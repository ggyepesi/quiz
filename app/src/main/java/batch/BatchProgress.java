package batch;

/**
 * Where the executor reports to. Intentionally a tiny interface of its own rather than a
 * dependency on {@code GenerationLog}: that type lives in the ModelBuilder tree, and this
 * package has to serve curation just as well. Callers adapt their own log to it in a
 * couple of lambdas.
 *
 * <p>A unit is opened BEFORE it is issued, so a slow batch is visible while it runs
 * instead of appearing only once it returns — the behaviour {@code runRootQuery} already
 * established, and the reason a 60-second query does not look like a hang.
 */
public interface BatchProgress {

    /** An opened unit, finished by its actual outcome. */
    interface Running {
        /** Detail retained with this attempt (for example its retry decision). */
        default void detail(String text) { }
        /** The original request was replaced by smaller work; it did not terminally fail. */
        default void adapted(String summary) { done(summary); }
        void done(String summary);
        void failed(String error);
        /** The run stopped this unit; the provider did not fail it. */
        default void cancelled(String reason) { }
    }

    /**
     * Opens a unit. {@code request} is the text the unit will ISSUE — SPARQL, an API URL
     * — which a log renders as the clickable request; it is empty for a unit that has
     * none. It is not an identifier: passing the unit's key here produced a "query" link
     * that opened the checkpoint key in WDQS.
     */
    Running started(String title, String request);

    /** Latest progress of the batch set, independent of individual attempts. */
    default void progress(String text) { }

    default void message(String text) { }

    BatchProgress NOOP = (title, request) -> new Running() {
        @Override public void done(String summary) { }
        @Override public void failed(String error) { }
    };
}
