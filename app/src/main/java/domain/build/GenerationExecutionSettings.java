package domain.build;

import domain.runtime.GenerationLog;
import wikidata.api.WikidataApiClient;
import wikidata.api.WikidataFactStore;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;

import java.util.prefs.Preferences;

/** Persistent, run-scoped execution policy. It changes cost and failure handling,
 * never the model or the meaning of a generated domain. */
public final class GenerationExecutionSettings {
    public enum MemoryProfile { AUTO, LOW, BALANCED, LARGE, CUSTOM }
    public enum NetworkProfile {
        GENTLE(2), BALANCED(6), FAST(10);
        private final int concurrency;
        NetworkProfile(int concurrency) { this.concurrency = concurrency; }
        public int concurrency() { return concurrency; }
    }

    private static final Preferences PREFS = Preferences.userNodeForPackage(
            GenerationExecutionSettings.class);
    // Written from the EDT while the plan is open, read by the run thread once it
    // starts. One shared instance, so the values have to be published.
    private volatile MemoryProfile memoryProfile;
    private volatile NetworkProfile networkProfile;
    private volatile int customMemoryMb;
    private volatile boolean requireComplete;
    private final boolean persist;

    public GenerationExecutionSettings() {
        this(true);
    }

    /** {@code persist=false} neither writes nor READS the stored profile: a test that
     *  inherited whichever profile this developer last chose would assert against a
     *  different machine's settings. */
    GenerationExecutionSettings(boolean persist) {
        this.persist = persist;
        memoryProfile = persist ? enumValue(MemoryProfile.class,
                PREFS.get("memoryProfile", MemoryProfile.AUTO.name()), MemoryProfile.AUTO)
                : MemoryProfile.AUTO;
        networkProfile = persist ? enumValue(NetworkProfile.class,
                PREFS.get("networkProfile", NetworkProfile.BALANCED.name()),
                NetworkProfile.BALANCED) : NetworkProfile.BALANCED;
        customMemoryMb = persist ? clampMemory(PREFS.getInt("customMemoryMb", 768)) : 768;
        requireComplete = !persist || PREFS.getBoolean("requireComplete", true);
    }

    public MemoryProfile memoryProfile() { return memoryProfile; }
    public void memoryProfile(MemoryProfile value) {
        memoryProfile = value == null ? MemoryProfile.AUTO : value; save();
    }
    public NetworkProfile networkProfile() { return networkProfile; }
    public void networkProfile(NetworkProfile value) {
        networkProfile = value == null ? NetworkProfile.BALANCED : value; save();
    }
    public int customMemoryMb() { return customMemoryMb; }
    public void customMemoryMb(int value) { customMemoryMb = clampMemory(value); save(); }
    public boolean requireComplete() { return requireComplete; }
    public void requireComplete(boolean value) { requireComplete = value; save(); }
    public int concurrency() { return networkProfile.concurrency(); }

    public int resolvedMemoryMb() {
        return switch (memoryProfile) {
            case LOW -> 384;
            case BALANCED -> 768;
            case LARGE -> 1536;
            case CUSTOM -> customMemoryMb;
            case AUTO -> {
                long heapMb = Runtime.getRuntime().maxMemory() / 1024L / 1024L;
                yield (int) Math.max(256L, Math.min(768L, heapMb / 4L));
            }
        };
    }

    public WikidataFactStore newFactStore() {
        return new WikidataFactStore(resolvedMemoryMb() * 1024L * 1024L);
    }

    /** Start a run with the bound datasource transport and a private fact store. */
    public WikidataApiClient openApi(QueryContext context, GenerationLog log) {
        var bound = WikidataAccess.of(context).api();
        var client = bound == null ? new WikidataApiClient(WikidataApiClient.DEFAULT_USER_AGENT)
                : bound.newRunClient();
        client.facts(newFactStore())
                .entityConcurrency(concurrency())
                .cancellation(context.cancellation());
        client.log(WikidataAccess.structuredRequestLog(Datasource.WIKIDATA, log));
        return client;
    }

    /** The effective policy written into the durable run log. Profiles alone are not
     * enough here: AUTO and CUSTOM must be recorded as the values this run actually
     * used, so a saved log can explain months later why it behaved as it did.
     *
     * <p>It states only what the policy owns. Whether a run could have resumed from a
     * checkpoint is a property of the executor's wiring, not of these settings, and a
     * durable log that asserts it would go on asserting it after that wiring changes. */
    public String resolvedDescription() {
        return "Execution settings: cache " + resolvedMemoryMb() + " MB ("
                + memoryProfile.name().toLowerCase() + "), network "
                + networkProfile.name().toLowerCase() + " ("
                + concurrency() + " concurrent entity requests), completeness "
                + (requireComplete ? "require complete" : "keep partial results") + ".";
    }

    private void save() {
        if (!persist) return;
        PREFS.put("memoryProfile", memoryProfile.name());
        PREFS.put("networkProfile", networkProfile.name());
        PREFS.putInt("customMemoryMb", customMemoryMb);
        PREFS.putBoolean("requireComplete", requireComplete);
    }

    private static <E extends Enum<E>> E enumValue(
            Class<E> type, String value, E fallback) {
        try { return Enum.valueOf(type, value); }
        catch (RuntimeException ignored) { return fallback; }
    }

    private static int clampMemory(int value) {
        return Math.max(64, Math.min(8192, value));
    }
}
