package wikidata.explore.query.logical;

import domain.config.GeneratedProjectModel;
import work.Query;
import work.QueryContext;
import domain.build.GenerationPipeline;
import domain.build.GenerationRun;
import domain.runtime.GenerationLog;
import domain.datasource.api.SourceExecutionPlan;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Loads DECLARED fields that were never fetched, over the entities already downloaded.
 *
 * <p>Between Generate and Remap. Declaring a field on a referenced-only or owned class —
 * {@code Nominee.type}, {@code Name.familyName} — changes no membership and invalidates
 * nothing in the pool: it is additive, and the only input it needs is the QIDs the pool
 * already holds. Remap cannot show it (nobody fetched the property), but a full
 * re-extraction is the wrong price, so this fetches just those properties for just those
 * entities.
 */
public class EnrichInstancesQuery implements Query<GenerationRun> {

    private final GenerationRun previousRun;
    private final GeneratedProjectModel projectModel;
    private final domain.build.CompiledPipelineRun compiledRun;
    private final domain.build.GenerationExecutionSettings executionSettings;

    private final domain.build.RunSteps steps;
    private final Supplier<SourceExecutionPlan> fieldSelection;

    /** Reporting each step it finishes, so the plan's steps are the run's steps. */
    public EnrichInstancesQuery(
            GenerationRun previousRun,
            domain.build.CompiledPipelineRun compiledRun,
            domain.build.GenerationExecutionSettings executionSettings,
            domain.build.RunSteps steps) {
        this(previousRun, compiledRun, executionSettings, steps, () -> null);
    }

    public EnrichInstancesQuery(GenerationRun previousRun, domain.build.CompiledPipelineRun compiledRun,
            domain.build.GenerationExecutionSettings executionSettings, domain.build.RunSteps steps,
            Supplier<SourceExecutionPlan> fieldSelection) {
        if (compiledRun == null) throw new IllegalArgumentException("No compiled pipeline run");
        this.previousRun = previousRun;
        this.compiledRun = compiledRun;
        this.projectModel = compiledRun.request().model();
        this.executionSettings = executionSettings == null
                ? new domain.build.GenerationExecutionSettings()
                : executionSettings;
        this.steps = steps == null
                ? domain.build.RunSteps.SILENT : steps;
        this.fieldSelection = fieldSelection;
    }

    @Override
    public String purpose() {
        return "Load newly declared fields (no re-extraction)";
    }

    @Override
    public String skeleton() {
        return "reuse downloaded objects -> materialize owned components -> "
                + "wbgetentities for declared PIDs -> stamp + canonicalize";
    }

    @Override
    public Map<String, String> parameters() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("rootClass", projectModel.rootClass().className());
        p.put("reusedObjects", String.valueOf(previousRun.dynamicObjects().size()));
        p.put("depth", String.valueOf(previousRun.depth()));
        p.put("cacheMb", String.valueOf(executionSettings.resolvedMemoryMb()));
        p.put("entityConcurrency", String.valueOf(executionSettings.concurrency()));
        p.put("requireComplete", String.valueOf(executionSettings.requireComplete()));
        var selection = fieldSelection.get();
        p.put("Scope", selection == null ? "Whole domain" : selection.steps().stream()
                .map(step -> step.target().className() + "." + step.target().fieldPath()).distinct()
                .collect(java.util.stream.Collectors.joining(", ")));
        return p;
    }

    @Override
    public GenerationRun execute(QueryContext context) throws Exception {
        if (compiledRun.blocked()) throw new IllegalStateException(compiledRun.explain());
        var selection = fieldSelection.get();
        boolean scopedFields = selection != null;
        var sourcePlan = scopedFields ? selection : compiledRun.domainSources();
        if (scopedFields && sourcePlan.steps().isEmpty()) {
            throw new IllegalArgumentException("Select fields to enrich.");
        }
        context.message(domain.config.ModelSourceExecutionPlan.enrichMessage(
                sourcePlan));
        // A STEP, not a bare message: the log window renders the tree, so a run that only
        // emits text sits at "Running..." saying nothing while its batches come and go.
        // Recording under a step gives every request its own entry — including one still
        // in flight, which is exactly the entry worth seeing when a run looks stuck.
        return context.step(
                "Enrich \"" + projectModel.name() + "\"",
                "Domain",   // a container node, not a SPARQL query
                null,
                parameters(),
                step -> {
                    GenerationLog genLog =
                            StepGenerationLog.of(context, step, "enrich");
                    try (wikidata.query.core.WikidataAccess.RequestLogs requestLogs =
                            wikidata.query.core.WikidataAccess.logRequests(
                                    context, genLog)) {
                    genLog.message(executionSettings.resolvedDescription());
                    wikidata.api.WikidataApiClient entityApi =
                            new wikidata.api.WikidataApiClient(
                                    wikidata.api.WikidataApiClient.DEFAULT_USER_AGENT)
                                    .facts(executionSettings.newFactStore())
                                    .entityConcurrency(executionSettings.concurrency())
                                    .cancellation(context.cancellation());
                    // The run owns this action-API client, so it is not among the
                    // process-bound SPARQL clients logRequests(...) can attach.
                    entityApi.log(wikidata.query.core.WikidataAccess
                            .structuredRequestLog(
                                    wikidata.query.core.Datasource.WIKIDATA, genLog));

                    // Also teed to stdout: a fetch over thousands of entities is
                    // I/O-bound — near-zero CPU for minutes — so the process itself
                    // cannot answer "working, or blocked?".
                    return new GenerationPipeline().enrich(
                            previousRun, compiledRun, entityApi,
                            genLog, context.cancellation(), steps, sourcePlan,
                            wikidata.query.core.WikidataAccess.sparql(
                                    context,
                                    wikidata.query.core.Datasource.DBPEDIA),
                            wikidata.query.core.WikidataAccess.sparql(
                                    context,
                                    wikidata.query.core.Datasource.WIKIDATA), scopedFields);
                    }
                });
    }

    @Override
    public int rowCount(GenerationRun result) {
        return result == null ? 0 : result.size();
    }

    @Override
    public String summary(GenerationRun result) {
        return rowCount(result) + " objects";
    }
}
