package work;

import work.Query;
import work.QueryStatus;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.CancellationException;

/**
 * Drives one workflow's log tree: owns the root {@link LogNode}, the stack
 * of currently-open steps, and the {@link LogListener}. This is the only
 * place {@link LogNode}s are mutated, so all writes happen on the worker
 * thread that runs the workflow; the listener marshals to the EDT.
 *
 * <p>The stack is touched only here, on that single thread, so it needs no
 * synchronization.
 */
public class WorkflowRecorder {

    private final LogNode root;

    private final Deque<LogNode> stack =
            new ArrayDeque<>();

    private LogListener listener;

    public WorkflowRecorder(LogNode root) {
        this.root = root == null
                ? new LogNode(LogKind.WORKFLOW, "Workflow")
                : root;
    }

    public static WorkflowRecorder forQuery(Query<?> query) {
        LogNode root =
                new LogNode(
                        LogKind.WORKFLOW,
                        query == null ? null : query.purpose());

        if (query != null) {
            root.description(query.description());
            root.parameters(LogNode.formatParameters(query.parameters()));
        }

        return new WorkflowRecorder(root);
    }

    public LogNode root() {
        return root;
    }

    /** Supplies immutable root-plan metadata before execution starts. */
    public void describeRoot(String description, Map<String, String> parameters) {
        root.description(description);
        root.parameters(LogNode.formatParameters(parameters));
    }

    public void setListener(LogListener listener) {
        this.listener = listener;
    }

    public void added() {
        fire(root, true);
    }

    public void start() {
        root.start();
        fire(root, false);
    }

    /** Opens a query step nested under the current step (or the root). */
    public LogNode beginQuery(
            String title,
            String queryType,
            String skeleton,
            Map<String, String> parameters) {

        LogNode node =
                new LogNode(LogKind.QUERY, title)
                        .queryType(queryType)
                        .skeleton(skeleton)
                        .parameters(LogNode.formatParameters(parameters));

        LogNode parent = stack.peek();
        (parent == null ? root : parent).addStep(node);

        node.start();
        stack.push(node);
        fire(node, false);
        return node;
    }

    /**
     * Runs {@code body} inside a freshly-opened step, completing it as ok
     * on normal return or failed / cancelled on exception. The step can
     * never be left unbalanced.
     */
    public <T> T step(
            String title,
            String queryType,
            String skeleton,
            Map<String, String> parameters,
            LogStepBody<T> body) throws Exception {

        return stepUnder(null, title, queryType, skeleton, parameters, body);
    }

    /** Like {@link #step}, but the first query step belongs to an explicit Process node. */
    public <T> T stepUnder(
            LogNode processParent,
            String title,
            String queryType,
            String skeleton,
            Map<String, String> parameters,
            LogStepBody<T> body) throws Exception {

        LogNode node = beginQueryUnder(
                processParent, title, queryType, skeleton, parameters);

        LogStep step = new LogStep(this, node);

        try {
            T result = body.run(step);
            complete(node, step.completionStatus(), step.summaryText(), null);
            return result;
        } catch (Exception e) {
            complete(node, statusFor(e), null, e);
            throw e;
        }
    }

    private LogNode beginQueryUnder(
            LogNode processParent,
            String title,
            String queryType,
            String skeleton,
            Map<String, String> parameters) {
        LogNode node = new LogNode(LogKind.QUERY, title)
                .queryType(queryType)
                .skeleton(skeleton)
                .parameters(LogNode.formatParameters(parameters));
        LogNode stacked = stack.peek();
        LogNode parent = stacked == null ? processParent : stacked;
        (parent == null ? root : parent).addStep(node);
        node.start();
        stack.push(node);
        fire(node, false);
        return node;
    }

    public void append(LogNode node, String text) {
        if (node == null || text == null || text.isBlank()) {
            return;
        }

        node.appendRequest(text);
        fire(node, false);
    }

    /** Records a standalone message on the current step, or the root. */
    public void message(String text) {
        if (text == null || text.isBlank()) {
            return;
        }

        LogNode target = stack.peek();
        LogNode changed = target == null ? root : target;
        changed.appendMessage(text);
        fire(changed, false);
    }

    /** Records a message against an explicit process node (safe for sibling subprocesses). */
    public void message(LogNode target, String text) {
        if (target == null || text == null || text.isBlank()) {
            return;
        }
        target.appendMessage(text);
        fire(target, false);
    }

    public void progress(LogNode target, String text) {
        if (target == null || target.status() != LogStatus.RUNNING || LogNode.blank(text)) return;
        target.progress(text);
        fire(target, false);
    }

    /** Uses the current query step when one is open, otherwise the owning Process node. */
    public void messageUnder(LogNode processParent, String text) {
        LogNode current = stack.peek();
        message(current == null ? processParent : current, text);
    }

    /** Opens a process/subprocess node without touching the legacy query-step stack. */
    public LogNode beginProcess(
            LogNode parent,
            String title,
            String description,
            Map<String, String> parameters) {
        LogNode child = new LogNode(LogKind.WORKFLOW, title)
                .description(description)
                .parameters(LogNode.formatParameters(parameters));
        child.start();
        (parent == null ? root : parent).addStep(child);
        fire(child, false);
        return child;
    }

    public void completeProcess(
            LogNode node, LogStatus status, String summary, Throwable error) {
        if (node == null) return;
        node.complete(status, summary, describeError(error));
        fireCompletion(node);
    }

    /** Terminally closes all descendants, including entries abandoned by third-party code. */
    public void finishProcess(
            LogStatus status, String summary, Throwable error) {
        boolean abandoned = finishTree(root, status, describeError(error));
        LogStatus terminal = status == LogStatus.OK && abandoned
                ? LogStatus.PARTIAL : status;
        // A process run (generation from the workbench) ends here, not in finish(), so
        // its result needs the same census of failed requests (#397).
        root.complete(terminal, withRequestCensus(summary), describeError(error));
        fireCompletion(root);
    }

    private boolean finishTree(LogNode parent, LogStatus status, String error) {
        boolean abandonedBelow = false;
        for (LogNode child : parent.steps()) {
            boolean childHasAbandonedRequest = finishTree(child, status, error);
            boolean abandonedRequest = !child.status().isTerminal()
                    && child.kind() == LogKind.REQUEST && status == LogStatus.OK;
            if (!child.status().isTerminal()) {
                LogStatus childStatus = abandonedRequest
                        ? LogStatus.FAILED
                        : status == LogStatus.OK && childHasAbandonedRequest
                                ? LogStatus.PARTIAL : status;
                child.complete(childStatus, null, abandonedRequest
                        ? "Endpoint request ended without OK, ERROR or CANCELLED"
                        : childHasAbandonedRequest
                                ? "A child endpoint request ended without a terminal event"
                                : error);
            } else if (status == LogStatus.OK && childHasAbandonedRequest
                    && child.status() == LogStatus.OK) {
                child.complete(LogStatus.PARTIAL, null,
                        "A child endpoint request ended without a terminal event");
            }
            abandonedBelow |= abandonedRequest || childHasAbandonedRequest;
        }
        return abandonedBelow;
    }

    public void complete(
            LogNode node,
            LogStatus status,
            String summary,
            Throwable error) {

        if (node == null) {
            return;
        }

        node.complete(
                status,
                summary,
                describeError(error));

        stack.remove(node);
        fireCompletion(node);
    }

    /**
     * Closes the workflow, draining any steps the body left open. The
     * {@code summary} is the workflow-level, domain-specific result text
     * (e.g. "92 objects") supplied by the query; the recorder no longer
     * assumes "rows".
     */
    public void finish(QueryStatus status, String summary, String error) {
        LogStatus terminal = LogStatus.from(status);

        while (!stack.isEmpty()) {
            LogNode open = stack.pop();
            open.complete(
                    terminal == LogStatus.OK
                            ? LogStatus.OK
                            : terminal,
                    terminal == LogStatus.OK
                            ? "Finished with workflow"
                            : null,
                    error);
        }

        // REQUEST nodes are not query-stack entries. Close any whose endpoint never
        // emitted a terminal event before taking the request census.
        boolean abandoned = finishTree(root, terminal, error);
        if (terminal == LogStatus.OK && abandoned) terminal = LogStatus.PARTIAL;

        root.complete(
                terminal,
                withRequestCensus(terminal == LogStatus.OK || terminal == LogStatus.PARTIAL
                        ? summary : error),
                error);
        fireCompletion(root);
    }

    /** The run's result names what became of every failed request (#397): a run with
     *  nine failures used to read exactly like a clean one. */
    private String withRequestCensus(String result) {
        String census = RequestCensus.of(root).describe();
        if (census == null) return result;
        return (result == null || result.isBlank() ? "" : result + "\n")
                + "REQUESTS\t" + census;
    }

    /**
     * Adds a finished sub-query node under {@code parent} and notifies the
     * listener. Thread-safe: {@link LogNode#steps} is copy-on-write and this
     * never touches the single-threaded step stack — so the per-parent child
     * queries that run in a pool can each record a structured, collapsible entry
     * instead of all appending to one ever-growing request blob.
     */
    public void addSubquery(
            LogNode parent, String title, String queryType,
            String request, String summary) {
        addSubquery(parent, title, queryType, request, summary, LogStatus.OK);
    }

    public void addSubquery(
            LogNode parent, String title, String queryType,
            String request, String summary, LogStatus status) {

        if (parent == null) {
            return;
        }
        LogNode child = new LogNode(LogKind.QUERY, title);
        child.queryType(queryType);
        if (request != null && !request.isBlank()) {
            child.appendRequest(request);
        }
        child.complete(status == null ? LogStatus.OK : status, summary, null);
        parent.addStep(child);
        fire(child, false);
    }

    /**
     * Adds a sub-query node in the RUNNING state and notifies the listener — so
     * the query is visible in the log <em>while</em> it executes, not only once it
     * returns. Finish it with {@link #completeSubquery}. Same copy-on-write safety
     * as {@link #addSubquery}.
     */
    public LogNode beginSubquery(
            LogNode parent, String title, String queryType, String request) {
        return begin(LogKind.QUERY, parent, title, queryType, request);
    }

    /** Like {@link #beginSubquery}, for one attempt at an endpoint ({@link
     *  LogKind#REQUEST}); finished with {@link #completeSubquery} the same way. */
    public LogNode beginRequest(
            LogNode parent, String title, String queryType, String request) {
        return beginRequest(parent, title, queryType, request, null, true);
    }

    /**
     * An attempt with what the census needs to judge it: {@code retryChain} names the
     * request it is an attempt at (shared by its retries), and {@code ownedByWork} says
     * whether {@code parent} is the logical work that issued it rather than a step it was
     * merely filed under.
     */
    public LogNode beginRequest(LogNode parent, String title, String queryType,
                                String request, String retryChain, boolean ownedByWork) {
        LogNode node = begin(LogKind.REQUEST, parent, title, queryType, request);
        if (node != null) node.attempt(retryChain, ownedByWork);
        return node;
    }

    private LogNode begin(LogKind kind,
            LogNode parent, String title, String queryType, String request) {

        if (parent == null) {
            return null;
        }
        LogNode child = new LogNode(kind, title);
        child.queryType(queryType);
        if (request != null && !request.isBlank()) {
            child.appendRequest(request);
        }
        child.start();
        parent.addStep(child);
        fire(child, false);
        return child;
    }

    /** Completes a node opened by {@link #beginSubquery} and notifies the listener. */
    public void completeSubquery(LogNode child, String summary, LogStatus status) {
        if (child == null) {
            return;
        }
        child.complete(status == null ? LogStatus.OK : status, summary, null);
        fireCompletion(child);
    }

    /** An ordinary change: a node was added or its running state advanced. */
    private void fire(LogNode changed, boolean added) {
        notifyListener(changed, added, false);
    }

    /** A change that closed a node, which a view must render even mid-workflow. */
    private void fireCompletion(LogNode changed) {
        notifyListener(changed, false, true);
    }

    private void notifyListener(
            LogNode changed, boolean added, boolean terminalUpdate) {
        if (listener != null) {
            listener.logNodeChanged(root, changed, added, terminalUpdate);
        }
    }

    private static LogStatus statusFor(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof InterruptedException
                    || t instanceof CancellationException) {
                return LogStatus.CANCELLED;
            }
        }
        return LogStatus.FAILED;
    }

    /**
     * A human-readable error string that is never blank — so a failed step shows
     * <em>why</em> it failed instead of a bare "Failed". Walks the cause chain
     * (e.g. ExecutionException → RuntimeException → HttpTimeoutException) and falls
     * back to the exception's simple class name when its message is empty (a
     * dropped connection / timeout often has a null message).
     */
    static String describeError(Throwable error) {
        if (error == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        Throwable prev = null;
        for (Throwable t = error; t != null && t != prev && sb.length() < 800;
             prev = t, t = t.getCause()) {
            String msg = t.getMessage();
            String part = msg == null || msg.isBlank()
                    ? t.getClass().getSimpleName()
                    : msg;
            if (sb.length() > 0) {
                // Skip a cause that adds nothing — a wrapper's message often
                // already embeds the cause's toString().
                if (sb.toString().contains(part)) {
                    continue;
                }
                sb.append("\n  caused by: ");
            }
            sb.append(part);
        }
        return sb.length() == 0 ? error.getClass().getSimpleName() : sb.toString();
    }
}
