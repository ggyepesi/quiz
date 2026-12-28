package domain.datasource.wikidata;

import domain.datasource.api.SourceRecipe;
import wikidata.api.WikidataApiClient;
import wikidata.api.WikidataApiClient.ApiEntity;
import wikidata.explore.query.logical.StepGenerationLog;
import wikidata.query.WikidataQueryBuilder;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.Query;
import work.QueryContext;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only evidence for choosing collections, independently of any saved creator population. */
public record CollectionCandidateDiscovery(SourceRecipe holdings, int limit)
        implements Query<List<CollectionCandidateDiscovery.Candidate>> {
    public static final int DEFAULT_LIMIT = 200;
    public static final int MAX_LIMIT = CollectionWorkRanking.MAX_LIMIT;

    public record Item(String qid, String label) { }
    public record Candidate(Item collection, long works, Long statements, List<Item> types, List<String> websites) { }
    public CollectionCandidateDiscovery {
        ranking(holdings, limit);
    }

    @Override public String purpose() { return "Find museums and collections by recorded holdings"; }
    @Override public String queryType() { return "Wikidata"; }
    @Override public String skeleton() {
        return ranking(holdings, limit).skeleton();
    }
    @Override public Map<String, String> parameters() {
        return ranking(holdings, limit).parameters();
    }

    @Override public List<Candidate> execute(QueryContext context) throws Exception {
        var rows = ranking(holdings, limit).execute(context);
        var ids = rows.stream().map(CollectionWorkRanking.CollectionCount::qid).toList();
        if (ids.isEmpty()) return List.of();
        var api = WikidataAccess.of(context).api();
        var items = entities(context, api, "Read collection names, types and websites", ids, List.of("P31", "P856"));
        var typeIds = items.values().stream().flatMap(entity -> entity.entityQids("P31").stream()).distinct().toList();
        var types = entities(context, api, "Read labels for collection types", typeIds, List.of());
        return candidates(rows, items, types, statementCounts(context, ids));
    }

    private static CollectionWorkRanking ranking(SourceRecipe recipe, int limit) {
        return new CollectionWorkRanking(CollectionHoldingsPopulation.workTypes(recipe),
                CollectionHoldingsPopulation.collectionProperty(recipe), limit);
    }

    @Override public int rowCount(List<Candidate> candidates) { return candidates.size(); }

    static Map<String, ApiEntity> entities(QueryContext context, WikidataApiClient api,
            String title, List<String> ids, List<String> properties) throws Exception {
        if (ids.isEmpty()) return Map.of();
        return context.step(title, "Wikidata API", null, Map.of("Items", Integer.toString(ids.size())),
                step -> api.getEntities(ids, properties, StepGenerationLog.of(context, step).batchSink()));
    }

    static List<Candidate> candidates(List<CollectionWorkRanking.CollectionCount> rows, Map<String, ApiEntity> entities,
                                      Map<String, ApiEntity> types, Map<String, Long> statementCounts) {
        return rows.stream().map(row -> {
            String qid = row.qid();
            var entity = entities.get(qid);
            var itemTypes = entity == null ? List.<Item>of() : entity.entityQids("P31").stream()
                    .distinct().map(type -> new Item(type, label(type, types.get(type)))).toList();
            var websites = entity == null ? List.<String>of()
                    : entity.values("P856").stream().filter(CollectionCandidateDiscovery::webLink).distinct().toList();
            return new Candidate(new Item(qid, label(qid, entity)), row.works(),
                    statementCounts.get(qid), itemTypes, websites);
        }).toList();
    }

    static Map<String, Long> statementCounts(QueryContext context, List<String> qids) throws Exception {
        if (qids.isEmpty()) return Map.of();
        String query = WikidataQueryBuilder.statementCounts(qids);
        var rows = context.step("Read Wikidata statement counts", "Wikidata", query,
                Map.of("Items", Integer.toString(qids.size())),
                step -> WikidataAccess.sparql(context, Datasource.WIKIDATA).query(query));
        var counts = new LinkedHashMap<String, Long>();
        for (var row : rows) counts.put(row.qid("item"), Long.parseLong(row.value("statements")));
        return counts;
    }

    static String label(String qid, ApiEntity entity) {
        return entity == null || entity.label() == null || entity.label().isBlank() ? qid : entity.label();
    }

    private static boolean webLink(String url) {
        try {
            URI uri = URI.create(url);
            return uri.getHost() != null
                    && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
