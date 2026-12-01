package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.BuildProcess;
import domain.build.BuildSources;
import domain.build.ProjectBuild;
import domain.build.WikipediaBuildLinks;
import domain.build.MembershipBuild;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelValidator;
import domain.persistence.ProjectSaveGuard;
import domain.transform.DynamicViewable;
import objectview.Viewable;
import objectview.render.RenderingMode;
import objectview.view.SearchableView;
import process.Process;
import process.ProcessOutcome;
import process.ProcessWorkflowPipeline;
import process.swing.Dialogs;
import process.swing.workflow.ProcessWorkflowAction;
import process.swing.workflow.ProcessWorkflowPlan;
import process.swing.workflow.ProcessWorkflowResults;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** The saved build's shared plan, process and inspection-only report. */
public final class BuildProjectWorkflow {
    private BuildProjectWorkflow() { }

    private static final String BUILD_REUSED = "Already up to date — nothing changed";

    private static final String MODEL_BUILDER_REVIEW =
            "In ModelBuilder, load the instances, accept or reject the Review entries "
                    + "named in the steps on that graph's tab, save, and build again.";

    /** One saved Build review choice as a plan card (#587). */
    static final String DECISION = "Build decision";

    /** One configured source binding as a Build plan card (#596). */
    static final String SOURCE = "Build source";

    // The build report's cards show exactly these fields (#363).
    static {
        objectview.field.RecordTypes.declare("Build step",
                objectview.field.RecordTypes.text("Done"),
                objectview.field.RecordTypes.text("State before"),
                objectview.field.RecordTypes.text("Because"),
                objectview.field.RecordTypes.text("Detail"));
        objectview.field.RecordTypes.declare("File", objectview.field.RecordTypes.text("Path"));
        objectview.field.RecordTypes.declare("Written");
        objectview.field.RecordTypes.declare("Build warning",
                objectview.field.RecordTypes.text("Detail"));
        objectview.field.RecordTypes.declare(DECISION,
                objectview.field.RecordTypes.text("Decision"),
                objectview.field.RecordTypes.text("Row"),
                objectview.field.RecordTypes.text("Article"));
        objectview.field.RecordTypes.declare(SOURCE,
                objectview.field.RecordTypes.text("Step"),
                objectview.field.RecordTypes.text("Reads"),
                objectview.field.RecordTypes.text("May change"));
        objectview.field.RecordTypes.declare("Membership source",
                objectview.field.RecordTypes.text("Members named"),
                objectview.field.RecordTypes.value("Citations"));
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
                String title, String explanation);
    }

    public static <T> ProcessWorkflowAction<ProjectBuild.Report, ProjectBuild.Report> action(
            java.awt.Component owner, GeneratedProjectModel saved, File modelFile,
            DomainStorage storage, ProjectSaveGuard guard,
            String reloadTitle, Reload<T> reload, Consumer<T> install, String inspection) {
        return action(owner, saved, modelFile, storage, guard, reloadTitle, reload, install, inspection,
                MODEL_BUILDER_REVIEW, ignored -> { }, () -> { }, null);
    }

    public static <T> ProcessWorkflowAction<ProjectBuild.Report, ProjectBuild.Report> action(
            java.awt.Component owner, GeneratedProjectModel saved, File modelFile,
            DomainStorage storage, ProjectSaveGuard guard,
            String reloadTitle, Reload<T> reload, Consumer<T> install, String inspection,
            Consumer<ProjectBuild.Report> completed, Runnable curationWritten, SavedFieldView savedFieldView) {
        return action(owner, saved, modelFile, storage, guard, reloadTitle, reload, install, inspection,
                MODEL_BUILDER_REVIEW, completed, curationWritten, savedFieldView);
    }

    public static <T> ProcessWorkflowAction<ProjectBuild.Report, ProjectBuild.Report> action(
            java.awt.Component owner, GeneratedProjectModel saved, File modelFile,
            DomainStorage storage, ProjectSaveGuard guard,
            String reloadTitle, Reload<T> reload, Consumer<T> install, String inspection,
            String reviewInstructions, Consumer<ProjectBuild.Report> completed,
            Runnable curationWritten, SavedFieldView savedFieldView) {
        List<Viewable> steps = saved.buildOperations().stream()
                .map(operation -> (Viewable) card(operation.declarationId(), operation.describe(saved), "Build step"))
                .toList();
        List<Viewable> files = Stream.of(modelFile, storage.snapshotFile(saved.name()),
                        storage.constructManifestFile(saved.name()), storage.buildManifestFile(saved.name()),
                        domain.curation.ManualCuration.fileForSnapshot(storage.snapshotFile(saved.name())))
                .map(file -> {
                    var card = card(file.getPath(), file.getName(), "File");
                    card.put("Path", file.getPath());
                    return (Viewable) card;
                }).toList();
        var warnings = GeneratedProjectModelValidator.transformationBuildProblems(saved);
        List<ProcessWorkflowPlan.Tab> tabs = new ArrayList<>();
        tabs.add(new ProcessWorkflowPlan.Tab("Steps", steps));
        tabs.add(ProcessWorkflowPlan.Tab.component("Sources",
                () -> sourceView(saved, storage)));
        tabs.add(ProcessWorkflowPlan.Tab.component("Saved decisions",
                () -> decisionView(saved, storage, guard, curationWritten)));
        if (MembershipBuild.configured(saved)) tabs.add(ProcessWorkflowPlan.Tab.component("Membership review",
                () -> membershipView(saved, storage, guard, curationWritten, savedFieldView)));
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
                (source, row) -> reviewMembershipConflict(owner, source, row, true, savedFieldView));
        return new ProcessWorkflowAction<>() {
            @Override public String id() { return "build-project"; }
            @Override public ProcessWorkflowPipeline pipeline() { return build.pipeline(); }
            @Override public Process<ProjectBuild.Report> process() { return build; }
            @Override public ProcessWorkflowPlan plan() {
                return new ProcessWorkflowPlan("Build " + saved.name(),
                        "Run the saved build of " + modelFile.getPath() + ". The build reuses current "
                                + "outputs and runs the remaining steps in order. A conflict awaiting review, "
                                + "incomplete generation or a save warning stops the build. Report: "
                                + storage.buildManifestFile(saved.name()).getPath()
                                + (warnings.isEmpty() ? "" : ". Review the build warnings below."),
                        tabs);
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
            @Override public void apply(List<ProjectBuild.Report> ignored) { }
        };
    }

    /** Warnings also apply to a saved project with no build steps at all. */
    public static String missingBuildWarnings(GeneratedProjectModel saved) {
        return String.join("\n", GeneratedProjectModelValidator.transformationBuildProblems(saved)
                .stream().map(GeneratedProjectModelValidator.Problem::message).toList());
    }

    private static JComponent sourceView(GeneratedProjectModel saved, DomainStorage storage) {
        var panel = new JPanel(new BorderLayout());
        String snapshot = storage.snapshotFile(saved.name()).getPath();
        panel.add(Dialogs.wrapped("Checking which steps would run using the snapshot "
                + snapshot + " and build manifest "
                + storage.buildManifestFile(saved.name()).getPath() + ". No sources are being fetched."),
                BorderLayout.NORTH);
        new SwingWorker<List<Viewable>, Void>() {
            @Override protected List<Viewable> doInBackground() throws Exception {
                return sources(saved, ProjectBuild.plan(saved, storage));
            }

            @Override protected void done() {
                panel.removeAll();
                try {
                    var cards = get();
                    if (cards.stream().noneMatch(card ->
                            !BuildSources.REVIEW_ONLY.equals(((DynamicViewable) card).get("Step")))) {
                        panel.add(Dialogs.wrapped("No source reads are scheduled for this build."),
                                BorderLayout.NORTH);
                    }
                    if (!cards.isEmpty()) {
                        panel.add(SearchableView.builder(cards).sample(cards.getFirst())
                                .mode(RenderingMode.CARD).collapsible(false).columns(2).build(),
                                BorderLayout.CENTER);
                    }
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

    /** Which step runs which source binding, what it reads and what it may change. */
    static List<Viewable> sources(GeneratedProjectModel saved, List<ProjectBuild.Step> plan) {
        var entries = BuildSources.of(saved, plan);
        List<Viewable> cards = new ArrayList<>();
        for (var entry : entries) {
            var card = card("source:" + cards.size(), entry.target() + " — " + entry.operation(), SOURCE);
            card.put("Step", entry.step());
            card.put("Reads", entry.effect().reads());
            card.put("May change", entry.effect().changesText());
            cards.add(card);
        }
        return List.copyOf(cards);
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
        List<ProcessWorkflowResults.Card<ProjectBuild.Report>> steps = new ArrayList<>();
        for (ProjectBuild.Done done : report.steps()) {
            var card = card(done.planned().operation().declarationId(), done.planned().description(), "Build step");
            card.put("Done", done.action().name());
            card.put("State before", done.planned().state().name());
            if (!done.planned().because().isEmpty()) {
                card.put("Because", String.join("; ", done.planned().because()));
            }
            if (!done.detail().isBlank()) card.put("Detail", done.detail());
            steps.add(new ProcessWorkflowResults.Card<>(card, null, false));
        }
        List<ProcessWorkflowResults.Card<ProjectBuild.Report>> files = new ArrayList<>();
        for (String line : report.files()) {
            files.add(new ProcessWorkflowResults.Card<>(card(line, line, "Written"), null, false));
        }
        boolean reused = report.outcome() == ProjectBuild.State.CURRENT && !report.steps().isEmpty()
                && report.steps().stream().allMatch(step -> step.action() == ProjectBuild.Action.REUSED);
        String summary = switch (report.outcome()) {
            case CURRENT -> {
                String result = reused ? BUILD_REUSED : "Build completed and saved.";
                if (outcome.error() != null) {
                    yield result + " Opening the " + (reused ? "saved" : "built") + " project failed: "
                            + outcome.error().getMessage();
                }
                yield reused ? result : result + " " + inspection;
            }
            case AWAITING_DECISION -> report.steps().stream()
                    .filter(step -> step.action() == ProjectBuild.Action.STOPPED
                            && !step.planned().operation().kind().targetsGraph())
                    .findFirst().map(step -> "Stopped: " + step.detail() + " The snapshot was not replaced.")
                    .orElse("Stopped: a graph result is awaiting a decision, and the "
                            + "snapshot was not replaced. " + reviewInstructions);
            case INCOMPLETE -> report.steps().stream()
                    .filter(step -> step.action() == ProjectBuild.Action.STOPPED)
                    .findFirst().map(step -> "Stopped at " + step.planned().description()
                            + ". " + step.detail() + " The snapshot was not replaced.")
                    .orElse("Stopped before saving an incomplete result.");
            default -> report.steps().stream().filter(step -> step.action() == ProjectBuild.Action.STOPPED)
                    .findFirst().map(step -> "Stopped at " + step.planned().description() + ". " + step.detail())
                    .orElse("Build stopped before completion.");
        } + " Manifest: " + report.manifest().getPath();
        return new ProcessWorkflowResults<>(
                "Build " + project.name() + " — " + report.outcome(), summary,
                reused ? BUILD_REUSED : "Build already saved",
                List.of(
                        new ProcessWorkflowResults.Tab<>("Steps", steps),
                        new ProcessWorkflowResults.Tab<>("Files written", files)),
                null, report.outcome() == ProjectBuild.State.CURRENT && !reused
                        ? "Close — build already saved" : "Close");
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
        var panel = new JPanel(new BorderLayout());
        var snapshot = storage.snapshotFile(model.name());
        var curation = domain.curation.ManualCuration.forSnapshot(snapshot, guard);
        panel.add(Dialogs.wrapped("Reviewing retained membership. No requests will be sent."), BorderLayout.NORTH);
        new SwingWorker<List<MembershipBuild.Inspection>, Void>() {
            @Override protected List<MembershipBuild.Inspection> doInBackground() throws Exception {
                return ProjectBuild.inspectMembership(model, storage, curation, new work.QueryContext());
            }

            @Override protected void done() {
                panel.removeAll();
                try {
                    var rows = get();
                    var cards = rows.stream().map(row -> {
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
                        return card;
                    }).toList();
                    if (cards.isEmpty()) {
                        panel.add(Dialogs.wrapped("No retained membership claims were found."));
                    } else {
                        var selected = new AtomicReference<MembershipBuild.Inspection>();
                        var save = new javax.swing.JButton("Save membership decision…");
                        save.setEnabled(false);
                        var view = SearchableView.builder(cards).sample(cards.getFirst()).columns(1)
                                .selectionListener(value -> {
                                    int index = cards.indexOf(value);
                                    selected.set(index < 0 ? null : rows.get(index));
                                    save.setEnabled(index >= 0 && rows.get(index).assessment().awaitingDecision());
                                }).build();
                        panel.add(view, BorderLayout.CENTER);
                        panel.add(save, BorderLayout.SOUTH);
                        save.addActionListener(event -> {
                            var row = selected.get();
                            if (row == null || !row.assessment().awaitingDecision()) return;
                            try {
                                int choice = reviewMembershipConflict(panel, model, row, false, savedFieldView);
                                if (choice < 0) return;
                                MembershipBuild.saveChoice(curation, row.assessment(), choice);
                                curationWritten.run();
                                view.dispose();
                                panel.removeAll();
                                panel.add(membershipView(model, storage, guard, curationWritten, savedFieldView));
                                panel.revalidate();
                                panel.repaint();
                            } catch (Exception failure) {
                                Dialogs.showMessage(panel, failure.getMessage(), "Could not save membership decision",
                                        javax.swing.JOptionPane.ERROR_MESSAGE);
                            }
                        });
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    panel.add(Dialogs.wrapped("Membership review interrupted."));
                } catch (ExecutionException failure) {
                    panel.add(Dialogs.wrapped("Membership review unavailable: " + failure.getCause().getMessage()));
                }
                panel.revalidate();
                panel.repaint();
            }
        }.execute();
        return panel;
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
                        dock[0] = savedFieldView.open(viewConfiguration, model, configuration.declaration(),
                                "Saved configuration — " + configuration.fieldPath(), configuration.summary());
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
