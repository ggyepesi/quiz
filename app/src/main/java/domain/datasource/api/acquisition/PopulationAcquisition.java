package domain.datasource.api.acquisition;

import work.Query;

import java.util.List;

/** One prepared, bounded population read supplied by a datasource operation. */
public record PopulationAcquisition(
        String namespace,
        String displayName,
        Query<AcquiredPopulation> query,
        int rankedLimit) {

    public PopulationAcquisition(String namespace, String displayName, Query<AcquiredPopulation> query) {
        this(namespace, displayName, query, 0);
    }

    /** Explicitly accepted identities that a ranked population must keep within its limit. */
    public record RequiredMembers(List<String> identities) {
        public RequiredMembers { identities = List.copyOf(identities); }
    }

    public boolean ranked() { return rankedLimit > 0; }

    public PopulationAcquisition {
        namespace = required(namespace, "Population namespace is required");
        displayName = required(displayName, "Population display name is required");
        if (query == null) throw new IllegalArgumentException("Population query is required");
    }

    /** The source could not establish the complete candidate set. */
    public static final class Incomplete extends Exception {
        public Incomplete(String message) { super(message); }
        public Incomplete(String message, Throwable cause) { super(message, cause); }
    }

    private static String required(String value, String message) {
        String clean = value == null ? "" : value.trim();
        if (clean.isBlank()) throw new IllegalArgumentException(message);
        return clean;
    }
}
