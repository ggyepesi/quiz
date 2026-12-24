package process.swing;

import org.junit.jupiter.api.Test;
import work.CancellationToken;
import process.Process;
import process.ProcessContext;
import process.ProcessInputHandler;
import process.ProcessOutcome;
import process.ProcessPlan;
import process.ProcessStatus;
import work.LogListener;
import work.LogNode;

import javax.swing.SwingUtilities;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A lock that never releases is worse than no lock: the configuration stays frozen and
 * only a restart frees it. The workbench locks on this signal, so what has to be true is
 * that the FINAL value is always false — after a process that fails as loudly as it
 * likes, not only after one that succeeds.
 */
class RunningStateReleaseTest {

    private static final class Recorder implements LogListener {
        @Override public void logChanged(
                LogNode root, boolean added, boolean terminalUpdate) { }
    }

    @Test void aFailedProcessStillReportsThatItStopped() throws Exception {
        SwingProcessRunner runner = new SwingProcessRunner(
                new work.QueryContext(), new Recorder(),
                ProcessInputHandler.unsupported());
        List<Boolean> states = new CopyOnWriteArrayList<>();
        runner.onRunningChanged(states::add);
        AtomicBoolean finished = new AtomicBoolean();

        runner.run(new Process<String>() {
            @Override public ProcessPlan plan() {
                return new ProcessPlan("boom", "throws", Map.of());
            }
            @Override public ProcessOutcome<String> execute(ProcessContext context) {
                throw new IllegalStateException("the run fails");
            }
        }, outcome -> finished.set(true), error -> finished.set(true));

        awaitRelease(runner, states);

        assertFalse(runner.isRunning(), "the runner is idle after a failure");
        assertTrue(states.contains(Boolean.TRUE), "the lock was taken");
        assertEquals(Boolean.FALSE, states.get(states.size() - 1),
                "and released — a failure is an ending like any other");
    }

    @Test void aCancelledProcessStillReportsThatItStopped() throws Exception {
        SwingProcessRunner runner = new SwingProcessRunner(
                new work.QueryContext(), new Recorder(), ProcessInputHandler.unsupported());
        List<Boolean> states = new CopyOnWriteArrayList<>();
        runner.onRunningChanged(states::add);
        var started = new CountDownLatch(1);
        List<Throwable> unexpected = new CopyOnWriteArrayList<>();

        runner.run(new Process<String>() {
            @Override public ProcessPlan plan() {
                return new ProcessPlan("slow", "waits to be cancelled", Map.of());
            }
            @Override public ProcessOutcome<String> execute(ProcessContext context) {
                started.countDown();
                CancellationToken token = context.cancellation();
                while (!token.isCancelled()) {
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                return new ProcessOutcome<>(
                        ProcessStatus.CANCELLED, null, null, "cancelled");
            }
        }, outcome -> { }, unexpected::add);

        assertTrue(started.await(10, TimeUnit.SECONDS), "the process starts");
        assertTrue(runner.isRunning(), "a started process is running until it is cancelled");
        runner.cancel();
        awaitRelease(runner, states);

        assertFalse(runner.isRunning());
        assertEquals(List.of(), unexpected, "the process ends by cancellation, not by an error");
        assertEquals(Boolean.FALSE, states.get(states.size() - 1),
                "cancelling releases the lock too");
    }

    /** The release is published from the EDT after done() has already run there, so the
     *  only reliable thing to wait for is the signal itself. */
    private static void awaitRelease(
            SwingProcessRunner runner, List<Boolean> states) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline
                && (runner.isRunning() || states.isEmpty()
                        || states.get(states.size() - 1))) {
            Thread.sleep(10);
        }
        SwingUtilities.invokeAndWait(() -> { });
    }
}
