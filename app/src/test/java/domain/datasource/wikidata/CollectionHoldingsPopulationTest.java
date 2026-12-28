package domain.datasource.wikidata;

import domain.datasource.EntityRef;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.acquisition.PopulationAcquisition;
import org.junit.jupiter.api.Test;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.query.core.WikidataAccess;

import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Admission counts named collections, even when acquisition had to split a batch. */
class CollectionHoldingsPopulationTest {
    @Test void severalWorksInOneCollectionCountOnceAndEvidenceKeepsTheirCounts() throws Exception {
        var requests = new ConcurrentLinkedQueue<String>();
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) throws Exception {
                requests.add(query);
                assertTrue(query.contains("COUNT(DISTINCT ?work)"), query);
                assertTrue(query.contains("wdt:P170") && query.contains("wdt:P195"), query);
                if (query.contains("wd:Q811 wd:Q812")) throw new HttpTimeoutException("split the two collections");
                if (query.contains("wd:Q811")) {
                    var duplicate = row("Q811", "Q21", 8);
                    return List.of(row("Q811", "Q20", 20), duplicate, duplicate, row("Q811", "unknown", 1));
                }
                return List.of(row("Q812", "Q21", 3));
            }
        }) {
            var query = new CollectionHoldingsPopulation().acquisition(recipe("2")).query();
            var acquired = query.execute(WikidataAccess.of(client, null).bind());
            var selected = EntityRef.wikidata("Q21");
            assertEquals(List.of(selected), acquired.members());
            assertEquals(List.of("Q811 · 8 works", "Q812 · 3 works"), acquired.sources().get(selected).stream()
                    .map(source -> source.label()).toList());
            assertEquals(List.of("https://www.wikidata.org/wiki/Q811", "https://www.wikidata.org/wiki/Q812"),
                    acquired.sources().get(selected).stream().map(source -> source.url()).toList());
            assertEquals(3, requests.size());
        }
    }

    @Test void oneUnavailableCollectionCannotMasqueradeAsEmptyAdmission() throws Exception {
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) throws Exception {
                if (query.contains("wd:Q812")) throw new HttpTimeoutException("unavailable collection");
                return List.of(row("Q811", "Q20", 1));
            }
        }) {
            var query = new CollectionHoldingsPopulation().acquisition(recipe("1")).query();
            var error = assertThrows(PopulationAcquisition.Incomplete.class,
                    () -> query.execute(WikidataAccess.of(client, null).bind()));
            assertTrue(error.getMessage().contains("Q812"));
        }
    }

    private static SourceRecipe recipe(String minimum) {
        return new SourceRecipe("wikidata", CollectionHoldingsPopulation.ID,
                Map.of("collections", "Q811 Q812 Q811", "minimumCollections", minimum));
    }

    private static WikidataBinding row(String collection, String creator, int works) {
        return new WikidataBinding(Map.of("collection", collection, "creator", creator,
                "works", Integer.toString(works)));
    }
}
