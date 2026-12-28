package domain.datasource.wikidata;

import domain.datasource.EntityRef;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.acquisition.PopulationAcquisition;
import org.junit.jupiter.api.Test;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.query.core.WikidataAccess;

import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A capped ranked population combines two independent ranks and reserves approved members within the cap. */
class RankedCollectionPopulationTest {
    private static final String LEONARDO = "Q762";
    private static final String TAGORE = "Q7241";
    private static final String CZIGANY = "Q683135";
    private static final String CUTOFF = "Q90000001";

    @Test void thePopulationLimitIsDeclaredAsAnInteger() {
        var parameter = new RankedCollectionPopulation().parameters().stream()
                .filter(input -> input.key().equals("limit")).findFirst().orElseThrow();
        assertEquals(ParameterDescriptor.Kind.INTEGER, parameter.kind());
    }

    @Test void theTwoRanksRetainDifferentCandidatesAndReviewUsesOnePlace() {
        var works = Map.of(TAGORE, 9, CUTOFF, 8, LEONARDO, 4, CZIGANY, 1);
        var sitelinks = Map.of(LEONARDO, 30, TAGORE, 20, CUTOFF, 2, CZIGANY, 1);
        var primary = RankedCollectionPopulation.select(works, sitelinks, List.of(), 3);
        assertEquals(List.of(LEONARDO, TAGORE, CUTOFF), primary.members());
        var reviewed = RankedCollectionPopulation.select(works, sitelinks, List.of(TAGORE, CZIGANY, CZIGANY), 3);
        assertEquals(List.of(LEONARDO, TAGORE, CZIGANY), reviewed.members());
        assertEquals(1, reviewed.approvedBelowCutoff());
        assertFalse(reviewed.members().contains(CUTOFF));
    }

    @Test void acquisitionCountsDistinctWorksAcrossCollectionsAndRetainsEachCollectionSource() throws Exception {
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) {
                if (query.contains("wikibase:sitelinks")) {
                    assertTrue(query.contains("wdt:P106") && query.contains("wd:Q1028181") && query.contains("wd:Q5"));
                    assertTrue(query.contains("MINUS") && query.contains("wd:Q1010"));
                    return List.of(site("Q5", 0), site("Q6", 0), site("Q7", 0));
                }
                assertTrue(query.contains("SELECT DISTINCT ?collection ?creator ?work"));
                return List.of(holding("Q10", "Q5", "Q100"), holding("Q11", "Q5", "Q100"),
                        holding("Q10", "Q6", "Q200"), holding("Q11", "Q6", "Q201"),
                        holding("Q10", "Q7", "Q300"), holding("Q11", "Q1010", "Q500"));
            }
        }) {
            var population = new RankedCollectionPopulation().acquisition(recipe("1"));
            assertEquals(1, population.rankedLimit());
            var selected = population.query().execute(WikidataAccess.of(client, null).bind());
            var best = EntityRef.wikidata("Q6");
            assertEquals(List.of(best), selected.members());
            assertEquals(List.of("https://www.wikidata.org/wiki/Q10", "https://www.wikidata.org/wiki/Q11"),
                    selected.sources().get(best).stream().map(source -> source.url()).toList());
        }
    }

    @Test void unavailableRankingCannotPublishAnEmptyPopulation() throws Exception {
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) throws Exception {
                throw new HttpTimeoutException("sitelinks unavailable");
            }
        }) {
            var population = new RankedCollectionPopulation().acquisition(recipe("5"));
            var context = WikidataAccess.of(client, null).bind();
            assertThrows(PopulationAcquisition.Incomplete.class, () -> population.query().execute(context));
            var exceed = context.with(PopulationAcquisition.RequiredMembers.class,
                    new PopulationAcquisition.RequiredMembers(List.of("Q11", "Q12", "Q13", "Q14", "Q15", "Q16")));
            assertTrue(assertThrows(PopulationAcquisition.Incomplete.class,
                    () -> population.query().execute(exceed)).getMessage().contains("exceed"));
        }
    }

    @Test void aRankedCollectionTimeoutStopsAcquisitionBeforeReadingCreators() throws Exception {
        var recipe = new SourceRecipe("wikidata", RankedCollectionPopulation.ID, Map.of(
                "collectionSource", "Rank collections by work count", "maximumCollections", "10",
                "workTypes", "Q100", "collectionProperty", "P527",
                "memberProperty", "P106", "memberValues", "Q1028181", "limit", "3"));
        var preview = new CollectionCandidateDiscovery(recipe, 10);
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) throws Exception {
                assertEquals(preview.skeleton(), query);
                throw new HttpTimeoutException("collections timed out");
            }
        }) {
            var population = new RankedCollectionPopulation().acquisition(recipe);
            var failure = assertThrows(PopulationAcquisition.Incomplete.class,
                    () -> population.query().execute(WikidataAccess.of(client, null).bind()));
            assertTrue(failure.getMessage().contains("Could not rank collections by work count"));
            assertTrue(failure.getMessage().contains("collections timed out"));
        }
    }

    private static SourceRecipe recipe(String limit) {
        return new SourceRecipe("wikidata", RankedCollectionPopulation.ID, Map.of(
                "collectionSource", "Use selected collections", "collections", "Q10 Q11", "memberProperty", "P106", "memberValues", "Q1028181",
                "memberTypes", "Q5", "excludedMembers", "Q1010", "limit", limit));
    }

    private static WikidataBinding site(String qid, int sites) {
        return new WikidataBinding(Map.of("creator", qid, "sitelinks", Integer.toString(sites)));
    }

    private static WikidataBinding holding(String collection, String creator, String work) {
        return new WikidataBinding(Map.of("collection", collection, "creator", creator, "work", work));
    }
}
