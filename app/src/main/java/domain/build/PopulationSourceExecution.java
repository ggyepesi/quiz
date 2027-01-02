package domain.build;

import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.acquisition.AcquiredPopulation;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.api.acquisition.PopulationRequest;
import domain.datasource.api.acquisition.ClassPopulationOperation;
import wikidata.WikidataIds;
import dataset.DomainStorage;
import domain.curation.ManualCuration;
import domain.curation.ReviewedAdmission;
import domain.config.RuleDirection;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.ImportedPopulationInputs;
import domain.config.MembershipPattern;
import domain.datasource.wikidata.CurrentReferencePopulation;
import domain.compile.rule.RuleNode;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectRegistry;
import domain.datasource.EntityRef;
import domain.datasource.api.acquisition.PopulationSource;

import java.util.Collection;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** Applies a resolved class-population step to the existing extraction rule. */
public final class PopulationSourceExecution {
    private PopulationSourceExecution() { }

    public static Resolution noPopulation() {
        return new Resolution(Resolution.Kind.NONE, List.of(), List.of(), null, "");
    }

    /** One answer to how a class receives its root instances in every run scope. */
    public record Resolution(
            Kind kind, List<String> qids, List<String> selectionNames,
            SourceExecutionPlan.Step step, String reason,
            List<WikidataDynamicObject> materializedObjects,
            Map<EntityRef, List<PopulationSource>> sources) {
        public enum Kind {
            LOCAL_SOURCE,
            LOCAL_ACQUISITION,
            LOCAL_ACQUIRED,
            IMPORTED_POPULATION,
            IMPORTED_MATERIALIZED,
            NONE
        }

        public Resolution(Kind kind, List<String> qids, List<String> selectionNames,
                SourceExecutionPlan.Step step, String reason) {
            this(kind, qids, selectionNames, step, reason, List.of());
        }

        public Resolution(Kind kind, List<String> qids, List<String> selectionNames,
                SourceExecutionPlan.Step step, String reason, List<WikidataDynamicObject> materializedObjects) {
            this(kind, qids, selectionNames, step, reason, materializedObjects, Map.of());
        }

        public Resolution {
            qids = List.copyOf(qids == null ? List.of() : qids);
            selectionNames = List.copyOf(
                    selectionNames == null ? List.of() : selectionNames);
            reason = reason == null ? "" : reason;
            materializedObjects = List.copyOf(
                    materializedObjects == null ? List.of() : materializedObjects);
        }

        public boolean available() { return kind != Kind.NONE; }
        public boolean importedPopulation() { return kind == Kind.IMPORTED_POPULATION; }
        public boolean importedMaterialized() { return kind == Kind.IMPORTED_MATERIALIZED; }
        public boolean pendingAcquisition() { return kind == Kind.LOCAL_ACQUISITION; }

        public boolean ranked() {
            if (step == null) return false;
            var acquisition = step.prepared().configuration(PopulationAcquisition.class);
            return acquisition != null && acquisition.ranked();
        }

        /** A preview can materialize a prefix without changing which members qualify. */
        public Resolution sampled(int limit) {
            if (!ranked() || limit == PipelineLimits.AS_CONFIGURED || qids.size() <= limit) return this;
            var members = qids.subList(0, limit);
            var retained = new LinkedHashMap<EntityRef, List<PopulationSource>>();
            for (String qid : members) {
                var identity = EntityRef.wikidata(qid);
                if (sources.containsKey(identity)) retained.put(identity, sources.get(identity));
            }
            return new Resolution(kind, members, selectionNames, step, reason, materializedObjects,
                    Map.copyOf(retained));
        }

        /** Whether this resolved population still has identities for Wikidata to materialize. */
        public boolean requiresRootQuery() {
            return switch (kind) {
                case LOCAL_SOURCE -> true;
                case LOCAL_ACQUISITION -> throw new IllegalStateException(
                        "Population source must be acquired before planning its root query");
                case LOCAL_ACQUIRED, IMPORTED_POPULATION -> !qids.isEmpty();
                case IMPORTED_MATERIALIZED -> !qidsRequiringAcquisition().isEmpty();
                case NONE -> false;
            };
        }
        public List<String> qidsRequiringAcquisition() {
            if (!importedMaterialized()) return qids;
            java.util.Set<String> materialized = materializedObjects.stream()
                    .map(WikidataDynamicObject::getIdentifier)
                    .collect(java.util.stream.Collectors.toSet());
            return qids.stream().filter(qid -> !materialized.contains(qid)).toList();
        }

        public RuleNode apply(RuleNode root) {
            return switch (kind) {
                // An offline caller resolved without a plan and carries no step; its
                // rule is already compiled, so there is nothing to adapt.
                case LOCAL_SOURCE -> step == null
                        ? root : PopulationSourceExecution.apply(root, step);
                case LOCAL_ACQUISITION -> throw new IllegalStateException(
                        "Population source must be acquired before it is applied");
                case LOCAL_ACQUIRED -> {
                    PopulationSourceExecution.applyExact(root, qids);
                    root.orderedExplicitPopulation(ranked());
                    yield root;
                }
                case IMPORTED_POPULATION -> PopulationSourceExecution.applyExact(root, qids);
                case IMPORTED_MATERIALIZED -> PopulationSourceExecution.applyExact(
                        root, qidsRequiringAcquisition());
                case NONE -> throw new IllegalStateException(
                        reason.isBlank() ? "No class population input" : reason);
            };
        }

        /**
         * Executes a self-acquiring population operation once, then returns the exact
         * identities which the ordinary extraction rule will materialize.
         */
        public Resolution acquire(work.QueryContext context, domain.runtime.GenerationLog log) throws Exception {
            return acquire(context, log, List.of());
        }

        /** Use the reviewed identities captured in the Build plan. */
        public Resolution acquire(work.QueryContext context, domain.runtime.GenerationLog log,
                List<String> reviewedIdentities) throws Exception {
            return acquire(context, log, reviewedIdentities, List.of());
        }

        /** Read the ranked population's review decisions from the project being previewed. */
        public Resolution acquire(work.QueryContext context, domain.runtime.GenerationLog log,
                GeneratedProjectModel project, GeneratedClassModel clazz, DomainStorage storage) throws Exception {
            if (!pendingAcquisition() || !ranked()) return acquire(context, log);
            if (storage == null) {
                throw new IllegalArgumentException("Project storage is required to read reviewed admissions for "
                        + clazz.className() + ".");
            }
            var reviewed = reviewedAdmissions(project, clazz, storage);
            var identities = reviewed.stream().map(input -> input.member().id()).distinct().toList();
            return acquire(context, log, identities, reviewed);
        }

        private Resolution acquire(work.QueryContext context, domain.runtime.GenerationLog log,
                List<String> reviewedIdentities, List<ReviewedAdmission> reviewed) throws Exception {
            if (!pendingAcquisition()) return this;
            if (ranked()) {
                if (context == null) context = new work.QueryContext();
                context = context.with(PopulationAcquisition.RequiredMembers.class,
                        new PopulationAcquisition.RequiredMembers(reviewedIdentities));
            }
            var population = acquirePopulation(step, context, log);
            var citations = new LinkedHashMap<>(population.sources());
            reviewedSources(reviewed).forEach((member, sources) -> citations.merge(member, sources,
                    (first, second) -> java.util.stream.Stream.concat(first.stream(), second.stream()).distinct().toList()));
            return new Resolution(Kind.LOCAL_ACQUIRED, qidsOf(population), List.of(), step, "",
                    recordsOf(population, step.target().className()), Map.copyOf(citations));
        }
    }

    public static List<ReviewedAdmission> reviewedAdmissions(GeneratedProjectModel project,
            GeneratedClassModel clazz, DomainStorage storage) throws java.io.IOException {
        if (clazz.isImported()) return List.of();
        return reviewedAdmissions(project, storage).stream()
                .filter(input -> input.member().declaration().equals(clazz.declarationId())).toList();
    }

    public static List<ReviewedAdmission> reviewedAdmissions(GeneratedProjectModel project,
            DomainStorage storage) throws java.io.IOException {
        if (storage == null) return List.of();
        return ManualCuration.forSnapshot(storage.snapshotFile(project.name()))
                .reviewedAdmissions();
    }

    public static Map<EntityRef, List<PopulationSource>> reviewedSources(List<ReviewedAdmission> admissions) {
        var sources = new LinkedHashMap<EntityRef, List<PopulationSource>>();
        for (var admission : admissions) {
            if (admission.citedOutsideTheModel()) {
                sources.computeIfAbsent(EntityRef.wikidata(admission.member().id()), unused -> new ArrayList<>())
                        .add(admission.citation());
            }
        }
        return sources;
    }

    private static AcquiredPopulation acquirePopulation(SourceExecutionPlan.Step step, work.QueryContext context,
            domain.runtime.GenerationLog log) throws Exception {
        if (step != null && step.operation() instanceof ClassPopulationOperation declared && declared.suppliesExplicitMembers()) {
            return new AcquiredPopulation(declared.selection(step.recipe()).values(), List.of());
        }
        PopulationAcquisition acquisition = step == null ? null
                : step.prepared().configuration(PopulationAcquisition.class);
        if (acquisition == null) {
            throw new IllegalStateException("Population acquisition is not prepared");
        }
        work.QueryContext runContext = context == null
                ? new work.QueryContext() : context;
        AcquiredPopulation result = acquisition.query().execute(runContext);
        for (domain.datasource.EntityRef member : result.members()) {
            if (member == null || !acquisition.namespace().equals(member.namespace())) {
                throw new IllegalStateException("Population source "
                        + acquisition.displayName() + " returned an identity outside "
                        + acquisition.namespace());
            }
            if (!domain.datasource.EntityRef.WIKIDATA.equals(member.namespace())
                    || !WikidataIds.isQid(member.id())) {
                throw new IllegalStateException("Generation cannot materialize population "
                        + "identity " + member.qualifiedId());
            }
        }
        if (log != null) {
            log.message("Load " + acquisition.displayName() + ": "
                    + qidsOf(result).size() + " resolved Wikidata QID(s)"
                    + (result.records().isEmpty()
                        ? "; " + result.unresolvedSourceRecords().size()
                            + " source record(s) left for review.\n"
                        : ", " + result.records().size() + " catalogue records; "
                            + result.unresolvedSourceRecords().size() + " matches to review.\n"));
            if (!result.unresolvedSourceRecords().isEmpty()) {
                log.message("Unresolved source records: "
                        + String.join(", ", result.unresolvedSourceRecords()) + ".\n");
            }
        }
        return result;
    }

    private static List<String> qidsOf(AcquiredPopulation population) {
        return population.members().stream().map(EntityRef::id).distinct().toList();
    }

    /** A configured admission source restricts primary membership before the cap. */
    public record Admission(AcquiredPopulation population) {
        public boolean restrict(RuleNode primary) {
            if (population == null) return true;
            var admitted = new LinkedHashSet<>(qidsOf(population));
            if (!primary.includedQids().isEmpty()) admitted.retainAll(primary.includedQids());
            if (admitted.isEmpty()) return false;
            primary.includedQids().clear();
            primary.includedQids().addAll(admitted);
            return true;
        }

        public Map<EntityRef, List<PopulationSource>> sources() {
            return population == null ? Map.of() : population.sources();
        }
    }

    public static Admission admission(GeneratedClassModel clazz, SourceExecutionPlan plan,
            work.QueryContext context, domain.runtime.GenerationLog log) throws Exception {
        if (clazz.isImported() || plan == null) return new Admission(null);
        var steps = plan.steps(SourceBindingTarget.populationAdmission(clazz.className()));
        if (steps.isEmpty()) return new Admission(null);
        var cache = context == null ? null : context.optional(BuildCandidates.class);
        var step = steps.getFirst();
        return new Admission(cache == null
                ? acquirePopulation(step, context, log) : cache.population(step, context, log));
    }

    public record AdditionalPopulation(List<RuleNode> plans, Map<EntityRef, List<PopulationSource>> sources,
                                       List<WikidataDynamicObject> records) {
        public static AdditionalPopulation empty() { return new AdditionalPopulation(List.of(), Map.of(), List.of()); }
    }

    private static List<WikidataDynamicObject> recordsOf(AcquiredPopulation population, String className) {
        if (population.records().isEmpty()) return List.of();
        var records = new LinkedHashMap<EntityRef, WikidataDynamicObject>();
        for (var row : population.records()) {
            var identity = row.identity();
            var record = new WikidataDynamicObject(EntityRef.WIKIDATA.equals(identity.namespace())
                    ? identity.id() : identity.qualifiedId(), row.label());
            record.type(row.className());
            record.addPopulationSources(row.sources());
            row.values().forEach(record::put);
            if (records.putIfAbsent(identity, record) != null) {
                throw new IllegalStateException("Repeated catalogue member " + identity.qualifiedId());
            }
        }
        for (var row : population.records()) {
            var record = records.get(row.identity());
            row.referenceFields().forEach((field, identities) -> record.put(field, identities.stream()
                    .map(identity -> java.util.Objects.requireNonNull(records.get(identity),
                            () -> "Catalogue reference is missing: " + identity.qualifiedId()))
                    .toList()));
        }
        return records.values().stream().filter(record -> record.directClassNames().contains(className)).toList();
    }

    /** A catalogue supplies fields on its own records. Merge them after root extraction,
     * with references to the same pooled instances that the extractors and inverts use. */
    public static void includeRecords(WikidataObjectRegistry pool, List<WikidataDynamicObject> records) {
        records.forEach(pool::adoptCatalogueRecord);
        for (var record : records) {
            var target = pool.get(record.getIdentifier());
            if (target != record) record.directClassNames().forEach(target::type);
            target.addPopulationSources(record.populationSources());
            record.dynamicFields().forEach((field, value) ->
                    target.put(field, rebindCatalogueValue(pool, value)));
        }
    }

    private static Object rebindCatalogueValue(WikidataObjectRegistry pool, Object value) {
        if (value instanceof List<?> values) {
            return values.stream().map(member -> rebindCatalogueValue(pool, member)).toList();
        }
        if (value instanceof WikidataDynamicObject record) {
            pool.adoptCatalogueRecord(record);
            return pool.get(record.getIdentifier());
        }
        return value;
    }

    /** Attach a citation only to an identity materialized by this class's population. */
    public static void retainSources(List<WikidataDynamicObject> members,
            Map<EntityRef, List<PopulationSource>> sources) {
        if (sources.isEmpty()) return;
        for (var member : members) {
            if (WikidataIds.isQid(member.qid())) {
                var origins = sources.getOrDefault(EntityRef.wikidata(member.qid()), List.of());
                member.addPopulationSources(origins);
                String name = member.getDisplayName();
                if (name == null || name.isBlank() || name.equalsIgnoreCase(member.qid())) {
                    var fallback = origins.stream().map(PopulationSource::fallbackName)
                            .filter(value -> value != null && !value.isBlank())
                            .distinct().limit(2).toList();
                    if (fallback.size() == 1) member.name(fallback.getFirst());
                }
            }
        }
    }

    /**
     * Additional sources nominate exact identities. They bypass the primary source's
     * relation while keeping the class's required fields and population filters.
     */
    public static AdditionalPopulation additionalPopulation(GeneratedClassModel clazz, SourceExecutionPlan plan,
            Supplier<RuleNode> compileRoot, work.QueryContext context, domain.runtime.GenerationLog log)
            throws Exception {
        return additionalPopulation(clazz, plan, compileRoot, context, log, List.of());
    }

    static AdditionalPopulation additionalPopulation(GeneratedClassModel clazz, SourceExecutionPlan plan,
            Supplier<RuleNode> compileRoot, work.QueryContext context, domain.runtime.GenerationLog log,
            List<ReviewedAdmission> reviewed) throws Exception {
        if (clazz.isImported()) return AdditionalPopulation.empty();
        var steps = plan == null ? List.<SourceExecutionPlan.Step>of()
                : plan.steps(SourceBindingTarget.additionalClassPopulation(clazz.className()));
        var cache = context == null ? null : context.optional(BuildCandidates.class);
        var members = new LinkedHashSet<String>();
        var records = new ArrayList<WikidataDynamicObject>();
        var sources = new LinkedHashMap<EntityRef, LinkedHashSet<PopulationSource>>();
        var mapping = clazz.instanceMapping();
        for (var step : steps) {
            var population = cache == null || step.operation() instanceof CurrentReferencePopulation
                    ? acquirePopulation(step, context, log) : cache.population(step, context, log);
            records.addAll(recordsOf(population, clazz.className()));
            for (var member : population.members()) {
                if (!mapping.allowedQids().isEmpty() && !mapping.allowedQids().contains(member.id())) continue;
                members.add(member.id());
                sources.computeIfAbsent(member, ignored -> new LinkedHashSet<>())
                        .addAll(population.sources().getOrDefault(member, List.of()));
            }
        }
        var reviewedIds = reviewed.stream().map(input -> input.member().id()).distinct().toList();
        members.removeAll(reviewedIds);
        reviewedSources(reviewed).forEach((member, evidence) ->
                sources.computeIfAbsent(member, unused -> new LinkedHashSet<>()).addAll(evidence));
        var result = new ArrayList<RuleNode>();
        candidateBatches(List.copyOf(members), candidates -> {
            var root = compileRoot.get();
            clearSourceRelation(root);
            root.propertyPid("");
            root.includedQids().clear();
            candidates.forEach(root::addIncludedQid);
            root.limit(Integer.MAX_VALUE);
            result.add(root);
        });
        candidateBatches(reviewedIds, candidates -> result.add(applyExact(compileRoot.get(), candidates)));
        var citations = new LinkedHashMap<EntityRef, List<PopulationSource>>();
        sources.forEach((member, sourceRecords) -> citations.put(member, List.copyOf(sourceRecords)));
        return new AdditionalPopulation(List.copyOf(result), Map.copyOf(citations), List.copyOf(records));
    }

    private static void candidateBatches(List<String> qids, java.util.function.Consumer<List<String>> batch) {
        final int batchSize = 250;
        for (int first = 0; first < qids.size(); first += batchSize) {
            batch.accept(qids.subList(first, Math.min(first + batchSize, qids.size())));
        }
    }

    /** Keeps one set of additional candidates across the Generate passes of a single Build. */
    static final class BuildCandidates {
        private final Map<SourceRecipe, AcquiredPopulation> values = new LinkedHashMap<>();

        AcquiredPopulation population(SourceExecutionPlan.Step step, work.QueryContext context,
                domain.runtime.GenerationLog log) throws Exception {
            var saved = values.get(step.recipe());
            if (saved != null) {
                if (log != null) log.message("Reuse " + (qidsOf(saved).size() + saved.records().size()) + " candidates from "
                        + step.prepared().description() + " in this Build.\n");
                return saved;
            }
            var population = acquirePopulation(step, context, log);
            values.put(step.recipe(), population);
            return population;
        }
    }

    /**
     * Resolves the population boundary before either a domain run or a class preview.
     * Imported classes never fall through to their owner's source recipe.
     *
     * <p>A plan that has no step for this class and no plan at all are different
     * answers. The first says the class has no population source, which is why a
     * reference-only class is skipped rather than asked for; the second is an offline
     * caller running an already compiled rule, where there is nothing to adapt. Reading
     * both off a null step made a domain run ask Wikidata for three classes that have
     * no population, each answering with the empty set.
     */
    public static Resolution resolve(GeneratedProjectModel project,
            GeneratedClassModel clazz, SourceExecutionPlan plan) {
        return resolve(project, clazz, plan, null);
    }

    public static Resolution resolve(GeneratedProjectModel project,
            GeneratedClassModel clazz, SourceExecutionPlan plan,
            ImportedMaterializedPopulationInputs materializedInputs) {
        if (clazz == null) {
            return new Resolution(Resolution.Kind.NONE, List.of(), List.of(), null,
                    "No class selected");
        }
        MembershipPattern membershipPattern = MembershipPattern.of(clazz, project);
        if (membershipPattern.classifiedLocally()) {
            return new Resolution(Resolution.Kind.NONE, List.of(), List.of(), null,
                    "its members are classified locally from already acquired entities, "
                            + "not by a population query");
        }
        if (clazz.isImported()) {
            ImportedPopulationInputs inputs = ImportedPopulationInputs.of(project);
            List<String> qids = inputs.qidsFor(clazz.className());
            List<String> names = inputs.selectionNamesFor(clazz.className());
            List<WikidataDynamicObject> materialized = materializedInputs == null
                    ? List.of() : materializedInputs.membersFor(clazz.className());
            List<String> published = materializedInputs == null
                    ? null : materializedInputs.identitiesFor(clazz.className());
            if (published != null) {
                return new Resolution(Resolution.Kind.IMPORTED_MATERIALIZED,
                        published,
                        names, null, "", materialized);
            }
            return qids.isEmpty()
                    ? new Resolution(Resolution.Kind.NONE, List.of(), names, null,
                            "Imported class contributes configuration only; no local "
                                    + "construct uses one of its saved populations")
                    : new Resolution(
                            Resolution.Kind.IMPORTED_POPULATION, qids, names, null, "");
        }
        if (clazz.materializedByTransformation()) {
            return new Resolution(Resolution.Kind.NONE, List.of(), List.of(), null,
                    "its members are produced by saved transformation, not by a "
                            + "population query");
        }
        if (clazz.reifiesStatements()) {
            return new Resolution(Resolution.Kind.NONE, List.of(), List.of(), null,
                    "it is produced by statement reification, not by a population query");
        }
        if (plan == null) {
            return new Resolution(Resolution.Kind.LOCAL_SOURCE,
                    List.of(), List.of(), null, "");
        }
        SourceExecutionPlan.Step localStep = plan.step(
                domain.datasource.api.SourceBindingTarget.classPopulation(clazz.className()));
        if (localStep == null) {
            return new Resolution(Resolution.Kind.NONE, List.of(), List.of(), null,
                    "no population source is configured");
        }
        PopulationRequest request = localStep.prepared().configuration(PopulationRequest.class);
        if (request != null) {
            return new Resolution(
                    Resolution.Kind.LOCAL_SOURCE, List.of(), List.of(), localStep, "");
        }
        PopulationAcquisition acquisition = localStep.prepared()
                .configuration(PopulationAcquisition.class);
        return acquisition == null
                ? new Resolution(Resolution.Kind.NONE, List.of(), List.of(), null,
                        localStep.prepared().description())
                : new Resolution(Resolution.Kind.LOCAL_ACQUISITION,
                        List.of(), List.of(), localStep, "");
    }

    public static RuleNode apply(RuleNode root, SourceExecutionPlan.Step step) {
        if (root == null) throw new IllegalArgumentException("Root rule is required");
        if (step == null || step.target().scope() != BindingScope.CLASS_POPULATION) {
            throw new IllegalArgumentException("A class-population plan step is required");
        }
        PopulationRequest selection = step.prepared().configuration(
                PopulationRequest.class);
        if (selection == null) {
            throw new IllegalArgumentException("Datasource operation "
                    + step.recipe().providerId() + "." + step.recipe().operationId()
                    + " cannot describe a class population to generation");
        }
        // The NAMESPACE, not the provider: this boundary can adapt any source whose
        // identifiers are Wikidata items, whoever fetched them.
        if (!domain.datasource.EntityRef.WIKIDATA.equals(selection.namespace())) {
            throw new IllegalArgumentException("Generation does not yet adapt population '"
                    + selection.namespace() + "' into its Wikidata extraction boundary");
        }
        clearSourceRelation(root);
        if (selection.kind() == PopulationRequest.Kind.RELATION) {
            String pid = selection.relationId().toUpperCase();
            if (!WikidataIds.isPid(pid)) {
                throw new IllegalArgumentException("Invalid Wikidata population property: " + pid);
            }
            root.relationMembership(selection);
            // includedQids remain: with a relation they are an independent restriction
            // over the selected population, not the population recipe itself.
        } else {
            root.includedQids().clear();
            selection.values().stream().map(domain.datasource.EntityRef::id)
                    .forEach(root::addIncludedQid);
            // The listed entities ARE the population, so the class's configured limit
            // (200 by default) could only subtract from what the modeller enumerated.
            // It cannot even be set to their number: the query projects ?valueLabel
            // through the en,mul label service, so an entity carrying both labels
            // occupies two rows and the cut starts before the last QID is reached.
            // What the modeller authored AROUND the seeds — exclusions, value filters,
            // label and sitelink requirements — deliberately restricts them and stays.
            // That is what separates this from applyExact, where nothing of an
            // imported producer's rule survives.
            root.limit(Integer.MAX_VALUE);
        }
        return root;
    }

    /**
     * Replaces a producer's membership rule with an explicitly saved population.
     *
     * <p>The QIDs are the population here, not an extra filter over the imported
     * class's original rule.  In particular, the imported relation, exclusions,
     * ranking and old limit must not silently turn a 410-member saved population back
     * into the producer's 1,319 members (or truncate it by counting multiple language
     * label rows before all QIDs have been visited).
     */
    public static RuleNode applyExact(RuleNode root, Collection<String> qids) {
        if (root == null) throw new IllegalArgumentException("Root rule is required");
        clearSourceRelation(root);
        root.propertyPid("");
        root.membershipPid("");
        root.membershipQid("");
        root.membershipFilterQualifierCondition(null);
        root.membershipConstraints().clear();
        root.includedFields().forEach(field -> field.optional(true));
        root.labelConfig().requireLabel(false);
        root.requireSitelink(false);
        root.rankBySitelinks(false);
        root.rankPropertyPid("");
        root.rankBand(RuleNode.UNBOUNDED, RuleNode.UNBOUNDED);
        root.relatedRanking(List.of());
        root.includedQids().clear();
        root.excludedQids().clear();
        root.allowedTypeQids().clear();
        root.excludedPredicateObjects().clear();
        root.valueFilters().clear();
        if (qids != null) qids.forEach(root::addIncludedQid);
        // VALUES already bounds the request.  A LIMIT equal to the number of QIDs is
        // not equivalent: the query selects ?valueLabel too, so one entity carrying
        // both an English and a mul label occupies two DISTINCT rows.  In History two
        // such rows displaced the final two unlabeled positions from a 410-QID
        // population.  Keep the query practically unlimited and let the registry's
        // QID identity perform the intended deduplication.
        root.limit(Integer.MAX_VALUE);
        return root;
    }

    private static void clearSourceRelation(RuleNode root) {
        root.sourceQid("");
        root.additionalSourceQids().clear();
        root.membershipIncludesDescendants(false);
        root.membershipQualifierCondition(null);
    }
}
