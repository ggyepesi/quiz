package domain.config;

import java.util.List;

/** A per-parent limit through this inclusive position in the ranked parent population.
 *  The first band starts at rank one and each following band starts after its predecessor.
 *  Eligible related items in this mode are ranked by descending Wikidata sitelinks. */
public record ParentRankLimit(int throughRank, int limit) {
    public ParentRankLimit {
        if (throughRank < 1 || limit < 1) {
            throw new IllegalArgumentException("The last rank and the limit must be positive.");
        }
    }

    public static int limitAt(List<ParentRankLimit> bands, int rank) {
        for (var band : bands) {
            if (rank <= band.throughRank()) return band.limit();
        }
        throw new IllegalArgumentException("No related-item limit configured for parent rank " + rank);
    }
}
