package wikidata;

import objectview.utils.RetryAfter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

public class WikidataSparqlClient implements AutoCloseable {
    /** A request log that captures the logical work active when a query is issued. */
    public interface CapturableRequestLog extends Consumer<String> {
        Consumer<String> capture();
    }

    public static final String WIKIDATA_ENDPOINT = "https://query.wikidata.org/sparql";
    public static final String DBPEDIA_ENDPOINT  = "https://dbpedia.org/sparql";
    // Stay below the common 8 KiB request-line ceiling. The query itself may be
    // much larger: SPARQL POST carries the same form parameters in the body.
    private static final int MAX_GET_URI_CHARACTERS = 7_000;
    private static final long REQUEST_TIMEOUT_SECONDS = 60;
    private static final long COMPLETION_WATCHDOG_SECONDS = 65;

    private final String endpoint;

    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String userAgent;
    private final ExecutorService executor;
    private final int maxParallelRequests;

    // Caps in-flight requests regardless of how many threads call query() — so
    // fanning qualifier-load batches out concurrently can't outrun WDQS. A permit
    // is taken before each send and released when it completes.
    private final Semaphore rateLimiter;

    // Optional courtesy spacing between request STARTS (0 = off). Complements the
    // permit gate: the semaphore bounds concurrency, this bounds burst rate.
    private volatile long minRequestSpacingMillis = 0;
    private final Object spacingLock = new Object();
    private long lastRequestStart = 0;

    private Consumer<String> log = s -> {};
    private volatile Consumer<String> requestLog;
    private final AtomicLong querySeq = new AtomicLong();

    private final Set<CompletableFuture<?>> runningQueries =
            ConcurrentHashMap.newKeySet();

    private boolean debugJson = false;

    public WikidataSparqlClient(String userAgent) {
        this(userAgent, 2);
    }

    public WikidataSparqlClient(String userAgent, int maxParallelRequests) {
        this(userAgent, maxParallelRequests, WIKIDATA_ENDPOINT);
    }

    /** Point the client at a different SPARQL endpoint (e.g. DBPEDIA_ENDPOINT). */
    public WikidataSparqlClient(
            String userAgent, int maxParallelRequests, String endpoint) {
        this(userAgent, maxParallelRequests, endpoint, null);
    }

    /** Creates a client with an explicitly selected HTTP protocol version. */
    public WikidataSparqlClient(
            String userAgent,
            int maxParallelRequests,
            String endpoint,
            HttpClient.Version httpVersion) {
        this.endpoint = endpoint == null || endpoint.isBlank()
                ? WIKIDATA_ENDPOINT : endpoint;
        this.userAgent =
                userAgent == null || userAgent.isBlank()
                        ? "QuizBot/1.0"
                        : userAgent;

        this.maxParallelRequests = Math.max(1, maxParallelRequests);
        this.executor =
                Executors.newFixedThreadPool(this.maxParallelRequests);

        this.rateLimiter =
                new Semaphore(this.maxParallelRequests, true);

        HttpClient.Builder httpBuilder = HttpClient.newBuilder()
                .executor(executor)
                .connectTimeout(Duration.ofSeconds(30));
        if (httpVersion != null) httpBuilder.version(httpVersion);
        this.http = httpBuilder.build();
    }

    /** The concurrency ceiling enforced by this client's request gate. */
    public int maxParallelRequests() {
        return maxParallelRequests;
    }

    public void log(Consumer<String> log) {
        this.log = log == null ? s -> {} : log;
    }

    /**
     * Installs the log for requests STARTED while the returned scope is open, and
     * restores the previous one when it closes.
     *
     * <p>What keeps a finished run's completion out of a later run's log is the CAPTURE
     * in {@link #queryAsync}, not the lifetime of this registration: a request takes the
     * sink before it goes asynchronous and carries it through every retry, so closing
     * the scope cannot silence a request already in flight.
     *
     * <p>A field rather than a thread-local, because a query is very often issued from
     * somewhere other than the thread that opened the scope — the edge loader runs one
     * query per parent on a pool, and those are the requests most worth timing. Isolating
     * concurrent runs on separate threads would be the only gain, and there are none;
     * losing every pooled request was the cost.
     */
    public AutoCloseable requestLog(Consumer<String> sink) {
        Consumer<String> previous = requestLog;
        requestLog = sink;
        return () -> requestLog = previous;
    }

    public void debugJson(boolean debugJson) {
        this.debugJson = debugJson;
    }

    /** Minimum spacing between request STARTS (courtesy throttle); 0 disables it. */
    public void minRequestSpacingMillis(long millis) {
        this.minRequestSpacingMillis = Math.max(0, millis);
    }

    public int runningQueryCount() {
        return runningQueries.size();
    }

    public boolean isQueryRunning() {
        return !runningQueries.isEmpty();
    }

    public void cancelCurrentQuery() {
        for (CompletableFuture<?> f : runningQueries) {
            if (f != null && !f.isDone()) {
                f.cancel(true);
            }
        }
    }

    public List<WikidataBinding> query(String sparql) throws Exception {
        try {
            return queryAsync(sparql).get();
        } catch (CancellationException e) {
            throw new InterruptedException("SPARQL query was cancelled.");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();

            if (cause instanceof CancellationException) {
                throw new InterruptedException("SPARQL query was cancelled.");
            }
            if (cause instanceof Exception ex) {
                throw ex;
            }

            throw new RuntimeException(cause);
        }
    }

    public CompletableFuture<List<WikidataBinding>> queryAsync(String sparql) {
        System.out.println("SPARQL " + sparql);
        Consumer<String> capturedLog = requestLog;
        if (capturedLog == null) capturedLog = log;
        if (capturedLog instanceof CapturableRequestLog scoped) {
            capturedLog = scoped.capture();
        }
        return queryAsyncWithRetry(sparql, 3, capturedLog, 0);
    }

    /**
     * @param chain the attempt number of this request's first attempt, or 0 for the first
     *              attempt itself. A retry logs it ("retry-of=14"), so the log can tell
     *              which attempts are one request (#397) without comparing query text.
     */
    private CompletableFuture<List<WikidataBinding>> queryAsyncWithRetry(
            String sparql,
            int attemptsLeft,
            Consumer<String> capturedLog,
            long chain) {

        long id = querySeq.incrementAndGet();
        long first = chain == 0 ? id : chain;
        return sendOnceAsync(sparql, capturedLog, id, first).handle((result, error) -> {
            if (error == null) {
                return CompletableFuture.completedFuture(result);
            }

            if (!shouldRetry(error, attemptsLeft)) {
                CompletableFuture<List<WikidataBinding>> failed =
                        new CompletableFuture<>();
                failed.completeExceptionally(error);
                return failed;
            }

            long backoff = backoffMillis(error, attemptsLeft);
            // Reported, because it is time the run spends and nothing else accounts for
            // it: a 429 whose Retry-After is a minute reads as a phase that stalled for
            // a minute with every request it made already explained.
            capturedLog.accept("[SPARQL] RETRY in " + backoff + " ms after "
                    + concise(error) + "\n");
            try {
                // Honor a 429's Retry-After; otherwise linear backoff.
                Thread.sleep(backoff);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            return queryAsyncWithRetry(sparql, attemptsLeft - 1, capturedLog, first);
        }).thenCompose(f -> f);
    }

    private CompletableFuture<List<WikidataBinding>> sendOnceAsync(
            String sparql, Consumer<String> capturedLog, long id, long first) {
        long started = System.nanoTime();
        HttpRequest req = request(endpoint, userAgent, sparql);

        capturedLog.accept("\n[SPARQL " + id + "] START " + req.method()
                           + (first == id ? "" : " retry-of=" + first) + "\n"
                           + sparql
                           + "\n");

        try {
            acquirePermit();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            CompletableFuture<List<WikidataBinding>> failed =
                    new CompletableFuture<>();
            failed.completeExceptionally(
                    new CancellationException("Interrupted before SPARQL send."));
            return failed;
        }

        CompletableFuture<List<WikidataBinding>> future =
                http.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                    .thenApply(res -> {
                        if (res.statusCode() != 200) {
                            throw new SparqlHttpException(
                                    res.statusCode(),
                                    RetryAfter.millis(
                                            res.headers()
                                               .firstValue("Retry-After")
                                               .orElse(null),
                                            -1),
                                    res.body());
                        }

                        return parseJson(res.body());
                    })
                    // HttpRequest.timeout is the primary boundary. This slightly
                    // wider future boundary is the backstop for an exchange whose
                    // transport timeout fires but whose completion chain is never
                    // completed — otherwise a workflow can remain RUNNING forever
                    // with no request left to explain it.
                    .orTimeout(COMPLETION_WATCHDOG_SECONDS, TimeUnit.SECONDS);

        runningQueries.add(future);

        future.whenComplete((r, e) -> {
            rateLimiter.release();
            long ms = (System.nanoTime() - started) / 1_000_000;

            if (e == null) {
                int rows = r == null ? -1 : r.size();
                capturedLog.accept("[SPARQL " + id + "] OK rows="
                                   + rows + " timeMs=" + ms + "\n");
            } else if (isCancellation(e)) {
                capturedLog.accept("[SPARQL " + id + "] CANCELLED timeMs="
                                   + ms + "\n");
            } else {
                capturedLog.accept("[SPARQL " + id + "] ERROR "
                                   + e.getClass().getSimpleName()
                                   + ": "
                                   + e.getMessage()
                                   + " timeMs=" + ms + "\n");
            }
            runningQueries.remove(future);
        });

        return future;
    }

    /**
     * One SPARQL protocol for every caller. A short query remains a cache-friendly
     * GET; a query whose encoded request line is no longer safely portable uses the
     * standard form-encoded POST representation instead. The query text and result
     * semantics are identical.
     */
    static HttpRequest request(String endpoint, String userAgent, String sparql) {
        String form = formBody(sparql);
        String getUri = endpoint + "?" + form;
        HttpRequest.Builder request = HttpRequest.newBuilder()
                .header("Accept", "application/sparql-results+json")
                .header("User-Agent", userAgent)
                .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS));
        if (getUri.length() <= MAX_GET_URI_CHARACTERS) {
            return request.uri(URI.create(getUri)).GET().build();
        }
        return request.uri(URI.create(endpoint))
                .header("Content-Type",
                        "application/x-www-form-urlencoded; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
    }

    static String formBody(String sparql) {
        return "query=" + URLEncoder.encode(sparql, StandardCharsets.UTF_8)
                + "&format=json";
    }

    private static boolean isCancellation(Throwable t) {
        while (t != null) {
            if (t instanceof CancellationException) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    /** Recognizes a timeout even when the HTTP client wraps it in a completion failure. */
    public static boolean isTimeout(Throwable t) {
        while (t != null) {
            if (t instanceof java.net.http.HttpTimeoutException
                    || t instanceof java.util.concurrent.TimeoutException) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    private void acquirePermit() throws InterruptedException {
        rateLimiter.acquire();

        long spacing = minRequestSpacingMillis;
        if (spacing > 0) {
            synchronized (spacingLock) {
                long wait = spacing
                        - (System.currentTimeMillis() - lastRequestStart);
                if (wait > 0) {
                    Thread.sleep(wait);
                }
                lastRequestStart = System.currentTimeMillis();
            }
        }
    }

    /**
     * Retry transient failures only: a timeout gets one second chance because an
     * identical query can return quickly after the first attempt warmed WDQS, a
     * cancellation is intentional, and an HTTP status the server won't recover
     * from (a 4xx other than 429) is a client error not worth repeating. A 429 or
     * 5xx, or a bare network error, is retried until attempts run out.
     */
    /**
     * A truncated partial-200 IS retried. Measured: a residual field batch (100
     * members, two OPTIONAL scalars, label SERVICE) truncated mid-run and then
     * returned 317 rows in 1-2s, twice, byte-identical — the truncation was
     * transient pressure on WDQS, not a query that cannot finish. The bodies stop
     * on buffer boundaries (32 KiB, 448 KiB observed), i.e. the response stream is
     * closed early rather than the query timing out.
     *
     * <p>A query that genuinely cannot finish fails the same way every attempt and
     * simply exhausts the budget — costing two extra requests, which is the right
     * price for telling the two apart. Narrowing such a query is the caller's job,
     * not the transport's: a smaller query is a different query.
     *
     * <p>A client-side {@link java.net.http.HttpTimeoutException} gets exactly one
     * retry. Observed in Explore: a cold discovery query crossed the 60s wall and
     * the identical manual rerun returned in seconds. A second timeout is final,
     * so an intrinsically expensive query cannot consume the full three attempts.
     */
    /** The failure in one line: a retry entry marks the wait, it does not reprint a
     *  stack. */
    private static String concise(Throwable error) {
        Throwable cause = error.getCause() == null ? error : error.getCause();
        String message = cause.getMessage();
        String text = message == null || message.isBlank()
                ? cause.getClass().getSimpleName()
                : cause.getClass().getSimpleName() + ": " + message;
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= 160 ? oneLine : oneLine.substring(0, 157) + "\u2026";
    }

    static boolean shouldRetry(Throwable error, int attemptsLeft) {
        if (attemptsLeft <= 1 || isCancellation(error)) {
            return false;
        }
        // queryAsync starts with three attempts. Retrying a timeout only from that
        // initial state gives it one second chance; another timeout arrives with
        // two attempts left and stops here.
        if (isTimeout(error)) {
            return attemptsLeft == 3;
        }
        if (isTruncated(error)) {
            return true;
        }
        SparqlHttpException http = httpError(error);
        return http == null || isRetryableStatus(http.statusCode());
    }

    private static boolean isTruncated(Throwable t) {
        while (t != null) {
            if (t instanceof TruncatedResponseException) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    /** The wait before the next attempt: a 429's Retry-After if given, else a
     *  linear 1s/2s/3s… backoff by attempt number. */
    static long backoffMillis(Throwable error, int attemptsLeft) {
        SparqlHttpException http = httpError(error);
        if (http != null && http.retryAfterMillis() > 0) {
            return http.retryAfterMillis();
        }
        return 1000L * (4 - attemptsLeft);
    }

    static boolean isRetryableStatus(int status) {
        return RetryAfter.isRetryableStatus(status);
    }

    private static SparqlHttpException httpError(Throwable t) {
        while (t != null) {
            if (t instanceof SparqlHttpException http) {
                return http;
            }
            t = t.getCause();
        }
        return null;
    }

    /** Carries the HTTP status and any Retry-After so the retry loop can decide
     *  whether — and how long — to wait, instead of parsing an error string. */
    public static final class SparqlHttpException extends RuntimeException {
        private final int statusCode;
        private final long retryAfterMillis;

        public SparqlHttpException(
                int statusCode, long retryAfterMillis, String body) {
            super("SPARQL HTTP " + statusCode
                    + (body == null || body.isBlank() ? "" : "\n" + body));
            this.statusCode = statusCode;
            this.retryAfterMillis = retryAfterMillis;
        }

        public int statusCode() {
            return statusCode;
        }

        /** Millis the server asked us to wait, or a negative value if it didn't. */
        public long retryAfterMillis() {
            return retryAfterMillis;
        }
    }

    private List<WikidataBinding> parseJson(String json) {
        if (debugJson) {
            System.out.println(json);
        }

        try {
            JsonNode root = mapper.readTree(json);
            JsonNode bindings = root.path("results").path("bindings");

            System.out.println("Json " + bindings.size() + " nodes");

            List<WikidataBinding> out = new ArrayList<>();

            for (JsonNode rowNode : bindings) {
                Map<String, String> row = new LinkedHashMap<>();

                Iterator<String> names = rowNode.fieldNames();

                while (names.hasNext()) {
                    String name = names.next();
                    String value =
                            rowNode.path(name).path("value").asText(null);

                    if (value != null) {
                        row.put(name, value);
                    }
                }

                out.add(new WikidataBinding(row));
            }

            return out;
        } catch (Exception e) {
            int len = json == null ? 0 : json.length();
            String head = json == null
                    ? ""
                    : json.substring(0, Math.min(400, len));
            String tail = json == null || len <= 400
                    ? ""
                    : "\n  … [last 200 chars] …\n"
                            + json.substring(Math.max(0, len - 200));
            // A truncated "partial 200" (WDQS returns HTTP 200 with a body cut off
            // mid-JSON under load) doesn't close its root object. Flag it so the
            // failure reads as transient (the retry re-issues it) rather than a
            // query bug.
            boolean truncated = json == null
                    || !json.stripTrailing().endsWith("}");
            String msg = "Cannot parse SPARQL JSON (" + len + " chars"
                    + (truncated
                            ? "; body does not end in '}' — a TRUNCATED partial-200"
                                    + " from WDQS, transient: retry"
                            : "")
                    + "). Body starts:\n" + head + tail;

            // Mirror to the console so it's copyable even when the UI dialog isn't.
            System.err.println("[SPARQL parse] " + msg);

            // Distinguished from an ordinary parse failure so the retry policy can
            // re-issue it (see shouldRetry): a truncated body is usually transient
            // pressure on WDQS, not an unfinishable query.
            throw truncated
                    ? new TruncatedResponseException(msg, e)
                    : new RuntimeException(msg, e);
        }
    }

    /** A partial/truncated 200 response body: HTTP 200 whose JSON stops mid-object,
     *  because WDQS closed the response stream early. Retried — see
     *  {@link #shouldRetry} for the evidence and for the case it does not cover. */
    public static final class TruncatedResponseException
            extends RuntimeException {
        public TruncatedResponseException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    @Override
    public void close() {
        cancelCurrentQuery();
        executor.shutdownNow();
    }
}
