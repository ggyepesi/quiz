package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.BuildProcess;
import domain.build.BuildSources;
import domain.build.ConfigurationPaths;
import domain.build.GenerateDomainPipeline;
import domain.build.ProjectBuild;
import domain.build.RelationChoices;
import domain.curation.ManualCuration;
import domain.transform.GroupSource;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.ReviewChoice;
import domain.runtime.TemplateGroupSnapshot.ReviewEntry;
import domain.datasource.SourceRef;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JOptionPane;
import domain.build.ProjectSave;
import domain.build.WikipediaBuildLinks;
import domain.build.MembershipBuild;
import domain.config.BuildOperation;
import domain.config.BuildOperation.Kind;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelValidator;
import domain.persistence.ProjectSaveGuard;
import domain.transform.DynamicViewable;
import objectview.Viewable;
import objectview.field.RecordTypes;
import objectview.render.RenderingMode;
import objectview.view.SearchableView;
import process.Process;
import process.ProcessOutcome;
import process.ProcessWorkflowPipeline;
import process.swing.DetachablePanel;
import process.swing.Dialogs;
import process.swing.workflow.ProcessWorkflowAction;
import process.swing.workflow.ProcessWorkflowPlan;
import process.swing.workflow.ProcessWorkflowPipelinePanel.PhaseGroup;
import process.swing.workflow.ProcessWorkflowResults;

import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The saved build's shared plan, process and inspection-only report. */
public final class BuildProjectWorkflow {
    public static final String RETRY_FAILED_LOOKUPS = "Retry failed lookups";
    private BuildProjectWorkflow() { }

    private static final String MODEL_BUILDER_REVIEW =
            "In ModelBuilder, load the instances, accept or reject the Review entries "
                    + "named in the steps on that graph's tab, save, and build again.";

    /** One saved Build review choice as a plan card (#587). */
    static final String DECISION = "Build decision";

    // The build report's cards show exactly these fields (#363).
    private static final String RELATION_CHOICE = "Related object choice";

    static {
        var stepFields = List.of(RecordTypes.text("Done"), RecordTypes.text("State before"),
                RecordTypes.text("Because"), RecordTypes.text("Detail"));
        RecordTypes.declare("Group list entry", RecordTypes.text("Group template"), RecordTypes.text("Decision"),
                RecordTypes.text("Reason"), RecordTypes.value("Wikipedia entry"),
                RecordTypes.value("Linked pages"), RecordTypes.value("Matched members"),
                RecordTypes.value("Accepted members"));
        RecordTypes.declare("Build pass", stepFields);
        var buildStepFields = new ArrayList<>(stepFields);
        buildStepFields.add(RecordTypes.records("Passes", "Build pass"));
        buildStepFields.add(RecordTypes.text("Hierarchy scope"));
        RecordTypes.declare("Build step", buildStepFields);
        objectview.field.RecordTypes.declare("File", objectview.field.RecordTypes.text("Path"));
        objectview.field.RecordTypes.declare("Written");
        objectview.field.RecordTypes.declare("Build warning",
                objectview.field.RecordTypes.text("Detail"));
        objectview.field.RecordTypes.declare(DECISION,
                objectview.field.RecordTypes.text("Decision"),
                objectview.field.RecordTypes.text("Row"),
                objectview.field.RecordTypes.text("Article"));
        objectview.field.RecordTypes.declare("Membership source",
                objectview.field.RecordTypes.text("Members named"),
                objectview.field.RecordTypes.value("Citations"));
        objectview.field.RecordTypes.declare(RELATION_CHOICE,
                objectview.field.RecordTypes.text("Decision"), objectview.field.RecordTypes.text("Question"),
                objectview.field.RecordTypes.value("Candidates"));
        objectview.field.RecordTypes.declare("Membership assessment",
                objectview.field.RecordTypes.text("Decision"), objectview.field.RecordTypes.text("Question"),
                objectview.field.RecordTypes.text("Members"),
                objectview.field.RecordTypes.value("Evidence"));
    }

    public record Loaded<T>(T value, String summary) { }

    @FunctionalInterface
    public interface Reload<T> {
        Loaded<T> read(Consumer<String> log) throws Exception;
    }

    @FunctionalInterface
    public interface SavedFieldView {
        /** Show or raise the host's field panel and return the action that docks it. */
        Runnable open(Component review, GeneratedProjectModel saved, GeneratedFieldModel field,
                String title);
    }

    public static <T> ProcessWorkflowAction<ProjectBuild.Report, ProjectBuild.Report> action(
            java.awt.Component owner, GeneratedProjectModel saved, File modelFile,
            DomainStorage storage, ProjectSaveGuard guard,
            String reloadTitle, Reload<T> reload, Consumer<T> install, String inspection) {
        return action(owner, saved, modelFile, storage, guard, reloadTitle, reload, install, inspection,
                MODEL_BUILDER_REVIEW, ignored -> { }, () -> { }, null, true);
    }

    public static <T> ProcessWorkflowAction<ProjectBuild.Report, ProjectBuild.Report> action(
            java.awt.Component owner, GeneratedProjectModel saved, File modelFile,
            DomainStorage storage, ProjectSaveGuard guard,
            String reloadTitle, Reload<T> reload, Consumer<T> install, String inspection,
            Consumer<ProjectBuild.Report> completed, Runnable curationWritten, SavedFieldView savedFieldView) {
        return action(owner, saved, modelFile, storage, guard, reloadTitle, reload, install, inspection,
                MODEL_BUILDER_REVIEW, completed, curationWritten, savedFieldView, true);
    }

    public static <T> ProcessWorkflowAction<ProjectBuild.Report, ProjectBuild.Report> action(
            java.awt.Component owner, GeneratedProjectModel saved, File modelFile,
            DomainStorage storage, ProjectSaveGuard guard,
            String reloadTitle, Reload<T> reload, Consumer<T> install, String inspection,
            String reviewInstructions, Consumer<ProjectBuild.Report> completed,
            Runnable curationWritten, SavedFieldView savedFieldView, boolean membershipReviewInPlan) {
        return action(owner, saved, modelFile, storage, guard, reloadTitle, reload, install, inspection,
                reviewInstructions, completed, curationWritten, savedFieldView, membershipReviewInPlan, false, null);
    }

    public static <T> ProcessWorkflowAction<ProjectBuild.Report, ProjectBuild.Report> action(
            java.awt.Component owner, GeneratedProjectModel saved, File modelFile,
            DomainStorage storage, ProjectSaveGuard guard,
            String reloadTitle, Reload<T> reload, Consumer<T> install, String inspection,
            String reviewInstructions, Consumer<ProjectBuild.Report> completed,
            Runnable curationWritten, SavedFieldView savedFieldView, boolean membershipReviewInPlan,
            boolean retryLookups, Runnable openRetryPlan) {
        return action(owner, saved, modelFile, storage, guard, reloadTitle, reload, install, inspection,
                reviewInstructions, completed, curationWritten, savedFieldView, membershipReviewInPlan,
                retryLookups, openRetryPlan, install, () -> true);
    }

    public static <T> ProcessWorkflowAction<ProjectBuild.Report, ProjectBuild.Report> action(
            Component owner, GeneratedProjectModel saved, File modelFile, DomainStorage storage, ProjectSaveGuard guard,
            String reloadTitle, Reload<T> reload, Consumer<T> install, String inspection,
            Consumer<ProjectBuild.Report> completed, Runnable curationWritten, SavedFieldView savedFieldView,
            Consumer<T> installReviewed, BooleanSupplier canReview) {
        return action(owner, saved, modelFile, storage, guard, reloadTitle, reload, install, inspection,
                MODEL_BUILDER_REVIEW, completed, curationWritten, savedFieldView, true,
                false, null, installReviewed, canReview);
    }

    public static <T> ProcessWorkflowAction<ProjectBuild.Report, ProjectBuild.Report> action(
            java.awt.Component owner, GeneratedProjectModel saved, File modelFile,
            DomainStorage storage, ProjectSaveGuard guard,
            String reloadTitle, Reload<T> reload, Consumer<T> install, String inspection,
            String reviewInstructions, Consumer<ProjectBuild.Report> completed,
            Runnable curationWritten, SavedFieldView savedFieldView, boolean membershipReviewInPlan,
            boolean retryLookups, Runnable openRetryPlan, Consumer<T> installReviewed, BooleanSupplier canReview) {
        var operations = saved.buildOperations();
        var groups = hierarchyGroups(saved, operations);
        var steps = stepCards(saved, operations, groups, Map.of());
        var buildFiles = new ArrayList<>(List.of(modelFile, storage.snapshotFile(saved.name()),
                        storage.constructManifestFile(saved.name()), storage.buildManifestFile(saved.name()),
                        domain.curation.ManualCuration.fileForSnapshot(storage.snapshotFile(saved.name()))));
        if (ProjectBuild.hasRankedLookupRecovery(saved)) buildFiles.add(storage.buildLookupRecoveryFile(saved.name()));
        List<Viewable> files = buildFiles.stream()
                .map(file -> {
                    var card = card(file.getPath(), file.getName(), "File");
                    card.put("Path", file.getPath());
                    return (Viewable) card;
                }).toList();
        var warnings = GeneratedProjectModelValidator.transformationBuildProblems(saved);
        List<ProcessWorkflowPlan.Tab> tabs = new ArrayList<>();
        tabs.add(new ProcessWorkflowPlan.Tab("Steps", steps).withSummary(
                "Build runs every configured step in order, including configured dependency builds. "
                        + "It stops for an unresolved review conflict or when generation is incomplete or stale. "
                        + "It asks before saving a result that leaves a previously populated class "
                        + "without top-level instances. After the build steps finish, the workbench opens the saved result."));
        tabs.add(ProcessWorkflowPlan.Tab.component(ConfigurationGraphView.TITLE,
                () -> sourceView(saved, storage)));
        tabs.add(ProcessWorkflowPlan.Tab.component("Saved decisions",
                () -> decisionView(saved, storage, guard, curationWritten)));
        if (membershipReviewInPlan && ProjectBuild.hasMembershipReview(saved)) tabs.add(ProcessWorkflowPlan.Tab.component("Membership review",
                () -> membershipView(saved, storage, guard, curationWritten, savedFieldView)));
        var reviewingTableRow = new AtomicBoolean();
        var readinessChanged = new AtomicReference<Runnable>(() -> { });
        if (ProjectBuild.hasTableRowReview(saved)) tabs.add(ProcessWorkflowPlan.Tab.component("Table row review",
                () -> new TableRowReviewPanel<>(saved, storage, guard, curationWritten, canReview, reload, installReviewed,
                        reviewing -> {
                            reviewingTableRow.set(reviewing);
                            readinessChanged.get().run();
                        })));
        tabs.add(new ProcessWorkflowPlan.Tab("Files it may read or write", files));
        if (!warnings.isEmpty()) {
            List<Viewable> cards = new ArrayList<>();
            for (var warning : warnings) {
                var card = card("warning:" + cards.size(), warning.location(), "Build warning");
                card.put("Detail", warning.message());
                cards.add(card);
            }
            tabs.add(new ProcessWorkflowPlan.Tab("Warnings (" + warnings.size() + ")",
                    cards, null, null, true));
        }
        var loaded = new AtomicReference<Loaded<T>>();
        var build = new BuildProcess(saved, storage, guard, new BuildProcess.Completion(reloadTitle,
                (report, context) -> {
                    var result = reload.read(context::message);
                    loaded.set(result);
                    return result.summary();
                }), conflict -> reviewWikipediaConflict(owner, conflict),
                (source, row) -> reviewMembershipConflict(owner, source, row, true, savedFieldView),
                (project, saveWarnings) -> reviewSave(owner, project, saveWarnings), retryLookups);
        String title = build.plan().title();
        ProcessWorkflowPlan plan;
        if (retryLookups) {
            plan = ProjectBuild.retryLookupCounts(saved, storage).map(counts -> new ProcessWorkflowPlan(title,
                    "Retry failed lookups for " + saved.name() + ". Reuse " + counts.reusable()
                            + " completed ranked " + lookupNoun(counts.reusable()) + " and retry " + counts.failed()
                            + " failed ranked " + lookupNoun(counts.failed()) + ". Build continues through its saved steps.",
                    tabs)).orElseGet(() -> new ProcessWorkflowPlan(title,
                    "There are no failed ranked lookups to retry for this saved build.", tabs, false, "Retry unavailable"));
        } else {
            plan = new ProcessWorkflowPlan(title, "Run the saved build of " + modelFile.getPath() + ".", tabs);
        }
        return new ProcessWorkflowAction<>() {
            @Override public String id() { return "build-project"; }
            @Override public ProcessWorkflowPipeline pipeline() { return build.pipeline(); }
            @Override public List<PhaseGroup> pipelineGroups() { return groups; }
            @Override public Process<ProjectBuild.Report> process() { return build; }
            @Override public ProcessWorkflowPlan plan() {
                return reviewingTableRow.get() ? new ProcessWorkflowPlan(plan.title(), plan.description(), plan.tabs(),
                        false, "Saving table row decision…", plan.pipelineVisible()) : plan;
            }
            @Override public void onPlanChanged(Runnable listener) { readinessChanged.set(listener); }
            @Override public String executeLabel() {
                return retryLookups ? RETRY_FAILED_LOOKUPS : ProcessWorkflowAction.super.executeLabel();
            }
            @Override public void afterCompletion(ProcessOutcome<ProjectBuild.Report> outcome) {
                var reloaded = loaded.getAndSet(null);
                if (reloaded != null) install.accept(reloaded.value());
                if (outcome != null && outcome.result() != null) completed.accept(outcome.result());
            }
            @Override public ProcessWorkflowResults<ProjectBuild.Report> results(
                    ProcessOutcome<ProjectBuild.Report> outcome) {
                return BuildProjectWorkflow.results(saved, outcome, inspection, reviewInstructions);
            }
            @Override public CompletionError completionError(ProcessOutcome<ProjectBuild.Report> outcome) {
                var report = outcome.result();
                var stopped = stoppedStep(report);
                if (report.outcome() == ProjectBuild.State.INCOMPLETE) {
                    // A save review already explained its warning before the user chose to keep the snapshot.
                    if (stopped.filter(step -> !step.saveWarnings().isEmpty()).isPresent()) return null;
                    var message = incompleteSummary(report, groups);
                    String title = "Build " + saved.name() + " incomplete";
                    if (ProjectBuild.canRetryLookups(saved, storage)) {
                        if (openRetryPlan != null) {
                            message += "\n\n" + RETRY_FAILED_LOOKUPS + " opens a plan showing how many lookups "
                                    + "will be reused and how many will be retried.";
                            return new CompletionError(title, message,
                                    new CompletionAction(RETRY_FAILED_LOOKUPS, openRetryPlan));
                        }
                        message += "\n\nIn Unified Workbench, choose " + RETRY_FAILED_LOOKUPS
                                + " under Build project.";
                    }
                    return new CompletionError(title, message);
                }
                if (report.outcome() != ProjectBuild.State.FAILED) return null;
                String title = stopped.filter(step -> step.planned().operation().kind() == Kind.SAVE_PROJECT_RESULT)
                        .isPresent() ? "Could not save " + saved.name() : "Build " + saved.name() + " failed";
                return new CompletionError(title, failureSummary(saved, report, groups));
            }
            @Override public void apply(List<ProjectBuild.Report> ignored) { }
        };
    }

    private static String lookupNoun(int count) { return count == 1 ? "lookup" : "lookups"; }

    /** Group only the consecutive passes which share one declared hierarchy scope. */
    private static List<PhaseGroup> hierarchyGroups(GeneratedProjectModel project, List<BuildOperation> operations) {
        var kinds = List.of(Kind.RUN_GRAPH_CONSTRAINT, Kind.APPLY_GRAPH_DECISIONS, Kind.LOAD_GRAPH_ADDITIONS,
                Kind.RUN_GRAPH_CONSTRAINT, Kind.APPLY_GRAPH_DECISIONS);
        var titles = List.of("Find parent paths within the scope", "Select the ancestors to load",
                "Load the selected ancestors", "Check the final population against the scope",
                "Keep the instances within scope");
        var groups = new ArrayList<PhaseGroup>();
        for (int i = 0; i + kinds.size() <= operations.size(); i++) {
            var passes = operations.subList(i, i + kinds.size());
            if (!passes.stream().map(BuildOperation::kind).toList().equals(kinds)) continue;
            String ancestorId = passes.get(0).targetDeclarationId();
            String filterId = passes.get(3).targetDeclarationId();
            var ancestor = project.importedGraphInputs(ancestorId);
            var filter = project.importedGraphInputs(filterId);
            if (ancestor == null || ancestor.hierarchy() == null
                    || filter == null || !filter.filterUsingGraphId().equals(ancestorId)
                    || !passes.get(1).targetDeclarationId().equals(ancestorId)
                    || !passes.get(2).targetDeclarationId().equals(ancestorId)
                    || !passes.get(4).targetDeclarationId().equals(filterId)) continue;
            var groupPasses = new ArrayList<PhaseGroup.Pass>();
            for (int pass = 0; pass < passes.size(); pass++) {
                groupPasses.add(new PhaseGroup.Pass(passes.get(pass).declarationId(), titles.get(pass)));
            }
            groups.add(new PhaseGroup("Apply the " + project.name() + " hierarchy scope", groupPasses));
            i += kinds.size() - 1;
        }
        return List.copyOf(groups);
    }

    private static List<DynamicViewable> stepCards(GeneratedProjectModel project, List<BuildOperation> operations,
            List<PhaseGroup> groups, Map<String, ProjectBuild.Done> done) {
        var groupsByStart = groups.stream().collect(Collectors.toMap(PhaseGroup::firstPhaseId, Function.identity()));
        var cards = new ArrayList<DynamicViewable>();
        for (int i = 0; i < operations.size(); i++) {
            var operation = operations.get(i);
            String id = operation.declarationId();
            var group = groupsByStart.get(id);
            if (group == null) {
                var result = done.get(id);
                String title = result == null ? operation.describe(project) : result.planned().description();
                var card = stepCard(id, title, "Build step", result);
                if (operation.kind() == Kind.GENERATE_PROJECT) {
                    var scope = GenerateDomainPipeline.hierarchyDetails(project);
                    if (!scope.isEmpty()) card.put("Hierarchy scope", String.join("\n", scope));
                }
                cards.add(card);
                continue;
            }
            var card = card(id, group.title(), "Build step");
            card.put("Passes", group.passes().stream()
                    .map(pass -> stepCard(pass.phaseId(), pass.title(), "Build pass", done.get(pass.phaseId())))
                    .toList());
            if (!done.isEmpty()) {
                var actions = group.passes().stream().map(pass -> done.get(pass.phaseId()).action()).toList();
                var action = actions.contains(ProjectBuild.Action.STOPPED) ? ProjectBuild.Action.STOPPED
                        : actions.contains(ProjectBuild.Action.NOT_REACHED) ? ProjectBuild.Action.NOT_REACHED
                        : ProjectBuild.Action.RAN;
                card.put("Done", action.name());
            }
            cards.add(card);
            i += group.passes().size() - 1;
        }
        return List.copyOf(cards);
    }

    private static DynamicViewable stepCard(String id, String title, String type, ProjectBuild.Done done) {
        var card = card(id, title, type);
        if (done == null) return card;
        card.put("Done", done.action().name());
        card.put("State before", done.planned().state().name());
        if (!done.planned().because().isEmpty()) card.put("Because", String.join("; ", done.planned().because()));
        if (!done.detail().isBlank()) card.put("Detail", done.detail());
        return card;
    }

    /** Warnings also apply to a saved project with no build steps at all. */
    public static String missingBuildWarnings(GeneratedProjectModel saved) {
        return String.join("\n", GeneratedProjectModelValidator.transformationBuildProblems(saved)
                .stream().map(GeneratedProjectModelValidator.Problem::message).toList());
    }

    private static JComponent sourceView(GeneratedProjectModel saved, DomainStorage storage) {
        var panel = new JPanel(new BorderLayout());
        panel.add(Dialogs.wrapped("Reading the saved configuration and the Build plan to draw the configuration graph. "
                + "No datasources are being fetched."), BorderLayout.NORTH);
        record Inputs(ConfigurationGraphOverview overview, ConfigurationPaths paths,
                      java.util.Map<String, String> labels, java.util.Map<String, String> propertyNames,
                      boolean scheduled) { }
        new SwingWorker<Inputs, Void>() {
            @Override protected Inputs doInBackground() throws Exception {
                var sources = BuildSources.saved(saved, storage);
                boolean scheduled = sources.stream().filter(source -> source.provider() != null)
                        .anyMatch(BuildSources.Source::scheduled);
                var paths = ConfigurationPaths.of(saved, sources);
                var labels = BuildSources.savedLabels(saved, storage);
                var propertyNames = ConfigurationPaths.propertyNames(new wikidata.explore.WikidataPropertyStore().file());
                var overview = new ConfigurationGraphOverview(saved, paths, id -> labels.getOrDefault(id, id),
                        id -> propertyNames.getOrDefault(id, ""));
                return new Inputs(overview, paths, labels, propertyNames, scheduled);
            }

            @Override protected void done() {
                panel.removeAll();
                try {
                    var inputs = get();
                    if (!inputs.scheduled()) {
                        panel.add(new JLabel("No datasource work scheduled for this build."), BorderLayout.NORTH);
                    }
                    var graph = new BuildInputsView(inputs.overview(), inputs.paths(), inputs.labels(), inputs.propertyNames());
                    panel.add(new DetachablePanel(graph, () -> ConfigurationGraphView.TITLE + " — " + saved.name()),
                            BorderLayout.CENTER);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    panel.add(Dialogs.wrapped("Checking the build source plan was interrupted."),
                            BorderLayout.NORTH);
                } catch (ExecutionException failure) {
                    panel.add(Dialogs.wrapped("Could not prepare the build source plan: "
                            + failure.getCause().getMessage()), BorderLayout.NORTH);
                }
                panel.revalidate();
                panel.repaint();
            }
        }.execute();
        return panel;
    }

    /**
     * The Build review choices saved in the curation sidecar, with the one command that
     * changes them. Selecting a card only says what Forget would remove; forgetting writes
     * the sidecar through the project's guard, and the next Build asks about that link again.
     */
    private static JComponent decisionView(GeneratedProjectModel saved, DomainStorage storage,
            ProjectSaveGuard guard, Runnable curationWritten) {
        var curation = domain.curation.ManualCuration.forSnapshot(storage.snapshotFile(saved.name()), guard);
        String file = curation.file().getPath();
        var panel = new JPanel(new BorderLayout());
        var statusHolder = new JPanel(new BorderLayout());
        Consumer<String> status = text -> {
            statusHolder.removeAll();
            statusHolder.add(Dialogs.wrapped(text), BorderLayout.CENTER);
            statusHolder.revalidate();
            statusHolder.repaint();
        };
        status.accept("Reading saved Build decisions from " + file + ".");
        var forget = new javax.swing.JButton("Forget decision");
        forget.setEnabled(false);
        var selected = new AtomicReference<domain.curation.InfoboxLinkDecision>();
        var south = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT));
        south.add(forget);
        panel.add(statusHolder, BorderLayout.NORTH);
        panel.add(south, BorderLayout.SOUTH);
        var content = new JPanel(new BorderLayout());
        panel.add(content, BorderLayout.CENTER);

        Consumer<String> reload = new Consumer<>() {
            @Override public void accept(String done) {
                new SwingWorker<List<domain.curation.InfoboxLinkDecision>, Void>() {
                    @Override protected List<domain.curation.InfoboxLinkDecision> doInBackground() throws Exception {
                        return curation.infoboxLinkDecisions();
                    }

                    @Override protected void done() {
                        content.removeAll();
                        selected.set(null);
                        forget.setEnabled(false);
                        try {
                            var decisions = get();
                            var cards = decisions(saved, decisions);
                            String prefix = done.isEmpty() ? "" : done + " ";
                            status.accept(prefix + (cards.isEmpty()
                                    ? "No saved Build decisions in " + file + "."
                                    : cards.size() + " saved Build decision(s) in " + file
                                            + ". Build reuses each while its row and candidates are unchanged."));
                            if (!cards.isEmpty()) {
                                content.add(SearchableView.builder(cards).sample(cards.getFirst())
                                        .mode(RenderingMode.CARD).collapsible(false)
                                        .selectionListener(value -> {
                                            int index = cards.indexOf(value);
                                            selected.set(index < 0 ? null : decisions.get(index));
                                            forget.setEnabled(index >= 0);
                                        }).build(), BorderLayout.CENTER);
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            status.accept("Reading " + file + " was interrupted.");
                        } catch (ExecutionException failure) {
                            status.accept("Could not read " + file + ": " + failure.getCause().getMessage());
                        }
                        content.revalidate();
                        content.repaint();
                    }
                }.execute();
            }
        };
        forget.addActionListener(event -> {
            var decision = selected.get();
            if (decision == null) return;
            forget.setEnabled(false);
            forget.setText("Forgetting…");
            status.accept("Removing the saved decision for " + decision.site().link() + " from " + file + ".");
            new SwingWorker<Boolean, Void>() {
                @Override protected Boolean doInBackground() throws Exception {
                    return curation.forgetInfoboxLinkDecision(decision.site());
                }

                @Override protected void done() {
                    forget.setText("Forget decision");
                    try {
                        boolean removed = get();
                        if (removed) curationWritten.run();
                        reload.accept(removed
                                ? "Forgot the decision for " + decision.site().link() + " in " + file
                                        + "; the next Build asks about that link again."
                                : "The decision for " + decision.site().link() + " was no longer saved.");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        status.accept("Forgetting was interrupted; " + file + " is unchanged.");
                    } catch (ExecutionException failure) {
                        status.accept("Could not forget the decision: " + failure.getCause().getMessage());
                        forget.setEnabled(true);
                    }
                }
            }.execute();
        });
        reload.accept("");
        return panel;
    }

    /** One card per saved decision, naming the owner and target by their class names. */
    static List<Viewable> decisions(GeneratedProjectModel saved,
            List<domain.curation.InfoboxLinkDecision> decisions) {
        List<Viewable> cards = new ArrayList<>();
        for (var decision : decisions) {
            var site = decision.site();
            var card = card("decision:" + cards.size(),
                    instance(saved, site.owner()) + "." + site.field() + " — " + site.link(), DECISION);
            card.put("Decision", decision.action() == domain.curation.InfoboxLinkDecision.Action.SKIP_LINK
                    ? "Skip this link" : "Use " + instance(saved, decision.target()));
            card.put("Row", site.row());
            card.put("Article", decision.sourceUrl() == null ? "" : decision.sourceUrl());
            cards.add(card);
        }
        return List.copyOf(cards);
    }

    private static String instance(GeneratedProjectModel saved, domain.curation.InfoboxLinkDecision.Instance value) {
        var declared = saved.findClassById(value.type());
        return (declared == null ? value.type() : declared.className()) + " " + value.id();
    }

    private static DynamicViewable relationChoiceCard(int index, RelationChoices.Choice choice) {
        var card = card(choice.owner().qid() + ":" + choice.field().name() + ":" + index,
                choice.owner().getDisplayName(), RELATION_CHOICE);
        card.put("Decision", "Awaiting choice");
        card.put("Question", relationQuestion(choice));
        var parts = new ArrayList<objectview.field.LinkedTextSequence.Part>();
        for (var candidate : choice.candidates()) {
            if (!parts.isEmpty()) parts.add(objectview.field.LinkedTextSequence.text("\n"));
            var statement = candidate.statement();
            parts.add(objectview.field.LinkedTextSequence.link(candidateName(statement)
                    + " · " + statement.rank() + " statement", statement.statementUrl()));
            if (candidate.needsAdmission()) {
                parts.add(objectview.field.LinkedTextSequence.text(" — not loaded; choosing it adds it to "
                        + choice.targetClass() + " at the next Build"));
            } else if (!candidate.choosable()) {
                parts.add(objectview.field.LinkedTextSequence.text(" — not loaded as " + choice.targetClass()));
            }
        }
        card.put("Candidates", objectview.field.LinkedTextSequence.of(
                parts.toArray(objectview.field.LinkedTextSequence.Part[]::new)));
        return card;
    }

    private static String relationQuestion(RelationChoices.Choice choice) {
        return "Which " + choice.targetClass() + " is " + choice.owner().getDisplayName() + "'s "
                + choice.field().name() + "? Its best-ranked " + choice.property() + " statements name "
                + choice.candidates().size() + " targets, so the field is empty until one is chosen.";
    }

    private static String candidateName(domain.provenance.WikidataStatementSource statement) {
        String label = statement.objectLabel();
        return label == null || label.isBlank() ? statement.object() : label + " (" + statement.object() + ")";
    }

    private static DynamicViewable card(String id, String title, String type) {
        var card = new DynamicViewable(id, title);
        card.type(type);
        return card;
    }

    /** The build's report as result tabs: every step as the build left it, and every file
     *  it wrote. */
    public static ProcessWorkflowResults<ProjectBuild.Report>
            results(GeneratedProjectModel project,
                    ProcessOutcome<ProjectBuild.Report> outcome, String inspection) {
        return results(project, outcome, inspection, MODEL_BUILDER_REVIEW);
    }

    private static ProcessWorkflowResults<ProjectBuild.Report> results(GeneratedProjectModel project,
            ProcessOutcome<ProjectBuild.Report> outcome, String inspection, String reviewInstructions) {
        ProjectBuild.Report report = outcome.result();
        if (report == null) {
            return new ProcessWorkflowResults<>(
                    "Build " + project.name() + " — failed",
                    outcome.error() == null ? outcome.summary() : outcome.error().getMessage(),
                    List.of());
        }
        var operations = report.steps().stream().map(done -> done.planned().operation()).toList();
        var groups = hierarchyGroups(project, operations);
        var doneById = report.steps().stream().collect(Collectors.toMap(
                done -> done.planned().operation().declarationId(), Function.identity()));
        var steps = stepCards(project, operations, groups, doneById).stream()
                .map(card -> new ProcessWorkflowResults.Card<ProjectBuild.Report>(card, null, false))
                .toList();
        List<ProcessWorkflowResults.Card<ProjectBuild.Report>> files = new ArrayList<>();
        for (String line : report.files()) {
            files.add(new ProcessWorkflowResults.Card<>(card(line, line, "Written"), null, false));
        }
        String manifest = report.manifest().getPath();
        var buildLog = card(manifest, "Build report", "File");
        buildLog.put("Path", manifest);
        files.add(new ProcessWorkflowResults.Card<>(buildLog, null, false));
        boolean saved = report.outcome() == ProjectBuild.State.CURRENT && report.steps().stream()
                .anyMatch(step -> step.action() == ProjectBuild.Action.RAN
                        && step.planned().operation().kind() == BuildOperation.Kind.SAVE_PROJECT_RESULT);
        String summary = switch (report.outcome()) {
            case CURRENT -> {
                String result = saved ? "Saved " + project.name() + "." : "Build completed.";
                if (outcome.error() != null) {
                    yield result + " Opening the built project failed: "
                            + outcome.error().getMessage();
                }
                yield result + (inspection.isBlank() ? "" : " " + inspection);
            }
            case AWAITING_DECISION -> report.steps().stream()
                    .filter(step -> step.action() == ProjectBuild.Action.STOPPED
                            && !step.planned().operation().kind().targetsGraph())
                    .findFirst().map(step -> "Stopped: " + step.detail() + " The snapshot was not replaced.")
                    .orElse("Stopped: a graph result is awaiting a decision, and the "
                            + "snapshot was not replaced. " + reviewInstructions);
            case INCOMPLETE -> incompleteSummary(report, groups);
            default -> failureSummary(project, report, groups);
        };
        return new ProcessWorkflowResults<>(
                "Build " + project.name() + " — " + report.outcome(), summary,
                "Build already saved",
                List.of(
                        new ProcessWorkflowResults.Tab<>("Steps", steps),
                        new ProcessWorkflowResults.Tab<>("Files written", files)),
                null, saved ? "Close — build already saved" : "Close");
    }

    private static Optional<ProjectBuild.Done> stoppedStep(ProjectBuild.Report report) {
        return report.steps().stream().filter(step -> step.action() == ProjectBuild.Action.STOPPED).findFirst();
    }

    private static String incompleteSummary(ProjectBuild.Report report, List<PhaseGroup> groups) {
        return stoppedStep(report).map(step -> "Stopped at " + displayedStep(step, groups)
                + ". " + step.detail() + " The snapshot was not replaced.")
                .orElse("Stopped before saving an incomplete result.");
    }

    private static String failureSummary(GeneratedProjectModel project,
            ProjectBuild.Report report, List<PhaseGroup> groups) {
        return stoppedStep(report).map(step -> failedStepSummary(project, report, step, groups))
                .orElse("Build stopped before completion.");
    }

    private static String displayedStep(ProjectBuild.Done step, List<PhaseGroup> groups) {
        String id = step.planned().operation().declarationId();
        for (var group : groups) {
            for (var pass : group.passes()) {
                if (pass.phaseId().equals(id)) return group.title() + " · " + pass.title();
            }
        }
        return step.planned().description();
    }

    private static String failedStepSummary(GeneratedProjectModel project,
            ProjectBuild.Report report, ProjectBuild.Done stopped, List<PhaseGroup> groups) {
        if (stopped.planned().operation().kind() != BuildOperation.Kind.SAVE_PROJECT_RESULT) {
            return "Stopped at " + displayedStep(stopped, groups) + ". " + stopped.detail();
        }
        if (!stopped.saveWarnings().isEmpty()) return saveRefusalMessage(report, stopped);
        String generation = generatedBefore(report, stopped) ? "Generation finished. " : "";
        return generation + "Saving " + project.name() + " failed. This step left the saved instances in place. "
                + stopped.detail();
    }

    private static String saveRefusalMessage(ProjectBuild.Report report, ProjectBuild.Done stopped) {
        String generation = generatedBefore(report, stopped) ? "Generation finished. " : "";
        return generation + "Save stopped before replacing any saved instances.\n\n"
                + saveWarnings(stopped.saveWarnings());
    }

    private static String saveWarnings(List<ProjectSave.Warning> warnings) {
        return String.join("\n\n", warnings.stream().map(ProjectSave.Warning::message).toList());
    }

    private static boolean reviewSave(Component owner, String project, List<ProjectSave.Warning> warnings)
            throws Exception {
        if (GraphicsEnvironment.isHeadless()) return false;
        var save = new AtomicBoolean();
        Runnable prompt = () -> save.set(Dialogs.choose(owner, "Save " + project + "?",
                saveWarnings(warnings), new String[]{"Keep saved instances", "Save new result"}, 0) == 1);
        if (SwingUtilities.isEventDispatchThread()) prompt.run();
        else SwingUtilities.invokeAndWait(prompt);
        return save.get();
    }

    private static boolean generatedBefore(ProjectBuild.Report report, ProjectBuild.Done stopped) {
        return report.steps().stream().takeWhile(step -> step != stopped)
                .anyMatch(step -> step.planned().operation().kind() == BuildOperation.Kind.GENERATE_PROJECT
                        && step.action() == ProjectBuild.Action.RAN);
    }

    private static int reviewWikipediaConflict(java.awt.Component owner,
            WikipediaBuildLinks.Conflict conflict)
            throws Exception {
        if (java.awt.GraphicsEnvironment.isHeadless()) return WikipediaBuildLinks.Review.STOP;
        List<String> options = new ArrayList<>();
        for (var candidate : conflict.choices()) {
            options.add("Use " + candidate.getDisplayName() + " (" + candidate.identityTypeName() + ")");
        }
        options.add("Skip this link");
        options.add("Stop build");
        var selected = new java.util.concurrent.atomic.AtomicInteger();
        Runnable prompt = () -> selected.set(process.swing.Dialogs.choose(owner,
                "Review Wikipedia link conflict", conflict.description()
                        + "\n\nKeep existing members. Choose a target, skip this link, or stop the build.",
                options.toArray(String[]::new), options.size() - 1));
        if (javax.swing.SwingUtilities.isEventDispatchThread()) prompt.run();
        else javax.swing.SwingUtilities.invokeAndWait(prompt);
        int index = selected.get();
        if (index < 0 || index == options.size() - 1) return WikipediaBuildLinks.Review.STOP;
        if (index == options.size() - 2) return WikipediaBuildLinks.Review.SKIP;
        return index;
    }

    private static JComponent membershipView(GeneratedProjectModel model, DomainStorage storage,
            ProjectSaveGuard guard, Runnable curationWritten, SavedFieldView savedFieldView) {
        var panel = new MembershipReview(model, storage, guard, curationWritten, correction -> { },
                savedFieldView, () -> true);
        panel.refresh();
        return panel;
    }

    /** Browse retained membership while keeping the project's other views available. */
    public static JDialog showMembershipReview(Component owner, GeneratedProjectModel model, DomainStorage storage,
            ProjectSaveGuard guard, Runnable curationWritten,
            java.util.function.Consumer<domain.curation.Correction> correctionSaved,
            SavedFieldView savedFieldView, BooleanSupplier canDecide) {
        var dialog = Dialogs.workbenchToolWindow(SwingUtilities.getWindowAncestor(owner),
                "Membership review — " + model.name());
        var panel = new MembershipReview(model, storage, guard, curationWritten, correctionSaved,
                savedFieldView, canDecide);
        dialog.setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent event) { panel.clearReview(); }
        });
        dialog.setContentPane(panel);
        dialog.setSize(840, 620);
        dialog.setLocationRelativeTo(owner);
        panel.refresh();
        dialog.setVisible(true);
        return dialog;
    }

    private static final class MembershipReview extends JPanel {
        private final GeneratedProjectModel model;
        private final DomainStorage storage;
        private final ProjectSaveGuard guard;
        private final Runnable curationWritten;
        private final java.util.function.Consumer<domain.curation.Correction> correctionSaved;
        private final SavedFieldView savedFieldView;
        private final BooleanSupplier canDecide;
        private SearchableView view;
        private SwingWorker<ProjectBuild.MembershipReview, Void> inspection;

        private MembershipReview(GeneratedProjectModel model, DomainStorage storage, ProjectSaveGuard guard,
                Runnable curationWritten, java.util.function.Consumer<domain.curation.Correction> correctionSaved,
                SavedFieldView savedFieldView, BooleanSupplier canDecide) {
            super(new BorderLayout());
            this.model = model;
            this.storage = storage;
            this.guard = guard;
            this.curationWritten = curationWritten;
            this.correctionSaved = correctionSaved;
            this.savedFieldView = savedFieldView;
            this.canDecide = canDecide;
        }

        private void clearReview() {
            if (inspection != null) {
                var old = inspection;
                inspection = null;
                old.cancel(true);
            }
            if (view != null) {
                view.dispose();
                view = null;
            }
            removeAll();
        }

        private void refresh() {
            clearReview();
            var snapshot = storage.snapshotFile(model.name());
            var curation = domain.curation.ManualCuration.forSnapshot(snapshot, guard);
            add(Dialogs.wrapped("Reviewing retained membership. No requests will be sent."), BorderLayout.NORTH);
            inspection = new SwingWorker<>() {
                @Override protected ProjectBuild.MembershipReview doInBackground() throws Exception {
                    guard.check();
                    var result = ProjectBuild.membershipReview(model, storage, curation, new work.QueryContext());
                    guard.check();
                    return result;
                }

                @Override protected void done() {
                    if (inspection != this) return;
                    inspection = null;
                    removeAll();
                    try {
                        var review = get();
                        var rows = review.claims();
                        long waiting = rows.stream().filter(row -> row.assessment().awaitingDecision()).count();
                        var cards = new ArrayList<DynamicViewable>();
                        rows.forEach(row -> {
                            var assessment = row.assessment();
                            var card = card(row.owner().getIdentifier() + ":" + assessment.site().field(),
                                    row.owner().getDisplayName(), "Membership assessment");
                            card.put("Decision", assessment.awaitingDecision()
                                    ? "Awaiting decision" : assessment.decision().rule().label());
                            if (assessment.awaitingDecision()) {
                                card.put("Question", MembershipReviewPresentation.prompt(row).question());
                            } else if (assessment.decision().rule() == domain.membership.CorroboratedMembership.Rule.CURATED) {
                                card.put("Members", "Kept as set in saved curation.");
                            } else {
                                card.put("Members", MembershipReviewPresentation.names(row, assessment.decision().members()));
                            }
                            card.put("Evidence", membershipEvidenceCards(row));
                            cards.add(card);
                        });
                        var saved = review.choices();
                        var entries = new java.util.IdentityHashMap<Viewable, ListReview>();
                        for (var groups : review.groupLists()) {
                            var members = review.members(groups.templateId());
                            for (var row : groups.reviewEntries()) {
                                var choice = row.savedChoice(groups.templateId(), saved, members.keySet());
                                if (choice == null) waiting++;
                                String status = choice == null ? "Awaiting review" : choice.members().isEmpty()
                                        ? "Rejected for this evidence" : "Accepted for this evidence";
                                var entry = groupListCard(row.groupId() + ":" + cards.size(), groups.name(), row.caption(),
                                        status, row.reason(), row.source(), row.linkedArticles(), row.matchedMembers());
                                if (choice != null && !choice.members().isEmpty()) {
                                    entry.put("Accepted members", choice.members().stream().map(members::get)
                                            .map(Viewable::getDisplayName).toList());
                                }
                                cards.add(entry);
                                if (row.evidenceKey() != null) {
                                    entries.put(entry, new ListReview(groups.templateId(), row, members, choice));
                                }
                            }
                        }
                        var relations = new java.util.IdentityHashMap<Viewable, RelationChoices.Choice>();
                        for (var choice : review.relationChoices()) {
                            waiting++;
                            var entry = relationChoiceCard(cards.size(), choice);
                            cards.add(entry);
                            relations.put(entry, choice);
                        }
                        add(new JLabel(waiting + (waiting == 1 ? " entry waiting for review" : " entries waiting for review")),
                                BorderLayout.NORTH);
                        if (cards.isEmpty()) {
                            add(Dialogs.wrapped("No retained membership claims were found."));
                        } else {
                            var selected = new AtomicReference<MembershipBuild.Inspection>();
                            var selectedList = new AtomicReference<ListReview>();
                            var save = new JButton("Save membership decision…");
                            var accept = new JButton("Choose members…");
                            var reject = new JButton("Reject entry");
                            var chooseTarget = new JButton("Choose target…");
                            chooseTarget.setEnabled(false);
                            var selectedRelation = new AtomicReference<RelationChoices.Choice>();
                            reject.setToolTipText("Keep any members saved by the previous Build.");
                            save.setEnabled(false);
                            accept.setEnabled(false);
                            reject.setEnabled(false);
                            view = SearchableView.builder(cards).sample(cards.getFirst()).columns(1)
                                    .selectionListener(value -> {
                                        int index = cards.indexOf(value);
                                        var membershipRow = index < 0 || index >= rows.size() ? null : rows.get(index);
                                        selected.set(membershipRow);
                                        save.setEnabled(membershipRow != null && membershipRow.assessment().awaitingDecision());
                                        var list = entries.get(value);
                                        selectedList.set(list);
                                        accept.setEnabled(list != null && list.row().canChooseFrom(list.members().keySet()));
                                        reject.setEnabled(list != null);
                                        selectedRelation.set(relations.get(value));
                                        chooseTarget.setEnabled(relations.containsKey(value));
                                    }).build();
                            add(view, BorderLayout.CENTER);
                            var actions = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.TRAILING));
                            if (!rows.isEmpty()) actions.add(save);
                            if (!entries.isEmpty()) {
                                actions.add(accept);
                                actions.add(reject);
                            }
                            if (!relations.isEmpty()) actions.add(chooseTarget);
                            chooseTarget.addActionListener(event -> chooseRelationTarget(curation, selectedRelation.get()));
                            add(actions, BorderLayout.SOUTH);
                            accept.addActionListener(event -> decideList(curation, selectedList.get(), true));
                            reject.addActionListener(event -> decideList(curation, selectedList.get(), false));
                            save.addActionListener(event -> {
                                var row = selected.get();
                                if (row == null || !row.assessment().awaitingDecision() || !allowDecision()) return;
                                try {
                                    int choice = reviewMembershipConflict(MembershipReview.this, model, row, false, savedFieldView);
                                    if (choice < 0 || !allowDecision()) return;
                                    MembershipBuild.saveChoice(curation, row.assessment(), choice);
                                    curationWritten.run();
                                    refresh();
                                } catch (Exception failure) {
                                    Dialogs.showMessage(MembershipReview.this, failure.getMessage(), "Could not save membership decision",
                                            javax.swing.JOptionPane.ERROR_MESSAGE);
                                }
                            });
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        add(Dialogs.wrapped("Membership review interrupted."));
                    } catch (ExecutionException failure) {
                        add(Dialogs.wrapped("Membership review unavailable: " + failure.getCause().getMessage()));
                    }
                    revalidate();
                    repaint();
                }
            };
            inspection.execute();
            revalidate();
            repaint();
        }
        private record ListReview(String templateId, ReviewEntry row, Map<Identity, Viewable> members,
                                  ReviewChoice savedChoice) { }

        /** Save the reviewer's target, or none, and hold it in the open project. */
        private void chooseRelationTarget(ManualCuration curation, RelationChoices.Choice choice) {
            if (choice == null || !allowDecision()) return;
            var choosable = choice.candidates().stream().filter(RelationChoices.Candidate::choosable).toList();
            var options = new ArrayList<String>();
            choosable.forEach(candidate -> options.add(candidate.loaded() != null
                    ? candidate.loaded().getDisplayName() + " (" + candidate.loaded().qid() + ")"
                    : candidateName(candidate.statement()) + " — not loaded"));
            options.add("None of these");
            options.add("Cancel");
            var message = new StringBuilder(relationQuestion(choice));
            var waiting = choice.candidates().stream().filter(candidate -> !candidate.choosable()).toList();
            if (!waiting.isEmpty()) {
                message.append("\n\nNot loaded as ").append(choice.targetClass()).append(", so not offered: ")
                        .append(waiting.stream().map(candidate -> candidateName(candidate.statement()))
                                .collect(java.util.stream.Collectors.joining(", "))).append('.');
            }
            if (choosable.stream().anyMatch(RelationChoices.Candidate::needsAdmission)) {
                message.append("\n\nChoosing a target marked not loaded also admits it to ").append(choice.targetClass())
                        .append(". The next Build loads it and links it.");
            }
            message.append("\n\nThe choice is saved in ").append(curation.file().getName())
                    .append(" and keeps ").append(choice.ownerClass()).append('.').append(choice.field().name())
                    .append(" as chosen in later Builds.");
            int index = Dialogs.choose(this, "Choose " + choice.ownerClass() + "." + choice.field().name(),
                    message.toString(), options.toArray(String[]::new), options.size() - 1);
            if (index < 0 || index == options.size() - 1 || !allowDecision()) return;
            try {
                var chosen = index < choosable.size() ? choosable.get(index) : null;
                var saved = RelationChoices.choose(curation, choice, chosen);
                curationWritten.run();
                correctionSaved.accept(saved);
                refresh();
                if (chosen != null && chosen.needsAdmission()) {
                    Dialogs.showMessage(this, candidateName(chosen.statement()) + " is admitted to "
                            + choice.targetClass() + " and chosen as " + choice.owner().getDisplayName() + "'s "
                            + choice.field().name() + ". Build the project to load it; the field is linked then.",
                            "Choice saved", JOptionPane.INFORMATION_MESSAGE);
                }
            } catch (Exception failure) {
                Dialogs.showMessage(this, failure.getMessage(), "Could not save the choice", JOptionPane.ERROR_MESSAGE);
            }
        }

        private boolean allowDecision() {
            if (canDecide.getAsBoolean()) return true;
            Dialogs.showMessage(this, "Finish the current workbench action before deciding membership.",
                    "Membership review", JOptionPane.INFORMATION_MESSAGE);
            return false;
        }

        private void decideList(ManualCuration curation, ListReview selected, boolean accept) {
            if (selected == null || !allowDecision()) return;
            if (accept) chooseListMembers(curation, selected);
            else saveListChoice(curation, selected, List.of());
        }

        private void chooseListMembers(ManualCuration curation, ListReview selected) {
            var row = selected.row();
            var dialog = Dialogs.reviewDialog(this, "Choose members of " + row.caption());
            var identities = new java.util.IdentityHashMap<Viewable, Identity>();
            selected.members().forEach((identity, member) -> identities.put(member, identity));
            var chosen = new AtomicReference<List<Identity>>(List.of());
            var status = new JLabel();
            var accept = new JButton("Accept");
            var picker = SearchableView.builder(selected.members().values()).collapsible(true)
                    .selectionSetListener(selection -> {
                        var members = selection.stream().map(identities::get).filter(java.util.Objects::nonNull).toList();
                        chosen.set(members);
                        String problem = row.selectionProblem(members.size());
                        status.setText(problem == null
                                ? selection.stream().filter(Viewable.class::isInstance).map(Viewable.class::cast)
                                    .map(Viewable::getDisplayName).collect(Collectors.joining(", "))
                                : problem);
                        accept.setEnabled(problem == null);
                    }).build();
            var initial = selected.savedChoice() != null && !selected.savedChoice().members().isEmpty()
                    ? selected.savedChoice().members() : row.candidates().stream().map(candidate -> candidate.identity()).toList();
            accept.setEnabled(false);
            status.setText(row.expectedCount() == null ? "Select the members to accept."
                    : "Select exactly " + row.expectedCount() + " members.");
            if (row.expectedCount() == null || initial.size() <= row.expectedCount()) {
                initial.stream().map(selected.members()::get).filter(java.util.Objects::nonNull)
                        .forEach(member -> picker.renderContext().select(member, true));
            }
            var cancel = new JButton("Cancel");
            var actions = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.TRAILING));
            actions.add(status);
            actions.add(cancel);
            actions.add(accept);
            var form = new JPanel(new BorderLayout(6, 6));
            form.add(Dialogs.wrapped("Search the loaded cards and use Ctrl-click or ⌘-click to keep more than one selected."),
                    BorderLayout.NORTH);
            form.add(picker, BorderLayout.CENTER);
            form.add(actions, BorderLayout.SOUTH);
            var complete = Dialogs.<List<Identity>>completion(dialog, members -> {
                if (members != null) saveListChoice(curation, selected, members);
            });
            Dialogs.completeOnClose(dialog, complete, () -> null);
            accept.addActionListener(event -> complete.accept(chosen.get()));
            cancel.addActionListener(event -> complete.accept(null));
            dialog.getRootPane().setDefaultButton(accept);
            dialog.setContentPane(form);
            dialog.setSize(760, 550);
            dialog.setLocationRelativeTo(this);
            try {
                dialog.setVisible(true);
            } finally {
                picker.dispose();
                dialog.dispose();
            }
        }

        private void saveListChoice(ManualCuration curation, ListReview selected, List<Identity> members) {
            if (!allowDecision()) return;
            try {
                curation.saveMembershipReviewChoice(selected.row().choose(selected.templateId(), members,
                        selected.members().keySet()));
                curationWritten.run();
                refresh();
            } catch (Exception failure) {
                Dialogs.showMessage(this, failure.getMessage(), "Could not apply membership decision",
                        JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    public static DynamicViewable groupListCard(String id, String template, String caption, String decision,
            String reason, SourceRef source, List<String> linkedArticles, List<?> members) {
        var entry = reviewEvidenceCard(id, caption, "Group list entry", decision, reason, source);
        entry.put("Group template", template);
        if (!linkedArticles.isEmpty()) entry.put("Linked pages", linkedArticles);
        if (!members.isEmpty()) entry.put("Matched members", members);
        return entry;
    }

    static DynamicViewable reviewEvidenceCard(String id, String caption, String type, String decision,
            String reason, SourceRef source) {
        var entry = card(id, caption, type);
        entry.put("Decision", decision);
        if (reason != null && !reason.isBlank()) entry.put("Reason", reason);
        entry.put("Wikipedia entry", GroupSource.link(source));
        return entry;
    }

    private static List<DynamicViewable> membershipEvidenceCards(MembershipBuild.Inspection row) {
        return row.assessment().evidence().stream().map(source -> {
            var card = card(source.key(), row.sourceName(source), "Membership source");
            card.put("Members named", MembershipReviewPresentation.names(row, source.members()));
            card.put("Citations", MembershipReviewPresentation.citations(source));
            return card;
        }).toList();
    }

    private static int reviewMembershipConflict(java.awt.Component owner, GeneratedProjectModel model,
            MembershipBuild.Inspection row, boolean building, SavedFieldView savedFieldView) throws Exception {
        if (java.awt.GraphicsEnvironment.isHeadless()) return -1;
        var presentation = MembershipReviewPresentation.prompt(row);
        var options = new ArrayList<>(presentation.options());
        options.add(building ? "Stop build" : "Leave undecided");
        var selected = new java.util.concurrent.atomic.AtomicInteger();
        Runnable prompt = () -> {
            var content = new JPanel(new BorderLayout(0, 6));
            String status = building ? "Build is waiting for your decision.\n\n" : "";
            content.add(Dialogs.wrapped(status + presentation.question()), BorderLayout.CENTER);
            var evidence = new javax.swing.JButton("View sources and member lists…");
            var actions = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0));
            actions.add(evidence);
            Runnable[] dock = {() -> { }};
            if (savedFieldView != null) {
                var configuration = MembershipReviewPresentation.configuration(model, row);
                var viewConfiguration = new javax.swing.JButton("View membership configuration…");
                viewConfiguration.setToolTipText("Read saved configuration: " + configuration.fieldPath());
                viewConfiguration.addActionListener(event -> {
                    try {
                        dock[0] = savedFieldView.open(viewConfiguration, configuration.model(), configuration.declaration(),
                                "Saved configuration — " + configuration.fieldPath());
                    } catch (IllegalStateException unavailable) {
                        Dialogs.showMessage(viewConfiguration, unavailable.getMessage(),
                                "Saved configuration unavailable", javax.swing.JOptionPane.INFORMATION_MESSAGE);
                    }
                });
                actions.add(viewConfiguration);
            }
            content.add(actions, BorderLayout.SOUTH);
            evidence.addActionListener(event -> {
                var cards = membershipEvidenceCards(row);
                var detail = SearchableView.builder(cards).sample(cards.getFirst()).columns(1)
                        .collapsible(false).build();
                detail.setPreferredSize(new java.awt.Dimension(560, 320));
                try {
                    Dialogs.showRaisedMessage(evidence, detail, row.owner().getDisplayName() + " — Membership evidence",
                            javax.swing.JOptionPane.PLAIN_MESSAGE);
                } finally {
                    detail.dispose();
                }
            });
            try {
                selected.set(Dialogs.choose(owner, "Review membership", content,
                        options.toArray(String[]::new), options.size() - 1));
            } finally {
                dock[0].run();
            }
        };
        if (javax.swing.SwingUtilities.isEventDispatchThread()) prompt.run();
        else javax.swing.SwingUtilities.invokeAndWait(prompt);
        return selected.get() < row.assessment().choices().size() ? selected.get() : -1;
    }

}
