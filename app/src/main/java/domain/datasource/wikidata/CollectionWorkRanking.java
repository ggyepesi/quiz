package domain.datasource.wikidata;

import wikidata.WikidataIds;
import wikidata.query.WikidataQueryBuilder;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.Query;
import work.QueryContext;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The collection selection used by the holdings preview and ranked creator acquisition. */
record CollectionWorkRanking(List<String> workTypes, String collectionProperty, int limit)
        implements Query<List<CollectionWorkRanking.CollectionCount>> {
    static final int MAX_LIMIT = 400;
    static final String TITLE = "Rank collections by work count";

    record CollectionCount(String qid, long works) { }

    CollectionWorkRanking {
        workTypes = List.copyOf(workTypes);
        requireLimit(limit);
    }

    static int requireLimit(int limit) {
        if (limit < 1 || limit > MAX_LIMIT) throw invalidLimit();
        return limit;
    }

    static IllegalArgumentException invalidLimit() {
        return new IllegalArgumentException("Choose a maximum of 1 to " + MAX_LIMIT + " collections.");
    }

    @Override public String purpose() { return TITLE; }

    @Override public String queryType() { return "Wikidata"; }

    @Override public String skeleton() {
        return WikidataQueryBuilder.collectionsByWorkCount(workTypes, collectionProperty, limit);
    }

    @Override public Map<String, String> parameters() {
        return Map.of("Work types", String.join(", ", workTypes),
                "Collection property", collectionProperty, "Maximum collections", Integer.toString(limit));
    }

    @Override public List<CollectionCount> execute(QueryContext context) throws Exception {
        String query = skeleton();
        return context.step(purpose(), queryType(), query, parameters(), step -> {
            var counts = new LinkedHashMap<String, CollectionCount>();
            for (var row : WikidataAccess.sparql(context, Datasource.WIKIDATA).query(query)) {
                String qid = row.qid("collection");
                if (!WikidataIds.isQid(qid)) continue;
                long works = Long.parseLong(row.value("works"));
                if (works > 0) counts.putIfAbsent(qid, new CollectionCount(qid, works));
            }
            step.summary(counts.size() + " collections selected.");
            return List.copyOf(counts.values());
        });
    }

    @Override public int rowCount(List<CollectionCount> rows) { return rows.size(); }
}
