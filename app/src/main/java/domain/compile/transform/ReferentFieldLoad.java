package domain.compile.transform;

import wikidata.WikidataIds;

import wikidata.api.WikidataApiClient;
import domain.runtime.GenerationLog;
import domain.runtime.AcquiredFieldSource;
import domain.runtime.Quantity;
import domain.runtime.WikidataDynamicObject;
import domain.datasource.schema.FieldType;
import domain.config.FieldProductionKind;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.MembershipPattern;
import domain.config.FieldSemantics;
import domain.config.OwnedComponentSite;
import domain.config.RuleDirection;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import wikidata.api.FactDemand;
import wikidata.api.FactDemandBinder;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Loads a REFERENCED-only or OWNED_COMPONENT class's declared property-fields onto
 * its instances — the general form of "give a non-root identity holder its own fields." A
 * referenced-only class (e.g. {@code Nominee}, {@code ForWork}) has no membership
 * of its own and is never extracted as a root, so the normal field pipeline never
 * runs for it; its members only ever appear as referents. This pass closes that
 * gap: declaring {@code Nominee.type} (P31) or {@code ForWork.genre} (P136) makes
 * the field fill from each referent entity's outgoing claim for that property.
 *
 * <p>So <em>declaring the field IS the configuration</em> — nothing hardcoded.
 * Run AFTER {@link ReferentClassStamp} (referents must know their class) and after
 * a value domain / labels pass. Scope: OUTGOING property-fields — ENTITY (labelled
 * refs via {@code wbgetentities}) and literals including dates and numbers read off
 * the statements' mainsnak — so a referenced class
 * can carry its own attributes, e.g. a {@code Ceremony} with a {@code year}/{@code
 * date}. Incoming relations belong exclusively to the bounded rule-tree field query;
 * admitting them here would read the opposite claim direction, record false empty
 * coverage, and report a second contradictory field result. A SINGLE field takes the
 * first value, a COLLECTION keeps all; an already-populated field is left alone.
 */
public final class ReferentFieldLoad {
    private static final String ALIASES_FIELD = "@aliases";
    private static final String ALIASES_PROPERTY = "@aliases";
    private static final String SITELINKS_FIELD = "@sitelinks";
    private static final String SITELINKS_PROPERTY = "@sitelinks";

    /** Immutable model-derived property bundles retained on each producer's first
     * claims fetch. Population QIDs remain dynamic; the property closure does not. */
    public record AcquisitionManifest(Map<String, Set<String>> propertiesByClass) {
        public AcquisitionManifest {
            Map<String, Set<String>> frozen = new LinkedHashMap<>();
            if (propertiesByClass != null) propertiesByClass.forEach((name, pids) ->
                    frozen.put(name, pids == null ? Set.of()
                            : Collections.unmodifiableSet(new LinkedHashSet<>(pids))));
            propertiesByClass = Collections.unmodifiableMap(frozen);
        }
        public Set<String> propertiesFor(String className) {
            return propertiesByClass.getOrDefault(className, Set.of());
        }
    }

    /** Bounded, model-derived retention intentions registered before acquisition.
     *  {@code coveredPairs} were NOT registered: their declaration is already loaded for
     *  that entity, so nothing will ask again. */
    public record RetentionPlan(
            int classes, int entities, int factPairs, int coveredPairs) { }

    /** What a field load did: values assigned, and the entities it could NOT reach.
     *  Not a pass/fail flag — a load over thousands of entities normally answers for
     *  almost all of them, and throwing that away because one batch of 50 was
     *  unreachable both mis-states what is missing and makes the next run re-ask for
     *  everything. An entity that answered is covered even when it has no such
     *  property; only an unreached one is unresolved. */
    private record LoadOutcome(int loaded, Set<String> unavailable) {
        LoadOutcome {
            unavailable = unavailable == null ? Set.of() : Set.copyOf(unavailable);
        }
        boolean completed() { return unavailable.isEmpty(); }
        static LoadOutcome completed(int loaded) { return new LoadOutcome(loaded, Set.of()); }
    }

    private record EntityFieldBatch(
            Map<String, WikidataApiClient.ApiEntity> entities,
            Map<String, WikidataApiClient.ApiEntity> labels,
            Set<String> unavailable) {
        EntityFieldBatch {
            unavailable = unavailable == null ? Set.of() : Set.copyOf(unavailable);
        }
        static EntityFieldBatch unreached(Collection<String> qids) {
            return new EntityFieldBatch(Map.of(), Map.of(), new LinkedHashSet<>(qids));
        }
    }

    /** {@code ranked}: the statements are every non-deprecated one, not yet reduced to
     *  the truthy ones, because some field of the batch reads them under a qualifier
     *  condition — each field then selects its own (QualifierCondition.select). */
    private record LiteralFieldBatch(
            Map<String, Map<String, List<WikidataApiClient.ApiStatement>>> statements,
            Set<String> unavailable, boolean ranked) {
        LiteralFieldBatch {
            unavailable = unavailable == null ? Set.of() : Set.copyOf(unavailable);
        }
        LiteralFieldBatch(
                Map<String, Map<String, List<WikidataApiClient.ApiStatement>>> statements,
                Set<String> unavailable) {
            this(statements, unavailable, false);
        }
        static LiteralFieldBatch unreached(Collection<String> qids) {
            return new LiteralFieldBatch(Map.of(), new LinkedHashSet<>(qids));
        }
    }

    /** What a load did: values assigned, and the declarations it COMPLETED — the ones a
     *  later run can skip entirely rather than re-asking for the entities that had no
     *  answer. */
    public record Result(
            int loaded,
            java.util.List<domain.runtime.LoadedDeclaration> completed,
            java.util.List<domain.runtime.LoadedDeclaration> failed) {
        public Result(int loaded,
                      java.util.List<domain.runtime.LoadedDeclaration> completed) {
            this(loaded, completed, java.util.List.of());
        }

        public Result {
            completed = completed == null ? java.util.List.of() : List.copyOf(completed);
            failed = failed == null ? java.util.List.of() : List.copyOf(failed);
        }
    }

    private ReferentFieldLoad() {}

    /**
     * Announces every currently reachable class member's property closure before any
     * loader starts fetching. Loaders still record actual demand and may repeat these
     * idempotent plans; the preflight matters when one producer banks facts that a later
     * producer consumes, because eviction must know about that later use immediately.
     * Newly stamped kinds/components are picked up by the next convergence iteration.
     *
     * <p>A plan describes FUTURE use, so a declaration already loaded for an entity is
     * not planned again: nothing will ask for it, and a plan that covers every
     * conceivable fact makes every document equally worth keeping — which is no
     * ordering at all, at the exact moment the budget needs one. Coverage is scoped to
     * the declaring class: the same QID/PID may still be pending for another direct
     * class carried by that entity. Prospective closure properties have no declaration
     * on the producer class and therefore remain conservatively planned.
     */
    public static RetentionPlan planRetention(
            Collection<WikidataDynamicObject> pool,
            WikidataApiClient api,
            AcquisitionManifest manifest,
            Collection<domain.runtime.LoadedDeclaration> alreadyLoaded) {
        if (pool == null || api == null || manifest == null
                || manifest.propertiesByClass().isEmpty()) {
            return new RetentionPlan(0, 0, 0, 0);
        }
        record ClassPid(String className, String pid) { }
        Map<ClassPid, Set<String>> coveredByClassPid = new LinkedHashMap<>();
        if (alreadyLoaded != null) {
            for (domain.runtime.LoadedDeclaration done : alreadyLoaded) {
                if (done == null) continue;
                coveredByClassPid.computeIfAbsent(
                        new ClassPid(done.className(), clean(done.propertyPid())),
                        ignored -> new LinkedHashSet<>()).addAll(done.coveredQids());
            }
        }
        Map<String, Set<String>> qidsByClass = new LinkedHashMap<>();
        for (WikidataDynamicObject object : collectReachable(pool)) {
            if (object == null || !WikidataIds.isQid(object.qid())) continue;
            for (String className : object.directClassNames()) {
                if (!manifest.propertiesFor(className).isEmpty()) {
                    qidsByClass.computeIfAbsent(className, ignored -> new LinkedHashSet<>())
                            .add(object.qid());
                }
            }
        }
        int entities = 0;
        int pairs = 0;
        int covered = 0;
        for (Map.Entry<String, Set<String>> entry : qidsByClass.entrySet()) {
            entities += entry.getValue().size();
            for (String pid : manifest.propertiesFor(entry.getKey())) {
                Set<String> done = coveredByClassPid.getOrDefault(
                        new ClassPid(entry.getKey(), pid), Set.of());
                Set<String> wanted = new LinkedHashSet<>(entry.getValue());
                int before = wanted.size();
                wanted.removeAll(done);
                covered += before - wanted.size();
                if (wanted.isEmpty()) continue;
                FactDemandBinder.Binding binding = FactDemandBinder.bind(
                        FactDemand.of("semantic convergence", entry.getKey(),
                                List.of(pid), "load referent/kind/owned fields"),
                        wanted, api.facts(), "semantic preflight");
                pairs += Math.toIntExact(binding.claimPairs());
            }
        }
        return new RetentionPlan(qidsByClass.size(), entities, pairs, covered);
    }

    /** @return the number of (referent, field) values loaded. */
    public static int apply(
            GeneratedProjectModel model,
            Collection<WikidataDynamicObject> pool,
            WikidataApiClient api,
            GenerationLog log) {
        return load(model, pool, api, log, java.util.List.of()).loaded();
    }

    /**
     * As {@link #apply}, skipping declarations a previous run already completed.
     *
     * @param alreadyLoaded exact declaration/QID coverage recorded by the snapshot
     */
    public static Result load(
            GeneratedProjectModel model,
            Collection<WikidataDynamicObject> pool,
            WikidataApiClient api,
            GenerationLog log,
            Collection<domain.runtime.LoadedDeclaration> alreadyLoaded) {

        return load(model, pool, api, log, alreadyLoaded, false);
    }

    public static Result load(
            GeneratedProjectModel model,
            Collection<WikidataDynamicObject> pool,
            WikidataApiClient api,
            GenerationLog log,
            Collection<domain.runtime.LoadedDeclaration> alreadyLoaded,
            boolean deferLabels) {

        return load(model, pool, api, log, alreadyLoaded, deferLabels,
                compileManifest(model));
    }

    public static Result load(
            GeneratedProjectModel model,
            Collection<WikidataDynamicObject> pool,
            WikidataApiClient api,
            GenerationLog log,
            Collection<domain.runtime.LoadedDeclaration> alreadyLoaded,
            boolean deferLabels,
            AcquisitionManifest manifest) {
        java.util.Set<String> aliases = model == null ? java.util.Set.of()
                : model.classes().stream().filter(java.util.Objects::nonNull)
                .map(GeneratedClassModel::className)
                .collect(java.util.stream.Collectors.toSet());
        return load(model, pool, api, log, alreadyLoaded, deferLabels, manifest, aliases);
    }

    public static Result load(
            GeneratedProjectModel model,
            Collection<WikidataDynamicObject> pool,
            WikidataApiClient api,
            GenerationLog log,
            Collection<domain.runtime.LoadedDeclaration> alreadyLoaded,
            boolean deferLabels,
            AcquisitionManifest manifest,
            java.util.Set<String> aliasClasses) {

        return load(model, pool, api, log, alreadyLoaded, deferLabels, manifest,
                aliasClasses, java.util.Set.of());
    }

    public static Result load(
            GeneratedProjectModel model,
            Collection<WikidataDynamicObject> pool,
            WikidataApiClient api,
            GenerationLog log,
            Collection<domain.runtime.LoadedDeclaration> alreadyLoaded,
            boolean deferLabels,
            AcquisitionManifest manifest,
            java.util.Set<String> aliasClasses,
            java.util.Set<String> sitelinkClasses) {
        return load(model, pool, api, log, alreadyLoaded, deferLabels, manifest,
                aliasClasses, sitelinkClasses, null);
    }

    /** Enrich's claim loader, bounded to already selected objects and prepared fields. */
    public static Result loadSelected(GeneratedProjectModel model,
            Collection<WikidataDynamicObject> selected, WikidataApiClient api,
            GenerationLog log, SourceExecutionPlan plan,
            Collection<domain.runtime.LoadedDeclaration> alreadyLoaded) {
        return load(model, selected, api, log, alreadyLoaded, true, null,
                Set.of(), Set.of(), plan);
    }

    public static boolean hasSelectedClaims(GeneratedProjectModel model, SourceExecutionPlan plan) {
        return plan.steps().stream().filter(ReferentFieldLoad::isClaimStep).anyMatch(step -> {
            var target = step.target();
            var owner = model.findClass(target.className());
            if (!loadsHere(owner, model)
                    || target.fieldPath().contains(".")) return false;
            var field = target.contextual()
                    ? domain.config.OwnedFieldSources.effectiveField(model, owner,
                            new domain.config.OwnedComponentSite(target.className(),
                                    target.contextClassName(), target.contextFieldPath()),
                            target.fieldPath())
                    : domain.config.OwnedFieldSources.declaredField(model, target.className(),
                            target.fieldPath());
            return field != null && loadableType(field.type()) && loadsOutgoingClaim(field);
        });
    }

    private static Result load(
            GeneratedProjectModel model, Collection<WikidataDynamicObject> pool,
            WikidataApiClient api, GenerationLog log,
            Collection<domain.runtime.LoadedDeclaration> alreadyLoaded, boolean deferLabels,
            AcquisitionManifest manifest, Set<String> aliasClasses, Set<String> sitelinkClasses,
            SourceExecutionPlan selection) {
        if (model == null || pool == null || api == null) {
            return new Result(0, java.util.List.of());
        }
        Map<String, domain.runtime.LoadedDeclaration> known = new LinkedHashMap<>();
        if (alreadyLoaded != null) {
            for (domain.runtime.LoadedDeclaration d : alreadyLoaded) {
                if (d != null) known.put(d.key(), d);
            }
        }

        // Classes never extracted as roots, and their declared property-fields.
        Map<String, List<GeneratedFieldModel>> byClass = new LinkedHashMap<>();
        for (GeneratedClassModel c : model.classes()) {
            if (!loadsHere(c, model)) {
                continue;
            }
            MembershipPattern pattern = MembershipPattern.of(c, model);
            List<GeneratedFieldModel> fields = new ArrayList<>();
            for (GeneratedFieldModel f : c.effectiveFields(model)) {
                if (f != null && loadableType(f.type())
                        && (loadsOutgoingClaim(f)
                        || pattern == MembershipPattern.OWNED_COMPONENT)) {
                    fields.add(f);
                }
            }
            if (!fields.isEmpty() || sitelinkClasses != null
                    && sitelinkClasses.contains(c.className())) {
                byClass.put(c.className(), fields);
            }
        }
        if (byClass.isEmpty()) {
            return new Result(0, java.util.List.of());
        }

        // Index the referents by every direct class membership. Walk the WHOLE reachable
        // graph (entity field values), not just the top-level pool: a referent can
        // exist ONLY nested inside another record — e.g. a Ceremony is a qualifier
        // value (P805) of a Nomination, never an extraction subject, so it never
        // lands in the top-level pool the way Nominee/ForWork (which ARE subjects)
        // do. Flattening finds it regardless of which pool the caller passes.
        Map<String, List<WikidataDynamicObject>> referents = new LinkedHashMap<>();
        for (WikidataDynamicObject o : selection == null ? collectReachable(pool) : pool) {
            if (o == null || o.qid() == null || !WikidataIds.isQid(o.qid())) {
                continue;
            }
            for (String className : o.directClassNames()) {
                if (byClass.containsKey(className)) {
                    referents.computeIfAbsent(className, k -> new ArrayList<>()).add(o);
                }
            }
        }

        GenerationLog sink = log == null ? GenerationLog.NOOP : log;
        int loaded = 0;
        List<domain.runtime.LoadedDeclaration> completed = new ArrayList<>();
        List<domain.runtime.LoadedDeclaration> failed = new ArrayList<>();
        for (Map.Entry<String, List<GeneratedFieldModel>> e : byClass.entrySet()) {
            List<WikidataDynamicObject> classObjects = referents.get(e.getKey());
            if (classObjects == null || classObjects.isEmpty()) {
                continue;
            }
            for (ReferentGroup load : referentGroups(
                    model, e.getKey(), e.getValue(), classObjects)) {
                String loadKey = load.loadKey();
                List<WikidataDynamicObject> objs = load.objects();
                List<GeneratedFieldModel> fields = selection == null ? load.fields()
                        : load.fields().stream().flatMap(field -> selection.steps().stream()
                                .filter(step -> matchesSelectedClaim(model, e.getKey(), loadKey, field, step))
                                .map(step -> domain.config.FieldSourceBindings.projectedField(field,
                                        step.binding())))
                                .filter(ReferentFieldLoad::loadsOutgoingClaim).toList();
                if (selection != null && fields.isEmpty()) continue;
                boolean retainAliases = aliasClasses != null && aliasClasses.contains(e.getKey())
                        && objs.stream().anyMatch(value -> !value.isPart());
                boolean retainSitelinks = sitelinkClasses != null
                        && sitelinkClasses.contains(e.getKey())
                        && objs.stream().anyMatch(value -> !value.isPart());
                EntityFieldBatch entityBatch = loadEntityFields(
                        loadKey, fields, objs, known, api, sink, deferLabels,
                        retainAliases, retainSitelinks,
                        manifest == null ? Set.of() : manifest.propertiesFor(e.getKey()));
                for (WikidataDynamicObject obj : objs) {
                    WikidataApiClient.ApiEntity metadata = entityBatch.entities().get(obj.qid());
                    // Aliases name the Wikidata ENTITY, not an owned projection that merely
                    // borrows its QID (Name@Person.structuredName).
                    if (retainAliases && !obj.isPart() && metadata != null) {
                        obj.aliases(metadata.aliases());
                    }
                    if (retainSitelinks && !obj.isPart() && metadata != null) {
                        obj.enwikiTitle(metadata.enwikiTitle());
                    }
                }
                LiteralFieldBatch literalBatch = loadLiteralFields(
                        loadKey, fields, objs, known, api, sink);
                // A literal-only load parses statements, not ApiEntity metadata, so those
                // classes still need one identity pass. Where an entity request already ran,
                // its response answered this and the pass below asks for nothing.
                if (retainAliases) {
                    String aliasesKey = domain.runtime.LoadedDeclaration.key(
                            loadKey, ALIASES_FIELD, ALIASES_PROPERTY);
                    domain.runtime.LoadedDeclaration aliasesDone = known.get(aliasesKey);
                    Set<String> aliasesCovered = aliasesDone == null
                            ? new LinkedHashSet<>()
                            : new LinkedHashSet<>(aliasesDone.coveredQids());
                    // Coverage follows what the response ANSWERED, never what it was assumed
                    // to answer: an entity request carries aliases (WikidataApiClient
                    // .entityProps), and the entity says so itself, so a document fetched
                    // without them can never be banked as though it had them.
                    entityBatch.entities().forEach((qid, metadata) -> {
                        if (metadata.aliasesAnswered()) aliasesCovered.add(qid);
                    });
                    List<String> metadataQids = objs.stream()
                            .filter(obj -> !obj.isPart() && !aliasesCovered.contains(obj.qid()))
                            .map(WikidataDynamicObject::qid).distinct().toList();
                    if (!metadataQids.isEmpty()) {
                        try (GenerationLog.Group group = sink.group(
                                "Load entity aliases on " + e.getKey() + " for "
                                        + metadataQids.size() + " entities")) {
                            Map<String, List<String>> metadata =
                                    api.getAliases(metadataQids, group.batchSink());
                            for (WikidataDynamicObject obj : objs) {
                                List<String> aliases = metadata.get(obj.qid());
                                if (!obj.isPart() && aliases != null) obj.aliases(aliases);
                            }
                            aliasesCovered.addAll(metadata.keySet());
                        } catch (Exception ex) {
                            sink.message("Entity aliases on " + e.getKey() + " unavailable ("
                                    + ex.getMessage() + ") — field values remain usable.\n");
                        }
                    }
                    if (!aliasesCovered.isEmpty()) {
                        completed.add(new domain.runtime.LoadedDeclaration(
                                loadKey, ALIASES_FIELD, ALIASES_PROPERTY, aliasesCovered));
                    }
                }
                if (retainSitelinks) {
                    String sitelinksKey = domain.runtime.LoadedDeclaration.key(
                            loadKey, SITELINKS_FIELD, SITELINKS_PROPERTY);
                    domain.runtime.LoadedDeclaration sitelinksDone =
                            known.get(sitelinksKey);
                    Set<String> sitelinksCovered = sitelinksDone == null
                            ? new LinkedHashSet<>()
                            : new LinkedHashSet<>(sitelinksDone.coveredQids());
                    sitelinksCovered.addAll(entityBatch.entities().keySet());
                    List<String> metadataQids = objs.stream()
                            .filter(obj -> !obj.isPart()
                                    && !sitelinksCovered.contains(obj.qid()))
                            .map(WikidataDynamicObject::qid).distinct().toList();
                    if (!metadataQids.isEmpty()) {
                        try (GenerationLog.Group group = sink.group(
                                "Load English Wikipedia article correspondence on "
                                        + e.getKey() + " for " + metadataQids.size()
                                        + " entities")) {
                            Map<String, WikidataApiClient.ApiEntity> metadata =
                                    api.getEntities(metadataQids, List.of(),
                                            Set.of(FactDemand.EntityMetadata.SITELINKS),
                                            group.batchSink());
                            for (WikidataDynamicObject obj : objs) {
                                WikidataApiClient.ApiEntity entity = metadata.get(obj.qid());
                                if (!obj.isPart() && entity != null) {
                                    obj.enwikiTitle(entity.enwikiTitle());
                                }
                            }
                            sitelinksCovered.addAll(metadata.keySet());
                        } catch (Exception ex) {
                            sink.message("English Wikipedia article correspondence on "
                                    + e.getKey() + " unavailable (" + ex.getMessage()
                                    + ") — other field values remain usable.\n");
                        }
                    }
                    if (!sitelinksCovered.isEmpty()) {
                        completed.add(new domain.runtime.LoadedDeclaration(
                                loadKey, SITELINKS_FIELD, SITELINKS_PROPERTY,
                                sitelinksCovered));
                    }
                }
                for (GeneratedFieldModel f : fields) {
                    String pid = clean(f.mapping().propertyPid());
                    String key = domain.runtime.LoadedDeclaration.key(
                            loadKey, f.name(), pid);
                    domain.runtime.LoadedDeclaration done = known.get(key);
                    Set<String> coveredQids = done == null
                            ? Set.of() : new LinkedHashSet<>(done.coveredQids());
                    Set<String> currentQids = new LinkedHashSet<>();
                    for (WikidataDynamicObject obj : objs) currentQids.add(obj.qid());
                    if (!coveredQids.isEmpty() && coveredQids.containsAll(currentQids)) {
                        sink.message("Referent field " + e.getKey() + "." + f.name()
                                + " (" + pid + ") already loaded for " + currentQids.size()
                                + " entities — skipped.\n");
                        completed.add(new domain.runtime.LoadedDeclaration(
                                loadKey, f.name(), pid, currentQids));
                        continue;
                    }
                    List<WikidataDynamicObject> uncovered = objs.stream()
                            .filter(obj -> !coveredQids.contains(obj.qid()))
                            .toList();
                    LoadOutcome outcome = loadField(
                            model, loadKey, uncovered, f, sink, entityBatch, literalBatch);
                    if (selection != null) {
                        for (var object : uncovered) {
                            if (object.get(f.name()) == null) {
                                object.recordFieldAnswer(f.name(),
                                        !outcome.unavailable().contains(object.qid()));
                            }
                        }
                    }
                    loaded += outcome.loaded();
                    // Coverage is per ENTITY, not per declaration: everything asked about
                    // that an answer came back for is covered — including an entity that
                    // simply has no such property — and only the entities no batch reached
                    // stay unresolved. Reporting the whole declaration as unresolved because
                    // one batch of 50 failed both overstated what is missing (4,972 entities
                    // named for ~150 real failures) and made the next run re-ask for all of
                    // it.
                    Set<String> nowCovered = new LinkedHashSet<>(currentQids);
                    nowCovered.removeAll(outcome.unavailable());
                    if (!nowCovered.isEmpty()) {
                        completed.add(new domain.runtime.LoadedDeclaration(
                                loadKey, f.name(), pid, nowCovered));
                    } else if (done != null) {
                        // Nothing new was reached; keep the coverage an earlier run earned.
                        completed.add(done);
                    }
                    if (!outcome.completed()) {
                        failed.add(new domain.runtime.LoadedDeclaration(
                                loadKey, f.name(), pid, outcome.unavailable()));
                    }
            }
            }
        }
        return new Result(loaded, List.copyOf(completed), List.copyOf(failed));
    }

    private static boolean matchesSelectedClaim(GeneratedProjectModel model, String className,
            String loadKey, GeneratedFieldModel field, SourceExecutionPlan.Step step) {
        var target = step.target();
        if (!isClaimStep(step)
                || !target.fieldPath().equals(field.name())
                || !model.isSameOrSubclass(className, target.className())) {
            return false;
        }
        if (!target.contextual()) return className.equals(loadKey)
                || domain.config.OwnedFieldSources.override(
                        domain.config.OwnedFieldSources.ownershipField(model,
                                domain.config.OwnedComponentSite.parse(loadKey)),
                        target.fieldPath()) == null;
        return loadKey.equals(new domain.config.OwnedComponentSite(target.className(),
                target.contextClassName(), target.contextFieldPath()).key());
    }

    private static boolean isClaimStep(SourceExecutionPlan.Step step) {
        return WikidataDatasourceProvider.ID.equals(step.recipe().providerId())
                && WikidataDatasourceProvider.PROPERTY_VALUE.equals(step.recipe().operationId())
                && step.target().slot() == domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE;
    }

    private record ReferentGroup(
            String loadKey, List<GeneratedFieldModel> fields,
            List<WikidataDynamicObject> objects) { }

    /** Owned instances carry their production site, so each site gets its own sources. */
    private static List<ReferentGroup> referentGroups(
            GeneratedProjectModel model, String className,
            List<GeneratedFieldModel> defaults, List<WikidataDynamicObject> objects) {
        GeneratedClassModel target = model.findClass(className);
        if (target == null || MembershipPattern.of(target, model)
                != MembershipPattern.OWNED_COMPONENT) {
            return List.of(new ReferentGroup(className, defaults, objects));
        }
        Map<String, List<WikidataDynamicObject>> bySourceContext = new LinkedHashMap<>();
        for (WikidataDynamicObject object : objects) {
            domain.config.OwnedComponentSite site =
                    domain.config.OwnedComponentSite.parse(object.typeKey());
            if (site == null || !className.equals(site.targetClass())) continue;
            GeneratedFieldModel ownership =
                    domain.config.OwnedFieldSources.ownershipField(model, site);
            String contextKey = ownership == null
                    || ownership.ownedFieldSources().isEmpty()
                    ? className : site.key();
            bySourceContext.computeIfAbsent(contextKey, ignored -> new ArrayList<>())
                    .add(object);
        }
        List<ReferentGroup> groups = new ArrayList<>();
        // An owned class is admitted with every loadable field, since a site override may
        // give a field the property its shared default lacks. Each group loads only the
        // fields that, in its own context, name a property.
        List<GeneratedFieldModel> sharedLoadable = defaults.stream()
                .filter(ReferentFieldLoad::loadsOutgoingClaim)
                .toList();
        bySourceContext.forEach((key, values) -> {
            if (className.equals(key)) {
                if (!sharedLoadable.isEmpty()) {
                    groups.add(new ReferentGroup(className, sharedLoadable, values));
                }
                return;
            }
            domain.config.OwnedComponentSite site =
                    domain.config.OwnedComponentSite.parse(key);
            List<GeneratedFieldModel> fields =
                    domain.config.OwnedFieldSources
                            .effectiveFields(model, target, site).stream()
                            .filter(field -> field != null && loadableType(field.type())
                                    && loadsOutgoingClaim(field))
                            .toList();
            if (!fields.isEmpty()) groups.add(new ReferentGroup(key, fields, values));
        });
        return List.copyOf(groups);
    }

    /**
     * Every entity class may gain members outside its own root query (population
     * subjects, graph traversal, role references, classification). Therefore every
     * non-statement class participates; populated fields and declaration coverage make
     * this incremental. Statement classes remain on the qualifier/reification path.
     */
    /** A statement class is reified rather than loaded, and a class of another domain
     *  keeps only the identity and label of each linked instance: its fields are that
     *  domain's to acquire. */
    private static boolean loadsHere(GeneratedClassModel clazz, GeneratedProjectModel model) {
        return clazz != null && !clazz.isReferenced()
                && MembershipPattern.of(clazz, model) != MembershipPattern.REIFIED;
    }

    private static boolean loadableType(FieldType t) {
        return t == FieldType.ENTITY || literalType(t);
    }

    private static boolean literalType(FieldType t) {
        return t == FieldType.DATE || t == FieldType.NUMBER
                || t == FieldType.STRING || t == FieldType.TEXT || t == FieldType.IMAGE;
    }

    /** This pass reads claims stored on the class member itself. The rule-tree
     * extractor owns incoming relations and logs their bounded SPARQL batches. */
    private static boolean loadsOutgoingClaim(GeneratedFieldModel field) {
        return field != null
                && !field.mapping().sourceType().filledAfterExtraction()
                && WikidataIds.isPid(clean(field.mapping().propertyPid()))
                // Scoped edges acquire only their selected owners during extraction.
                // A later catch-up read must not populate the field for other owners.
                && !(field.mapping().productionKind() == FieldProductionKind.CHILD_OBJECTS
                        && (field.mapping().startingSubjects() != null
                            || field.mapping().additionalRelation() != null
                            || !field.mapping().allowedTypeQids().isEmpty()
                            || !field.mapping().excludedTypeQids().isEmpty()
                            || field.mapping().qualifierCondition() != null))
                // Entity fields can genuinely point either way. Literal/media fields
                // are statement values stored on the member and are the reason this
                // pass also supports old programmatic models whose direction default
                // predates their explicit field type.
                && (field.type() != FieldType.ENTITY
                    || FieldSemantics.effectiveDirection(field)
                            == RuleDirection.ROOT_TO_ITEM);
    }

    private static LoadOutcome loadField(
            GeneratedProjectModel model,
            String className,
            List<WikidataDynamicObject> objs,
            GeneratedFieldModel field, GenerationLog log,
            EntityFieldBatch entityBatch, LiteralFieldBatch literalBatch) {
        return field.type() == FieldType.ENTITY
                ? loadEntityField(model, className, objs, field, log, entityBatch)
                : loadLiteralField(className, objs, field, log, literalBatch);
    }

    /** Fetch all entity-valued sibling fields together. wbgetentities returns the
     * complete claims document for an entity, so asking once per PID only downloads
     * the same body repeatedly (notably Name.givenName + Name.familyName). */
    private static EntityFieldBatch loadEntityFields(
            String className, List<GeneratedFieldModel> fields,
            List<WikidataDynamicObject> objs,
            Map<String, domain.runtime.LoadedDeclaration> known,
            WikidataApiClient api, GenerationLog log, boolean deferLabels,
            boolean retainAliases, boolean retainSitelinks,
            Set<String> prospectivePids) {
        Set<String> qids = new LinkedHashSet<>();
        Set<String> pids = new LinkedHashSet<>();
        for (GeneratedFieldModel field : fields) {
            if (field.type() != FieldType.ENTITY) continue;
            String pid = clean(field.mapping().propertyPid());
            domain.runtime.LoadedDeclaration done = known.get(
                    domain.runtime.LoadedDeclaration.key(
                            className, field.name(), pid));
            Set<String> covered = done == null ? Set.of()
                    : new LinkedHashSet<>(done.coveredQids());
            Set<String> fieldQids = new LinkedHashSet<>();
            for (WikidataDynamicObject obj : objs) {
                if (!covered.contains(obj.qid()) && obj.get(field.name()) == null) {
                    qids.add(obj.qid());
                    fieldQids.add(obj.qid());
                    pids.add(pid);
                }
            }
            api.facts().recordDemand(className, fieldQids, List.of(pid));
        }
        if (qids.isEmpty()) {
            return new EntityFieldBatch(Map.of(), Map.of(), Set.of());
        }
        int declaredPidCount = pids.size();
        pids.addAll(prospectivePids);
        FactDemandBinder.bind(FactDemand.of(
                        "semantic field acquisition", className, pids,
                        "retain sibling and prospective kind/owned properties"),
                qids, api.facts(), "referent entity fields");

        Map<String, WikidataApiClient.ApiEntity> details;
        Set<String> unavailable;
        int plannedBatches = WikidataApiClient.entityBatchCount(qids.size());
        try (GenerationLog.Group group = log.group("Load " + declaredPidCount
                + " referent field(s) on " + className + " for " + qids.size()
                + " entities in " + plannedBatches + " batch request(s) of up to "
                + WikidataApiClient.ENTITY_BATCH_SIZE
                + " entities; retain " + pids.size() + " planned property slice(s) ("
                + String.join(", ", pids) + ")")) {
            // Partial, not all-or-nothing: what the reachable batches answered is real
            // data, and an entity that answered without the property genuinely lacks it.
            // Only the entities no batch reached are unresolved.
            WikidataApiClient.PartialEntities partial = api.getEntityClaimsPartial(
                    new ArrayList<>(qids), new ArrayList<>(pids),
                    metadataProjection(!deferLabels, retainAliases, retainSitelinks),
                    group.batchSink());
            details = partial.entities();
            unavailable = new LinkedHashSet<>(partial.unavailableQids());
            if (!unavailable.isEmpty()) {
                log.message("Referent entity fields on " + className + ": "
                        + unavailable.size() + " of " + qids.size()
                        + " entities unreachable in " + partial.failedBatches()
                        + " batch(es); the rest were loaded.\n");
            }
        } catch (Exception ex) {
            if (Thread.currentThread().isInterrupted()) {
                Thread.currentThread().interrupt();
                throw new java.util.concurrent.CancellationException(
                        "Referent field load interrupted");
            }
            log.message("Referent entity fields on " + className + " failed ("
                    + ex.getMessage() + ")\n");
            return EntityFieldBatch.unreached(qids);
        }

        Set<String> valueQids = new LinkedHashSet<>();
        for (WikidataApiClient.ApiEntity entity : details.values()) {
            for (String pid : pids) valueQids.addAll(entity.entityQids(pid));
            for (GeneratedFieldModel field : fields) {
                if (field.type() == FieldType.ENTITY && !valueQualifier(className, field).isBlank()) {
                    valueQids.addAll(entityValues(className, field, entity));
                }
            }
        }
        Map<String, WikidataApiClient.ApiEntity> labels;
        if (deferLabels) {
            return new EntityFieldBatch(details, Map.of(), unavailable);
        }
        try (GenerationLog.Group group = log.group("Resolve " + valueQids.size()
                + " value label(s) for " + className)) {
            labels = valueQids.isEmpty() ? Map.of()
                    : api.getEntities(new ArrayList<>(valueQids), List.of(),
                    Set.of(FactDemand.EntityMetadata.LABEL), group.batchSink());
        } catch (Exception ex) {
            labels = Map.of();
        }
        return new EntityFieldBatch(details, labels, unavailable);
    }

    private static Set<FactDemand.EntityMetadata> metadataProjection(
            boolean label, boolean aliases, boolean sitelinks) {
        java.util.EnumSet<FactDemand.EntityMetadata> metadata =
                java.util.EnumSet.noneOf(FactDemand.EntityMetadata.class);
        if (label) metadata.add(FactDemand.EntityMetadata.LABEL);
        if (aliases) metadata.add(FactDemand.EntityMetadata.ALIASES);
        if (sitelinks) metadata.add(FactDemand.EntityMetadata.SITELINKS);
        return metadata;
    }

    /**
     * Properties that a member of {@code producerClass} may need after its kind is
     * known. wbgetentities already sends the complete claims body, so retaining this
     * model-derived closure on the FIRST evidence fetch avoids downloading that body
     * again after classification. Parsing and declaration coverage remain separate:
     * this only tells the run-scoped fact store what portion of the answer to bank.
     */
    public static AcquisitionManifest compileManifest(GeneratedProjectModel model) {
        return compileManifest(model, List.of());
    }

    /**
     * The semantic field closure plus facts consumed after convergence.  An entity
     * response contains the complete claims body, so a finalizer's prospective P31
     * demand must be retained by the earlier P570 (for example) fetch rather than
     * causing the same population to be downloaded again during finalization.
     */
    public static AcquisitionManifest compileManifest(
            GeneratedProjectModel model, Collection<FactDemand> downstreamDemands) {
        Map<String, Set<String>> byClass = new LinkedHashMap<>();
        for (FactDemand demand : factDemands(model)) {
            byClass.computeIfAbsent(demand.targetClass(), ignored -> new LinkedHashSet<>())
                    .addAll(demand.propertyPids());
        }
        if (downstreamDemands != null) for (FactDemand demand : downstreamDemands) {
            if (demand == null || demand.targetClass().isBlank()) continue;
            byClass.computeIfAbsent(demand.targetClass(), ignored -> new LinkedHashSet<>())
                    .addAll(demand.propertyPids());
        }
        return new AcquisitionManifest(byClass);
    }

    /**
     * Model-derived semantic property closure in the shared pipeline-demand form.
     * The QID population is bound later, after role stamping or kind classification
     * makes instances of the target class reachable.
     */
    public static List<FactDemand> factDemands(GeneratedProjectModel model) {
        List<FactDemand> out = new ArrayList<>();
        if (model == null) return out;
        for (GeneratedClassModel clazz : model.classes()) {
            if (!loadsHere(clazz, model)) continue;
            Set<String> pids = prospectivePids(model, clazz.className());
            if (!pids.isEmpty()) {
                out.add(FactDemand.of(
                        "semantic convergence", clazz.className(), pids,
                        "load declared referent/kind fields and owned-component closure"));
            }
        }
        return List.copyOf(out);
    }

    private static Set<String> prospectivePids(
            GeneratedProjectModel model, String producerClass) {
        GeneratedClassModel producer = model == null
                ? null : model.findClass(producerClass);
        if (producer == null) return Set.of();
        Set<String> producerPids = new LinkedHashSet<>();
        for (GeneratedFieldModel field : producer.effectiveFields(model)) {
            if (loadsOutgoingClaim(field)) {
                producerPids.add(clean(field.mapping().propertyPid()));
            }
        }
        if (producer.ownedClass()) {
            for (MembershipPattern.OwnedBy ownedBy :
                    MembershipPattern.ownedBy(producer, model)) {
                domain.config.OwnedComponentSite site =
                        new domain.config.OwnedComponentSite(
                                producer.className(), ownedBy.ownerClass(),
                                ownedBy.fieldName());
                for (GeneratedFieldModel field :
                        domain.config.OwnedFieldSources.effectiveFields(
                                model, producer, site)) {
                    if (loadsOutgoingClaim(field)) {
                        producerPids.add(clean(field.mapping().propertyPid()));
                    }
                }
            }
        }
        // Sibling entity and literal fields share the same physical claims response.
        // Bank all of them on the first entity-valued/evidence fetch.
        Set<String> planned = new LinkedHashSet<>(producerPids);
        collectOwnedPropertyClosure(model, producerClass, planned,
                new LinkedHashSet<>());
        for (var rule : model.entityKindRules()) {
            if (rule == null || !rule.isConfigured()
                    || !producerPids.contains(rule.propertyPid())) continue;
            collectOwnedPropertyClosure(model, rule.className(), planned,
                    new LinkedHashSet<>());
        }
        return Collections.unmodifiableSet(planned);
    }

    /**
     * The properties an entity of these KINDS will be asked about once it has one —
     * each class's own declarations, following its owned components.
     *
     * <p>Shared so the two places that fetch kind evidence bank the same closure. The
     * classifier's own fetch is the only one a model gets when it does not expose the
     * evidence property as a field: without this it would retain P31 alone, and every
     * property those entities need after classification would be fetched again.
     */
    public static Set<String> kindPropertyClosure(
            GeneratedProjectModel model, Collection<String> classNames) {
        Set<String> pids = new LinkedHashSet<>();
        if (model == null || classNames == null) return pids;
        Set<String> visited = new LinkedHashSet<>();
        for (String className : classNames) {
            collectOwnedPropertyClosure(model, className, pids, visited);
        }
        return Collections.unmodifiableSet(pids);
    }

    private static void collectOwnedPropertyClosure(
            GeneratedProjectModel model, String className, Set<String> pids,
            Set<String> visited) {
        if (className == null || !visited.add(className)) return;
        GeneratedClassModel clazz = model.findClass(className);
        if (clazz == null) return;
        for (GeneratedFieldModel field : clazz.effectiveFields(model)) {
            if (loadsOutgoingClaim(field)) {
                pids.add(clean(field.mapping().propertyPid()));
            }
            if (field.type() != FieldType.ENTITY) continue;
            GeneratedClassModel target = model.findClass(field.entityClassName());
            boolean owned = field.mapping().productionKind()
                    == FieldProductionKind.OWNED_COMPONENT
                    || target != null && target.ownedClass();
            if (owned && target != null) {
                GeneratedClassModel declaring = model.declaringClass(field);
                domain.config.OwnedComponentSite site =
                        new domain.config.OwnedComponentSite(
                                target.className(), declaring == null
                                        ? clazz.className() : declaring.className(),
                                field.name());
                collectOwnedPropertyClosure(model, target, site, pids, visited);
            }
        }
    }

    private static void collectOwnedPropertyClosure(
            GeneratedProjectModel model, GeneratedClassModel target,
            domain.config.OwnedComponentSite site, Set<String> pids,
            Set<String> visited) {
        if (target == null || site == null || !visited.add(site.key())) return;
        for (GeneratedFieldModel field :
                domain.config.OwnedFieldSources.effectiveFields(
                        model, target, site)) {
            if (loadsOutgoingClaim(field)) {
                pids.add(clean(field.mapping().propertyPid()));
            }
            if (field.type() != FieldType.ENTITY) continue;
            GeneratedClassModel nested = model.findClass(field.entityClassName());
            if (nested == null || !(field.mapping().productionKind()
                    == FieldProductionKind.OWNED_COMPONENT || nested.ownedClass())) continue;
            GeneratedClassModel declaring = model.declaringClass(field);
            collectOwnedPropertyClosure(model, nested,
                    new domain.config.OwnedComponentSite(nested.className(),
                            declaring == null ? target.className() : declaring.className(),
                            field.name()), pids, visited);
        }
    }

    /** Fetch literal siblings from one claims body, just as entity-valued sibling
     * fields are grouped above. Parsing remains per PID and assignment per field. */
    private static LiteralFieldBatch loadLiteralFields(
            String className, List<GeneratedFieldModel> fields,
            List<WikidataDynamicObject> objs,
            Map<String, domain.runtime.LoadedDeclaration> known,
            WikidataApiClient api, GenerationLog log) {
        Set<String> qids = new LinkedHashSet<>();
        Set<String> pids = new LinkedHashSet<>();
        boolean ranked = false;
        for (GeneratedFieldModel field : fields) {
            if (!literalType(field.type())) continue;
            ranked |= field.mapping().qualifierCondition() != null
                    || !valueQualifier(className, field).isBlank();
            String pid = clean(field.mapping().propertyPid());
            domain.runtime.LoadedDeclaration done = known.get(
                    domain.runtime.LoadedDeclaration.key(
                            className, field.name(), pid));
            Set<String> covered = done == null ? Set.of()
                    : new LinkedHashSet<>(done.coveredQids());
            Set<String> fieldQids = new LinkedHashSet<>();
            for (WikidataDynamicObject obj : objs) {
                if (!covered.contains(obj.qid()) && obj.get(field.name()) == null) {
                    qids.add(obj.qid());
                    fieldQids.add(obj.qid());
                    pids.add(pid);
                }
            }
            api.facts().recordDemand(className, fieldQids, List.of(pid));
        }
        if (qids.isEmpty()) return new LiteralFieldBatch(Map.of(), Set.of());
        FactDemandBinder.bind(FactDemand.of(
                        "semantic literal acquisition", className, pids,
                        "retain sibling literal properties"),
                qids, api.facts(), "referent literal fields");

        try (GenerationLog.Group group = log.group("Load " + pids.size()
                + " literal referent fields on " + className + " for " + qids.size()
                + " entities (" + String.join(", ", pids) + ")")) {
            // Partial, for the same reason as the entity batch above: the entities a
            // reachable batch answered for are loaded and covered; only unreached ones
            // stay unresolved.
            WikidataApiClient.PartialStatements partial = ranked
                    ? api.getStatementsByPropertyPartial(
                            new ArrayList<>(qids), new ArrayList<>(pids), group.batchSink(),
                            WikidataApiClient.StatementBatchCommitter.NONE,
                            WikidataApiClient.StatementDetail.RANKED)
                    : api.getStatementsByPropertyPartial(
                            new ArrayList<>(qids), new ArrayList<>(pids), group.batchSink());
            if (!partial.unavailableQids().isEmpty()) {
                log.message("Referent literal fields on " + className + ": "
                        + partial.unavailableQids().size() + " of " + qids.size()
                        + " entities unreachable in " + partial.failedBatches()
                        + " batch(es); the rest were loaded.\n");
            }
            return new LiteralFieldBatch(partial.statements(),
                    new LinkedHashSet<>(partial.unavailableQids()), ranked);
        } catch (Exception ex) {
            if (Thread.currentThread().isInterrupted()) {
                Thread.currentThread().interrupt();
                throw new java.util.concurrent.CancellationException(
                        "Referent field load interrupted");
            }
            log.message("Referent literal fields on " + className + " failed ("
                    + ex.getMessage() + ")\n");
            return LiteralFieldBatch.unreached(qids);
        }
    }

    /** The entities of THIS field that no batch reached — the class-wide unavailable
     *  set narrowed to the ones this field actually asked about. */
    private static Set<String> unreachedOf(
            Collection<String> asked, Set<String> unavailable) {
        if (unavailable.isEmpty()) return Set.of();
        Set<String> out = new LinkedHashSet<>(asked);
        out.retainAll(unavailable);
        return out;
    }

    /** The entities still MISSING this field. A populated field is left alone at
     *  assignment, so fetching for it downloads a property that is already known and
     *  throws the answer away — on a re-run over a whole domain that is most of the
     *  requests. Filtering here makes the cost proportional to what is missing. */
    private static List<String> qidsMissing(
            List<WikidataDynamicObject> objs, GeneratedFieldModel field) {
        List<String> qids = new ArrayList<>(objs.size());
        for (WikidataDynamicObject o : objs) {
            if (o.get(field.name()) == null) {
                qids.add(o.qid());
            }
        }
        return qids;
    }

    /** Literal values read from the selected statements. */
    private static LoadOutcome loadLiteralField(
            String className, List<WikidataDynamicObject> objs,
            GeneratedFieldModel field, GenerationLog log, LiteralFieldBatch batch) {

        String pid = clean(field.mapping().propertyPid());
        List<String> qids = qidsMissing(objs, field);
        if (qids.isEmpty()) {
            return LoadOutcome.completed(0);
        }

        Map<String, List<WikidataApiClient.ApiStatement>> stmts =
                batch.statements().getOrDefault(pid, Map.of());
        Set<String> unreached = unreachedOf(qids, batch.unavailable());

        boolean collection = field.cardinality() != null
                && field.cardinality().isCollection();
        boolean date = field.type() == FieldType.DATE;
        boolean image = field.type() == FieldType.IMAGE;
        boolean number = field.type() == FieldType.NUMBER;
        String qualifier = valueQualifier(className, field);
        // Configuration is invariant for the whole field. Resolve it before touching
        // any object so an invalid language fails immediately rather than part-way
        // through a large population, and do not repeat the same work per entity.
        String literalLanguage = date || image || number ? ""
                : wikidata.WikidataLanguageDefaults.literalCode(
                        field.mapping().valueLanguage());
        // Calendar models this build cannot translate, for THIS field and this load.
        java.util.Set<String> untranslatedCalendars = new java.util.TreeSet<>();
        int loaded = 0;
        for (WikidataDynamicObject o : objs) {
            if (o.get(field.name()) != null) {
                continue;
            }
            List<WikidataApiClient.ApiStatement> ss = stmts.get(o.qid());
            if (ss != null && batch.ranked()) {
                ss = wikidata.QualifierCondition.select(ss,
                        field.mapping().qualifierCondition(),
                        WikidataApiClient.ApiStatement::rank,
                        WikidataApiClient.ApiStatement::qualifiers);
            }
            if (ss == null || ss.isEmpty()) {
                continue;
            }
            List<Object> values = new ArrayList<>();
            List<String> rawValues = qualifier.isBlank() ? ss.stream()
                    .map(WikidataApiClient.ApiStatement::value)
                    .filter(java.util.Objects::nonNull)
                    .toList() : ss.stream().filter(statement -> !statement.value().isBlank())
                    .findFirst().map(statement -> statement.qualifier(qualifier)).orElse(List.of());
            List<String> selectedValues = date || image || number
                    ? rawValues
                    : wikidata.MonolingualTextCodec.select(
                            rawValues, literalLanguage);
            for (String selected : selectedValues) {
                String raw = date ? selected : image
                        ? wikidata.MonolingualTextCodec.text(selected) : selected;
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                // An untranslatable calendar drops that value rather than the load.
                Object v;
                if (date) {
                    v = wikidata.CalendarModelCodec.readTimeReporting(raw,
                            model -> untranslatedCalendars.add(model));
                } else if (image) {
                    String label = wikidata.explore.CommonsMedia.fileName(raw);
                    v = new domain.runtime.WikidataMediaValue(
                            label, wikidata.explore.CommonsMedia.filePathUrl(raw),
                            wikidata.explore.CommonsMedia.isSvg(label));
                } else if (number) {
                    // Keep the numeric literal in the same form as SPARQL extraction.
                    Quantity quantity = Quantity.from(raw, field.unit());
                    v = quantity != null && Double.isFinite(quantity.amount()) ? raw : null;
                } else {
                    v = raw;
                }
                if (v != null) {
                    values.add(v);
                }
            }
            if (values.isEmpty()) {
                continue;
            }
            o.put(field.name(), collection ? values : values.get(0));
            AcquiredFieldSource.wikidata(o, field.name(), pid, field.mapping().propertyLabel(),
                    RuleDirection.ROOT_TO_ITEM.name());
            loaded++;
        }
        log.message("Semantic completion " + className + "." + field.name()
                + " (" + pid + "): checked " + qids.size()
                + " previously missing member(s), added " + loaded
                + " value(s), " + unreached.size() + " unavailable.\n");
        if (!untranslatedCalendars.isEmpty() && log != null) {
            log.message("WARNING: " + className + "." + field.name()
                    + " kept value(s) untyped — calendar model(s) "
                    + String.join(", ", untranslatedCalendars)
                    + " cannot be translated, and reading them as Gregorian would "
                    + "misdate exactly the values unusual enough to state one.\n");
        }
        return new LoadOutcome(loaded, unreached);
    }

    private static LoadOutcome loadEntityField(
            GeneratedProjectModel model,
            String className,
            List<WikidataDynamicObject> objs,
            GeneratedFieldModel field, GenerationLog log,
            EntityFieldBatch batch) {

        String pid = clean(field.mapping().propertyPid());
        List<String> qids = qidsMissing(objs, field);
        if (qids.isEmpty()) {
            return LoadOutcome.completed(0);
        }

        Set<String> unreached = unreachedOf(qids, batch.unavailable());

        boolean collection = field.cardinality() != null
                && field.cardinality().isCollection();
        Set<String> allowedQids = FieldValueRestrictions.allowedQids(model, field);
        int loaded = 0;
        for (WikidataDynamicObject o : objs) {
            WikidataApiClient.ApiEntity e = batch.entities().get(o.qid());
            if (e == null || o.get(field.name()) != null) {
                continue;   // no data, or already populated
            }
            List<WikidataDynamicObject> values = new ArrayList<>();
            for (String vq : entityValues(className, field, e)) {
                // Referent loading runs after the ordinary transform sequence. Apply
                // the field's authored vocabulary here as well, before a later semantic
                // iteration can stamp the referent as a member of its target class.
                // Otherwise an empty restricted field is treated as missing, reloaded,
                // and the values the restriction removed become class instances.
                if (!allowedQids.isEmpty() && !allowedQids.contains(vq)) {
                    continue;
                }
                WikidataApiClient.ApiEntity le = batch.labels().get(vq);
                String label = le == null || le.label() == null || le.label().isBlank()
                        ? vq : le.label();
                values.add(new WikidataDynamicObject(vq, label));
            }
            if (values.isEmpty()) {
                continue;
            }
            o.put(field.name(), collection ? values : values.get(0));
            AcquiredFieldSource.wikidata(o, field.name(), pid, field.mapping().propertyLabel(),
                    RuleDirection.ROOT_TO_ITEM.name());
            loaded++;
        }
        log.message("Semantic completion " + className + "." + field.name()
                + " (" + pid + "): checked " + qids.size()
                + " previously missing member(s), added " + loaded
                + " value(s), " + unreached.size() + " unavailable.\n");

        // NOTE: the DESCRIPTIVE vocabulary for this field's target (e.g. Nominee.type ->
        // NomineeType) is NOT built here — that is done post-prune from the SERVED pool
        // by DescriptiveVocabularyBuild, so it lists exactly the types that survive
        // (a type whose only bearer was pruned must not linger in the vocabulary).
        return new LoadOutcome(loaded, unreached);
    }

    private static String valueQualifier(String loadKey, GeneratedFieldModel field) {
        return field.mapping().readsPropertyQualifier() && OwnedComponentSite.parse(loadKey) != null
                ? field.mapping().qualifierPid() : "";
    }

    private static List<String> entityValues(String loadKey, GeneratedFieldModel field,
            WikidataApiClient.ApiEntity entity) {
        String pid = clean(field.mapping().propertyPid());
        String qualifier = valueQualifier(loadKey, field);
        var condition = field.mapping().qualifierCondition();
        if (!qualifier.isBlank()) {
            return entity.claimsWhere(pid, condition).stream()
                    .filter(statement -> !statement.value().isBlank()).limit(1)
                    .flatMap(statement -> statement.qualifier(qualifier).stream())
                    .filter(WikidataIds::isQid).distinct().toList();
        }
        String language = wikidata.WikidataLanguageDefaults.entityQid(field.mapping().valueLanguage());
        return language.isBlank() && condition == null
                ? entity.entityQids(pid) : entity.entityQidsInLanguage(pid, language, condition);
    }

    /** Delegates to the one graph walk the snapshot writer also uses, so a field load
     *  sees exactly the objects that will be saved. */
    private static List<WikidataDynamicObject> collectReachable(
            Collection<WikidataDynamicObject> roots) {
        return domain.runtime.WikidataObjectGraph.reachable(roots);
    }

    private static String clean(String s) {
        if (s == null) {
            return "";
        }
        s = s.trim();
        int slash = s.lastIndexOf('/');
        return slash >= 0 ? s.substring(slash + 1) : s;
    }
}
