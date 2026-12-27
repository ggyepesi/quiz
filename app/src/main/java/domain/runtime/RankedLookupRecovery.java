package domain.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import wikidata.WikidataBinding;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Source rows for ranked lookups in one explicit Build, before they enter the object pool. */
public final class RankedLookupRecovery {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int VERSION = 1;

    private final File file;
    private final String runId = UUID.randomUUID().toString();
    private final String fingerprint;
    private final Map<String, Answer> previous;
    private final Map<String, Answer> answers;
    private final AtomicInteger reused = new AtomicInteger();
    private final AtomicInteger retried = new AtomicInteger();

    private RankedLookupRecovery(File file, String fingerprint, Map<String, Answer> previous) {
        this.file = file;
        this.fingerprint = fingerprint;
        this.previous = Map.copyOf(previous);
        this.answers = new ConcurrentHashMap<>(previous);
    }

    public record RetryCounts(int reusable, int failed) { }

    /** Read a compatible checkpoint without starting or changing the recovery run. */
    public static Optional<RetryCounts> retryCounts(File file, String fingerprint) throws IOException {
        var saved = matching(file, fingerprint);
        int failed = (int) saved.values().stream().filter(Answer::failed).count();
        return failed == 0 ? Optional.empty() : Optional.of(new RetryCounts(saved.size() - failed, failed));
    }

    /** The caller holds the project's save lock while replacing the previous run marker. */
    public static RankedLookupRecovery start(File file, String fingerprint, boolean retry) throws IOException {
        Map<String, Answer> saved = retry ? matching(file, fingerprint) : Map.of();
        if (retry && !hasFailures(saved)) {
            throw new IOException("There are no failed ranked lookups to retry for this saved build.");
        }
        var run = new RankedLookupRecovery(file, fingerprint, saved);
        run.write();
        return run;
    }

    /** The caller holds the same save lock. A newer Build owns its own recovery file. */
    public void finish(boolean current) throws IOException {
        if (!file.isFile() || !runId.equals(read(file).runId())) return;
        if (current || !hasFailures(answers)) Files.deleteIfExists(file.toPath());
        else write();
    }

    public Step step(String id) { return new Step(id); }

    public String summary() {
        return previous.isEmpty() ? ""
                : "Build lookups: " + reused.get() + " reused · " + retried.get() + " retried";
    }

    public final class Step {
        private final String id;

        private Step(String id) { this.id = id; }

        String key(String ownerClass, String field, String query) throws IOException {
            return JSON.writeValueAsString(List.of(id, ownerClass, field, query));
        }

        Answer previous(String key) { return previous.get(key); }

        void reused() { reused.incrementAndGet(); }
        void retried() { retried.incrementAndGet(); }
        String summary() { return RankedLookupRecovery.this.summary(); }

        void completed(String key, List<WikidataBinding> rows) {
            answers.put(key, new Answer(rows.stream().map(WikidataBinding::values).toList(), ""));
        }

        void failed(String key, String reason) {
            answers.put(key, new Answer(List.of(), reason == null || reason.isBlank() ? "The lookup failed." : reason));
        }

        void forget(String key) { answers.remove(key); }
    }

    record Answer(List<Map<String, String>> rows, String failure) {
        boolean failed() { return !failure.isBlank(); }
        List<WikidataBinding> bindings() { return rows.stream().map(WikidataBinding::new).toList(); }
    }

    private record Checkpoint(int version, String runId, String fingerprint, Map<String, Answer> answers) { }

    private static Checkpoint read(File file) throws IOException {
        return JSON.readValue(file, Checkpoint.class);
    }

    private static Map<String, Answer> matching(File file, String fingerprint) throws IOException {
        if (!file.isFile() || fingerprint.isBlank()) return Map.of();
        var saved = read(file);
        return saved != null && saved.version() == VERSION && fingerprint.equals(saved.fingerprint())
                && saved.answers() != null ? saved.answers() : Map.of();
    }

    private static boolean hasFailures(Map<String, Answer> saved) {
        return saved.values().stream().anyMatch(Answer::failed);
    }

    private void write() throws IOException {
        var directory = file.toPath().toAbsolutePath().getParent();
        Files.createDirectories(directory);
        var temporary = Files.createTempFile(directory, file.getName(), ".tmp");
        try {
            JSON.writeValue(temporary.toFile(), new Checkpoint(VERSION, runId, fingerprint, Map.copyOf(answers)));
            DomainStorage.replaceAtomically(temporary.toFile(), file);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
