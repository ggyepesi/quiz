package domain.build;

import domain.datasource.EntityRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.graph.execution.RelationRouteExecutor;
import domain.datasource.graph.store.InMemoryGraphStore;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.wikidata.WikidataRelationRouteSpec;
import domain.datasource.schema.FieldType;
import domain.provenance.WikidataStatementSource;
import wikidata.WikidataIds;
import wikidata.WikidataSparqlClient;
import wikidata.api.WikidataApiClient;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.LinkPopulationBound;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Fills entity collections from finite, explicitly configured Wikidata routes. */
public final class WikidataRelationRouteFieldAcquisition {
    private WikidataRelationRouteFieldAcquisition() { }

    public static Result apply(
            GeneratedProjectModel model,
            List<WikidataDynamicObject> pool,
            SourceExecutionPlan plan,
            WikidataApiClient api,
            WikidataSparqlClient sparql,
            GenerationLog log,
            work.CancellationToken cancellation) throws Exception {
        if (model == null || pool == null || pool.isEmpty() || plan == null) {
            return new Result(0, 0, List.of(), List.of());
        }
        GenerationLog sink = log == null ? GenerationLog.NOOP : log;
        List<Declaration> declarations = declarations(model, plan);
        if (declarations.isEmpty()) return new Result(0, 0, List.of(), List.of());
        WikidataGraphAdjacencyAcquisition acquirer =
                new WikidataGraphAdjacencyAcquisition(api, sparql, sink, cancellation);
        InMemoryGraphStore store = new InMemoryGraphStore();
        return apply(model, pool, plan, sink, acquirer, store, pool, api);
    }

    /** Run-scoped entry used by the source family so fixed-point passes share acquired
     * adjacency and never ask the same route edge from the network twice. */
    static Result apply(
            GeneratedProjectModel model,
            List<WikidataDynamicObject> pool,
            SourceExecutionPlan plan,
            GenerationLog log,
            WikidataGraphAdjacencyAcquisition acquirer,
            InMemoryGraphStore store,
            List<WikidataDynamicObject> dependencies,
            WikidataApiClient api) throws Exception {
        if (model == null || pool == null || pool.isEmpty() || plan == null) {
            return new Result(0, 0, List.of(), List.of());
        }
        GenerationLog sink = log == null ? GenerationLog.NOOP : log;
        List<Declaration> declarations = declarations(model, plan);
        if (declarations.isEmpty()) return new Result(0, 0, List.of(), List.of());
        int fields = 0;
        int values = 0;
        LinkedHashSet<EntityRef> incomplete = new LinkedHashSet<>();
        LinkedHashSet<EntityRef> unavailable = new LinkedHashSet<>();

        for (Declaration declaration : declarations) {
            List<WikidataDynamicObject> reachable =
                    domain.runtime.WikidataObjectGraph.reachable(pool);
            Map<EntityRef, List<WikidataDynamicObject>> owners = owners(
                    model, dependencies == pool ? reachable : pool, declaration);
            if (owners.isEmpty()) continue;
            owners.values().stream().flatMap(List::stream).forEach(owner ->
                    owner.clearWikidataRelationRouteMatches(
                            declaration.owner().className(), declaration.field().name()));
            var routes = declaration.spec().routes();
            var fieldPath = declaration.owner().className() + "." + declaration.field().name();
            var publication = declaration.publication();
            RelationRouteExecutor.Result result;
            if (publication != null && WikidataRelationRouteSpec.isDirectIncomingProperty(routes)) {
                var route = routes.getFirst();
                var subjects = publication.qids().stream().sorted().map(EntityRef::wikidata).toList();
                sink.message("Read outgoing " + route.steps().getFirst().relation().relationId()
                        + " from " + subjects.size() + " saved members of “"
                        + publication.bound().selectionName() + "” and match to "
                        + owners.size() + " owners of " + fieldPath + ".\n");
                result = RelationRouteExecutor.executeIncomingFrom(
                        store, route, owners.keySet(), subjects, acquirer);
            } else {
                sink.message("Follow " + routes.size() + " bounded route(s) for " + fieldPath
                        + " from " + owners.size() + " owner(s).\n");
                result = RelationRouteExecutor.execute(
                        store, routes, List.copyOf(owners.keySet()), acquirer);
            }
            fields++;
            incomplete.addAll(result.incomplete());
            unavailable.addAll(result.unavailable());
            if (declaration.spec().readsLabels()) {
                if (result.incomplete().isEmpty() && result.unavailable().isEmpty()) {
                    values += storeLabels(declaration, owners, result, acquirer, api, sink, unavailable);
                }
                continue;
            }
            Map<EntityRef, WikidataDynamicObject> references = references(
                    model, dependencies == pool ? reachable
                            : domain.runtime.WikidataObjectGraph.reachable(dependencies),
                    declaration);
            for (Map.Entry<EntityRef, List<WikidataDynamicObject>> owner : owners.entrySet()) {
                for (RelationRouteExecutor.Match match : result.matches(owner.getKey())) {
                    EntityRef terminal = match.terminal();
                    if (!EntityRef.WIKIDATA.equals(terminal.namespace())
                            || !WikidataIds.isQid(terminal.id())
                            || (declaration.publication() != null
                                    && !declaration.publication().qids().contains(terminal.id()))) continue;
                    List<domain.provenance.WikidataStatementSource> evidence =
                            statementSources(match.path(), acquirer);
                    WikidataDynamicObject reference = declaration.spec().existingMembersOnly()
                            ? references.get(terminal) : references.computeIfAbsent(
                            terminal, ignored -> new WikidataDynamicObject(
                                    terminal.id(), terminal.id()));
                    for (WikidataDynamicObject copy : owner.getValue()) {
                        // A route links; it does not admit. The reference stays bare, and
                        // the ordinary referent stamping decides its class exactly as for
                        // a property-loaded value. On a reference cycle, reuse the
                        // compatible typed member already in the pool; a genuinely new
                        // terminal remains bare and cannot grow the authored population.
                        if (reference != null && mergeReference(copy, declaration.field().name(), reference)) {
                            domain.runtime.AcquiredFieldSource.wikidata(copy,
                                    declaration.field().name(), "", match.route().label(), "");
                            values++;
                        }
                        copy.addWikidataRelationRouteMatch(
                                new domain.provenance.WikidataRelationRouteMatch(
                                        declaration.owner().className(),
                                        declaration.field().name(),
                                        match.route().id(), match.route().label(),
                                        new domain.provenance.WikidataSource(terminal.id()),
                                        domain.provenance.WikidataRelationRouteMatch.Status.MATCHED,
                                        evidence.stream().map(domain.provenance
                                                .WikidataStatementSource::statement).toList()));
                        evidence.forEach(copy::addWikidataStatementSource);
                    }
                }
            }
        }
        sink.message("Wikidata relation routes: " + values + " field value(s) on "
                + fields + " field(s); " + incomplete.size() + " incomplete and "
                + unavailable.size() + " unavailable adjacency node(s).\n");
        return new Result(fields, values, List.copyOf(incomplete),
                List.copyOf(unavailable));
    }

    private static int storeLabels(Declaration declaration, Map<EntityRef, List<WikidataDynamicObject>> owners,
            RelationRouteExecutor.Result matches, WikidataGraphAdjacencyAcquisition acquirer,
            WikidataApiClient api, GenerationLog log,
            LinkedHashSet<EntityRef> unavailable) throws Exception {
        String language = declaration.spec().labelLanguage();
        List<String> qids = owners.keySet().stream().flatMap(owner -> matches.matches(owner).stream())
                .map(match -> match.terminal().id()).distinct().toList();
        Map<String, WikidataApiClient.ApiEntity> labels = Map.of();
        if (!qids.isEmpty()) {
            if (api == null) throw new IllegalStateException("Related Wikidata labels need the entity API.");
            try (GenerationLog.Group group = log.group("Read " + language + " labels of " + qids.size()
                    + " related Wikidata items")) {
                var response = api.getEntityLabelsPartial(qids, java.util.Set.of(language), group.batchSink());
                labels = response.entities();
                if (!response.unavailableQids().isEmpty()) {
                    response.unavailableQids().stream().map(EntityRef::wikidata).forEach(unavailable::add);
                    return 0;
                }
            }
        }

        int count = 0;
        String field = declaration.field().name();
        for (var entry : owners.entrySet()) {
            var texts = new LinkedHashSet<String>();
            var evidence = new LinkedHashSet<WikidataStatementSource>();
            for (var match : matches.matches(entry.getKey())) {
                var answer = labels.get(match.terminal().id());
                var label = answer == null || answer.exactLabels() == null
                        ? null : answer.exactLabels().get(language);
                if (label == null || label.isBlank()) {
                    texts.clear();
                    evidence.clear();
                    break;
                }
                texts.add(label);
                evidence.addAll(statementSources(match.path(), acquirer));
            }
            var values = List.copyOf(texts);
            for (var owner : entry.getValue()) {
                if (texts.isEmpty()) owner.remove(field);
                else {
                    if (!values.equals(owner.get(field))) {
                        owner.put(field, values);
                        count += values.size();
                    }
                    evidence.forEach(owner::addWikidataStatementSource);
                }
                owner.recordFieldAnswer(field, true);
            }
        }
        return count;
    }

    private static Map<EntityRef, WikidataDynamicObject> references(
            GeneratedProjectModel model,
            List<WikidataDynamicObject> pool,
            Declaration declaration) {
        LinkedHashMap<EntityRef, WikidataDynamicObject> result = new LinkedHashMap<>();
        for (WikidataDynamicObject object : pool) {
            if (object == null || !object.hasTypeStamp()
                    || !WikidataIds.isQid(object.qid())
                    || !domain.config.EntityRepresentations.fieldAccepts(
                            model, declaration.field().entityClassName(),
                            object.directClassNames())) continue;
            result.putIfAbsent(EntityRef.wikidata(object.qid()), object);
        }
        return result;
    }

    /** Merge by source identity, replacing an older bare copy with the compatible typed
     * pool member without counting that replacement as a newly acquired route value. */
    private static boolean mergeReference(
            WikidataDynamicObject owner, String field, WikidataDynamicObject reference) {
        Object existing = owner.get(field);
        if (existing instanceof WikidataDynamicObject value
                && value.qid().equals(reference.qid())) {
            if (value != reference && !value.hasTypeStamp() && reference.hasTypeStamp()) {
                owner.put(field, reference);
            }
            return false;
        }
        if (existing instanceof List<?> values) {
            for (int index = 0; index < values.size(); index++) {
                Object value = values.get(index);
                if (value instanceof WikidataDynamicObject dynamic
                        && dynamic.qid().equals(reference.qid())) {
                    if (dynamic != reference && !dynamic.hasTypeStamp()
                            && reference.hasTypeStamp()) {
                        List<Object> replacement = new ArrayList<>(values);
                        replacement.set(index, reference);
                        owner.put(field, replacement);
                    }
                    return false;
                }
            }
        }
        owner.merge(field, reference);
        return true;
    }

    private static List<Declaration> declarations(
            GeneratedProjectModel model, SourceExecutionPlan plan) {
        List<Declaration> result = new ArrayList<>();
        for (SourceExecutionPlan.Step step : plan.steps(BindingScope.FIELD_VALUE)) {
            WikidataRelationRouteSpec spec = step.prepared()
                    .configuration(WikidataRelationRouteSpec.class);
            if (spec == null) continue;
            GeneratedClassModel owner = model.findClass(step.target().className());
            GeneratedFieldModel field = domain.config.OwnedFieldSources
                    .declaredField(model, step.target().className(),
                            step.target().fieldPath());
            if (owner == null || field == null) {
                throw new IllegalArgumentException("Relation-route source targets unknown field "
                        + step.target().className() + "." + step.target().fieldPath());
            }
            if (step.target().fieldPath().contains(".")) {
                throw new IllegalArgumentException(
                        "Relation-route sources currently require a top-level field: "
                                + step.target().className() + "."
                                + step.target().fieldPath());
            }
            boolean matchingType = spec.readsLabels() ? field.type() == FieldType.STRING
                    : field.type() == FieldType.ENTITY && !field.entityClassName().isBlank();
            if (!matchingType || field.cardinality() != FieldCardinality.COLLECTION) {
                throw new IllegalArgumentException("Relation-route target "
                        + owner.className() + "." + field.name()
                        + (spec.readsLabels() ? " must be a collection of text values"
                                : " must be a collection of a configured entity class"));
            }
            var bound = field.linkPopulationBound();
            var publication = bound == null ? null : bound.resolve(model.findClass(field.entityClassName()));
            if (bound != null && (publication == null || publication.qids().isEmpty())) {
                throw new IllegalStateException(owner.className() + "." + field.name()
                        + " needs the published population “" + bound.selectionName() + "” from "
                        + field.entityClassName() + ".");
            }
            result.add(new Declaration(owner, field, step.target(), spec, publication));
        }
        return List.copyOf(result);
    }

    private static Map<EntityRef, List<WikidataDynamicObject>> owners(
            GeneratedProjectModel model,
            List<WikidataDynamicObject> pool,
            Declaration declaration) {
        LinkedHashMap<EntityRef, List<WikidataDynamicObject>> result =
                new LinkedHashMap<>();
        for (WikidataDynamicObject object : pool) {
            if (object == null || !WikidataIds.isQid(object.qid())
                    || !FieldSourceTargeting.applies(model, object,
                            declaration.owner(), declaration.target())) continue;
            result.computeIfAbsent(EntityRef.wikidata(object.qid()),
                    ignored -> new ArrayList<>()).add(object);
        }
        return result;
    }

    /**
     * The Wikidata statements that made one route path true, as the owner's ordinary
     * statement provenance. A statement step and the qualifier step that reads it are
     * one statement; a property edge without a statement id (none was returned) is
     * left out rather than recorded as an anonymous claim.
     */
    private static List<WikidataStatementSource> statementSources(
            List<domain.datasource.graph.store.GraphEdge> path, WikidataGraphAdjacencyAcquisition acquirer) {
        List<domain.provenance.WikidataStatementSource> sources = new ArrayList<>();
        for (int index = 0; index < path.size(); index++) {
            domain.datasource.graph.store.GraphEdge edge = path.get(index);
            domain.datasource.wikidata.WikidataRouteRelation relation =
                    domain.datasource.wikidata.WikidataRouteRelation.parse(edge.relation());
            if (relation == null || edge.provenanceId().isBlank()) continue;
            switch (relation.kind()) {
                case PROPERTY -> {
                    if (edge.target() instanceof EntityRef object) {
                        sources.add(new domain.provenance.WikidataStatementSource(
                                edge.provenanceId(), edge.source().id(), relation.pid(),
                                object.id(), ""));
                    }
                }
                case STATEMENT_VALUE -> {
                    var statement = acquirer.retainedStatement(edge.provenanceId());
                    if (statement != null && edge.target() instanceof EntityRef object) {
                        var references = statement.references().stream()
                                .map(ref -> new WikidataStatementSource.Reference(ref.hash(), ref.claims())).toList();
                        sources.add(new WikidataStatementSource(statement.id(), edge.source().id(), relation.pid(),
                                object.id(), "", statement.rank(), statement.qualifiers(), references));
                    }
                }
                case STATEMENT -> {
                    String subject = edge.source().id();
                    Map<String, List<String>> qualifiers = Map.of();
                    if (index + 1 < path.size()) {
                        domain.datasource.graph.store.GraphEdge next = path.get(index + 1);
                        domain.datasource.wikidata.WikidataRouteRelation read =
                                domain.datasource.wikidata.WikidataRouteRelation.parse(
                                        next.relation());
                        if (read != null && read.kind()
                                == domain.datasource.wikidata.WikidataRouteRelation.Kind.QUALIFIER
                                && next.target() instanceof EntityRef value) {
                            qualifiers = Map.of(read.pid(), List.of(value.id()));
                        }
                    }
                    sources.add(new domain.provenance.WikidataStatementSource(
                            edge.provenanceId(), subject, relation.pid(), "", "",
                            "normal", qualifiers, List.of()));
                }
                case QUALIFIER -> { }
            }
        }
        return List.copyOf(sources);
    }

    private record Declaration(
            GeneratedClassModel owner,
            GeneratedFieldModel field,
            SourceBindingTarget target,
            WikidataRelationRouteSpec spec,
            LinkPopulationBound.Publication publication) { }

    public record Result(
            int fields,
            int values,
            List<EntityRef> incomplete,
            List<EntityRef> unavailable) {
        public Result {
            incomplete = incomplete == null ? List.of() : List.copyOf(incomplete);
            unavailable = unavailable == null ? List.of() : List.copyOf(unavailable);
        }
        public boolean complete() { return incomplete.isEmpty() && unavailable.isEmpty(); }
    }
}
