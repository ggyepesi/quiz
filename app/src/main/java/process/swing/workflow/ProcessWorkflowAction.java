package process.swing.workflow;

import process.ProcessWorkflowPipeline;

import process.Process;
import process.ProcessOutcome;

import java.util.List;
import javax.swing.JComponent;
import java.util.function.Function;

/**
 * Plug-in contract for a TransformApp curation operation.
 *
 * <p>An action describes domain work only. The shared Swing host owns dialogs, lifecycle,
 * logging, cancellation, virtualized rendering and error handling.</p>
 */
public interface ProcessWorkflowAction<R, D> {
    String id();
    /**
     * What this action acts on, when one action id can be started for different targets
     * (one graph of several, one selection of instances). An open workflow window is
     * reused only for the same id and subject.
     */
    default String subject() { return ""; }
    ProcessWorkflowPlan plan();
    /** The confirmation button for executing this action's plan. */
    default String executeLabel() { return "Execute"; }
    /** Subscribe when controls in the plan can change its readiness to execute. */
    default void onPlanChanged(Runnable listener) { }
    /** Optional executable pipeline shown consistently in Plan, Running and Results. */
    default ProcessWorkflowPipeline pipeline() { return null; }
    /** Optional presentation of consecutive phases as one block. */
    default List<ProcessWorkflowPipelinePanel.PhaseGroup> pipelineGroups() { return List.of(); }

    /** Optional run-scoped controls, hosted consistently on the Plan page. */
    default JComponent executionSettings() { return null; }
    /** Optional value-to-URL mapping shared by this action's plan and result cards. */
    default Function<Object, String> valueLinker() { return null; }
    /** Whether this terminal result may be applied. */
    default boolean applyAllowed(process.ProcessStatus status) { return true; }
    /**
     * Whether result cards may be selected as a set. Single-card selection remains the
     * compatibility default; actions opt in only when applying independent decisions
     * together has domain-defined semantics.
     */
    default boolean multipleResultSelection() { return false; }
    /**
     * An already-computed result that should open directly for review and apply.
     * Null keeps the ordinary Plan → Execute → Results lifecycle.
     */
    default ProcessOutcome<R> preparedOutcome() { return null; }
    Process<R> process();
    ProcessWorkflowResults<D> results(ProcessOutcome<R> outcome);
    /**
     * Continuation for work whose successful execution has already changed durable state.
     * It runs once, before the result page is built; inspection or closing that page must
     * not be required to make the owning editor agree with what the process saved.
     */
    default void afterCompletion(ProcessOutcome<R> outcome) throws Exception { }
    /** An error to show once, above the results of a completed run. */
    default CompletionError completionError(ProcessOutcome<R> outcome) { return null; }
    record CompletionError(String title, String message, CompletionAction action) {
        public CompletionError(String title, String message) { this(title, message, null); }
    }
    record CompletionAction(String label, Runnable open) { }

    void apply(List<D> decisions) throws Exception;
    default boolean appliesInBackground() { return false; }
    /** Complete on the Swing thread. Actions that write files can do the write off that thread. */
    default void apply(List<D> decisions, java.util.function.Consumer<Exception> complete) {
        try {
            apply(decisions);
        } catch (Exception failure) {
            complete.accept(failure);
            return;
        }
        complete.accept(null);
    }
    /** Continuation invoked only after successful apply, confirmation, and dialog close. */
    default void afterApply() { }
}
