package domain.build;

import domain.curation.ReviewedAdmission;
import domain.datasource.wikidata.CurrentReferencePopulation;
import dataset.DomainStorage;
import domain.datasource.api.SourceExecutionPlan.Field;
import domain.datasource.api.acquisition.PopulationAcquisition;
import work.QueryContext;
import wikidata.WikidataIds;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;

import domain.compile.codegen.GeneratedViewableRuntimeBuilder;
import domain.compile.codegen.GeneratedViewableRuntime;
import domain.compile.codegen.GeneratedViewableMapper;
import domain.compile.transform.DisambiguationPrune;
import domain.compile.transform.ModelInverts;
import domain.compile.transform.SnapshotEntityKindClassifier;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.RuleTreeExtractor;
import domain.runtime.RankedLookupRecovery;
import domain.runtime.GenerationLog;
import domain.config.FieldSourceMapping;
import domain.datasource.schema.FieldType;
import domain.datasource.graph.store.GraphStoreProvider;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import wikidata.WikidataBinding;
import domain.compile.rule.RuleTreeSerializer;
import domain.compile.rule.RuleTreeCompiler;
import domain.compile.rule.RuleNode;
import objectview.Viewable;
import wikidata.WikidataSparqlClient;
import domain.config.GeneratedProjectModel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import wikidata.api.FactDemand;

/**
 * The generation pipeline as separately callable stages:
 *
 *   plan          model snapshot  -> RuleNode query plan
 *   extract       plan + depth    -> downloaded dynamic objects  (slow, network)
 *   buildRuntime  model snapshot  -> compiled generated class    (fast, local)
 *   materialize   runtime + data  -> mapped Viewable instances   (fast, local)
 *
 * fullRun() chains all four. remap() reuses a previous run's download
 * and re-runs only the local stages; callers must check
 * sameExtraction() first.
 */
public class GenerationPipeline {

    public record ExtractionResult(
            List<WikidataDynamicObject> objects, int childQueryFailures) { }

    private GenerationRun partialPopulationPreview(GeneratedProjectModel snapshot, int depth, RuleNode plan,
            GenerationLog log, PopulationAcquisition.Incomplete incomplete) throws Exception {
        if (log != null) log.message(incomplete.getMessage() + "\n");
        return new GenerationRun(snapshot, depth, plan, List.of(), buildRuntime(snapshot), List.of(),
                null, List.of(), GenerationRun.Quality.partial(List.of(incomplete.getMessage()), List.of()));
    }

    public RuleNode plan(GeneratedProjectModel snapshot) {
        return RuleTreeCompiler.compileProject(snapshot);
    }

    public List<WikidataDynamicObject> extract(
            WikidataSparqlClient client,
            RuleNode plan,
            int depth,
            GenerationLog log) throws Exception {

        return new RuleTreeExtractor(client).load(plan, depth, log);
    }

    /** Extracts into a SHARED registry so several class runs (a whole-domain
     *  generation) pool into one graph keyed by QID — an entity referenced by
     *  one class and generated as another's root becomes a single, type-stamped
     *  object with references already linked. */
    public List<WikidataDynamicObject> extract(
            WikidataSparqlClient client,
            RuleNode plan,
            int depth,
            GenerationLog log,
            domain.runtime.WikidataObjectRegistry registry) throws Exception {

        RuleTreeExtractor extractor = new RuleTreeExtractor(client, registry);
        extractor.log(log);
        return extractor.load(plan, depth, log);
    }

    public ExtractionResult extractResult(
            WikidataSparqlClient client,
            RuleNode plan,
            int depth,
            GenerationLog log,
            domain.runtime.WikidataObjectRegistry registry,
            work.CancellationToken cancellation,
            wikidata.api.WikidataApiClient entityApi,
            List<FactDemand> factDemands, RankedLookupRecovery.Step recovery) throws Exception {
        return extractResult(client, plan, depth, log, registry, cancellation, entityApi,
                factDemands, recovery, true);
    }

    private ExtractionResult extractResult(
            WikidataSparqlClient client, RuleNode plan, int depth, GenerationLog log,
            domain.runtime.WikidataObjectRegistry registry, work.CancellationToken cancellation,
            wikidata.api.WikidataApiClient entityApi, List<FactDemand> factDemands,
            RankedLookupRecovery.Step recovery, boolean deferLabels) throws Exception {
        RuleTreeExtractor extractor = new RuleTreeExtractor(client, registry)
                .cancellation(cancellation)
                .api(entityApi)
                .factDemands(factDemands)
                .lookupRecovery(recovery)
                .deferLabels(deferLabels);
        extractor.log(log);
        List<WikidataDynamicObject> objects = extractor.load(plan, depth, log);
        return new ExtractionResult(objects, extractor.childQueryFailures());
    }

    /** Shared-registry extraction using the generation run's action-API/fact store. */
    public List<WikidataDynamicObject> extract(
            WikidataSparqlClient client,
            RuleNode plan,
            int depth,
            GenerationLog log,
            domain.runtime.WikidataObjectRegistry registry,
            work.CancellationToken cancellation,
            wikidata.api.WikidataApiClient entityApi) throws Exception {
        RuleTreeExtractor extractor = new RuleTreeExtractor(client, registry)
                .cancellation(cancellation)
                .api(entityApi);
        extractor.log(log);
        return extractor.load(plan, depth, log);
    }

    /** Shared-registry extraction bound to the process's real cancellation token. */
    public List<WikidataDynamicObject> extract(
            WikidataSparqlClient client,
            RuleNode plan,
            int depth,
            GenerationLog log,
            domain.runtime.WikidataObjectRegistry registry,
            work.CancellationToken cancellation) throws Exception {

        RuleTreeExtractor extractor = new RuleTreeExtractor(client, registry)
                .cancellation(cancellation);
        extractor.log(log);
        return extractor.load(plan, depth, log);
    }

    public GeneratedViewableRuntime buildRuntime(
            GeneratedProjectModel snapshot) throws Exception {

        // Compile every class in the project (root + e.g. Star), so a
        // multi-class run maps each object to its own type.
        return new GeneratedViewableRuntimeBuilder()
                .build(snapshot);
    }

    public List<Viewable> materialize(
            GeneratedViewableRuntime runtime,
            List<WikidataDynamicObject> dynamicObjects) throws Exception {
        return materialize(runtime, dynamicObjects, message -> { });
    }

    /**
     * Materializes, and reports what it refused to store. A reference whose entity is
     * carried as a class the field cannot hold is dropped rather than crashing the run,
     * so the count is the only thing that distinguishes two of them from a mis-stamping
     * that emptied a field across the domain.
     */
    public List<Viewable> materialize(
            GeneratedViewableRuntime runtime,
            List<WikidataDynamicObject> dynamicObjects,
            java.util.function.Consumer<String> report) throws Exception {
        // Graph classes are annotation records, shown through their graph-result panel.
        // They may remain reachable in a saved pool after Apply, but exposing them as
        // ordinary generated instances produces a tab of labels with none of the
        // annotation schema and duplicates the result UI.
        java.util.Set<String> annotationTypes = runtime.project() == null
                ? java.util.Set.of()
                : runtime.project().graphClasses().stream()
                        .map(GeneratedClassModel::className)
                        .collect(java.util.stream.Collectors.toSet());
        List<WikidataDynamicObject> visible = annotationTypes.isEmpty()
                ? dynamicObjects
                : dynamicObjects.stream()
                        .filter(value -> value == null
                                || !annotationTypes.contains(value.typeName()))
                        .toList();
        GeneratedViewableMapper mapper = new GeneratedViewableMapper(runtime);
        List<Viewable> instances = mapper.mapRoots(visible);
        mapper.refusedReferences().forEach((what, count) -> report.accept(
                count + " reference(s) not stored — " + what));
        return instances;
    }

    /**
     * Resolves each quantity (NUMBER) field's unit ONCE for the whole field —
     * the truthy value drops the unit, so one small aggregate query per field
     * fetches the dominant unit symbol (P5061) over the class's members. Sets it
     * on the field model so the mapper can render "1538 K". Best-effort: a
     * failed/empty lookup just leaves the field dimensionless.
     */
    public void resolveUnits(
            GeneratedProjectModel project,
            WikidataSparqlClient client,
            GenerationLog log) {

        if (project == null || client == null) {
            return;
        }
        for (GeneratedClassModel cls : project.classes()) {
            String members = membershipPattern(cls, project);
            if (members == null) {
                continue;
            }
            for (GeneratedFieldModel f : cls.fields()) {
                if (f == null || f.type() != FieldType.NUMBER || !f.unit().isBlank()) {
                    continue;
                }
                String pid = f.mapping() == null
                        ? "" : RuleNode.cleanPid(f.mapping().propertyPid());
                if (pid == null || !WikidataIds.isPid(pid)) {
                    continue;
                }
                // P5061 unit symbols are monolingual; prefer the English one
                // (e.g. "g/cm³", not a localized "g/sm³").
                String q = "SELECT ?sym (COUNT(*) AS ?n) WHERE { "
                        + members
                        + " ?value p:" + pid + "/psv:" + pid + "/wikibase:quantityUnit ?u ."
                        + " ?u wdt:P5061 ?sym . FILTER(LANG(?sym) = \"en\") }"
                        + " GROUP BY ?sym ORDER BY DESC(?n) LIMIT 1";
                // A step of its own carrying its query, so its requests are named by
                // the work they serve and a lookup that gives up says what was not
                // checked (#397).
                GenerationLog.Running lookup = (log == null ? GenerationLog.NOOP : log)
                        .subqueryStarted("Unit of " + cls.className() + "." + f.name(), q);
                try {
                    List<WikidataBinding> rows = client.query(q);
                    String sym = rows.isEmpty() ? null : displayUnitSymbol(
                            rows.get(0).value("sym"));
                    if (sym != null && !sym.isBlank()) {
                        f.unit(sym);
                        lookup.done("unit " + sym);
                    } else {
                        lookup.done("dimensionless or no unit stated");
                    }
                } catch (Exception e) {
                    lookup.failed("unit not checked for " + f.name() + ": " + e.getMessage());
                }
            }
        }
    }

    /**
     * Wikidata uses the symbol {@code 1} for a dimensionless quantity. It describes
     * the number's dimension; it is not text to append to the displayed value. Thus
     * atomic number 51 remains "51", rather than rendering as "51 1".
     */
    static String displayUnitSymbol(String symbol) {
        if (symbol == null) return null;
        String clean = symbol.trim();
        return clean.equals("1") ? "" : clean;
    }

    private String membershipPattern(
            GeneratedClassModel cls, GeneratedProjectModel project) {
        domain.config.EntityBound membership = cls.effectiveMembership(project);
        if ((membership.qids().isEmpty() && membership.qualifierCondition() == null)
                || membership.relationPid().isBlank()) {
            return null;
        }
        String pid = RuleNode.cleanPid(membership.relationPid());
        var condition = membership.qualifierCondition();
        if (membership.fromValues()) {
            String values = membership.qids().stream()
                    .map(qid -> "wd:" + qid)
                    .collect(java.util.stream.Collectors.joining(" "));
            return "VALUES ?membershipRoot { " + values + " } "
                    + wikidata.query.StatementPatterns.value(
                            "?membershipRoot", pid, "?value", condition, "membership");
        }
        if (condition != null) {
            if (membership.qids().isEmpty()) {
                return wikidata.query.StatementPatterns.qualifiedMembershipExists(
                        "?value", pid, "?membershipStatement",
                        membership.qualifierCondition());
            }
            String pattern = wikidata.query.StatementPatterns.qualifiedMembership(
                    "?value", pid, "?membershipStatement",
                    membership.qualifierCondition());
            String values = membership.qids().stream()
                    .map(qid -> "wd:" + qid)
                    .collect(java.util.stream.Collectors.joining(" "));
            return "VALUES ?membershipRoot { " + values + " } " + pattern
                    + " ?membershipStatement ps:" + pid + " ?membershipRoot .";
        }
        if (membership.qids().size() == 1) {
            return "?value wdt:" + pid + " wd:" + membership.qids().get(0) + " .";
        }
        // Every target, joined the way membership is: a bound naming four types means
        // members of any of them. Taking the first sampled one type's units and called
        // them the class's — which was invisible while the leading QID looked primary.
        StringBuilder values = new StringBuilder("VALUES ?membershipRoot {");
        for (String qid : membership.qids()) {
            values.append(" wd:").append(qid);
        }
        return values.append(" } ?value wdt:").append(pid)
                .append(" ?membershipRoot .").toString();
    }

    public GenerationRun fullRun(
            GeneratedProjectModel snapshot,
            int depth,
            WikidataSparqlClient client,
            GenerationLog log) throws Exception {
        return fullRun(snapshot, depth, client, log, null, null);
    }

    /** Single-class preview with the same post-extraction source orbit as domain
     * generation. The compatibility overload remains for offline/tests without an entity
     * client; interactive Generate class instances supplies both dependencies. */
    public GenerationRun fullRun(
            GeneratedProjectModel snapshot,
            int depth,
            WikidataSparqlClient client,
            GenerationLog log,
            wikidata.api.WikidataApiClient entityApi,
            work.CancellationToken cancellation) throws Exception {

        domain.datasource.api.SourceExecutionPlan sourcePlan =
                domain.config.ModelSourceExecutionPlan.synchronizeAndCompile(
                        snapshot, domain.datasource.Datasources.standard());
        return fullRun(snapshot, depth, client, log, entityApi, cancellation, sourcePlan);
    }

    /** Single-class generation consuming the same resolved datasource plan as the
     * whole-domain operation. */
    public GenerationRun fullRun(
            GeneratedProjectModel snapshot,
            int depth,
            WikidataSparqlClient client,
            GenerationLog log,
            wikidata.api.WikidataApiClient entityApi,
            work.CancellationToken cancellation,
            domain.datasource.api.SourceExecutionPlan sourcePlan) throws Exception {
        return fullRun(snapshot, depth, client, log, entityApi, cancellation,
                sourcePlan, null);
    }

    /** Interactive entry point with both endpoint clients supplied by QueryContext. */
    public GenerationRun fullRun(
            GeneratedProjectModel snapshot,
            int depth,
            WikidataSparqlClient client,
            GenerationLog log,
            wikidata.api.WikidataApiClient entityApi,
            work.CancellationToken cancellation,
            domain.datasource.api.SourceExecutionPlan sourcePlan,
            WikidataSparqlClient dbpedia) throws Exception {

        CompiledPipelineRun run = CompiledPipelineRun.compile(
                PipelineRequest.generateClassPreview(
                        snapshot, snapshot.rootClass().className(), depth));
        return fullRun(run, depth, client, log, entityApi, cancellation, sourcePlan, dbpedia);
    }

    /** Single-class production using the compiled run its caller displayed. */
    public GenerationRun fullRun(
            CompiledPipelineRun run,
            int depth,
            WikidataSparqlClient client,
            GenerationLog log,
            wikidata.api.WikidataApiClient entityApi,
            work.CancellationToken cancellation,
            domain.datasource.api.SourceExecutionPlan sourcePlan,
            WikidataSparqlClient dbpedia) throws Exception {
        return fullRun(run, depth, client, log, entityApi, cancellation, sourcePlan, dbpedia,
                null);
    }

    /**
     * As above, reading imported publications from {@code storage} — the same storage a full
     * Generate reads them from, so a preview and the run it previews see one publication.
     * Null means the default location, by the one rule in
     * {@link ImportedMaterializedPopulationInputs#resolve}.
     */
    public GenerationRun fullRun(
            CompiledPipelineRun run,
            int depth,
            WikidataSparqlClient client,
            GenerationLog log,
            wikidata.api.WikidataApiClient entityApi,
            work.CancellationToken cancellation,
            domain.datasource.api.SourceExecutionPlan sourcePlan,
            WikidataSparqlClient dbpedia,
            dataset.DomainStorage storage) throws Exception {
        return fullRun(run, depth, client, log, entityApi, cancellation, sourcePlan,
                dbpedia, storage, null);
    }

    /** The same run with the caller's observable context for datasource-owned work. */
    public GenerationRun fullRun(
            CompiledPipelineRun run,
            int depth,
            WikidataSparqlClient client,
            GenerationLog log,
            wikidata.api.WikidataApiClient entityApi,
            work.CancellationToken cancellation,
            domain.datasource.api.SourceExecutionPlan sourcePlan,
            WikidataSparqlClient dbpedia,
            dataset.DomainStorage storage,
            work.QueryContext sourceContext) throws Exception {

        if (run == null) throw new IllegalArgumentException("No compiled pipeline run");
        if (run.blocked()) throw new IllegalStateException(run.explain());
        GeneratedProjectModel snapshot = run.request().model();

        // Before ANY acquisition, for the reason Enrich compiles first — except that
        // here the model was never checked at all, so an invalid one did not merely
        // waste the fetching: it went on to build a runtime and materialize instances
        // from a model nothing had refused, and the run looked like it worked.
        domain.compile.CompiledProjectModel compiled = run.model();
        ImportedMaterializedPopulationInputs materializedInputs =
                ImportedMaterializedPopulationInputs.resolve(snapshot, storage);
        materializedInputs.refreshRunSelections(snapshot);
        RuleNode plan = plan(snapshot);
        var acquisitionContext = sourceContext == null
                ? WikidataAccess.of(client, entityApi).bind().withCancellation(cancellation) : sourceContext;
        PopulationSourceExecution.Resolution populationInput;
        PopulationSourceExecution.Admission admission;
        var target = snapshot.rootClass();
        var current = acquisitionContext.optional(CurrentReferencePopulation.Input.class);
        try {
            if (current == null) {
                var required = CurrentReferencePopulation.productionOrder(snapshot, List.of(target));
                if (required.size() > 1) {
                    var members = new ArrayList<WikidataDynamicObject>();
                    current = new CurrentReferencePopulation.Input(snapshot, members);
                    for (var owner : required.subList(0, required.size() - 1)) {
                        if (log != null) log.message("Acquire " + owner.className() + " for "
                                + target.className() + " from this run.\n");
                        int ownerDepth = owner.generationDepth();
                        var ownerRun = CompiledPipelineRun.compile(PipelineRequest.generateClassPreview(
                                snapshot.copyWithRoot(owner), owner.className(), ownerDepth));
                        var discovered = fullRun(ownerRun, ownerDepth, client, log, entityApi, cancellation,
                                sourcePlan, dbpedia, storage, acquisitionContext.with(
                                        CurrentReferencePopulation.Input.class, current));
                        try {
                            if (!discovered.quality().complete()) {
                                throw new PopulationAcquisition.Incomplete(
                                        "Could not finish acquiring " + owner.className() + " for " + target.className() + ".");
                            }
                            discovered.dynamicObjects().stream().filter(member -> member.directClassNames().stream()
                                    .anyMatch(type -> snapshot.isSameOrSubclass(type, owner.className())))
                                    .forEach(members::add);
                        } finally {
                            GenerationRuns.handOver(discovered, null);
                        }
                    }
                }
            }
            populationInput = PopulationSourceExecution.resolve(
                    snapshot, snapshot.rootClass(), sourcePlan, materializedInputs)
                    .acquire(acquisitionContext, log, snapshot, snapshot.rootClass(), storage)
                    .sampled(run.request().limits().members());
            admission = PopulationSourceExecution.admission(snapshot.rootClass(), sourcePlan, acquisitionContext, log);
        } catch (PopulationAcquisition.Incomplete incomplete) {
            return partialPopulationPreview(snapshot, depth, plan, log, incomplete);
        }
        PopulationSourceExecution.AdditionalPopulation additional;
        List<ReviewedAdmission> reviewed;
        try {
            var currentContext = current == null ? acquisitionContext : acquisitionContext.with(
                    CurrentReferencePopulation.Input.class, current);
            reviewed = populationInput.ranked() ? List.of()
                    : PopulationSourceExecution.reviewedAdmissions(snapshot, target, storage);
            additional = PopulationSourceExecution.additionalPopulation(snapshot.rootClass(),
                    sourcePlan, () -> plan(snapshot), currentContext, log, reviewed);
        } catch (PopulationAcquisition.Incomplete incomplete) {
            return partialPopulationPreview(snapshot, depth, plan, log, incomplete);
        }
        var additionalPlans = additional.plans();
        if (!populationInput.available() && additionalPlans.isEmpty() && additional.records().isEmpty()) {
            if (log != null) log.message("Preview skipped: "
                    + populationInput.reason() + ".\n");
            GeneratedViewableRuntime runtime = buildRuntime(snapshot);
            return new GenerationRun(snapshot, depth, plan, List.of(), runtime, List.of());
        }
        boolean queryPrimary = populationInput.requiresRootQuery();
        if (queryPrimary) {
            populationInput.apply(plan);
            queryPrimary = admission.restrict(plan);
            if (!queryPrimary && log != null) {
                log.message("Admit only found no eligible primary candidates for " + snapshot.rootClass().className() + ".\n");
            }
        }
        if (populationInput.importedPopulation() && log != null) {
            log.message("Load imported population "
                    + String.join(", ", populationInput.selectionNames()) + ": "
                    + populationInput.qids().size() + " "
                    + snapshot.rootClass().className() + " QIDs.\n");
        }

        List<WikidataDynamicObject> dynamicObjects = new ArrayList<>();
        if (populationInput.importedMaterialized()) {
            dynamicObjects.addAll(domain.compile.transform.PoolCopy.deepCopy(populationInput.materializedObjects()));
        }
        GenerationQualityTracker previewTracker = new GenerationQualityTracker();
        try {
            var shared = new domain.runtime.WikidataObjectRegistry();
            var members = new LinkedHashSet<WikidataDynamicObject>();
            var plans = new ArrayList<RuleNode>();
            if (queryPrimary) plans.add(plan);
            if (!populationInput.importedMaterialized()) plans.addAll(additionalPlans);
            int failed = 0;
            var demands = GenerationFactDemandPlan.compile(snapshot, compiled, sourcePlan).forClass(target.className());
            for (RuleNode candidate : plans) {
                var extracted = extractResult(client, candidate, depth, log, shared, cancellation,
                        entityApi, demands, acquisitionContext.optional(RankedLookupRecovery.Step.class), false);
                failed += extracted.childQueryFailures();
                if (candidate == plan) PopulationSourceExecution.retainSources(extracted.objects(), admission.sources());
                members.addAll(extracted.objects());
            }
            if (failed > 0) previewTracker.failed("child extraction", failed + " child extraction query(ies) did not complete");
            dynamicObjects.addAll(members);
        } catch (PopulationAcquisition.Incomplete incomplete) {
            return partialPopulationPreview(snapshot, depth, plan, log, incomplete);
        }
        PopulationSourceExecution.retainSources(dynamicObjects, populationInput.sources());
        PopulationSourceExecution.retainSources(dynamicObjects, additional.sources());
        var catalogueRecords = new ArrayList<>(additional.records());
        if (!populationInput.importedMaterialized()) {
            catalogueRecords.addAll(populationInput.materializedObjects());
        }
        if (!catalogueRecords.isEmpty()) {
            var shared = new domain.runtime.WikidataObjectRegistry();
            dynamicObjects.forEach(shared::adoptCatalogueRecord);
            PopulationSourceExecution.includeRecords(shared, catalogueRecords);
            dynamicObjects = new ArrayList<>(shared.values());
        }
        if (populationInput.importedMaterialized() && log != null) {
            log.message("Load published population "
                    + String.join(", ", populationInput.selectionNames()) + ": "
                    + dynamicObjects.size() + " typed "
                    + snapshot.rootClass().className()
                    + " instances"
                    + (populationInput.qidsRequiringAcquisition().isEmpty()
                        ? "; no Wikidata population request.\n"
                        : "; additional published QIDs were acquired.\n"));
        }

        // Preview uses the same acquisition -> semantic-convergence staging as Generate
        // and Enrich. Its smaller root scope and request limits remain preview concerns;
        // configured source semantics do not change with the button that invoked them.
        if (!reviewed.isEmpty()) {
            var reviewedIds = reviewed.stream().map(input -> input.member().id()).distinct().toList();
            var missing = ProjectBuild.missingReviewedAdmissions(Map.of(target.className(), reviewedIds), dynamicObjects);
            if (!missing.isEmpty()) {
                previewTracker.failed("reviewed admissions", "Could not acquire " + String.join(", ", missing));
            }
        }
        var scope = PopulationHierarchyAcquisition.apply(snapshot, dynamicObjects,
                acquisitionContext.optional(GraphStoreProvider.class),
                entityApi, client, previewTracker, log, cancellation);
        SemanticConvergence.Result ancestorSemantics = null;
        if (!scope.ancestors().isEmpty()) {
            var ancestorContext = new PipelineContext(run, entityApi, log, cancellation);
            var ancestors = PopulationHierarchyAcquisition.loadAncestors(ancestorContext, scope, dynamicObjects,
                    client, GenerationFactDemandPlan.compile(snapshot, compiled, sourcePlan), previewTracker);
            if (ancestors.count() > 0) {
                ancestorSemantics = SemanticConvergence.apply(snapshot, dynamicObjects, entityApi, log,
                        List.of(), previewTracker, sourcePlan);
                scope.preserveMembership(dynamicObjects);
            }
        }
        ExternalSourceAcquisition.Applied externalApplied =
                ExternalSourceAcquisition.applyWithSemanticReplay(
                        snapshot, dynamicObjects, sourcePlan,
                        StandardExternalSourceFamilies.services(
                                client, dbpedia, entityApi),
                        log, cancellation,
                        ExternalSourceAcquisition.FailurePolicy.CONTINUE_OPTIONAL,
                        ancestorSemantics == null ? List.of() : ancestorSemantics.completedDeclarations().values(),
                        previewTracker, StandardExternalSourceFamilies.create(),
                        java.util.Set.of(
                                domain.datasource.wikidata.WikidataDatasourceProvider
                                        .FAMILY_RELATION_ROUTE_FIELD,
                                domain.datasource.wikidata.WikidataDatasourceProvider
                                        .FAMILY_COMPUTED_FIELD,
                                domain.datasource.dbpedia.DbpediaDatasourceProvider.FAMILY_FIELD,
                                domain.datasource.wikipedia.WikipediaDatasourceProvider
                                        .FAMILY_INFOBOX_FIELD,
                                domain.datasource.wikipedia.WikipediaDatasourceProvider
                                        .FAMILY_ARTICLE_INTRODUCTION_FIELD,
                                domain.datasource.wikipedia.WikipediaDatasourceProvider
                                        .FAMILY_ARTICLE_SECTION_FIELD,
                                domain.datasource.pageviews.PageviewsDatasourceProvider
                                        .FAMILY_FIELD), null, savedClassMembers(acquisitionContext));
        ExternalSourceAcquisition.Result external = externalApplied.sources();
        SemanticConvergence.Result semantic = SemanticConvergence.combine(ancestorSemantics, externalApplied.semantic());
        scope.preserveMembership(dynamicObjects);

        // Semantic convergence runs here only when an entity-valued source added
        // references; otherwise this preview still omits it (a known gap against "scope
        // and limits only", docs/parameterized-generation-pipeline.md). Without it NO owned
        // components are made — nothing on this path fetches their declared properties,
        // so each would be an empty part. Generate domain and Enrich produce them. Say
        // so, or their absence reads as a fault in the model.
        int sites = semantic == null ? ownedComponentSites(snapshot) : 0;
        if (sites > 0 && log != null) {
            log.message("Preview: " + sites + " owned-component field(s) NOT materialized "
                    + "— parts are produced with their values by Generate domain or "
                    + "Enrich, and would be empty here.\n");
        }

        // The idempotent transforms — inverts, value restrictions, projections. Preview
        // never reifies, so those stages are simply no-ops here; running the same
        // construct is what stops preview quietly showing values a declared restriction
        // would have pruned.
        domain.compile.transform.StatementTransforms.applyIdempotent(
                compiled, dynamicObjects, log);

        // displayName from each class's CanonicalSpec (see Canonicalization).
        domain.compile.transform.Canonicalization.apply(snapshot, dynamicObjects, log);
        if (semantic != null) {
            // A class preview can compose parts when an entity-valued source replays
            // semantics. Apply the same content rule before showing those parts.
            domain.compile.transform.EntityFieldTypeConstraints.apply(snapshot, dynamicObjects, log);
            ModelInverts.includeOwnedTargets(snapshot, compiled, dynamicObjects);
            domain.compile.transform.OwnedComponents.pruneValuelessParts(snapshot, dynamicObjects);
            domain.compile.transform.StatementTransforms.refreshOwnedInverses(compiled, dynamicObjects, log);
        }

        // Resolve units BEFORE building the runtime. The mapper reads
        // field.unit() live at materialize, and buildRuntime happens to share the
        // field-model references — but resolving first keeps this correct even if
        // buildRuntime ever snapshots the model, expressing "resolve, then build".
        resolveUnits(snapshot, client, log);
        GeneratedViewableRuntime runtime = buildRuntime(snapshot);

        List<Viewable> instances =
                materialize(runtime, dynamicObjects);

        return new GenerationRun(
                snapshot, depth, plan, dynamicObjects, runtime, instances,
                null, semantic == null ? List.of()
                        : List.copyOf(semantic.completedDeclarations().values()),
                previewQuality(external, previewTracker.quality()), List.of(),
                GenerationRun.SelfReferenceAudit.notRun(),
                semantic == null ? GenerationRun.OwnedCompositionAudit.notRun()
                        : GenerationRun.OwnedCompositionAudit.ran(
                                semantic.ownedComponentsCreated()),
                semantic == null ? GenerationRun.KindClassificationAudit.notRun()
                        : GenerationRun.KindClassificationAudit.ran(
                                semantic.newlyClassifiedKinds()),
                GenerationRun.ProjectionAudit.notRun());
    }

    /** Other saved classes can resolve links during a single-class generation. */
    public record SavedClassMembers(List<WikidataDynamicObject> instances) { }

    private static List<WikidataDynamicObject> savedClassMembers(QueryContext context) {
        var saved = context.optional(SavedClassMembers.class);
        return saved == null ? List.of() : saved.instances();
    }

    static GenerationRun.Quality previewQuality(ExternalSourceAcquisition.Result external) {
        return previewQuality(external, GenerationRun.Quality.completeQuality());
    }

    static GenerationRun.Quality previewQuality(
            ExternalSourceAcquisition.Result external,
            GenerationRun.Quality semantic) {
        LinkedHashSet<String> warnings = new LinkedHashSet<>();
        LinkedHashSet<String> qids = new LinkedHashSet<>();
        if (external != null) warnings.addAll(external.failures());
        if (semantic != null) {
            warnings.addAll(semantic.warnings());
            qids.addAll(semantic.unavailableQids());
        }
        if (warnings.isEmpty() && qids.isEmpty()) {
            return GenerationRun.Quality.completeQuality();
        }
        return GenerationRun.Quality.partial(List.copyOf(warnings), List.copyOf(qids));
    }

    public GenerationRun remap(
            GenerationRun previous,
            GeneratedProjectModel snapshot) throws Exception {
        return remap(previous, snapshot, null);
    }

    public GenerationRun remap(
            GenerationRun previous,
            GeneratedProjectModel snapshot,
            GenerationLog log) throws Exception {
        return remap(previous, snapshot, log, RunSteps.SILENT);
    }

    /** As above, reporting each step it finishes. */
    public GenerationRun remap(
            GenerationRun previous,
            GeneratedProjectModel snapshot,
            GenerationLog log,
            RunSteps steps) throws Exception {
        domain.datasource.graph.GraphDiscoveryState observed =
                WikidataGraphDiscoveryState.compute(snapshot, previous.dynamicObjects());
        CompiledPipelineRun run = CompiledPipelineRun.compile(PipelineRequest.remap(
                snapshot, previous.remapCheckpoint(observed)));
        return remap(previous, run, log, steps);
    }

    public GenerationRun remap(
            GenerationRun previous,
            CompiledPipelineRun run,
            GenerationLog log,
            RunSteps steps) throws Exception {

        steps = steps == null ? RunSteps.SILENT : steps;
        if (run == null) throw new IllegalArgumentException("No compiled pipeline run");
        if (run.blocked()) throw new IllegalStateException(run.explain());
        GeneratedProjectModel snapshot = run.request().model();
        steps.started(GenerateDomainPipeline.PLAN,
                "Compile the model and stage the saved graph");
        domain.compile.CompiledProjectModel compiled = run.model();
        RuleNode plan = plan(snapshot);
        GeneratedViewableRuntime runtime = buildRuntime(snapshot);

        GenerationRun.RemapState rs = previous.remapState();
        RemapScope scope = RemapScope.of(previous);
        if (scope.retransform()) {
            return retransform(previous, run, snapshot, plan, runtime, rs, log,
                    steps);
        }

        // No cached enriched pool (e.g. a snapshot loaded after an app restart, or a
        // single-class run): the pool is already reified/inverted, so we CAN'T re-run
        // those (they'd double-apply) — but the idempotent, overwrite-only transforms
        // still take effect, so a projection added since this snapshot was saved
        // (e.g. Nomination.year <- edition.date.year) fills on Remap rather than
        // silently no-op'ing.
        // Remap stages a new result; kind assignment can change carrier/type keys, so
        // never mutate the previous run that remains visible until Apply succeeds.
        List<WikidataDynamicObject> pool =
                domain.compile.transform.PoolCopy.deepCopy(previous.dynamicObjects());
        steps.completed(GenerateDomainPipeline.PLAN,
                pool.size() + " object(s) staged");
        steps.started(GenerateDomainPipeline.CONSTRUCT,
                "Replay local transforms");
        List<WikidataDynamicObject> projectedRecords = new ArrayList<>();
        int filled = domain.compile.transform.StatementTransforms.applyIdempotent(
                compiled, pool, log, projectedRecords);
        steps.completed(GenerateDomainPipeline.CONSTRUCT,
                filled + " projected field value(s) changed");
        steps.started(GenerateDomainPipeline.SEMANTIC,
                "Settle entity kinds and compose owned parts");
        // Through the worklist, not past it. Remap ran three of its steps by hand —
        // classify from stored evidence, compose parts, stamp the new components — and
        // so did one pass where the worklist runs to a fixed point, and never stamped
        // roles on the pool before classifying. Composition can unlock composition, so
        // one pass is a different answer, not a cheaper one.
        //
        // Remap may not acquire, so the context carries no client and the worklist takes
        // its local path. The previous run's objects are the evidence that path reads
        // instead of asking: the pool here is a staged copy, because kind assignment can
        // change a carrier's type key and the visible run must not move before Apply.
        PipelineState tailState = PipelineState.over(
                GraphCheckpoint.Stage.CONSTRUCTED_GRAPH, pool, previous.dynamicObjects());
        PipelineContext tailContext = new PipelineContext(run, null, log, null);
        tailState.useRuntime(runtime);
        new PipelineExecutor()
                .with(new SemanticWorklistStep())
                .run(tailContext, tailState);
        SemanticConvergence.Result converged = tailState.convergence();
        steps.completed(GenerateDomainPipeline.SEMANTIC,
                converged.classifiedKinds() + " kind(s), "
                        + converged.ownedCreated() + " owned part(s)");
        steps.started(GenerateDomainPipeline.FINALIZE,
                "Finalize and validate the transformed graph");
        PopulationHierarchyAcquisition.preserveMembership(snapshot, pool, previous.dynamicObjects());
        new PipelineExecutor().with(new FinalizeStep()).run(tailContext, tailState);
        DomainFinalization.Result finalization = tailState.finalization();
        int restricted = finalization.requiredDropped();
        steps.completed(GenerateDomainPipeline.FINALIZE,
                restricted + " dropped (required-field)"
                        + finalization.ownedPartsSummary());
        if (log != null) {
            log.message("Remap (idempotent transforms only): "
                    + pool.size() + " objects re-materialized, "
                    + filled + " projected field(s) filled, "
                    + converged.classifiedKinds() + " entity kind(s) assigned, "
                    + restricted + " dropped (required-field).\n"
                    + scope.limitation() + "\n");
        }

        steps.started(GenerateDomainPipeline.MATERIALIZE,
                "Map the final graph into instances");
        new PipelineExecutor().with(new MaterializeStep()).run(tailContext, tailState);
        List<Viewable> instances = tailState.instances();
        steps.completed(GenerateDomainPipeline.MATERIALIZE,
                instances.size() + " instance(s) materialized");

        return new GenerationRun(
                snapshot, previous.depth(), plan,
                pool, tailState.runtime(), instances, rs,
                previous.loadedDeclarations(),
                remapQuality(previous.quality(), converged.unresolvedKindQids()),
                finalization.coverage(),
                GenerationRun.SelfReferenceAudit.notRun(
                        previous.selfReferenceAudit().ledger()),
                GenerationRun.OwnedCompositionAudit.ran(converged.ownedComponentsCreated()),
                GenerationRun.KindClassificationAudit.ran(converged.newlyClassifiedKinds()),
                GenerationRun.ProjectionAudit.ran(projectedRecords)).producedLike(previous);
    }

    /**
     * Fills DECLARED fields that were never fetched, over the pool already downloaded.
     *
     * <p>The third mode, between the other two. Generate re-extracts; Remap re-transforms
     * offline and so can never show a property nobody fetched. But declaring
     * {@code Nominee.type} or {@code Name.familyName} changes no membership and
     * invalidates nothing already in the pool — it is ADDITIVE, and its input is just
     * the QIDs the pool already holds. Paying for a full re-extraction to add two
     * per-entity properties is the wrong price.
     *
     * <p>So: materialize any newly declared components, fetch the declared PIDs of
     * referenced-only and owned classes for the entities already present, then give the
     * new values their classes and display names. A field that already has a value is
     * left alone ({@link domain.compile.transform.ReferentFieldLoad}), so re-running
     * only fills gaps.
     */
    public GenerationRun enrich(
            GenerationRun previous,
            GeneratedProjectModel snapshot,
            wikidata.api.WikidataApiClient entityApi,
            GenerationLog log) throws Exception {
        return enrich(previous, snapshot, entityApi, log, new work.CancellationToken());
    }

    public GenerationRun enrich(
            GenerationRun previous,
            GeneratedProjectModel snapshot,
            wikidata.api.WikidataApiClient entityApi,
            GenerationLog log,
            work.CancellationToken cancellation) throws Exception {
        return enrich(previous, snapshot, entityApi, log, cancellation, RunSteps.SILENT);
    }

    /** As above, reporting each step it finishes. */
    public GenerationRun enrich(
            GenerationRun previous,
            GeneratedProjectModel snapshot,
            wikidata.api.WikidataApiClient entityApi,
            GenerationLog log,
            work.CancellationToken cancellation,
            RunSteps steps) throws Exception {
        return enrich(previous, snapshot, entityApi, log, cancellation, steps, null);
    }

    /**
     * As above, consuming a plan its caller already compiled and ANNOUNCED. Compiling a
     * second one here would make the plan the run obeys a different object from the one
     * the reader was shown — and compiling writes, so it would also be a second writer.
     */
    public GenerationRun enrich(
            GenerationRun previous,
            GeneratedProjectModel snapshot,
            wikidata.api.WikidataApiClient entityApi,
            GenerationLog log,
            work.CancellationToken cancellation,
            RunSteps steps,
            domain.datasource.api.SourceExecutionPlan announcedPlan) throws Exception {
        return enrich(previous, snapshot, entityApi, log, cancellation, steps,
                announcedPlan, null);
    }

    /** Interactive entry point consuming the plan and endpoint client its caller announced. */
    public GenerationRun enrich(
            GenerationRun previous,
            GeneratedProjectModel snapshot,
            wikidata.api.WikidataApiClient entityApi,
            GenerationLog log,
            work.CancellationToken cancellation,
            RunSteps steps,
            domain.datasource.api.SourceExecutionPlan announcedPlan,
            WikidataSparqlClient dbpediaClient) throws Exception {
        domain.datasource.graph.GraphDiscoveryState observed =
                WikidataGraphDiscoveryState.compute(snapshot, previous.dynamicObjects());
        CompiledPipelineRun run = CompiledPipelineRun.compile(PipelineRequest.enrich(
                snapshot, previous.checkpoint(observed)));
        return enrich(previous, run, entityApi, log, cancellation, steps,
                announcedPlan, dbpediaClient, null);
    }

    public GenerationRun enrich(
            GenerationRun previous,
            CompiledPipelineRun run,
            wikidata.api.WikidataApiClient entityApi,
            GenerationLog log,
            work.CancellationToken cancellation,
            RunSteps steps,
            domain.datasource.api.SourceExecutionPlan announcedPlan,
            WikidataSparqlClient dbpediaClient,
            WikidataSparqlClient wikidataSparql) throws Exception {
        return enrich(previous, run, entityApi, log, cancellation, steps, announcedPlan,
                dbpediaClient, wikidataSparql, false);
    }

    public GenerationRun enrich(
            GenerationRun previous, CompiledPipelineRun run, wikidata.api.WikidataApiClient entityApi,
            GenerationLog log, work.CancellationToken cancellation, RunSteps steps,
            domain.datasource.api.SourceExecutionPlan announcedPlan, WikidataSparqlClient dbpediaClient,
            WikidataSparqlClient wikidataSparql, boolean scopedFields) throws Exception {
        return enrich(previous, run, entityApi, log, cancellation, steps, announcedPlan, dbpediaClient,
                wikidataSparql, scopedFields, List.of(), null, null);
    }

    public GenerationRun enrich(
            GenerationRun previous, CompiledPipelineRun run, wikidata.api.WikidataApiClient entityApi,
            GenerationLog log, work.CancellationToken cancellation, RunSteps steps,
            domain.datasource.api.SourceExecutionPlan announcedPlan, WikidataSparqlClient dbpediaClient,
            WikidataSparqlClient wikidataSparql, boolean scopedFields,
            List<Field> relationships, DomainStorage storage, QueryContext context) throws Exception {
        steps = steps == null ? RunSteps.SILENT : steps;
        if (run == null) throw new IllegalArgumentException("No compiled pipeline run");
        if (run.blocked()) throw new IllegalStateException(run.explain());
        GeneratedProjectModel snapshot = run.request().model();

        steps.started(GenerateDomainPipeline.PLAN,
                "Compile the model and stage the saved graph");

        // Say what is happening BEFORE each slow phase, not after: compiling the
        // runtime and copying tens of thousands of objects take real time and used to
        // pass in silence, so the run looked hung until the first fetch batch.
        GenerationLog sink = log == null ? GenerationLog.NOOP : log;
        sink.message("Enrich: compiling the model's classes...\n");
        domain.datasource.api.SourceExecutionPlan sourcePlan = announcedPlan != null
                ? announcedPlan : run.domainSources();
        // Compile the domain before ANY acquisition. Source-plan validation alone is
        // not enough: a broken class/field model must fail while this is still a plan,
        // not after semantic and external providers have spent minutes fetching data.
        domain.compile.CompiledProjectModel compiled = run.model();
        RuleNode plan = plan(snapshot);
        GeneratedViewableRuntime runtime = buildRuntime(snapshot);

        // STAGED, like every shared workflow action. Loading evidence can classify an
        // entity, change its carrier/type key, and unlock owned values; cancellation or
        // failure must not mutate the currently applied snapshot before Apply.
        sink.message("Enrich: walking " + previous.dynamicObjects().size()
                + " downloaded object(s) in a staged copy to find what the declarations "
                + "apply to...\n");
        List<WikidataDynamicObject> pool =
                domain.compile.transform.PoolCopy.deepCopy(previous.dynamicObjects());
        var existingQids = scopedFields ? domain.runtime.WikidataObjectGraph.reachable(pool).stream()
                .map(WikidataDynamicObject::qid).filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toUnmodifiableSet()) : java.util.Set.<String>of();
        var previousCandidatesByKind = scopedFields
                ? SnapshotEntityKindClassifier.candidatesByKind(snapshot, pool) : null;
        var previouslyVettedQids = scopedFields ? DisambiguationPrune.modeledQids(snapshot, pool) : Set.<String>of();
        steps.completed(GenerateDomainPipeline.PLAN,
                pool.size() + " object(s) staged");
        if (scopedFields) {
            String fields = java.util.stream.Stream.concat(
                    sourcePlan.steps().stream().map(step -> new Field(step.target().className(), step.target().fieldPath())),
                    relationships.stream()).distinct().map(field -> field.className() + "." + field.path())
                    .collect(java.util.stream.Collectors.joining(", "));
            sink.message("Enrich: fetching values for " + fields + "...\n");
        } else {
            sink.message("Enrich: fetching declared properties"
                    + reportPendingLoads(snapshot) + "...\n");
        }

        GenerationQualityTracker quality = new GenerationQualityTracker();
        steps.started(GenerateDomainPipeline.SEMANTIC,
                "Load newly declared properties, settle kinds and compose owned parts");
        SemanticConvergence.Result convergence = SemanticConvergence.apply(
                snapshot, pool, pool, entityApi, log, previous.loadedDeclarations(), quality,
                sourcePlan, previousCandidatesByKind);
        int loaded = convergence.loadedFields();
        steps.completed(GenerateDomainPipeline.SEMANTIC,
                convergence.loadedFields() + " field value(s), "
                        + convergence.classifiedKinds() + " kind(s), "
                        + convergence.ownedCreated() + " owned part(s)");
        var articleOwners = WikipediaArticleAcquisition.targets(snapshot, pool,
                sourcePlan.steps().stream().map(domain.datasource.api.SourceExecutionPlan.Step::binding).toList());
        steps.started(GenerateDomainPipeline.EXTERNAL_EVIDENCE,
                "Acquire " + StandardExternalSourceFamilies.describe(sourcePlan)
                        + (articleOwners.isEmpty() ? "" : "; retain structured Wikipedia articles for "
                                + articleOwners.size() + " eligible owner(s)"));
        // A section field can project the same revision that an evidence recipe retains.
        String articleFailure = "";
        if (!articleOwners.isEmpty()) {
            sink.message("Enrich: read and retain missing structured Wikipedia articles for "
                    + articleOwners.size() + " eligible owner(s).");
            var articles = WikipediaArticleAcquisition.retain(articleOwners, pool, entityApi,
                    new wikipedia.WikipediaArticleClient(), sink, cancellation == null
                            ? new work.CancellationToken() : cancellation);
            sink.message("Enrich: " + articles.summary());
            if (!articles.complete()) articleFailure = articles.problem();
        }

        ExternalSourceAcquisition.Applied acquired =
                ExternalSourceAcquisition.applyWithSemanticReplay(
                snapshot, pool, sourcePlan,
                StandardExternalSourceFamilies.services(
                        wikidataSparql, dbpediaClient, entityApi,
                        storage == null ? context : (context == null ? new QueryContext() : context)
                                .with(DomainStorage.class, storage)),
                sink, cancellation,
                ExternalSourceAcquisition.FailurePolicy.CONTINUE_OPTIONAL,
                convergence.completedDeclarations().values(), quality,
                StandardExternalSourceFamilies.create(), null, previousCandidatesByKind);
        ExternalSourceAcquisition.Result external = acquired.sources();
        convergence = SemanticConvergence.combine(convergence, acquired.semantic());
        loaded = convergence.loadedFields();

        if (!articleFailure.isEmpty()) external = external.withFailure(articleFailure);

        // Finalization is deliberately after semantic convergence: names, expectations
        // and vocabularies describe the final classes/fields rather than iteration one.
        if (external.complete()) {
            steps.completed(GenerateDomainPipeline.EXTERNAL_EVIDENCE,
                    external.summary());
        } else {
            external.failures().forEach(failure -> quality.failed(
                    "external-evidence", failure));
            steps.partial(GenerateDomainPipeline.EXTERNAL_EVIDENCE,
                    String.join("; ", external.failures()));
        }
        steps.started(GenerateDomainPipeline.CONSTRUCT, relationships.isEmpty()
                ? "Replay the transforms that an already-reified pool can re-run"
                : "Refresh the selected relationship maps and their backlinks");
        var refreshed = StatementMapRefresh.Result.EMPTY;
        if (!relationships.isEmpty()) {
            if (storage == null) throw new IllegalStateException("Open a saved project before refreshing relationships.");
            var access = WikidataAccess.of(wikidataSparql, entityApi).with(Datasource.DBPEDIA, dbpediaClient);
            var relationshipContext = access.bindTo(context).with(DomainStorage.class, storage);
            if (cancellation != null) relationshipContext = relationshipContext.withCancellation(cancellation);
            refreshed = StatementMapRefresh.apply(snapshot, compiled, pool, relationships, storage,
                    relationshipContext, sink);
        }
        List<WikidataDynamicObject> projectedRecords = new ArrayList<>();
        domain.compile.transform.StatementTransforms.applyIdempotent(
                compiled, pool, log, projectedRecords);
        steps.completed(GenerateDomainPipeline.CONSTRUCT,
                (refreshed.fields() == 0 ? "" : refreshed.fields() + " relationship map(s) refreshed, ")
                        + projectedRecords.size() + " projected field value(s) changed");
        steps.started(GenerateDomainPipeline.LABELS,
                scopedFields ? "Resolve labels for newly reached entities" : "Resolve the names of anything still showing as a bare QID");
        var labels = FinalLabelHydration.apply(pool, entityApi, log, quality, snapshot,
                scopedFields ? run.domainSources() : sourcePlan, existingQids);
        steps.completed(GenerateDomainPipeline.LABELS,
                labels.resolved() + " resolved, " + labels.missing() + " missing, "
                        + labels.unavailableQids().size() + " unavailable");
        steps.started(GenerateDomainPipeline.FINALIZE,
                "Canonicalize, prune, check expectations and build vocabularies");
        // Through the executor, over one state carried to materialization. Enrich MAY
        // acquire, so its context carries the client and finalization can resolve what
        // it needs — the same step, doing more because it was given more.
        PipelineState tailState =
                PipelineState.over(GraphCheckpoint.Stage.CONSTRUCTED_GRAPH, pool);
        PipelineContext tailContext = new PipelineContext(run, entityApi, log, cancellation);
        tailState.useRuntime(runtime);
        PopulationHierarchyAcquisition.preserveMembership(snapshot, pool, previous.dynamicObjects());
        new PipelineExecutor().with(new FinalizeStep(previouslyVettedQids)).run(tailContext, tailState);
        DomainFinalization.Result finalization = tailState.finalization();
        refreshed.pruneUnreferenced(snapshot, pool, sink);

        steps.completed(GenerateDomainPipeline.FINALIZE,
                finalization.requiredDropped() + " dropped (required-field)"
                        + finalization.ownedPartsSummary());
        sink.message("Enrich: " + convergence.ownedCreated() + " component(s) materialized, "
                + loaded + " declared field value(s) loaded over "
                + pool.size() + " objects, " + external.summary()
                + " acquired (no re-extraction). "
                + "Re-materializing...\n");

        steps.started(GenerateDomainPipeline.MATERIALIZE,
                "Map the final graph into instances");
        new PipelineExecutor().with(new MaterializeStep()).run(tailContext, tailState);
        List<Viewable> instances = tailState.instances();
        steps.completed(GenerateDomainPipeline.MATERIALIZE,
                instances.size() + " instance(s) materialized");

        // The cached enriched pool is a SEPARATE deep copy taken at generation time, so
        // it does not hold what was just fetched — and it is the PRE-reify pool, so it
        // cannot simply be replaced with this one either (a later Remap would reify the
        // already-reified records twice). Dropping it puts Remap on its no-cached-pool
        // path, which re-materializes the enriched objects instead of re-transforming a
        // stale copy of them: the same state a snapshot has after being loaded.
        GenerationRun.Quality finalQuality = reconcileQuality(
                previous.quality(), quality.quality());
        return new GenerationRun(
                snapshot, previous.depth(), plan, pool, tailState.runtime(), instances, null,
                List.copyOf(convergence.completedDeclarations().values()), finalQuality,
                finalization.coverage(),
                // Enrich converges semantics, which composes owned parts; it never
                // reifies, so the self-reference rule genuinely did not run.
                GenerationRun.SelfReferenceAudit.notRun(
                        previous.selfReferenceAudit().ledger()),
                GenerationRun.OwnedCompositionAudit.ran(
                        convergence.ownedComponentsCreated()),
                GenerationRun.KindClassificationAudit.ran(
                        convergence.newlyClassifiedKinds()),
                GenerationRun.ProjectionAudit.ran(projectedRecords)).producedLike(previous);
    }

    /**
     * Enrich re-runs every incomplete field/kind/label acquisition against the final
     * graph. Those are final-state assertions, so an old PARTIAL must not survive a
     * successful repair merely because its failure happened historically. Extraction
     * is not re-run by Enrich; its warnings therefore remain unresolved.
     */
    static GenerationRun.Quality reconcileQuality(
            GenerationRun.Quality prior, GenerationRun.Quality current) {
        java.util.LinkedHashSet<String> warnings = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> qids = new java.util.LinkedHashSet<>();
        if (prior != null && !prior.complete()) {
            prior.warnings().stream().filter(GenerationPipeline::notRepairableByEnrich)
                    .forEach(warnings::add);
        }
        if (current != null && !current.complete()) {
            warnings.addAll(current.warnings());
            qids.addAll(current.unavailableQids());
        }
        if (warnings.isEmpty() && qids.isEmpty()) {
            return GenerationRun.Quality.completeQuality();
        }
        return GenerationRun.Quality.partial(List.copyOf(warnings), List.copyOf(qids));
    }

    /** Final-state quality for a local run which deliberately made no remote attempt. */
    static GenerationRun.Quality remapQuality(
            GenerationRun.Quality prior, java.util.Collection<String> unresolvedKinds) {
        java.util.LinkedHashSet<String> unresolved = new java.util.LinkedHashSet<>();
        if (unresolvedKinds != null) unresolved.addAll(unresolvedKinds);
        if (unresolved.isEmpty()) {
            return prior == null ? GenerationRun.Quality.completeQuality() : prior;
        }
        java.util.LinkedHashSet<String> warnings = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> qids = new java.util.LinkedHashSet<>();
        if (prior != null) {
            warnings.addAll(prior.warnings());
            qids.addAll(prior.unavailableQids());
        }
        warnings.add("Local reconstruction lacks retained entity-kind evidence for "
                + unresolved.size() + " entities; Enrich can acquire it");
        qids.addAll(unresolved);
        return GenerationRun.Quality.partial(
                java.util.List.copyOf(warnings), java.util.List.copyOf(qids));
    }

    private static boolean notRepairableByEnrich(String warning) {
        if (warning == null) return false;
        String normalized = warning.toLowerCase(java.util.Locale.ROOT);
        return normalized.contains("child extraction")
                || normalized.contains("root extraction");
    }

    /** How many fields produce an owned component — for the preview to say what it is
     *  deliberately not doing. */
    private static int ownedComponentSites(GeneratedProjectModel snapshot) {
        int sites = 0;
        for (GeneratedClassModel clazz : snapshot.classes()) {
            if (clazz == null) continue;
            for (GeneratedFieldModel field : clazz.fields()) {
                if (field != null && field.type() == FieldType.ENTITY
                        && field.mapping().productionKind()
                                == domain.config.FieldProductionKind.OWNED_COMPONENT) {
                    sites++;
                }
            }
        }
        return sites;
    }

    /** The class.field (PID) pairs an enrich run will try to load — named up front, so
     *  a run that turns out to fetch nothing says which declarations it considered. */
    private static String reportPendingLoads(GeneratedProjectModel snapshot) {
        List<String> declared = new ArrayList<>();
        for (GeneratedClassModel clazz : snapshot.classes()) {
            if (clazz == null) continue;
            domain.config.MembershipPattern pattern =
                    domain.config.MembershipPattern.of(clazz, snapshot);
            if (pattern != domain.config.MembershipPattern.REFERENCED
                    && pattern != domain.config.MembershipPattern.OWNED_COMPONENT) {
                continue;
            }
            for (GeneratedFieldModel field : clazz.fields()) {
                String pid = field == null || field.mapping() == null
                        ? "" : field.mapping().propertyPid();
                if (pid != null && pid.matches("(?i)P\\d+")) {
                    declared.add(clazz.className() + "." + field.name() + " (" + pid + ")");
                }
            }
        }
        return declared.isEmpty()
                ? " — none declared on a referenced-only or owned class"
                : ": " + String.join(", ", declared);
    }

    /**
     * Offline re-transform: run the PURE transforms (reify → restrictions →
     * inverts → canonicalize → companion-match) on a fresh deep copy of the cached
     * ENRICHED pool, so model edits to reify/dedup/canonical/facet config take
     * effect without re-fetching. Only the companion sets are reused (no P166
     * refetch). Mirrors GenerateDomainQuery's transform block.
     */
    private GenerationRun retransform(
            GenerationRun previous, CompiledPipelineRun run,
            GeneratedProjectModel snapshot,
            RuleNode plan, GeneratedViewableRuntime runtime,
            GenerationRun.RemapState rs, GenerationLog log,
            RunSteps steps) throws Exception {

        List<WikidataDynamicObject> pool =
                domain.compile.transform.PoolCopy.deepCopy(rs.enrichedPool());
        steps.completed(GenerateDomainPipeline.PLAN,
                pool.size() + " pre-reification object(s) staged");
        steps.started(GenerateDomainPipeline.CONSTRUCT,
                "Reify statements and replay local transforms");

        // The same executable path as Generate, with a different declared operation:
        // companion sets are replayed from the run rather than acquired. The executor
        // can therefore enforce that this Remap has no network-capable construction.
        PipelineState state = PipelineState.over(
                GraphCheckpoint.Stage.NORMALIZED_SOURCE_GRAPH, pool,
                previous.dynamicObjects(), previous.dynamicObjects());
        PipelineContext context = new PipelineContext(run, null, log, null);
        state.useRuntime(runtime);
        new PipelineExecutor()
                .with(ConstructRecordsStep.replaying(rs.companionSets()))
                .run(context, state);
        domain.compile.transform.StatementTransforms.Result transformed =
                state.construction();
        List<WikidataDynamicObject> reified = transformed.reified();
        int filled = transformed.projectedFields();
        steps.completed(GenerateDomainPipeline.CONSTRUCT,
                reified.size() + " statement record(s), " + filled
                        + " projected field value(s) changed");

        steps.started(GenerateDomainPipeline.SEMANTIC,
                "Settle entity kinds and compose owned parts");
        new PipelineExecutor().with(new SemanticWorklistStep()).run(context, state);
        SemanticConvergence.Result converged = state.convergence();
        steps.completed(GenerateDomainPipeline.SEMANTIC,
                converged.classifiedKinds() + " kind(s), "
                        + converged.ownedCreated() + " owned part(s)");
        steps.started(GenerateDomainPipeline.FINALIZE,
                "Finalize and validate the transformed graph");
        PopulationHierarchyAcquisition.preserveMembership(snapshot, pool, previous.dynamicObjects());
        new PipelineExecutor().with(new FinalizeStep()).run(context, state);
        DomainFinalization.Result finalization = state.finalization();
        int restricted = finalization.requiredDropped();
        steps.completed(GenerateDomainPipeline.FINALIZE,
                restricted + " dropped (required-field)"
                        + finalization.ownedPartsSummary());

        if (log != null) {
            log.message("Remap (retransform): " + pool.size()
                    + " objects, " + reified.size() + " reified, "
                    + filled + " projected field(s) filled, "
                    + converged.classifiedKinds() + " entity kind(s) assigned, "
                    + restricted + " dropped (required-field).\n");
        }

        steps.started(GenerateDomainPipeline.MATERIALIZE,
                "Map the final graph into instances");
        new PipelineExecutor().with(new MaterializeStep()).run(context, state);
        List<Viewable> instances = state.instances();
        steps.completed(GenerateDomainPipeline.MATERIALIZE,
                instances.size() + " instance(s) materialized");

        return new GenerationRun(
                snapshot, previous.depth(), plan, pool, state.runtime(), instances, rs,
                previous.loadedDeclarations(),
                remapQuality(previous.quality(), converged.unresolvedKindQids()),
                finalization.coverage(),
                GenerationRun.SelfReferenceAudit.ran(
                        transformed.selfReferenceFindings(),
                        finalization.suspectedSelfReferences()),
                GenerationRun.OwnedCompositionAudit.ran(
                        converged.ownedComponentsCreated()),
                GenerationRun.KindClassificationAudit.ran(
                        converged.newlyClassifiedKinds()),
                GenerationRun.ProjectionAudit.ran(
                        transformed.projectionChangedInstances())).producedLike(previous);
    }

    /**
     * True when the snapshot would extract exactly what the previous run
     * already downloaded. The extractor's only inputs are (plan, depth),
     * so equal plans and depths fetch the same data.
     */
    public boolean sameExtraction(
            GenerationRun previous,
            GeneratedProjectModel snapshot,
            int depth) {

        if (previous == null || depth != previous.depth()) {
            return false;
        }

        String a = planSignature(previous.plan());
        String b = planSignature(plan(snapshot));

        return a != null && a.equals(b);
    }

    private static String planSignature(RuleNode plan) {
        try {
            return new RuleTreeSerializer()
                    .mapper()
                    .writeValueAsString(plan);
        } catch (Exception e) {
            return null;
        }
    }

}
