package domain.datasource.wikidata;

import domain.datasource.api.SourceRecipe;
import org.junit.jupiter.api.Test;
import wikidata.WikidataBinding;
import wikidata.api.WikidataApiClient.ApiEntity;
import wikidata.WikidataSparqlClient;
import wikidata.query.WikidataQueryBuilder;
import wikidata.query.core.WikidataAccess;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CollectionCandidateDiscoveryTest {
    @Test void theHoldingsShortlistUsesTheWorkTypeBeforeReadingStatementCounts() {
        var recipe = new SourceRecipe("wikidata", "collection-holdings", Map.of(
                "workTypes", "Q1 Q2", "collectionProperty", "P527"));
        String query = new CollectionCandidateDiscovery(recipe, 10).skeleton();
        assertTrue(query.contains("VALUES ?workType { wd:Q1 wd:Q2 }"));
        assertTrue(query.contains("?work wdt:P527 ?collection"));
        assertTrue(query.contains("COUNT(DISTINCT ?work)"));
        assertTrue(query.contains("LIMIT 10"));
        assertFalse(query.contains("wikibase:statements"));
        assertTrue(WikidataQueryBuilder.statementCounts(List.of("Q10", "Q11")).contains("VALUES ?item { wd:Q10 wd:Q11 }"));
        assertTrue(query.contains("STRSTARTS(STR(?collection),"));
    }

    @Test void namedCollectionsKeepHoldingsAndStatementCountsAsSeparateEvidence() {
        var rows = List.of(new CollectionWorkRanking.CollectionCount("Q10", 90),
                new CollectionWorkRanking.CollectionCount("Q11", 50));
        var museum = new ApiEntity("Q10", "Museum", Map.of("P31", List.of("Q5")), false, Map.of(), List.of(),
                false, Map.of("P856", List.of("https://museum.example/", "mailto:hello@museum.example")),
                "", Map.of());
        var candidates = CollectionCandidateDiscovery.candidates(rows, Map.of("Q10", museum),
                Map.of("Q5", new ApiEntity("Q5", "Museum type", Map.of())), Map.of("Q10", 12L));
        assertEquals(List.of("Q10", "Q11"), candidates.stream().map(value -> value.collection().qid()).toList());
        assertEquals(90, candidates.getFirst().works());
        assertEquals(12L, candidates.getFirst().statements());
        assertEquals(List.of(new CollectionCandidateDiscovery.Item("Q5", "Museum type")), candidates.getFirst().types());
        assertEquals(List.of("https://museum.example/"), candidates.getFirst().websites());
        assertNull(candidates.getLast().statements());
    }

    @Test void namedCollectionsIgnoreUnknownValuesAndKeepTheSourceOrder() throws Exception {
        try (var source = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) {
                return List.of(row("http://www.wikidata.org/entity/Q10", "90"),
                        row("http://www.wikidata.org/entity/Q11", "50"),
                        row("http://www.wikidata.org/.well-known/genid/other", "30"));
            }
        }) {
            var ranking = new CollectionWorkRanking(List.of("Q3305213"), "P195", 3);
            var expected = List.of(new CollectionWorkRanking.CollectionCount("Q10", 90),
                    new CollectionWorkRanking.CollectionCount("Q11", 50));
            assertEquals(expected, ranking.execute(WikidataAccess.of(source, null).bind()));
        }
    }

    private static WikidataBinding row(String id, String works) {
        return new WikidataBinding(Map.of("collection", id, "works", works));
    }
}
