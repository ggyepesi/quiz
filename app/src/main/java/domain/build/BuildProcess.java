package domain.build;

import dataset.DomainStorage;
import domain.config.BuildOperation;
import process.Process;
import process.ProcessContext;
import process.ProcessOutcome;
import process.ProcessPlan;
import process.ProcessWorkflowPipeline;
import domain.config.GeneratedProjectModel;
import domain.persistence.ProjectSaveGuard;

import java.util.Map;
import java.util.Objects;

/**
 * A project build as a process, so the desktop runs it through the same runner, log and
 * cancellation as every other long operation. The build itself is {@link ProjectBuild};
 * this adds nothing to it.
 *
 * <p>A build that ends anywhere but CURRENT is PARTIAL, not FAILED: its report — which
 * step stopped it and why, and what it already wrote — is the useful result.
 */
public final class BuildProcess implements Process<ProjectBuild.Report> {

    private final GeneratedProjectModel model;
    private final DomainStorage storage;
    private final Completion completion;
    private final ProjectSaveGuard saveGuard;
    private final WikipediaBuildLinks.Review wikipediaReview;
    private final MembershipBuild.Review membershipReview;
    private final ProjectBuild.SaveReview saveReview;
    private final boolean retryLookups;
    private final ProcessWorkflowPipeline pipeline;

    /**
     * Work the launching editor needs done with a CURRENT build's saved files before the
     * result appears. It runs in the build's own worker as the last visible phase, so
     * reading a large snapshot never blocks the event thread while the window still says
     * Running, and the reader sees which files are being read.
     */
    public record Completion(String title, Step step) {
        public Completion {
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(step, "step");
        }

        @FunctionalInterface
        public interface Step {
            /** @return the phase's completion summary */
            String run(ProjectBuild.Report report, ProcessContext context) throws Exception;
        }
    }

    static final String COMPLETION_PHASE = "build-completion";

    public BuildProcess(GeneratedProjectModel model, DomainStorage storage) {
        this(model, storage, null);
    }

    public BuildProcess(GeneratedProjectModel model, DomainStorage storage,
                        Completion completion) {
        this(model, storage, null, completion);
    }

    public BuildProcess(GeneratedProjectModel model, DomainStorage storage,
                        ProjectSaveGuard saveGuard, Completion completion) {
        this(model, storage, saveGuard, completion, null);
    }

    public BuildProcess(GeneratedProjectModel model, DomainStorage storage,
                        ProjectSaveGuard saveGuard, Completion completion,
                        WikipediaBuildLinks.Review wikipediaReview) {
        this(model, storage, saveGuard, completion, wikipediaReview, null);
    }

    public BuildProcess(GeneratedProjectModel model, DomainStorage storage,
                        ProjectSaveGuard saveGuard, Completion completion,
                        WikipediaBuildLinks.Review wikipediaReview, MembershipBuild.Review membershipReview) {
        this(model, storage, saveGuard, completion, wikipediaReview, membershipReview, null);
    }

    public BuildProcess(GeneratedProjectModel model, DomainStorage storage,
                        ProjectSaveGuard saveGuard, Completion completion,
                        WikipediaBuildLinks.Review wikipediaReview, MembershipBuild.Review membershipReview,
                        ProjectBuild.SaveReview saveReview) {
        this(model, storage, saveGuard, completion, wikipediaReview, membershipReview, saveReview, false);
    }

    public BuildProcess(GeneratedProjectModel model, DomainStorage storage,
                        ProjectSaveGuard saveGuard, Completion completion,
                        WikipediaBuildLinks.Review wikipediaReview, MembershipBuild.Review membershipReview,
                        ProjectBuild.SaveReview saveReview, boolean retryLookups) {
        this.model = Objects.requireNonNull(model, "model");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.completion = completion;
        this.saveGuard = saveGuard;
        this.wikipediaReview = wikipediaReview;
        this.membershipReview = membershipReview;
        this.saveReview = saveReview;
        this.retryLookups = retryLookups;
        this.pipeline = configuredPipeline(model, completion);
    }

    /** The planned build phases, used unchanged by Plan, Running, QueryLog and Results. */
    public ProcessWorkflowPipeline pipeline() { return pipeline; }

    @Override public ProcessPlan plan() {
        return new ProcessPlan(retryLookups ? "Retry failed lookups — " + model.name() : "Build " + model.name(),
                retryLookups ? "Reuse completed ranked lookups from the unfinished build of " + model.name() + "."
                        : "Run the saved build of " + model.name() + ".",
                Map.of("project", model.name(),
                        "manifest", storage.buildManifestFile(model.name()).getPath()));
    }

    @Override public ProcessOutcome<ProjectBuild.Report> execute(ProcessContext context)
            throws Exception {
        pipeline.reset();
        var queries = context.queries();
        if (wikipediaReview != null) queries = queries.with(WikipediaBuildLinks.Review.class, wikipediaReview);
        if (membershipReview != null) queries = queries.with(MembershipBuild.Review.class,
                (source, inspection) -> pipeline.awaitDecision("Awaiting membership decision",
                        () -> membershipReview.decide(source, inspection)));
        if (saveReview != null) queries = queries.with(ProjectBuild.SaveReview.class,
                (project, warnings) -> pipeline.awaitDecision("Awaiting save decision",
                        () -> saveReview.saveResult(project, warnings)));
        ProjectBuild.Report report = ProjectBuild.run(model, storage, queries,
                context::message,
                new PipelineObserver(model.name(), pipeline, context), saveGuard, retryLookups);
        String summary = "Build " + report.outcome() + "; manifest "
                + report.manifest().getPath();
        if (report.outcome() != ProjectBuild.State.CURRENT) {
            if (completion != null) {
                pipeline.cancel(COMPLETION_PHASE,
                        "NOT_REACHED — the build ended " + report.outcome());
            }
            return ProcessOutcome.partial(report, null, summary);
        }
        if (completion != null) {
            context.progress(completion.title());
            pipeline.start(COMPLETION_PHASE, "RUNNING — " + completion.title());
            try {
                pipeline.complete(COMPLETION_PHASE,
                        "RAN — " + completion.step().run(report, context));
            } catch (Exception failure) {
                // The build's own files are written and stay CURRENT; only bringing them
                // into the editor failed, so the report is kept and the reason named.
                String reason = failure.getMessage() == null
                        ? failure.getClass().getSimpleName() : failure.getMessage();
                pipeline.fail(COMPLETION_PHASE, "FAILED — " + reason);
                return ProcessOutcome.partial(report, failure, summary + "; "
                        + completion.title() + " failed: " + reason);
            }
        }
        return ProcessOutcome.succeeded(report, summary);
    }

    private static ProcessWorkflowPipeline configuredPipeline(
            GeneratedProjectModel model, Completion completion) {
        java.util.List<ProcessWorkflowPipeline.Phase> phases = new java.util.ArrayList<>();
        var operations = ProjectBuild.plannedOperations(model);
        var rankingBefore = RankedRelatedFields.configured(model)
                ? ProjectBuild.linkPreparationOperations(operations) : java.util.List.of();
        var rankingIds = new java.util.HashSet<String>();
        for (var operation : operations) {
            String description = ProjectBuild.describeOperation(model, operation);
            if (rankingBefore.contains(operation)) {
                String id = ProjectBuild.rankingPhaseId(operation);
                rankingIds.add(id);
                phases.add(new ProcessWorkflowPipeline.Phase(id, ProjectBuild.RANK_LINKED_CANDIDATES,
                        "Rank the additional candidates linked to the related objects before " + description + ".",
                        java.util.List.of("Project: " + model.name())));
            }
            phases.add(new ProcessWorkflowPipeline.Phase(
                    operation.declarationId(), description,
                    "Build step for " + model.name() + ".",
                    java.util.List.of("Project: " + model.name(),
                            "Operation: " + operation.kind().label())));
        }
        if (completion != null) {
            phases.add(new ProcessWorkflowPipeline.Phase(COMPLETION_PHASE,
                    completion.title(),
                    "Runs after a CURRENT build of " + model.name()
                            + ", before its result is shown.",
                    java.util.List.of("Project: " + model.name())));
        }
        return new ProcessWorkflowPipeline(phases,
                phase -> !COMPLETION_PHASE.equals(phase.id()) && !rankingIds.contains(phase.id()));
    }

    /** Projects the coordinator's structured events onto the root build's phases. A
     * dependency stays one timed phase; while its own build runs, that phase names the
     * exact upstream project and step currently executing. */
    private static final class PipelineObserver implements ProjectBuild.Observer {
        private final String rootProject;
        private final ProcessWorkflowPipeline pipeline;
        private final ProcessContext context;
        private String activeDependency = "";

        private PipelineObserver(String rootProject, ProcessWorkflowPipeline pipeline, ProcessContext context) {
            this.rootProject = rootProject;
            this.pipeline = pipeline;
            this.context = context;
        }

        @Override public void planned(String projectName,
                                      java.util.List<ProjectBuild.Step> steps) {
            if (rootProject.equals(projectName)) {
                for (ProjectBuild.Step step : steps) {
                    pipeline.progress(step.operation().declarationId(),
                            "PLANNED — " + step.explain());
                }
            } else {
                dependencyProgress(projectName + " — plan: " + steps.size() + " step(s)");
            }
        }

        @Override public void started(String projectName, ProjectBuild.Step step, String progress) {
            if (rootProject.equals(projectName)) {
                context.progress(progress);
                String id = step.operation().declarationId();
                pipeline.start(id, "RUNNING — " + step.explain());
                activeDependency = step.operation().kind() == BuildOperation.Kind.BUILD_DEPENDENCY
                        ? id : "";
            } else {
                dependencyProgress(projectName + " — " + progress);
            }
        }

        @Override public void rankingStarted(String projectName, BuildOperation next) {
            if (!rootProject.equals(projectName)) {
                dependencyProgress(projectName + " — " + ProjectBuild.RANK_LINKED_CANDIDATES);
                return;
            }
            context.progress(ProjectBuild.RANK_LINKED_CANDIDATES);
            pipeline.start(ProjectBuild.rankingPhaseId(next), "Ranking additional linked candidates");
        }

        @Override public void rankingFinished(String projectName, BuildOperation next,
                                              String incompleteReason) {
            if (!rootProject.equals(projectName)) return;
            String id = ProjectBuild.rankingPhaseId(next);
            if (incompleteReason.isBlank()) pipeline.complete(id, "Finished ranking linked candidates");
            else pipeline.partial(id, incompleteReason);
        }

        @Override public void finished(String projectName, ProjectBuild.Done step,
                                       ProjectBuild.State projectState) {
            if (!rootProject.equals(projectName)) {
                dependencyProgress(projectName + " — " + step.action() + " "
                        + step.planned().description()
                        + detail(step.detail()));
                return;
            }
            String id = step.planned().operation().declarationId();
            if (step.action() != ProjectBuild.Action.RAN) {
                String rankingId = ProjectBuild.rankingPhaseId(step.planned().operation());
                var ranking = pipeline.snapshot().stream().filter(phase -> phase.phase().id().equals(rankingId))
                        .findFirst().orElse(null);
                if (ranking != null && ranking.status() == ProcessWorkflowPipeline.Status.PENDING) {
                    pipeline.cancel(rankingId, "NOT_REACHED — the build stopped before ranking");
                } else if (ranking != null && ranking.status() == ProcessWorkflowPipeline.Status.PARTIAL) {
                    pipeline.cancel(id, "NOT_REACHED — ranking linked candidates was incomplete");
                    return;
                }
            }
            String summary = step.action() + detail(step.detail());
            switch (step.action()) {
                case RAN -> pipeline.complete(id, summary);
                case STOPPED -> {
                    if (projectState == ProjectBuild.State.FAILED) {
                        pipeline.fail(id, summary);
                    } else {
                        pipeline.partial(id, summary);
                    }
                }
                case NOT_REACHED -> pipeline.cancel(id, summary);
            }
            if (id.equals(activeDependency)) activeDependency = "";
        }

        private void dependencyProgress(String summary) {
            if (!activeDependency.isBlank()) pipeline.progress(activeDependency, summary);
        }

        private static String detail(String value) {
            return value == null || value.isBlank() ? "" : " — " + value;
        }
    }
}
