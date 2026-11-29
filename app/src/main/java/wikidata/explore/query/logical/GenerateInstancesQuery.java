package wikidata.explore.query.logical;

import domain.config.GeneratedProjectModel;
import wikidata.query.core.Datasource;
import work.Query;
import work.QueryContext;
import domain.build.GenerationPipeline;
import domain.build.GenerationRun;
import domain.build.GenerationRuns;

import java.util.LinkedHashMap;
import java.util.Map;
import wikidata.query.core.WikidataAccess;

/**
 * Expects a snapshot of the project model (see
 * GeneratedProjectModel#copy()) — execute() runs off the EDT and must
 * not share the live, editable model.
 */
public class GenerateInstancesQuery
        implements Query<GenerationRun> {
    private final GeneratedProjectModel projectModel;
    private final int depth;
    private final domain.build.CompiledPipelineRun compiledRun;
    private final domain.build.GenerationExecutionSettings executionSettings;
    private final GeneratedProjectModel appendProject;
    private final GenerationRun loaded;

    public GenerateInstancesQuery(
            GeneratedProjectModel projectModel,
            int depth) {

        this(domain.build.CompiledPipelineRun.compile(
                        domain.build.PipelineRequest.generateClassPreview(
                                projectModel, projectModel.rootClass().className(), depth)),
                new domain.build.GenerationExecutionSettings(), depth);
    }

    public GenerateInstancesQuery(
            domain.build.CompiledPipelineRun compiledRun,
            domain.build.GenerationExecutionSettings executionSettings,
            int depth) {
        this(compiledRun, executionSettings, depth, null, null);
    }

    public GenerateInstancesQuery(
            domain.build.CompiledPipelineRun compiledRun,
            domain.build.GenerationExecutionSettings executionSettings,
            int depth, GeneratedProjectModel appendProject, GenerationRun loaded) {

        if (compiledRun == null) throw new IllegalArgumentException("No compiled pipeline run");
        this.compiledRun = compiledRun;
        this.projectModel = compiledRun.request().model();
        this.executionSettings = executionSettings == null
                ? new domain.build.GenerationExecutionSettings()
                : executionSettings;
        this.depth = depth;
        this.appendProject = appendProject;
        this.loaded = loaded;
    }

    @Override
    public String purpose() {
        return loaded == null ? "Generate class instances" : "Generate class instances to add";
    }

    @Override
    public String skeleton() {
        return "compile project model -> RuleTreeExtractor -> dynamic objects -> generated Viewable objects";
    }

    @Override
    public Map<String, String> parameters() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("Class", projectModel.rootClass().className());
        p.put("cacheMb", String.valueOf(executionSettings.resolvedMemoryMb()));
        p.put("entityConcurrency", String.valueOf(executionSettings.concurrency()));
        p.put("requireComplete", String.valueOf(executionSettings.requireComplete()));
        return p;
    }

    @Override
    public GenerationRun execute(QueryContext context)
            throws Exception {

        if (compiledRun.blocked()) throw new IllegalStateException(compiledRun.explain());

        domain.datasource.api.SourceExecutionPlan sourcePlan =
                domain.config.ModelSourceExecutionPlan.synchronizeAndCompile(
                        projectModel, domain.datasource.Datasources.standard());
        context.message(domain.config.ModelSourceExecutionPlan.generationMessage(
                sourcePlan));

        Map<String, String> stepParams = new LinkedHashMap<>();
        stepParams.put("qid", projectModel.rootClass()
                                          .instanceMapping()
                                          .sourceQid());
        stepParams.put("depth", String.valueOf(depth));

        GenerationPipeline pipeline = new GenerationPipeline();

        GenerationRun generated = context.step(
                "Extract via SPARQL",
                "Extract",   // container node; the real SPARQL is in the child subqueries
                null,
                stepParams,
                step -> {
                    // The step's request is a one-line note; the actual queries
                    // (root + each per-parent child) are recorded as structured,
                    // collapsible SUB-QUERIES under this step rather than appended
                    // to one ever-growing request blob.
                    step.request("Extraction — see sub-queries below.");

                    // message -> step request text; subquery -> a child log node.
                    domain.runtime.GenerationLog genLog =
                            new domain.runtime.GenerationLog() {
                                @Override public void message(String text) {
                                    context.message(text);
                                }
                                @Override public void subquery(
                                        String title, String request, String summary) {
                                    step.subquery(title, request, summary);
                                }
                            };
                    // Every endpoint this run can reach reports its requests, and their
                    // timings, into THIS run's log.
                    try (WikidataAccess.RequestLogs requestLogs =
                            WikidataAccess.logRequests(context, genLog)) {

                    genLog.message(executionSettings.resolvedDescription());
                    wikidata.api.WikidataApiClient entityApi =
                            new wikidata.api.WikidataApiClient(
                                    wikidata.api.WikidataApiClient.DEFAULT_USER_AGENT)
                                    .facts(executionSettings.newFactStore())
                                    .entityConcurrency(executionSettings.concurrency())
                                    .cancellation(context.cancellation());
                    entityApi.log(WikidataAccess.structuredRequestLog(
                            Datasource.WIKIDATA, genLog));

                    GenerationRun run =
                            pipeline.fullRun(
                                    compiledRun,
                                    depth,
                                    WikidataAccess.sparql(context, Datasource.WIKIDATA),
                                    genLog,
                                    entityApi,
                                    context.cancellation(),
                                    sourcePlan,
                                    WikidataAccess.sparql(context, Datasource.DBPEDIA),
                                    context.optional(dataset.DomainStorage.class),
                                    context);

                    step.summary(run.size() + " objects");
                    return run;
                    }
                });
        if (loaded == null) return generated;
        try {
            context.message("Combining the generated " + projectModel.rootClass().className()
                    + " result with the loaded instances. Existing instances are kept.\n");
            return GenerationRuns.appendClass(appendProject, loaded, generated);
        } finally {
            GenerationRuns.handOver(generated, null);
        }
    }

    @Override
    public int rowCount(GenerationRun result) {
        return result == null ? 0 : result.size();
    }

    @Override
    public String summary(GenerationRun result) {
        if (result == null || loaded == null) return rowCount(result) + " objects";
        return (result.dynamicObjects().size() - loaded.dynamicObjects().size())
                + " new object(s); " + loaded.dynamicObjects().size()
                + " loaded object(s) kept. Nothing was saved.";
    }
}
