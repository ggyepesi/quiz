package domain.build;

import process.Process;
import process.ProcessContext;
import process.ProcessOutcome;
import process.ProcessPlan;
import process.QuerySubprocess;
import domain.config.GeneratedProjectModel;
import dataset.DomainStorage;
import wikidata.explore.query.logical.GenerateDomainQuery;

import java.util.Map;

/** Process façade for domain generation; the established Query is an explicit subprocess. */
public final class GenerateDomainProcess implements Process<GenerationRun> {
    private final GeneratedProjectModel project;
    private final CompiledPipelineRun compiledRun;
    private final process.ProcessWorkflowPipeline pipeline;
    private final GenerationExecutionSettings settings;
    private final GenerationRecoveryStore recovery;
    private final DomainStorage storage;

    public GenerateDomainProcess(GeneratedProjectModel project) {
        this(CompiledPipelineRun.compile(PipelineRequest.generateDomain(project)),
                null, new GenerationExecutionSettings(), null);
    }

    public GenerateDomainProcess(
            CompiledPipelineRun compiledRun,
            process.ProcessWorkflowPipeline pipeline,
            GenerationExecutionSettings settings) {
        this(compiledRun, pipeline, settings, null);
    }

    public GenerateDomainProcess(
            CompiledPipelineRun compiledRun,
            process.ProcessWorkflowPipeline pipeline,
            GenerationExecutionSettings settings,
            GenerationRecoveryStore recovery) {
        this(compiledRun, pipeline, settings, recovery, null);
    }

    public GenerateDomainProcess(CompiledPipelineRun compiledRun, process.ProcessWorkflowPipeline pipeline,
            GenerationExecutionSettings settings, GenerationRecoveryStore recovery, DomainStorage storage) {
        if (compiledRun == null) throw new IllegalArgumentException("No compiled pipeline run");
        this.compiledRun = compiledRun;
        this.project = compiledRun.request().model();
        this.settings = settings == null ? new GenerationExecutionSettings() : settings;
        this.pipeline = pipeline == null
                ? GenerateDomainPipeline.configured(compiledRun) : pipeline;
        this.recovery = recovery;
        this.storage = storage;
    }

    @Override public ProcessPlan plan() {
        return new ProcessPlan(
                "Generate domain",
                "Generate every configured class into one shared domain snapshot",
                Map.of("domain", this.project.name(),
                        "classes", Integer.toString(this.project.classes().size()),
                        "cacheMb", Integer.toString(this.settings.resolvedMemoryMb()),
                        "entityConcurrency", Integer.toString(this.settings.concurrency()),
                        "requireComplete", Boolean.toString(this.settings.requireComplete())),
                pipeline.snapshot().stream()
                        .map(state -> new ProcessPlan(
                                state.phase().title(), state.phase().description(),
                                Map.of("phaseId", state.phase().id())))
                        .toList());
    }

    @Override public ProcessOutcome<GenerationRun> execute(ProcessContext context) {
        ProcessOutcome<GenerationRun> outcome =
                context.run(new QuerySubprocess<>(new GenerateDomainQuery(
                        compiledRun, pipeline, settings, recovery, storage)));
        boolean scopeIncomplete = pipeline.snapshot().stream().anyMatch(state ->
                state.phase().id().equals(GenerateDomainPipeline.HIERARCHY_SCOPE)
                        && state.status() == process.ProcessWorkflowPipeline.Status.PARTIAL);
        outcome = RunCompleteness.decide(outcome, settings.requireComplete() || scopeIncomplete);
        if (outcome.result() != null) {
            RunPhaseSummaries.record(pipeline, RuleEffects.fromRun(
                    outcome.result().fieldCoverage(),
                    outcome.result().selfReferenceAudit(),
                    outcome.result().ownedCompositionAudit(),
                    outcome.result().kindClassificationAudit(),
                    outcome.result().projectionAudit()));
        }
        return outcome;
    }
}
