package work;

import objectview.annotations.Hidden;
import objectview.annotations.Inline;
import objectview.annotations.Label;
import objectview.annotations.Link;
import objectview.ViewableAdapter;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * One node in the log tree: the workflow root, a query step, or a
 * standalone message.
 *
 * <p>Nodes are dumb data. They are created and mutated only by a {@link
 * WorkflowRecorder} on the worker thread, and read on the EDT while the
 * tree is rendered via {@link objectview.ViewableAdapter} reflection. The
 * mutating methods are therefore package-private (only the recorder calls
 * them) and {@link #steps} is copy-on-write so the renderer iterates a
 * stable snapshot without locking.
 */
public class LogNode extends ViewableAdapter {

    @Hidden
    private LogKind kind;

    // title and queryType are carried in the display label (getDisplayName),
    // not rendered as their own rows; status likewise shows in the label.
    @Hidden
    private String title;

    @Hidden
    private String queryType;

    @Hidden
    private LogStatus status = LogStatus.PENDING;

    private String description;
    // Short "key = value" lines, kept inline (a String) so they show at a glance —
    // the long, collapsible content is the separate `messages` list below.
    private String parameters;
    private String skeleton;
    // The actual query text (SPARQL / action-API URL). Drives {@link #link}.
    private String request;
    // Human-readable log lines emitted against this node (message()/append()) — NOT
    // requests. A LIST (one line per element) so a long body (e.g. the reify recipe
    // or the "DROPPED self-nomination …" run) renders as a collapsible collection.
    //
    // Thread-safe for the same reason {@link #steps} is, and it is the same list: the
    // worker thread appends while the EDT renders this node as a card, so a fail-fast
    // iterator takes down the event dispatch mid-run. A generation that logs 324
    // dropped self-nominations into one node is exactly when someone opens the log to
    // watch. Empty renders identically to absent, so holding it eagerly costs nothing.
    private final List<String> messages = new CopyOnWriteArrayList<>();

    // A runnable link derived from request + queryType: SPARQL opens the
    // Wikidata Query Service editor, API opens the HTTP request. Carried as
    // "caption|url" so the chip shows a short caption, not the long URL.
    @Link
    private String link;

    @Hidden
    private volatile String progress;
    private volatile String summary;
    private String error;

    // Rendered as a formatted string ("570 ms"); the raw millis stay
    // available programmatically but aren't shown (0 reads as nothing).
    private String time;

    @Hidden
    private long timeMs;

    @Inline
    @Label("Log entries")
    private final Collection<LogNode> steps =
            new CopyOnWriteArrayList<>();

    @Hidden
    private long startedAtMs;

    public LogNode() {}

    public LogNode(LogKind kind, String title) {
        this.kind = kind;
        this.title = emptyToNull(title);
    }

    // --- mutation, recorder-only ---

    void start() {
        status = LogStatus.RUNNING;
        progress = null;
        summary = LogStatus.RUNNING.defaultSummary();
        error = null;
        startedAtMs = System.currentTimeMillis();
    }

    void progress(String text) {
        summary = null;
        progress = text;
    }

    String currentProgress() { return progress; }

    void complete(LogStatus status, String summary, String error) {
        this.status = status == null ? LogStatus.OK : status;
        this.error = emptyToNull(error);

        if (!blank(summary)) {
            this.summary = summary;
        } else if (this.error != null) {
            this.summary = this.error;
        } else {
            this.summary = this.status.defaultSummary();
        }

        progress = null;

        if (startedAtMs > 0) {
            timeMs = System.currentTimeMillis() - startedAtMs;
            time = timeMs > 0 ? timeMs + " ms" : null;
        }
    }

    void addStep(LogNode step) {
        if (step != null) {
            steps.add(step);
        }
    }

    void appendRequest(String text) {
        request = appendText(request, text);
        updateLink();
    }

    /** Appends log text as message LINES (split on newlines) — a message is not a
     *  request, so it renders as its own collapsible collection, not in the query. */
    void appendMessage(String text) {
        if (blank(text)) {
            return;
        }
        // Added as one batch: two threads lazily creating the list used to be able to
        // lose one of them entirely.
        messages.addAll(List.of(text.split("\n")));
    }

    private static volatile RequestLinks links = RequestLinks.NONE;

    /**
     * Installs the rules for the sources this application has. Called once at start-up;
     * until it is, no request is browsable — the log knows how to SHOW a link and nothing
     * about where any request could be opened.
     */
    public static void linksProvidedBy(RequestLinks provider) {
        links = provider == null ? RequestLinks.NONE : provider;
    }

    private void updateLink() {
        if (blank(request) || blank(queryType)) {
            link = null;
            return;
        }
        RequestLinks.Resolved resolved = links.forRequest(queryType, request.strip());
        if (resolved == null) {
            link = null;
            return;
        }
        // A source may report that the step was mislabelled — a sub-query logged under a
        // default type that turns out to be something else — because only something that
        // reads the request can tell.
        if (!blank(resolved.correctedQueryType())) {
            queryType = resolved.correctedQueryType();
        }
        link = resolved.link();
    }

    LogNode queryType(String queryType) {
        this.queryType = emptyToNull(queryType);
        return this;
    }

    LogNode description(String description) {
        this.description = emptyToNull(description);
        return this;
    }

    LogNode skeleton(String skeleton) {
        this.skeleton = emptyToNull(skeleton);
        return this;
    }

    LogNode parameters(String parameters) {
        this.parameters = emptyToNull(parameters);
        return this;
    }

    // --- Viewable ---

    @Override
    public String getIdentifier() {
        return getClass().getSimpleName()
                + "@"
                + Integer.toHexString(System.identityHashCode(this));
    }

    @Override
    public String getDisplayName() {
        String t = blank(title)
                ? (kind == null ? "Log" : kind.label())
                : title;

        // queryType only when the title doesn't already convey it.
        if (!blank(queryType) && !t.toLowerCase().contains(queryType.toLowerCase())) {
            t = t + " · " + queryType;
        }

        String s = status == null || status == LogStatus.PENDING
                ? ""
                : " · " + status;
        String current = progress;
        return t + s + (current == null ? "" : " · " + current);
    }

    // --- shared formatting helpers ---

    static String formatParameters(Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            return null;
        }

        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (!sb.isEmpty()) {
                sb.append("\n");
            }
            sb.append(e.getKey()).append(" = ").append(e.getValue());
        }
        return sb.toString();
    }

    static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    static String emptyToNull(String s) {
        return blank(s) ? null : s;
    }

    static String appendText(String oldText, String newText) {
        if (blank(newText)) {
            return oldText;
        }

        if (blank(oldText)) {
            return newText;
        }

        if (oldText.endsWith("\n") || newText.startsWith("\n")) {
            return oldText + newText;
        }

        return oldText + "\n" + newText;
    }

    // --- accessors ---

    public LogKind kind() { return kind; }

    // For an endpoint attempt (LogKind.REQUEST, #397): the identity of the request it is
    // an attempt at — its client's first attempt — shared by every retry; and whether
    // logical work issued it. An attempt filed straight under a step has no owner whose
    // outcome could say it was recovered.
    @Hidden
    private String retryChain;

    @Hidden
    private boolean ownedByWork;

    public String retryChain() { return retryChain; }

    public boolean ownedByWork() { return ownedByWork; }

    void attempt(String retryChain, boolean ownedByWork) {
        this.retryChain = retryChain == null || retryChain.isBlank() ? null : retryChain;
        this.ownedByWork = ownedByWork;
    }
    public String title() { return title; }
    public String queryType() { return queryType; }
    public String description() { return description; }
    public String parameters() { return parameters; }
    public String skeleton() { return skeleton; }
    public String request() { return request; }
    public List<String> messages() { return messages; }
    public String link() { return link; }
    public LogStatus status() { return status; }
    public String summary() {
        String current = progress;
        return current == null ? summary : current;
    }
    public String error() { return error; }
    public long timeMs() { return timeMs; }
    public String time() { return time; }
    public Collection<LogNode> steps() { return steps; }
}
