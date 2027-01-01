package domain.compile.transform;

import wikidata.WikidataIds;

import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.WikidataApiClient;
import wikidata.api.WikidataApiClient.ApiStatement;
import domain.compile.CompiledStatementSource;
import domain.config.StatementClassSource.PropertyRole;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.provenance.WikidataStatementSource;
import wikidata.api.FactDemand;
import wikidata.api.FactDemandBinder;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Non-lossy LOAD enrichment: for each entity in the pool of a configured type,
 * load a property's <i>statements</i> (with qualifiers) and attach one statement
 * object per statement under {@code entityType.statementField}. A later
 * {@code reify(promote)} lifts these into top-level events (e.g. Nomination).
 *
 * <p>Statements + qualifiers are read from the {@code wbgetentities} action API
 * (a claim carries its mainsnak value AND its qualifiers), not from SPARQL: the
 * old {@code ?e p:Pxxx ?st . ?st ps:Pxxx ?value . OPTIONAL {?st pq:Pyyy ?q} +
 * SERVICE label} query soft-timed-out on WDQS and needed halve-retry + recovery
 * rounds. The action API doesn't drop tails, so all of that machinery is gone.
 *
 * <p>A statement object is stamped {@code statementType}, keyed by its statement
 * GUID (unique + stable), holds the main value under {@code valueField} plus each
 * qualifier under its field, and is named after its value. Value/qualifier entity
 * refs reuse an already-labelled pool object when one exists (by qid); any that
 * don't are named in one shared best-effort label pass.
 */
public class QualifierLoader {

    private WikidataApiClient api;
    private boolean deferLabels;
    private int discoveryLimit;
    private StatementFactDemands factDemands = StatementFactDemands.EMPTY;
    private work.CancellationToken cancellation = new work.CancellationToken();

    /** Override the action-API client (share one / inject a stub for tests). */
    public QualifierLoader api(WikidataApiClient api) {
        this.api = api;
        return this;
    }

    public QualifierLoader deferLabels(boolean defer) {
        deferLabels = defer;
        return this;
    }

    public QualifierLoader cancellation(work.CancellationToken token) {
        cancellation = token == null ? new work.CancellationToken() : token;
        return this;
    }

    /** Bounds only reverse subject discovery for inspection. Zero means production's
     * complete population, preserving generation semantics. */
    public QualifierLoader discoveryLimit(int limit) {
        discoveryLimit = Math.max(0, limit);
        return this;
    }

    public QualifierLoader factDemands(StatementFactDemands demands) {
        factDemands = demands == null ? StatementFactDemands.EMPTY : demands;
        return this;
    }

    private WikidataApiClient api() {
        if (api == null) {
            api = new WikidataApiClient(WikidataApiClient.DEFAULT_USER_AGENT);
        }
        return api;
    }

    public List<WikidataDynamicObject> enrich(
            Collection<WikidataDynamicObject> pool,
            QualifierLoadConfig cfg,
            WikidataSparqlClient client,
            GenerationLog log) {
        return enrichProperty(pool, cfg, client, log, "", List.of(), List.of());
    }

    /** Acquires each configured property once and stores the roles matched by each statement. */
    public List<WikidataDynamicObject> enrich(Collection<WikidataDynamicObject> pool,
            QualifierLoadConfig cfg, WikidataSparqlClient client, GenerationLog log,
            CompiledStatementSource source) {
        if (source.propertyRoles().isEmpty()) {
            return enrichProperty(pool, cfg, client, log, "", List.of(), source.excludedTypeQids());
        }
        Map<String, List<PropertyRole>> rolesByProperty = new LinkedHashMap<>();
        for (var role : source.propertyRoles()) {
            rolesByProperty.computeIfAbsent(role.propertyPid(), ignored -> new ArrayList<>()).add(role);
        }
        List<WikidataDynamicObject> created = new ArrayList<>();
        rolesByProperty.forEach((property, roles) -> created.addAll(enrichProperty(
                pool, cfg.withProperty(property), client, log, source.propertyRoleField(), roles,
                source.excludedTypeQids())));
        return created;
    }

    private List<WikidataDynamicObject> enrichProperty(Collection<WikidataDynamicObject> pool,
            QualifierLoadConfig cfg, WikidataSparqlClient client, GenerationLog log,
            String roleField, List<PropertyRole> propertyRoles, List<String> excludedTypes) {
        List<WikidataDynamicObject> created = new ArrayList<>();
        // Calendar models this build cannot translate, per qualifier field, for
        // this load only — never process-wide state that outlives the run.
        Map<String, java.util.Set<String>> untranslated = new java.util.TreeMap<>();
        if (pool == null || cfg == null || !cfg.valid()) {
            return created;
        }

        // Index the entityType pool (whose statements we reify) and the WHOLE pool
        // (so a value/qualifier ref reuses an already-labelled pool object by qid).
        Map<String, WikidataDynamicObject> byQid = new LinkedHashMap<>();
        Map<String, WikidataDynamicObject> poolByQid = new LinkedHashMap<>();
        for (WikidataDynamicObject o : pool) {
            if (o == null || o.qid() == null || !WikidataIds.isQid(o.qid())) {
                continue;
            }
            poolByQid.putIfAbsent(o.qid(), o);
            if (o.directClassNames().contains(cfg.entityType())) {
                byQid.putIfAbsent(o.qid(), o);
            }
        }

        String valueField = blankTo(cfg.valueField(), "value");
        String stmtType = blankTo(cfg.statementType(), cfg.statementField());
        GenerationLog sink = log == null ? GenerationLog.NOOP : log;

        // The allowed value set, read from ONE bound. This used to be an if/else over
        // two independent fields, so a model that set both had its type filter silently
        // ignored — a precedence nobody wrote down, applied at query time. The choice is
        // now made once at compile, and here there is nothing left to rank: an end is
        // bounded one way or it is not bounded at all (null = accept every value).
        Set<String> allowedValues = switch (cfg.objectBound().kind()) {
            case EXPLICIT -> new HashSet<>(cfg.objectBound().qids());
            case RELATION -> client == null ? null : new HashSet<>(
                    fetchValueQids(client, cfg.objectBound(), log));
            case UNBOUNDED -> null;
            // A selection is a REFERENCE, and only the project knows its members, so
            // compilation resolves it before anything executes. Arriving here means it
            // did not, which is a wiring fault rather than a data condition — silently
            // treating it as unbounded would scan Wikidata instead of saying so.
            case VOCABULARY -> throw new IllegalStateException(
                    "Selection bound '" + cfg.objectBound().selectionName()
                            + "' reached the loader unresolved");
        };

        if (cfg.linkPopulation() != null) {
            var published = cfg.linkPopulation().qids();
            if (published.isEmpty()) {
                throw new IllegalStateException("The published population “"
                        + cfg.linkPopulation().bound().selectionName() + "” is missing or empty.");
            }
            if (allowedValues == null) allowedValues = published;
            else allowedValues.retainAll(published);
        }

        // Discovery and materialization are separate graph operations. An explicit
        // vocabulary normally supplies both sets; a seeded target class can supply
        // only the reverse-traversal seeds while leaving forward statements open.
        Set<String> discoveryValues = cfg.hasDiscoveryValueQids()
                ? new HashSet<>(cfg.discoveryValueQids())
                : allowedValues;

        // POPULATION subjects: with no source-class members in the pool, discover the
        // entities that carry the statement property into the value domain, stamp
        // them the load type, and index them — before the empty-pool bail. Guarded by
        // the value set (no unbounded membership scan).
        if (cfg.discoverSubjects()
                && (discoveryValues != null || cfg.subjectBound().bounded())) {
            List<WikidataDynamicObject> discovered =
                    new PopulationSubjectLoader().cancellation(cancellation).discover(
                            pool, cfg.propertyPid(), discoveryValues,
                            cfg.objectBound(),
                            cfg.subjectBound(),
                            cfg.entityType(), cfg.valueDomainLabel(), client, log,
                            discoveryLimit);

            // SPARQL discovery yields QIDs only. Acquire the statement property, the
            // prospective role closure, and exactly the entity metadata those later
            // roles declare. Leaving metadata out here makes the fact store correctly
            // refuse the claims-only document later and downloads the same population
            // again merely to add aliases.
            List<String> newQids = new ArrayList<>();
            for (WikidataDynamicObject s : discovered) {
                if (s != null && s.qid() != null && WikidataIds.isQid(s.qid())) {
                    newQids.add(s.qid());
                }
            }
            if (!newQids.isEmpty()) {
                try {
                    api().facts().recordDemand(
                            "statement acquisition " + cfg.statementType(),
                            newQids, List.of(cfg.propertyPid()));
                    FactDemandBinder.bind(FactDemand.of(
                                    "statement acquisition", cfg.entityType(),
                                    List.of(cfg.propertyPid()),
                                    "load statements and qualifiers"),
                            newQids, api().facts(), "discovered statement subjects");
                    FactDemandBinder.Binding roleBinding = FactDemandBinder.bind(
                            factDemands.subjectDemands(), newQids, api().facts(),
                            "statement-subject role propagation");
                    LinkedHashSet<String> firstRequestPids = new LinkedHashSet<>();
                    firstRequestPids.add(cfg.propertyPid());
                    factDemands.subjectDemands().forEach(d ->
                            firstRequestPids.addAll(d.propertyPids()));
                    java.util.EnumSet<FactDemand.EntityMetadata> firstRequestMetadata =
                            java.util.EnumSet.of(FactDemand.EntityMetadata.LABEL);
                    factDemands.subjectDemands().forEach(d ->
                            firstRequestMetadata.addAll(d.metadata()));
                    Map<String, WikidataApiClient.ApiEntity> details;
                    try (GenerationLog.Group acquisition = sink.group(
                            "Acquire discovered " + cfg.entityType() + " subjects ("
                                    + newQids.size() + " entities, "
                                    + firstRequestPids.size() + " properties)")) {
                        details = api().getEntities(newQids,
                                new ArrayList<>(firstRequestPids), firstRequestMetadata,
                                FactDemand.labelLanguages(factDemands.subjectDemands()),
                                acquisition.batchSink());
                    }
                    if (log != null && (roleBinding.claimPairs() > 0
                            || roleBinding.metadataPairs() > 0)) {
                        log.message("Statement-subject propagation: retained "
                                + roleBinding.claimPairs() + " QID/property pair(s) for "
                                + roleBinding.consumers() + " downstream role consumer(s); "
                                + roleBinding.metadataPairs()
                                + " QID/metadata pair(s).\n");
                    }
                    for (WikidataDynamicObject s : discovered) {
                        WikidataApiClient.ApiEntity e = details.get(s.qid());
                        if (e != null && e.label() != null && !e.label().isBlank()) {
                            s.name(e.label());
                        }
                    }
                } catch (Exception e) {
                    if (Thread.currentThread().isInterrupted()) {
                        Thread.currentThread().interrupt();
                    }
                    // best effort: a subject keeps its QID label
                }
            }

            for (WikidataDynamicObject s : discovered) {
                if (s != null && s.qid() != null && WikidataIds.isQid(s.qid())) {
                    pool.add(s);   // a newly-discovered subject joins the shared pool
                    byQid.putIfAbsent(s.qid(), s);
                    poolByQid.putIfAbsent(s.qid(), s);
                }
            }
        }

        if (byQid.isEmpty()) {
            return created;
        }

        var qualifierPids = new LinkedHashSet<String>();
        if (cfg.qualifiers() != null) {
            for (QualifierLoadConfig.Qualifier q : cfg.qualifiers()) {
                if (q != null && q.pid() != null && WikidataIds.isPid(q.pid())) {
                    qualifierPids.add(q.pid());
                }
            }
        }
        propertyRoles.stream().map(PropertyRole::condition).filter(java.util.Objects::nonNull)
                .forEach(rule -> qualifierPids.add(rule.qualifierPid()));
        Set<String> retainedQualifiers = Set.copyOf(qualifierPids);
        var condition = cfg.qualifierCondition();
        if (condition != null) qualifierPids.add(condition.qualifierPid());

        Map<String, WikidataDynamicObject> refCache = new LinkedHashMap<>();

        try (GenerationLog.Group g = sink.group("Qualifier load " + cfg.entityType()
                + " " + cfg.propertyPid() + " (" + byQid.size() + " entities)")) {

            Map<String, List<ApiStatement>> statements = new LinkedHashMap<>();
            Map<String, ApiStatement> excludedValues;
            try {
                api().facts().recordDemand(
                        "statement acquisition " + cfg.statementType(),
                        byQid.keySet(), List.of(cfg.propertyPid()));
                var acquired = api().getStatements(new ArrayList<>(byQid.keySet()),
                        cfg.propertyPid(), List.copyOf(qualifierPids), g.batchSink());
                Set<String> allowed = allowedValues;
                for (String id : byQid.keySet()) {
                    statements.put(id, acquired.getOrDefault(id, List.of()).stream()
                            .filter(s -> condition == null || condition.matches(s.qualifiers()))
                            .filter(s -> allowed == null || allowed.contains(s.value())).toList());
                }
                var candidateValues = statements.values().stream().flatMap(List::stream)
                        .map(ApiStatement::value).toList();
                excludedValues = excludedValueTypes(api(), excludedTypes, candidateValues, g);
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) {
                    Thread.currentThread().interrupt();
                    return created;
                }
                g.message("WARNING: qualifier load via wbgetentities failed ("
                        + e.getMessage() + ") — generation cannot safely continue.\n");
                throw new IllegalStateException(
                        "Required qualifier statements could not be loaded completely", e);
            }

            Map<String, String> citationLabels = cfg.keepIndividualStatements()
                    ? citationLabels(statements, g) : Map.of();
            // One statement object per claim: its value + qualifiers.
            for (Map.Entry<String, WikidataDynamicObject> en : byQid.entrySet()) {
                WikidataDynamicObject entity = en.getValue();
                for (ApiStatement s : statements.get(en.getKey())) {
                    ApiStatement excludedType = excludedValues.get(s.value());
                    if (excludedType != null) {
                        g.message("Exclude " + entity.getDisplayName() + " (" + en.getKey() + ") → "
                                + s.value() + " because its Wikidata type is " + excludedType.value()
                                + " · " + WikidataStatementSource.statementUrl(s.id())
                                + " · " + WikidataStatementSource.statementUrl(excludedType.id()) + "\n");
                        continue;
                    }
                    Object value = "quantity".equals(s.valueType())
                            ? s.value() : ref(s.value(), poolByQid, refCache);
                    String valueLabel = value instanceof WikidataDynamicObject entityValue
                            ? entityValue.getDisplayName() : s.value();
                    Map<String, List<String>> evidenceQualifiers = s.qualifiers();
                    if (condition != null) {
                        // Filtering may read a qualifier not used by a field or a role.
                        evidenceQualifiers = new LinkedHashMap<>(s.qualifiers());
                        evidenceQualifiers.keySet().retainAll(retainedQualifiers);
                    }
                    var evidence = new WikidataStatementSource(s.id(), en.getKey(), cfg.propertyPid(),
                            s.value(), valueLabel, s.rank(), evidenceQualifiers,
                            s.references().stream().map(reference -> WikidataStatementSource.Reference.of(
                                    reference.hash(), reference.claims(), citationLabels)).toList());
                    var roles = propertyRoles.stream()
                            .filter(rule -> rule.matches(cfg.propertyPid(), s.qualifiers()))
                            .map(PropertyRole::role).distinct().toList();
                    if (!propertyRoles.isEmpty() && roles.isEmpty()) {
                        entity.addWikidataStatementSource(evidence);
                        continue;
                    }
                    var stmt = new WikidataDynamicObject(s.id(), valueLabel);
                    stmt.type(stmtType);
                    stmt.addWikidataStatementSource(evidence);
                    stmt.put(valueField, value);
                    if (!roles.isEmpty()) stmt.put(roleField, roles);
                    applyQualifiers(stmt, s, cfg, poolByQid, refCache,
                            untranslated);
                    entity.merge(cfg.statementField(), stmt);
                    created.add(stmt);
                }
            }

            if (!untranslated.isEmpty()) {
                untranslated.forEach((field, models) -> g.message(
                        "WARNING: " + field + " kept " + models.size()
                                + " value(s) untyped — calendar model(s) "
                                + String.join(", ", models)
                                + " cannot be translated, and reading them as "
                                + "Gregorian would misdate exactly the values "
                                + "unusual enough to state one.\n"));
            }

            bindFieldPopulations(created, cfg, api().facts(), sink);

            // Name the value/qualifier refs that weren't already pooled+labelled,
            // then let each statement's name follow its (now-labelled) value.
            if (!deferLabels) resolveRefLabels(refCache, g);
            for (WikidataDynamicObject stmt : created) {
                if (stmt.get(valueField) instanceof WikidataDynamicObject v) {
                    stmt.name(v.getDisplayName());
                }
            }

            g.message("Qualifier load " + cfg.entityType() + " " + cfg.propertyPid()
                    + " -> " + created.size() + " " + stmtType + " statements\n");
        }
        return created;
    }

    /** The configured value type exclusion applies regardless of which source supplies the candidate. */
    public static Map<String, ApiStatement> excludedValueTypes(WikidataApiClient api,
            List<String> excludedTypes, Collection<String> candidates, GenerationLog log) throws Exception {
        if (excludedTypes.isEmpty()) return Map.of();
        List<String> targets = candidates.stream().filter(WikidataIds::isQid).distinct().toList();
        if (targets.isEmpty()) return Map.of();

        try (GenerationLog.Group lookup = log.group("Read Wikidata value types for " + targets.size() + " items")) {
            api.facts().recordDemand("statement value type filter", targets, List.of("P31"));
            var types = api.getStatements(targets, "P31", List.of(), lookup.batchSink(),
                    WikidataApiClient.StatementDetail.RANKED);
            Map<String, ApiStatement> excluded = new LinkedHashMap<>();
            types.forEach((qid, claims) -> claims.stream()
                    .filter(claim -> !"deprecated".equals(claim.rank()) && excludedTypes.contains(claim.value()))
                    .findFirst().ifPresent(claim -> excluded.put(qid, claim)));
            return excluded;
        }
    }

    private Map<String, String> citationLabels(
            Map<String, List<WikidataApiClient.ApiStatement>> statements, GenerationLog log) {
        List<String> works = statements.values().stream().flatMap(List::stream)
                .flatMap(statement -> statement.references().stream())
                .flatMap(reference -> reference.claims()
                        .getOrDefault(WikidataStatementSource.Reference.STATED_IN, List.of()).stream())
                .filter(WikidataIds::isQid).distinct().toList();
        if (works.isEmpty()) return Map.of();
        try {
            Map<String, String> labels = new LinkedHashMap<>();
            api().getEntities(works, List.of(), log.batchSink()).forEach((id, work) -> {
                if (!work.label().isBlank()) labels.put(id, work.label());
            });
            return labels;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("Cited work label lookup cancelled");
        } catch (Exception failure) {
            log.message("Could not read labels for cited works: " + failure.getMessage());
            return Map.of();
        }
    }

    private void bindFieldPopulations(
            List<WikidataDynamicObject> statements,
            QualifierLoadConfig cfg,
            wikidata.api.WikidataFactStore facts,
            GenerationLog log) {
        if (statements == null || statements.isEmpty()) return;
        for (Map.Entry<String, List<FactDemand>> route : factDemands.fieldDemands().entrySet()) {
            LinkedHashSet<String> qids = new LinkedHashSet<>();
            for (WikidataDynamicObject statement : statements) {
                collectQids(statement.get(route.getKey()), qids);
            }
            FactDemandBinder.Binding binding = FactDemandBinder.bind(
                    route.getValue(), qids, facts,
                    "statement field " + cfg.statementType() + "." + route.getKey());
            if (binding.claimPairs() > 0 && log != null) {
                log.message("Statement-field propagation " + cfg.statementType() + "."
                        + route.getKey() + ": " + binding.entities() + " QID(s), "
                        + binding.claimPairs() + " planned property pair(s).\n");
            }
        }
    }

    private static void collectQids(Object value, Set<String> out) {
        if (value instanceof WikidataDynamicObject object) {
            if (WikidataIds.isQid(object.qid())) out.add(object.qid());
        } else if (value instanceof Collection<?> values) {
            values.forEach(item -> collectQids(item, out));
        }
    }

    /** Apply each configured qualifier from the statement onto the reified object,
     *  per its kind: ENTITY -> a (pool-unified) ref, YEAR -> a FlexibleDate parsed
     *  from the ISO time, STRING -> the raw literal. A {@code multi} qualifier keeps
     *  every value (e.g. co-nominees); a single one keeps the first. */
    private static void applyQualifiers(
            WikidataDynamicObject stmt, WikidataApiClient.ApiStatement s,
            QualifierLoadConfig cfg,
            Map<String, WikidataDynamicObject> poolByQid,
            Map<String, WikidataDynamicObject> refCache,
            Map<String, java.util.Set<String>> untranslated) {

        if (cfg.qualifiers() == null) {
            return;
        }
        for (QualifierLoadConfig.Qualifier q : cfg.qualifiers()) {
            if (q == null || q.pid() == null || !WikidataIds.isPid(q.pid())) {
                continue;
            }
            List<String> vals = s.qualifier(q.pid());
            if (vals.isEmpty()) {
                continue;
            }
            switch (q.kind() == null ? QualifierLoadConfig.Kind.STRING : q.kind()) {
                case ENTITY -> {
                    for (String vq : vals) {
                        if (!WikidataIds.isQid(vq)) {
                            continue;
                        }
                        WikidataDynamicObject ref = ref(vq, poolByQid, refCache);
                        if (q.multi()) {
                            stmt.merge(q.fieldName(), ref);
                        } else {
                            stmt.put(q.fieldName(), ref);
                            break;
                        }
                    }
                }
                case YEAR -> {
                    for (String value : vals) {
                        Integer year = parseYear(value);
                        if (year != null) {
                            putQualifier(stmt, q, new aux.FlexibleDate(year));
                            if (!q.multi()) break;
                        }
                    }
                }
                case DATE -> {
                    // The literal is read whole rather than mined for a year, so the
                    // precision it states survives — and so does its calendar, which
                    // the API attached to the value and only this parser reads back.
                    for (String value : vals) {
                        // An untranslatable calendar drops THAT value, not the
                        // statement: the rest of the reified record is still true.
                        aux.FlexibleDate date =
                                wikidata.CalendarModelCodec.readTimeReporting(
                                        value, model -> untranslated
                                                .computeIfAbsent(q.fieldName(),
                                                        k -> new java.util.TreeSet<>())
                                                .add(model));
                        if (date != null) {
                            putQualifier(stmt, q, date);
                            if (!q.multi()) break;
                        }
                    }
                }
                case STRING -> {
                    // Exact-language values win; untagged is a fallback only when
                    // the requested language has no answer. The shared codec also
                    // strips transport metadata from ordinary literal fields.
                    for (String text : wikidata.MonolingualTextCodec.select(
                            vals, q.language())) {
                        putQualifier(stmt, q, text);
                        if (!q.multi()) break;
                    }
                }
            }
        }
    }

    private static void putQualifier(
            WikidataDynamicObject statement,
            QualifierLoadConfig.Qualifier qualifier,
            Object value) {
        if (qualifier.multi()) {
            statement.merge(qualifier.fieldName(), value);
        } else {
            statement.put(qualifier.fieldName(), value);
        }
    }

    /** Resolve a QID to an already-labelled pool object, or a fresh QID-named ref
     *  (cached so a category shared across statements is one object, and labelled
     *  once by {@link #resolveRefLabels}). */
    private static WikidataDynamicObject ref(
            String qid, Map<String, WikidataDynamicObject> poolByQid,
            Map<String, WikidataDynamicObject> refCache) {
        WikidataDynamicObject pooled = poolByQid.get(qid);
        if (pooled != null) {
            return pooled;
        }
        return refCache.computeIfAbsent(qid, k -> new WikidataDynamicObject(k, k));
    }

    /** One shared best-effort wbgetentities labels pass over the fresh refs (values +
     *  qualifier entities not already in the pool). A failure leaves the QIDs. */
    private void resolveRefLabels(
            Map<String, WikidataDynamicObject> refCache, GenerationLog log) {
        List<String> qids = new ArrayList<>();
        for (WikidataDynamicObject o : refCache.values()) {
            if (o.getDisplayName().equals(o.qid())) {
                qids.add(o.qid());
            }
        }
        if (qids.isEmpty()) {
            return;
        }
        try {
            Map<String, WikidataApiClient.ApiEntity> details =
                    api().getEntities(qids, List.of(),
                            log == null ? null : log.batchSink());
            for (WikidataDynamicObject o : refCache.values()) {
                WikidataApiClient.ApiEntity e = details.get(o.qid());
                if (e != null && !e.label().isBlank()
                        && o.getDisplayName().equals(o.qid())) {
                    o.name(e.label());
                }
            }
        } catch (Exception e) {
            if (log != null) {
                log.message("Qualifier-load ref label resolution failed ("
                        + e.getMessage() + ") — some refs keep their QID.\n");
            }
        }
    }

    // Fetch the value set (the instances of the value type, e.g. the Oscar
    // categories) so the reify can keep only statements whose value is one of them.
    /**
     * The members of a relation bound — ALL of its targets, through ITS relation.
     *
     * <p>This read only the first target and assumed P31, so a bound naming two types,
     * or reaching through P279, or asking for descendants, executed as something
     * narrower than it said. Compilation had already stopped narrowing the bound; this
     * was the same loss one layer down.
     */
    private List<String> fetchValueQids(
            WikidataSparqlClient client, domain.config.EntityBound bound,
            GenerationLog log) {
        try {
            return RelationalObjectPopulationLoader.load(
                    client, bound, log, cancellation);
        } catch (java.util.concurrent.CancellationException cancelled) {
            throw cancelled;
        } catch (Exception e) {
            if (log != null) {
                log.message("Required value-domain acquisition failed: "
                        + e.getMessage() + "\n");
            }
            throw new IllegalStateException(
                    "Required value-domain acquisition failed for "
                            + bound.relationPid() + " into "
                            + String.join(", ", bound.qids()), e);
        }
    }

    // A time qualifier's ISO string reduces to its 4-digit year; a STRING/ENTITY
    // qualifier that is a bare year is handled leniently by the same regex.
    private static Integer parseYear(String s) {
        if (s == null) {
            return null;
        }
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(-?\\d{1,4})").matcher(s);
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    private static String blankTo(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s;
    }
}
