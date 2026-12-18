package wikidata.explore.query.logical;

import domain.runtime.GenerationLog;
import work.QueryContext;
import work.LogNode;
import work.LogStep;

import java.util.Deque;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import work.LogStatus;

/**
 * A {@link GenerationLog} that records into the query log's TREE, not just its text.
 *
 * <p>Public because it is the one adapter from a query's {@link LogStep} to the shared
 * logging contract: with it, {@code StepGenerationLog.of(context, step).batchProgress()}
 * gives any query the same batch rendering every other batched load already has.
 *
 * <p>The difference decides whether a long run can be watched. A flat log only prints
 * what has already happened, so a fetch over thousands of entities shows nothing until
 * each batch returns — and nothing at all while one hangs. Recording as steps opens a
 * child entry when a request STARTS and completes it when it returns, so an in-flight
 * request is visible as itself, and groups report how many requests they made.
 */
public final class StepGenerationLog {

    private StepGenerationLog() {}

    public static GenerationLog of(QueryContext context, LogStep step) {
        return of(context, step, null);
    }

    /** With {@code echoPrefix}, every message is also printed to stdout with a
     *  timestamp — for a run whose progress must be readable outside the app. */
    public static GenerationLog of(QueryContext context, LogStep step, String echoPrefix) {
        // Each thread's stack of the logical work it is running, innermost first. Work
        // may finish on another thread than the one that started it (the batch executor
        // commits on its coordinator), so a stack is thread-safe and work is removed
        // from the stack it was pushed onto, never from the finishing thread's.
        ThreadLocal<Deque<LogNode>> requestOwners =
                ThreadLocal.withInitial(ConcurrentLinkedDeque::new);
        return new GenerationLog() {
            @Override public void message(String text) {
                context.message(text);
                echo(echoPrefix, text);
            }
            @Override public void subquery(String title, String request, String summary) {
                step.subquery(title, request, summary);
                echo(echoPrefix, title + "  " + summary);
            }
            @Override public void subqueryFailed(String title, String request, String error) {
                step.subqueryFailed(title, request, error);
                echo(echoPrefix, title + "  FAILED " + error);
            }
            @Override public Running subqueryStarted(String title, String request) {
                echo(echoPrefix, title + "  started");
                return logicalWork(step, title, request, echoPrefix, requestOwners);
            }
            @Override public Running requestStarted(String title, String request) {
                return requestStarted(title, request, null);
            }
            @Override public Running requestStarted(
                    String title, String request, String chain) {
                echo(echoPrefix, title + "  started");
                return request(step, currentOwner(requestOwners), title, request,
                        echoPrefix, chain);
            }
            @Override public RequestOwner currentRequestOwner() {
                LogNode owner = currentOwner(requestOwners);
                return (title, request, chain) -> request(
                        step, owner, title, request, echoPrefix, chain);
            }
            @Override public void progress(String text) { step.progress(text); }
            @Override public Group group(String title) {
                return beginGroup(step, title, echoPrefix, requestOwners, ignored -> { });
            }
        };
    }

    private static GenerationLog.Group beginGroup(LogStep step, String title, String echoPrefix,
            ThreadLocal<Deque<LogNode>> requestOwners, Consumer<GroupOutcome> closed) {
        echo(echoPrefix, title);
        LogStep sub = step.beginGroup(title);
        return new GenerationLog.Group() {
            // Batches within a group can record concurrently, so count atomically.
            private final AtomicInteger n = new AtomicInteger();
            private final AtomicInteger failures = new AtomicInteger();
            private final AtomicInteger cancellations = new AtomicInteger();
            private final AtomicReference<String> firstFailure =
                    new AtomicReference<>();
            @Override public void message(String text) {
                sub.message(text);
                echo(echoPrefix, text);
            }
            @Override public void progress(String text) { sub.progress(text); }
            @Override public GenerationLog.Group group(String childTitle) {
                return beginGroup(sub, childTitle, echoPrefix, requestOwners, outcome -> {
                    n.addAndGet(outcome.requests());
                    failures.addAndGet(outcome.failures());
                    cancellations.addAndGet(outcome.cancellations());
                    if (outcome.firstFailure() != null) {
                        firstFailure.compareAndSet(null, outcome.firstFailure());
                    }
                });
            }
            @Override public void subquery(String ti, String r, String s) {
                sub.subquery(ti, r, s);
                n.incrementAndGet();
                echo(echoPrefix, ti + "  " + s);
            }
            @Override public void subqueryFailed(String ti, String r, String e) {
                sub.subqueryFailed(ti, r, e);
                n.incrementAndGet();
                recordFailure(e);
                echo(echoPrefix, ti + "  FAILED " + e);
            }
            @Override public Running subqueryStarted(String ti, String r) {
                return started(ti, r);
            }
            @Override public Running requestStarted(String ti, String r) {
                return requestStarted(ti, r, null);
            }
            @Override public Running requestStarted(
                    String ti, String r, String chain) {
                n.incrementAndGet();
                echo(echoPrefix, ti + "  started");
                return request(sub, currentOwner(requestOwners), ti, r,
                        echoPrefix, chain);
            }
            @Override public RequestOwner currentRequestOwner() {
                LogNode owner = currentOwner(requestOwners);
                return (ti, r, chain) -> request(sub, owner, ti, r, echoPrefix,
                        chain);
            }
            private Running started(String ti, String r) {
                n.incrementAndGet();
                echo(echoPrefix, ti + "  started");
                Running child = logicalWork(
                        sub, ti, r, echoPrefix, requestOwners);
                return new Running() {
                    @Override public void done(String summary) {
                        child.done(summary);
                    }
                    @Override public void adapted(String summary) {
                        child.adapted(summary);
                    }
                    @Override public void failed(String error) {
                        recordFailure(error);
                        child.failed(error);
                    }
                    @Override public void cancelled(String reason) {
                        cancellations.incrementAndGet();
                        child.cancelled(reason);
                    }
                };
            }
            @Override public void close() {
                int failed = failures.get();
                int cancelled = cancellations.get();
                String summary = n.get() + " request(s)"
                        + (failed == 0 ? "" : "; " + failed + " failed: "
                        + concise(firstFailure.get()))
                        + (cancelled == 0 ? "" : "; " + cancelled + " cancelled");
                sub.completeGroup(summary, cancelled > 0 ? LogStatus.CANCELLED
                        : failed == 0 ? LogStatus.OK : LogStatus.PARTIAL);
                echo(echoPrefix, title + " — " + summary);
                closed.accept(new GroupOutcome(n.get(), failed, cancelled, firstFailure.get()));
            }
            private void recordFailure(String error) {
                failures.incrementAndGet();
                firstFailure.compareAndSet(null, error);
            }
        };
    }

    private record GroupOutcome(int requests, int failures, int cancellations, String firstFailure) { }

    private static GenerationLog.Running logicalWork(
            LogStep step, String title, String request, String echoPrefix,
            ThreadLocal<Deque<LogNode>> requestOwners) {
        LogNode child = step.beginSubquery(title, request);
        Deque<LogNode> owners = requestOwners.get();
        if (child != null) owners.push(child);
        AtomicBoolean finished = new AtomicBoolean();
        return new GenerationLog.Running() {
            @Override public void done(String summary) {
                finish(() -> step.completeSubquery(child, summary), summary);
            }
            @Override public void adapted(String summary) {
                finish(() -> step.adaptSubquery(child, summary), summary);
            }
            @Override public void failed(String error) {
                finish(() -> step.failSubquery(child, error), "FAILED " + error);
            }
            @Override public void cancelled(String reason) {
                finish(() -> step.cancelSubquery(child, reason), "CANCELLED " + reason);
            }
            private void finish(Runnable completion, String outcome) {
                if (!finished.compareAndSet(false, true)) return;
                completion.run();
                if (child != null) owners.removeFirstOccurrence(child);
                echo(echoPrefix, title + "  " + outcome);
            }
        };
    }

    private static GenerationLog.Running request(
            LogStep step, LogNode owner, String title, String request, String echoPrefix,
            String retryChain) {
        LogNode child = owner == null
                ? step.beginRequest(title, request, retryChain)
                : step.beginRequestUnder(owner, title, request, retryChain);
        return new GenerationLog.Running() {
            @Override public void done(String summary) {
                step.completeSubquery(child, summary);
                echo(echoPrefix, title + "  " + summary);
            }
            @Override public void failed(String error) {
                step.failSubquery(child, error);
                echo(echoPrefix, title + "  FAILED " + error);
            }
            @Override public void cancelled(String reason) {
                step.cancelSubquery(child, reason);
                echo(echoPrefix, title + "  CANCELLED " + reason);
            }
        };
    }

    private static LogNode currentOwner(ThreadLocal<Deque<LogNode>> requestOwners) {
        return requestOwners.get().peek();
    }

    private static void echo(String prefix, String text) {
        if (prefix == null || text == null || text.isBlank()) return;
        String stamp = java.time.LocalTime.now().withNano(0).toString();
        for (String line : text.split("\\R")) {
            if (!line.isBlank()) System.out.println("[" + prefix + " " + stamp + "] " + line);
        }
    }

    private static String concise(String error) {
        if (error == null || error.isBlank()) return "unspecified failure";
        String oneLine = error.replaceAll("\\s+", " ").trim();
        int url = oneLine.indexOf(" | URL:");
        if (url > 0) oneLine = oneLine.substring(0, url);
        return oneLine.length() <= 220 ? oneLine : oneLine.substring(0, 217) + "…";
    }
}
