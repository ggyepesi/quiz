package work;

/**
 * Handle to a single open log step, passed to a {@link LogStepBody}. The
 * body records request text and an optional success summary through it;
 * opening the step and completing it (ok / failed) is handled by the
 * scope runner, so the body cannot leave a step unbalanced.
 *
 * <p>When logging is disabled the recorder is null and every call is a
 * no-op, so query code can use the same body unconditionally.
 */
public final class LogStep {

    private final WorkflowRecorder recorder;
    private final LogNode node;
    private String summary;
    private LogStatus completionStatus = LogStatus.OK;

    LogStep(WorkflowRecorder recorder, LogNode node) {
        this.recorder = recorder;
        this.node = node;
    }

    /** A no-op step used when logging is disabled (no recorder). */
    public static LogStep disabled() {
        return new LogStep(null, null);
    }

    public LogStep request(String text) {
        if (recorder != null) {
            recorder.append(node, text);
        }
        return this;
    }

    public void progress(String text) {
        if (recorder != null) recorder.progress(node, text);
    }

    public void message(String text) {
        if (recorder != null) recorder.message(node, text);
    }

    public LogStep summary(String summary) {
        this.summary = summary;
        return this;
    }

    /** Marks a normally-returning step as partial rather than misleadingly OK. */
    public LogStep partial(String summary) {
        this.summary = summary;
        this.completionStatus = LogStatus.PARTIAL;
        return this;
    }

    /** Records a structured child sub-query under this step (collapsible in the
     *  log), instead of appending its text to this step's request blob. */
    public LogStep subquery(String title, String request, String summary) {
        if (recorder != null && node != null) {
            recorder.addSubquery(node, title, "SPARQL", request, summary);
        }
        return this;
    }

    /** Like {@link #subquery} but marks the child step FAILED, so a per-parent
     *  timeout (or other failure) is visible under this step instead of being
     *  lost when the query throws. */
    public LogStep subqueryFailed(String title, String request, String error) {
        if (recorder != null && node != null) {
            recorder.addSubquery(node, title, "SPARQL", request,
                    error == null || error.isBlank() ? "FAILED" : "FAILED: " + error,
                    LogStatus.FAILED);
        }
        return this;
    }

    /** Opens a child sub-query in the RUNNING state (visible while it executes);
     *  finish it with {@link #completeSubquery} / {@link #failSubquery}. Returns
     *  null when logging is disabled, which the finish calls tolerate. */
    public LogNode beginSubquery(String title, String request) {
        return recorder != null && node != null
                ? recorder.beginSubquery(node, title, "SPARQL", request)
                : null;
    }

    /** {@link #beginSubquery} for one attempt at an endpoint that no logical work
     *  issued (#397): it is filed under this step, which does not own its outcome. */
    public LogNode beginRequest(String title, String request) {
        return beginRequest(title, request, null);
    }

    public LogNode beginRequest(String title, String request, String retryChain) {
        return recorder != null && node != null
                ? recorder.beginRequest(node, title, "SPARQL", request, retryChain, false)
                : null;
    }

    /** Opens an endpoint attempt beneath the logical work that issued it. */
    public LogNode beginRequestUnder(LogNode parent, String title, String request) {
        return beginRequestUnder(parent, title, request, null);
    }

    public LogNode beginRequestUnder(LogNode parent, String title, String request,
                                     String retryChain) {
        return recorder != null && node != null
                ? recorder.beginRequest(parent, title, "SPARQL", request, retryChain, true)
                : null;
    }

    public void completeSubquery(LogNode child, String summary) {
        if (recorder != null) {
            recorder.completeSubquery(child, summary, LogStatus.OK);
        }
    }

    public void failSubquery(LogNode child, String error) {
        if (recorder != null) {
            recorder.completeSubquery(child,
                    error == null || error.isBlank() ? "FAILED" : "FAILED: " + error,
                    LogStatus.FAILED);
        }
    }

    public void cancelSubquery(LogNode child, String reason) {
        if (recorder != null) {
            recorder.completeSubquery(child, reason, LogStatus.CANCELLED);
        }
    }

    /** Marks logical work as replaced by smaller work rather than failed. */
    public void adaptSubquery(LogNode child, String summary) {
        if (recorder != null) {
            recorder.completeSubquery(child, summary, LogStatus.ADAPTED);
        }
    }

    /** Opens a child GROUP node (RUNNING) and returns a step bound to it, so
     *  sub-queries logged on the returned step nest under the group. Finalize with
     *  {@link #completeGroup}. Returns a disabled step when logging is off. */
    public LogStep beginGroup(String title) {
        LogNode g = recorder != null && node != null
                ? recorder.beginSubquery(node, title, "", null)
                : null;
        return g == null ? disabled() : new LogStep(recorder, g);
    }

    /** Completes THIS step's own node (used to close a group step). */
    public void completeGroup(String summary) {
        completeGroup(summary, LogStatus.OK);
    }

    /** Completes a group with the status derived from its child requests. */
    public void completeGroup(String summary, LogStatus status) {
        if (recorder != null && node != null) {
            recorder.completeSubquery(node, LogNode.appendText(summary, node.currentProgress()),
                    status == null ? LogStatus.OK : status);
        }
    }

    public LogNode node() {
        return node;
    }

    String summaryText() {
        return summary;
    }

    LogStatus completionStatus() {
        return completionStatus;
    }
}
