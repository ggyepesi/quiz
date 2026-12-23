package domain.datasource.graph.constraint;

import java.util.List;

/** A period whose recorded start and end can each be uncertain or missing. */
public record GraphPeriod(Days start, Days end) {
    public static final GraphPeriod UNKNOWN = new GraphPeriod(null, null);
    public enum Overlap { CONFIRMED, DISJOINT, UNKNOWN }
    public record Days(long earliest, long latest) {}

    public static Days spanning(List<Days> values) {
        if (values.isEmpty()) return null;
        return new Days(values.stream().mapToLong(Days::earliest).min().orElseThrow(),
                values.stream().mapToLong(Days::latest).max().orElseThrow());
    }

    public static Overlap overlap(List<GraphPeriod> periods) {
        long earliestStart = Long.MIN_VALUE;
        long latestStart = Long.MIN_VALUE;
        long earliestEnd = Long.MAX_VALUE;
        long latestEnd = Long.MAX_VALUE;
        boolean complete = true;
        for (GraphPeriod period : periods) {
            if (period.start == null || period.end == null) complete = false;
            if (period.start != null) {
                earliestStart = Math.max(earliestStart, period.start.earliest);
                latestStart = Math.max(latestStart, period.start.latest);
            }
            if (period.end != null) {
                earliestEnd = Math.min(earliestEnd, period.end.earliest);
                latestEnd = Math.min(latestEnd, period.end.latest);
            }
        }
        if (earliestStart > latestEnd) return Overlap.DISJOINT;
        return complete && latestStart <= earliestEnd ? Overlap.CONFIRMED : Overlap.UNKNOWN;
    }
}
