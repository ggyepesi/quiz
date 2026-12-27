package process.swing.workflow;

import process.ProcessWorkflowPipeline;
import process.PhaseExplanation.ModelReference;

import objectview.Viewable;
import objectview.render.RenderingMode;
import objectview.utils.swing.SwingWindowActivation;
import objectview.view.SearchableView;
import process.ProcessOutcome;
import process.ProcessStatus;
import process.swing.SwingCancellationConfirmation;
import process.swing.Dialogs;
import process.swing.SwingProcessRunner;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One Plan → Running → Results → Apply Swing skeleton for every curation action. */
public final class SwingProcessWorkflow {
    private static final String WORKFLOW_PROPERTY =
            SwingProcessWorkflow.class.getName() + ".workflow";

    /** What an open workflow window is: which action, on what, for which owner window,
     * and how far its lifecycle has progressed. */
    record Registration(String id, String subject, Window owner,
                        java.util.function.Supplier<ProcessWorkflowState.Stage> stage) { }

    private SwingProcessWorkflow() { }

    /** A failure dialog must always say what failed, even for JDK exceptions whose
     * message is null (for example {@link UnsupportedOperationException}). */
    static String failureMessage(Throwable failure) {
        if (failure == null) return "Process failed";
        String message = failure.getMessage();
        String type = failure.getClass().getSimpleName();
        if (message == null || message.isBlank()) return type;
        // A linkage failure's message is commonly only a JVM class path. Showing that
        // path under a default OK button made a failed generation look successful and
        // hid the one fact that explains why no result exists.
        return failure instanceof LinkageError ? type + ": " + message : message;
    }

    static String failedOutcomeMessage(ProcessOutcome<?> outcome) {
        String detail = outcome != null && outcome.error() != null
                ? failureMessage(outcome.error()) : "No result was produced.";
        return "Process failed. No result was produced.\n\n" + detail;
    }

    static ProcessWorkflowAction.CompletionError failedExecutionError(String title, ProcessOutcome<?> outcome) {
        if (outcome != null && (outcome.result() != null || outcome.status() != ProcessStatus.FAILED)) return null;
        return new ProcessWorkflowAction.CompletionError(title + " failed", failedOutcomeMessage(outcome));
    }

    /** Index after framework-owned tabs have been inserted before action tabs. */
    static int initialPlanTabIndex(List<ProcessWorkflowPlan.Tab> actionTabs,
                                   int leadingTabs, boolean hasPipeline) {
        for (int i = 0; i < actionTabs.size(); i++) {
            if (actionTabs.get(i).initiallySelected()) return leadingTabs + i;
        }
        return hasPipeline ? 0 : -1;
    }

    public static <R, D> JFrame start(
            Component owner, SwingProcessRunner runner, ProcessWorkflowAction<R, D> action) {
        return start(owner, runner, action, null);
    }

    public static <R, D> JFrame start(
            Component owner, SwingProcessRunner runner, ProcessWorkflowAction<R, D> action,
            Consumer<ModelReference> navigateReference) {
        return start(owner, runner, action, navigateReference, () -> true);
    }

    /** A windowed plan can recheck its host and the inputs it was prepared with at Execute. */
    public static <R, D> JFrame start(
            Component owner, SwingProcessRunner runner, ProcessWorkflowAction<R, D> action,
            Consumer<ModelReference> navigateReference, BooleanSupplier beforeExecute) {
        Window ownerWindow = SwingUtilities.getWindowAncestor(owner);
        JFrame existing = existingWorkflow(ownerWindow, action.id(), action.subject());
        if (existing != null) {
            if (!holdsWork(registration(existing))) {
                // A Plan page was computed from an earlier request; replace it rather
                // than show the reader a plan for configuration that has since changed.
                existing.dispose();
            } else {
                return SwingWindowActivation.showAndFocus(existing);
            }
        }
        Session<R, D> session = new Session<>(owner, runner, action, navigateReference, beforeExecute, null);
        ProcessOutcome<R> prepared = action.preparedOutcome();
        if (prepared == null) session.showPlan();
        else session.review(prepared);
        return SwingWindowActivation.showAndFocus(session.window);
    }

    /** Hosts the same workflow inside an action navigator. The host owns its result deck and close action. */
    public record Embedded(JPanel view, BooleanSupplier beforeExecute, Runnable close,
            Supplier<JTabbedPane> resultViews, Consumer<JTabbedPane> publishResults) { }

    public static <R, D> void embed(SwingProcessRunner runner,
            ProcessWorkflowAction<R, D> action, Embedded host) {
        Session<R, D> session = new Session<>(host.view(), runner, action, null, host.beforeExecute(), host);
        ProcessOutcome<R> prepared = action.preparedOutcome();
        if (prepared == null) session.showPlan();
        else session.review(prepared);
    }

    /** One visible lifecycle per user action on one subject. A completed workflow may
     * still hold an unapplied result, so runner-idle is not permission to open another
     * window for the same action and subject; a different subject is a different
     * lifecycle (running graph B never re-focuses graph A's results). */
    private static JFrame existingWorkflow(Window owner, String actionId, String subject) {
        for (Window candidate : Window.getWindows()) {
            if (candidate instanceof JFrame frame
                    && sameWorkflow(actionId, subject, registration(frame),
                            frame.isDisplayable(), owner)) {
                return frame;
            }
        }
        return null;
    }

    /** Every open workflow window started from {@code owner}. Workflow windows are
     * independent frames (so they can be minimized), so their owner's project boundary
     * closes them through this list rather than {@code getOwnedWindows()}. */
    public static List<Window> openWorkflows(Window owner) {
        List<Window> result = new ArrayList<>();
        for (Window candidate : Window.getWindows()) {
            Registration registration = candidate instanceof JFrame frame
                    ? registration(frame) : null;
            if (registration != null && candidate.isDisplayable()
                    && registration.owner() == owner) {
                result.add(candidate);
            }
        }
        return List.copyOf(result);
    }

    private static Registration registration(JFrame frame) {
        return frame.getRootPane().getClientProperty(WORKFLOW_PROPERTY)
                instanceof Registration registration ? registration : null;
    }

    static boolean sameWorkflow(String requestedId, String requestedSubject,
                                Registration stored, boolean displayable,
                                Window requestedOwner) {
        return displayable && stored != null
                && requestedId != null && !requestedId.isBlank()
                && requestedId.equals(stored.id())
                && clean(requestedSubject).equals(clean(stored.subject()))
                && sameOwner(requestedOwner, stored.owner());
    }

    static boolean sameOwner(Object requestedOwner, Object storedOwner) {
        return requestedOwner == storedOwner;
    }

    /** Running, reviewing or applying: the window holds work a new request must not
     * silently discard. A Plan page holds none. */
    static boolean holdsWork(Registration registration) {
        return registration != null
                && registration.stage().get() != ProcessWorkflowState.Stage.PLAN;
    }

    private static String clean(String value) {
        return value == null ? "" : value;
    }

    private static final class Session<R, D> {
        final Component owner;
        final SwingProcessRunner runner;
        final ProcessWorkflowAction<R, D> action;
        final ProcessWorkflowState state = new ProcessWorkflowState();
        // What this action's apply does, for the buttons and the confirmation — set
        // when the results arrive, since only the action knows.
        String applyVerb = "Apply";
        final JFrame window;
        final ProcessWorkflowPipeline pipeline;
        final ProcessWorkflowPipelinePanel pipelinePanel;
        final JLabel runningHeading = new JLabel();
        final Runnable updateRunningHeading = () -> SwingUtilities.invokeLater(this::refreshRunningHeading);
        String runningDescription = "";
        final Embedded embedded;
        final BooleanSupplier beforeExecute;
        boolean reviewingPrepared;

        Session(Component owner, SwingProcessRunner runner, ProcessWorkflowAction<R, D> action,
                Consumer<ModelReference> navigateReference, BooleanSupplier beforeExecute, Embedded embedded) {
            this.owner = owner; this.runner = runner; this.action = action;
            this.embedded = embedded;
            this.beforeExecute = beforeExecute;
            this.pipeline = action.pipeline();
            this.pipelinePanel = pipeline == null ? null
                    : new ProcessWorkflowPipelinePanel(pipeline, action.pipelineGroups());
            if (pipelinePanel != null) {
                pipelinePanel.onNavigateReference(navigateReference);
            }
            if (embedded != null) {
                window = null;
                return;
            }
            Window workflowOwner = SwingUtilities.getWindowAncestor(owner);
            window = new JFrame(action.plan().title());
            window.getRootPane().putClientProperty(WORKFLOW_PROPERTY, new Registration(
                    action.id(), action.subject(), workflowOwner, state::stage));
            window.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            if (workflowOwner != null) {
                // An independent frame is not disposed with its owner; the workflow
                // still belongs to the window that started it.
                WindowAdapter ownerClosed = new WindowAdapter() {
                    @Override public void windowClosed(WindowEvent event) {
                        window.dispose();
                    }
                };
                workflowOwner.addWindowListener(ownerClosed);
                window.addWindowListener(new WindowAdapter() {
                    @Override public void windowClosed(WindowEvent event) {
                        workflowOwner.removeWindowListener(ownerClosed);
                    }
                });
            }
            window.addWindowListener(new WindowAdapter() {
                @Override public void windowClosing(WindowEvent event) {
                    if (closeAllowed(state.stage(), () ->
                            SwingCancellationConfirmation.requestForVisibleRun(
                                    window, runner::cancel))) {
                        window.dispose();
                    }
                }
            });
            window.setSize(new Dimension(940, 700));
            window.setLocationRelativeTo(owner);
        }

        void showPlan() {
            ProcessWorkflowPlan plan = action.plan();
            JPanel panel = page("1 · Plan", plan.description());
            JTabbedPane planTabs = tabs(plan.tabs());
            int leadingTabs = 0;
            boolean pipelineInPlan = pipelinePanel != null && plan.pipelineVisible();
            if (pipelineInPlan) {
                planTabs.insertTab("Pipeline", null, pipelinePanel,
                        "Configured execution pipeline", 0);
                leadingTabs++;
            }
            JComponent executionSettings = action.executionSettings();
            if (executionSettings != null) {
                planTabs.insertTab("Execution settings", null, executionSettings,
                        "Run-scoped resource and reliability settings",
                        pipelineInPlan ? 1 : 0);
                leadingTabs++;
            }
            int initialTab = initialPlanTabIndex(
                    plan.tabs(), leadingTabs, pipelineInPlan);
            if (initialTab >= 0) planTabs.setSelectedIndex(initialTab);
            panel.add(planTabs, BorderLayout.CENTER);
            JButton cancel = new JButton("Cancel");
            JButton execute = new JButton(plan.executable()
                    ? action.executeLabel() : plan.noWorkMessage());
            execute.setEnabled(plan.executable());
            action.onPlanChanged(() -> {
                var current = action.plan();
                execute.setText(current.executable() ? action.executeLabel() : current.noWorkMessage());
                execute.setEnabled(current.executable());
            });
            cancel.addActionListener(e -> dismiss());
            execute.addActionListener(e -> execute());
            panel.add(buttons(cancel, execute), BorderLayout.SOUTH);
            install(plan.title(), panel);
        }

        void execute() {
            if (!action.plan().executable() || runner.isRunning()
                    || !beforeExecute.getAsBoolean()) return;
            state.execute();
            if (pipeline != null) pipeline.reset();
            runningDescription = action.process().plan().description();
            refreshRunningHeading();
            if (pipeline != null) pipeline.addListener(updateRunningHeading);
            JPanel panel = page(runningHeading);
            panel.add(pipelinePanel == null
                    ? new JLabel("Queries are running. Progress is recorded in Query logs.")
                    : pipelinePanel, BorderLayout.CENTER);
            JButton cancel = new JButton("Cancel process");
            SwingCancellationConfirmation.wire(
                    cancel, dialogParent(), runner::isRunning, runner::cancel);
            panel.add(buttons(cancel), BorderLayout.SOUTH);
            // The window is named for what the reader started, not for whichever
            // component is currently talking. Expanding graph-frontier nodes runs a
            // generation, so the process called this "Generate domain" and the reason
            // the reader gave it — the two nodes they chose — disappeared exactly when
            // the work they were watching began. The phase is already on the page.
            install(action.plan().title(), panel);
            // SwingProcessRunner.done() already invokes both callbacks on the EDT.
            // Re-queueing completion detached exceptions from the runner's guard and
            // could strand a completed result behind the stale Running page forever.
            runner.run(action.process(), this::completed, error -> {
                        if (pipeline != null) pipeline.finish(ProcessStatus.FAILED,
                                failureMessage(error));
                        Dialogs.showMessage(dialogParent(), failureMessage(error),
                                "Process failed", JOptionPane.ERROR_MESSAGE);
                        dismiss();
                    });
        }

        void completed(ProcessOutcome<R> outcome) {
            if (pipeline != null) pipeline.removeListener(updateRunningHeading);
            if (pipeline != null && outcome != null) {
                pipeline.finish(outcome.status(), outcome.summary());
            }
            try {
                action.afterCompletion(outcome);
            } catch (Exception synchronizationFailure) {
                String message = "Could not open the completed result: " + failureMessage(synchronizationFailure);
                if (outcome != null && outcome.result() != null) {
                    outcome = ProcessOutcome.partial(outcome.result(), synchronizationFailure, message);
                } else {
                    Dialogs.showMessage(dialogParent(), message,
                            "Could not open completed result", JOptionPane.ERROR_MESSAGE);
                }
            }
            state.results();
            presentResults(outcome);
            if (outcome != null && outcome.result() != null && !GraphicsEnvironment.isHeadless()) {
                var error = action.completionError(outcome);
                if (error == null) return;
                var followUp = error.action();
                if (followUp == null) {
                    Dialogs.showMessage(dialogParent(), error.message(), error.title(),
                            JOptionPane.ERROR_MESSAGE);
                } else if (Dialogs.offerErrorAction(dialogParent(), error.message(), error.title(), followUp.label())) {
                    // Finish the runner's completion callback before the next plan checks whether it is busy.
                    SwingUtilities.invokeLater(followUp.open());
                }
            }
        }

        /** Review state produced by an earlier operation, without a pretend Execute. */
        void review(ProcessOutcome<R> outcome) {
            reviewingPrepared = true;
            state.review();
            presentResults(outcome);
        }

        private void presentResults(ProcessOutcome<R> outcome) {
            if (outcome == null || outcome.result() == null) {
                String title = action.plan().title();
                var failure = failedExecutionError(title, outcome);
                String message = failure != null ? failure.message()
                        : outcome.error() != null ? failureMessage(outcome.error())
                        : "No result was produced.";
                if (embedded != null) {
                    JPanel panel = resultPage(failure != null ? "Process failed" : "Process stopped", message);
                    if (pipelinePanel != null) panel.add(pipelinePanel, BorderLayout.CENTER);
                    JButton close = new JButton("Close");
                    close.addActionListener(event -> dismiss());
                    panel.add(buttons(close), BorderLayout.SOUTH);
                    install(title, panel);
                }
                if (!GraphicsEnvironment.isHeadless()) {
                    if (failure != null) {
                        Dialogs.showMessage(dialogParent(), message, failure.title(), JOptionPane.ERROR_MESSAGE);
                    } else if (embedded == null) {
                        Dialogs.showMessage(dialogParent(), message, "No result", JOptionPane.WARNING_MESSAGE);
                    }
                }
                if (embedded == null) dismiss();
                return;
            }
            ProcessWorkflowResults<D> results;
            try {
                results = action.results(outcome);
            } catch (Throwable resultFailure) {
                showFallbackResults(outcome.summary(), resultFailure, null, outcome.status());
                return;
            }
            try {
                showResults(results, outcome.status());
            } catch (Throwable renderingFailure) {
                showFallbackResults(outcome.summary(), renderingFailure, results,
                        outcome.status());
            }
        }

        /** Never leave a completed process looking RUNNING because its rich result
         * page failed. Actions with one safe result (generation) can still be accepted. */
        void showFallbackResults(String summary, Throwable failure,
                                 ProcessWorkflowResults<D> results, ProcessStatus status) {
            JPanel panel = resultPage(reviewingPrepared ? "Review" : "3 · Results", summary);
            panel.add(Dialogs.scrollableMessage("The detailed result preview could not be rendered.\n"
                    + failureMessage(failure)), BorderLayout.CENTER);
            JButton close = new JButton(results == null
                    ? "Close without applying" : results.closeVerb());
            boolean wholeResult = results != null && results.resultDecision() != null;
            JButton accept = new JButton(wholeResult
                    ? results.applyVerb() : "Accept completed result");
            close.addActionListener(e -> closeResults());
            List<ProcessWorkflowResults.Card<D>> safe = results == null ? List.of()
                    : results.tabs().stream().flatMap(tab -> tab.cards().stream())
                            .filter(ProcessWorkflowResults.Card::includeInApplyAll).toList();
            accept.setEnabled(action.applyAllowed(status)
                    && (wholeResult || !safe.isEmpty()));
            accept.addActionListener(e -> {
                if (wholeResult) applyDecision(results.resultDecision().get(), true,
                        results.resultConfirmation());
                else apply(safe);
            });
            panel.add(buttons(close, accept), BorderLayout.SOUTH);
            install(action.plan().title() + " — results", panel);
        }

        void showResults(ProcessWorkflowResults<D> results, ProcessStatus status) {
            applyVerb = results.applyVerb();
            boolean applicationAllowed = action.applyAllowed(status);
            boolean hasDecision = results.resultDecision() != null || results.tabs().stream().anyMatch(this::actionable);
            JPanel panel = resultPage(reviewingPrepared ? "Review" : "3 · Results", results.summary()
                    + (status == ProcessStatus.PARTIAL && hasDecision
                    ? applicationAllowed ? " (partial result)"
                    : " (partial result — applying is disabled by execution settings)"
                    : ""));
            AtomicReference<List<ProcessWorkflowResults.Card<D>>> selected =
                    new AtomicReference<>(List.of());
            JButton applySelected = new JButton(results.applyVerb() + " selected card"
                    + (action.multipleResultSelection() ? "s" : ""));
            applySelected.setEnabled(false);
            List<ProcessWorkflowResults.Card<D>> bulk = results.tabs().stream()
                    .flatMap(tab -> tab.cards().stream())
                    .filter(ProcessWorkflowResults.Card::includeInApplyAll).toList();
            JTabbedPane tabs = embedded == null ? new JTabbedPane() : embedded.resultViews().get();
            int fixedTabCount = 0;
            if (pipelinePanel != null) {
                tabs.addTab("Pipeline", pipelinePanel);
                fixedTabCount = 1;
            }
            for (ProcessWorkflowResults.Tab<D> tab : results.tabs()) {
                // Large result tabs (20k+ cards are normal) stay lazy. Building and
                // search-indexing every tab here blocks the EDT after the process has
                // completed, leaving the stale Running page and Cancel button visible.
                JPanel placeholder = new JPanel(new BorderLayout());
                placeholder.add(new JLabel("  Open this tab to render its results"),
                        BorderLayout.NORTH);
                tabs.addTab(tab.title() + " (" + tab.cards().size() + ")", placeholder);
            }
            java.util.Set<Integer> builtTabs = new java.util.HashSet<>();
            final int resultTabOffset = fixedTabCount;
            Runnable buildSelectedTab = () -> {
                int index = tabs.getSelectedIndex();
                if (index < resultTabOffset) return;
                int resultIndex = index - resultTabOffset;
                if (resultIndex < 0 || resultIndex >= results.tabs().size()
                        || !builtTabs.add(resultIndex)) return;
                ProcessWorkflowResults.Tab<D> tab = results.tabs().get(resultIndex);
                try {
                    tabs.setComponentAt(index, resultTab(
                            tab, selected, applySelected, applicationAllowed));
                } catch (Throwable failure) {
                    tabs.setComponentAt(index, Dialogs.scrollableMessage("Could not render this tab:\n"
                            + failureMessage(failure)));
                }
            };
            Runnable syncApplyToTab = () -> {
                int index = tabs.getSelectedIndex() - resultTabOffset;
                boolean actionable = index >= 0 && index < results.tabs().size()
                        && actionable(results.tabs().get(index));
                selected.set(List.of());
                applySelected.setEnabled(false);
                // Hidden, not greyed. A disabled Expand beside expanded nodes reads as
                // "you may not do this yet"; there is nothing to do here at all.
                applySelected.setVisible(actionable);
            };
            tabs.addChangeListener(e -> {
                buildSelectedTab.run();
                syncApplyToTab.run();
            });
            buildSelectedTab.run(); // Summary is normally first and intentionally small.
            syncApplyToTab.run();
            panel.add(tabs, BorderLayout.CENTER);
            JButton close = new JButton(results.closeVerb());
            close.addActionListener(e -> closeResults());
            applySelected.addActionListener(e -> apply(selected.get()));
            // Offered only when some result opted into it. A workflow whose every
            // decision is deliberate marks none — expanding the whole graph frontier
            // is the growth a curated frontier exists to prevent — and a permanently
            // dead button reading "all safe results (0)" reads as "no results" rather
            // than "this action is not on offer here".
            if (results.resultDecision() != null) {
                applySelected.setVisible(false);
                JButton applyResult = new JButton(results.applyVerb());
                applyResult.setEnabled(applicationAllowed);
                applyResult.addActionListener(e ->
                        applyDecision(results.resultDecision().get(), true,
                                results.resultConfirmation()));
                panel.add(buttons(close, applyResult), BorderLayout.SOUTH);
            } else if (bulk.isEmpty()) {
                panel.add(buttons(close, applySelected), BorderLayout.SOUTH);
            } else {
                JButton applyAll = new JButton(
                        results.applyVerb() + " all safe results (" + bulk.size() + ")");
                applyAll.setEnabled(applicationAllowed);
                applyAll.addActionListener(e -> apply(bulk));
                panel.add(buttons(close, applySelected, applyAll), BorderLayout.SOUTH);
            }
            install(action.plan().title(), panel);
            if (embedded != null) embedded.publishResults().accept(tabs);
        }

        /** Whether applying from this tab could do anything: some card decides. */
        private boolean actionable(ProcessWorkflowResults.Tab<D> tab) {
            return tab.cards().stream().anyMatch(card -> card.decision().get() != null);
        }

        private JComponent resultTab(
                ProcessWorkflowResults.Tab<D> tab,
                AtomicReference<List<ProcessWorkflowResults.Card<D>>> selected,
                JButton applySelected,
                boolean applicationAllowed) {
            List<Viewable> views = tab.cards().stream()
                    .map(ProcessWorkflowResults.Card::view).toList();
            if (views.isEmpty()) return new JLabel("  (none)");
            java.util.Map<Viewable, ProcessWorkflowResults.Card<D>> cards =
                    new java.util.IdentityHashMap<>();
            tab.cards().forEach(card -> cards.put(card.view(), card));
            Viewable shapeSample = tab.shapeSample() == null ? views.get(0) : tab.shapeSample();
            SearchableView.Builder builder = SearchableView.builder(views).sample(shapeSample)
                    .mode(RenderingMode.CARD).collapsible(false).columns(2)
                    // RenderContext also asks about nested referenced Viewables.
                    // Only top-level result cards have workflow decorations.
                    .cardDecorator(view -> {
                        ProcessWorkflowResults.Card<D> card = cards.get(view);
                        return card == null ? null : card.decoration().get();
                    });
            if (action.valueLinker() != null) {
                builder.valueLinker(action.valueLinker());
            }
            if (action.multipleResultSelection()) {
                builder.selectionSetListener(values -> {
                        List<ProcessWorkflowResults.Card<D>> chosen = values.stream()
                                .filter(Viewable.class::isInstance)
                                .map(Viewable.class::cast).map(cards::get)
                                .filter(java.util.Objects::nonNull).toList();
                        selected.set(chosen);
                        applySelected.setText(resultsApplyLabel(
                                applyVerb, chosen.size()));
                        applySelected.setEnabled(applicationAllowed && !chosen.isEmpty());
                    });
            } else {
                builder.selectionListener(value -> {
                    ProcessWorkflowResults.Card<D> card = value instanceof Viewable view
                            ? cards.get(view) : null;
                    boolean actionable = card != null && card.decision().get() != null;
                    selected.set(actionable ? List.of(card) : List.of());
                    applySelected.setEnabled(applicationAllowed && actionable);
                });
            }
            SearchableView view = builder.build();
            // A tab whose cards carry no decision cannot be applied from — the listeners
            // above already filter those out, so selecting there moves nothing. Showing
            // Select all beside cards that answer nothing is an offer the workflow
            // cannot keep.
            if (!action.multipleResultSelection()
                    || (!actionable(tab) && tab.selectionActions().isEmpty())) return view;
            JPanel panel = new JPanel(new BorderLayout(4, 4));
            JPanel selection = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
            JButton selectAll = new JButton("Select all");
            JButton clear = new JButton("Clear selection");
            selectAll.addActionListener(e -> view.renderContext().selectAll());
            clear.addActionListener(e -> view.renderContext().clearSelection());
            selection.add(selectAll);
            selection.add(clear);
            for (ProcessWorkflowResults.SelectionAction edit : tab.selectionActions()) {
                JButton button = new JButton(edit.label());
                button.addActionListener(ignored -> {
                    List<Viewable> chosen = selected.get().stream()
                            .map(ProcessWorkflowResults.Card::view).toList();
                    if (chosen.isEmpty()) return;
                    edit.apply().accept(chosen);
                    view.refreshViewables(chosen);
                });
                selection.add(button);
            }
            selection.add(new JLabel("Shift-click selects an interval"));
            panel.add(selection, BorderLayout.NORTH);
            panel.add(view, BorderLayout.CENTER);
            return panel;
        }

        private static String resultsApplyLabel(String verb, int selected) {
            return verb + " selected card" + (selected == 1 ? "" : "s")
                    + (selected == 0 ? "" : " (" + selected + ")");
        }

        void apply(List<ProcessWorkflowResults.Card<D>> cards) {
            List<D> decisions = cards.stream().map(card -> card == null ? null : card.decision().get())
                    .filter(java.util.Objects::nonNull).toList();
            if (decisions.isEmpty()) return;
            applyDecisions(decisions, false);
        }

        void applyDecision(D decision, boolean wholeResult, String confirmation) {
            if (decision == null || state.stage() != ProcessWorkflowState.Stage.RESULTS) return;
            if (wholeResult && confirmation != null && !confirmation.isBlank()) {
                if (!Dialogs.confirmPersistence(owner, applyVerb, confirmation)) return;
            }
            applyDecisions(List.of(decision), wholeResult);
        }

        private void applyDecisions(List<D> decisions, boolean wholeResult) {
            if (state.stage() != ProcessWorkflowState.Stage.RESULTS) return;
            state.apply();
            boolean asynchronous = action.appliesInBackground();
            var workflowOwner = asynchronous && window != null ? SwingUtilities.getWindowAncestor(owner) : null;
            boolean ownerEnabled = workflowOwner != null && workflowOwner.isEnabled();
            if (ownerEnabled) workflowOwner.setEnabled(false);
            String resultTitle = asynchronous && window != null ? window.getTitle() : null;
            if (resultTitle != null) {
                window.setTitle(applyVerb + "… — " + resultTitle);
                window.setEnabled(false);
            }
            action.apply(decisions, error -> {
                if (resultTitle != null) {
                    window.setTitle(resultTitle);
                    window.setEnabled(true);
                }
                if (ownerEnabled) workflowOwner.setEnabled(true);
                finishApply(error, wholeResult, decisions.size());
            });
        }

        private void finishApply(Exception error, boolean wholeResult, int decisions) {
            if (error != null) {
                state.retryApply();
                Dialogs.showMessage(dialogParent(), failureMessage(error),
                        applyVerb + " failed", JOptionPane.ERROR_MESSAGE);
                return;
            }
            state.applied();
            if (embedded == null) {
                JOptionPane.showMessageDialog(owner,
                        wholeResult ? applyVerb + " completed."
                                : applyVerb + ": " + decisions + " decision(s).");
            }
            dismiss();
            // A continuation that opens another workflow must run after this window
            // is gone; it is not part of the already-committed apply transaction.
            try {
                action.afterApply();
            } catch (RuntimeException continuationFailure) {
                Dialogs.showMessage(owner, failureMessage(continuationFailure),
                        "Applied, but the next window could not be opened", JOptionPane.ERROR_MESSAGE);
            }
        }

        private JTabbedPane tabs(List<ProcessWorkflowPlan.Tab> definitions) {
            JTabbedPane tabs = new JTabbedPane();
            for (ProcessWorkflowPlan.Tab tab : definitions) {
                if (tab.content() != null) {
                    JComponent content = tab.content().get();
                    tabs.addTab(tab.title(), withSummary(tab, content == null
                            ? new JLabel("  (none)") : content));
                    continue;
                }
                List<Viewable> cards = new ArrayList<>(tab.cards());
                SearchableView.Builder builder = cards.isEmpty() ? null
                        : SearchableView.builder(cards).sample(cards.get(0))
                                .mode(RenderingMode.CARD).collapsible(false).columns(2)
                                .cardDecorator(tab.decoration());
                if (builder != null && action.valueLinker() != null) {
                    builder.valueLinker(action.valueLinker());
                }
                JComponent content = builder == null ? new JLabel("  (none)")
                        : builder.build();
                tabs.addTab(tab.title() + " (" + cards.size() + ")", withSummary(tab, content));
            }
            return tabs;
        }

        private static JComponent withSummary(ProcessWorkflowPlan.Tab tab, JComponent content) {
            if (tab.summary().isBlank()) return content;
            var panel = new JPanel(new BorderLayout());
            panel.add(Dialogs.wrapped(tab.summary()), BorderLayout.NORTH);
            panel.add(content, BorderLayout.CENTER);
            return panel;
        }

        private JPanel page(String stage, String description) {
            return page(new JLabel(heading(stage, description)));
        }

        private JPanel resultPage(String stage, String summary) {
            JPanel heading = new JPanel(new BorderLayout());
            heading.add(new JLabel("<html><b>" + html(stage) + "</b></html>"), BorderLayout.NORTH);
            heading.add(Dialogs.scrollableMessage(summary), BorderLayout.CENTER);
            return page(heading);
        }

        private void refreshRunningHeading() {
            String wait = pipeline == null ? "" : pipeline.decisionWait();
            String stage = "Running";
            if (!wait.isBlank()) {
                stage = wait;
            } else if (pipelinePanel != null) {
                String phase = pipelinePanel.runningPhaseTitle();
                if (!phase.isBlank()) stage += " — " + phase;
            }
            runningHeading.setText(heading("2 · " + stage, runningDescription));
        }

        private static String heading(String stage, String description) {
            return "<html><b>" + html(stage) + "</b><br>" + html(description) + "</html>";
        }

        private JPanel page(JComponent heading) {
            JPanel panel = new JPanel(new BorderLayout(8, 8));
            panel.setBorder(javax.swing.BorderFactory.createEmptyBorder(10, 10, 10, 10));
            panel.add(heading, BorderLayout.NORTH);
            return panel;
        }

        private void install(String title, JPanel panel) {
            if (embedded != null) {
                JPanel view = embedded.view();
                view.removeAll();
                view.add(panel, BorderLayout.CENTER);
                view.revalidate();
                view.repaint();
                return;
            }
            window.setTitle(title);
            window.setContentPane(panel);
            window.revalidate(); window.repaint();
        }

        private Component dialogParent() { return window == null ? owner : window; }

        private void closeResults() {
            if (state.stage() != ProcessWorkflowState.Stage.APPLYING) dismiss();
        }

        private void dismiss() {
            if (pipeline != null) pipeline.removeListener(updateRunningHeading);
            if (embedded == null) window.dispose();
            else embedded.close().run();
        }

        private static JPanel buttons(JButton... values) {
            JPanel panel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
            for (JButton value : values) panel.add(value);
            return panel;
        }

        private static String html(String value) {
            return value == null ? "" : value.replace("&", "&amp;")
                    .replace("<", "&lt;").replace(">", "&gt;");
        }
    }

    /** A running workflow keeps its only progress window unless stopping it was explicit. */
    static boolean closeAllowed(
            ProcessWorkflowState.Stage stage, BooleanSupplier requestCancellation) {
        return stage != ProcessWorkflowState.Stage.APPLYING
                && (stage != ProcessWorkflowState.Stage.RUNNING || requestCancellation.getAsBoolean());
    }
}
