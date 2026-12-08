package domain.datasource.wikipedia;

import domain.datasource.wikipedia.WikipediaCategoryMatchQuery.Outcome;
import domain.datasource.wikipedia.WikipediaCategoryMatchQuery.Target;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;
import wikidata.api.WikidataApiClient;
import wikidata.api.WikidataApiClient.ApiEntity;
import wikidata.api.WikidataApiClient.ApiEntity.ApiClaimValue;
import wikidata.explore.wikiproject.WikiProjectArticle;
import wikidata.explore.wikiproject.WikiProjectCategoryReader;
import wikidata.explore.wikiproject.WikiProjectMediaWikiClient;
import wikidata.query.core.WikidataAccess;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikipediaCategoryMatchQueryTest {
    @Test void categoryArticlesJoinBothLoadedClassesAndExposeOtherVersions() throws Exception {
        var dominica = instance("Q784", "Dominica", "Country");
        var california = instance("Q99", "California", "USState");
        var decoy = instance("Q16", "Dominica", "Country");
        var requests = new ArrayList<String>();
        var reader = new WikiProjectCategoryReader(new WikiProjectMediaWikiClient("test", 0) {
            @Override public String getOnce(String query) {
                requests.add(query);
                return requests.size() == 1 ? """
                        {"continue":{"gcmcontinue":"page|2"},"query":{"pages":[
                        {"pageid":11,"title":"Flag of California","pageprops":{"wikibase_item":"Q330517"}},
                        {"pageid":12,"title":"Flag of Dominica","pageprops":{"wikibase_item":"Q179383"}}]}}
                        """ : """
                        {"query":{"pages":[
                        {"pageid":13,"title":"Flag of an unmodeled place","pageprops":{"wikibase_item":"Q8"}},
                        {"pageid":14,"title":"An article without an item"}]}}
                        """;
            }
        });
        var query = new WikipediaCategoryMatchQuery("Flags displaying animals", "P163", "P41", List.of(
                new Target(dominica, "Q784", List.of("Flag of Dominica.svg")),
                new Target(california, "Q99", List.of("Flag of California.svg")),
                new Target(decoy, "Q16", List.of("Flag of Canada.svg"))),
                new WikipediaCategoryPopulationOperation(() -> reader));
        var api = new WikidataApiClient("test") {
            @Override public Map<String, ApiEntity> getEntities(List<String> qids, List<String> properties, BatchLog log) {
                assertEquals(List.of("Q784", "Q99", "Q16"), qids);
                assertEquals(List.of("P163", "P41"), properties);
                return Map.of("Q784", entity("Q784", "Q179383", "Flag of Dominica.svg", "Flag of Dominica (1981–1988).svg"),
                        "Q99", entity("Q99", "Q330517", "Flag_of_California.svg"),
                        "Q16", entity("Q16", "Q17479", "Flag of Canada.svg"));
            }
        };

        var result = query.execute(WikidataAccess.of(null, api).bind());

        assertEquals(2, requests.size());
        assertTrue(requests.getLast().contains("gcmcontinue=page%7C2"));
        assertEquals(List.of(Outcome.UNMATCHED, Outcome.UNMATCHED, Outcome.MATCHED, Outcome.REVIEW),
                result.stream().map(WikipediaCategoryMatchQuery.Match::outcome).toList());
        assertSame(california, result.get(2).candidates().getFirst().target().instance());
        var candidate = result.get(3).candidates().getFirst();
        assertSame(dominica, candidate.target().instance());
        assertEquals(List.of("Flag of Dominica.svg", "Flag of Dominica (1981–1988).svg"), candidate.recordedFiles());
        assertEquals("https://en.wikipedia.org/wiki/Flag_of_Dominica", result.get(3).article().wikipediaUrl());
        assertEquals("Dominica", decoy.getDisplayName());
    }

    @Test void conflictingIdentityOrDifferentDisplayedFileRequiresReview() {
        var article = new WikiProjectArticle("Source article", "", 1, "Category:Example");
        article.qid("Q7");
        var first = new Target(instance("Q1", "First", "Item"), "Q1", List.of("Old.svg"));
        var second = new Target(instance("Q2", "Second", "Item"), "Q2", List.of("Other.svg"));
        Map<String, ApiEntity> facts = Map.of("Q1", entity("Q1", "Q7", "Current.svg"),
                "Q2", entity("Q2", "Q7", "Other.svg"));
        var version = WikipediaCategoryMatchQuery.match(List.of(article), List.of(first), facts, "P163", "P41").getFirst();
        assertEquals(Outcome.REVIEW, version.outcome());
        assertEquals(List.of("Current.svg"), version.candidates().getFirst().recordedFiles());
        var identity = WikipediaCategoryMatchQuery.match(List.of(article), List.of(first, second), facts, "P163", "P41").getFirst();
        assertEquals(Outcome.REVIEW, identity.outcome());
        assertEquals(2, identity.candidates().size());
    }

    private static WikidataDynamicObject instance(String qid, String label, String type) {
        var value = new WikidataDynamicObject(qid, label);
        value.type(type);
        return value;
    }

    private static ApiEntity entity(String qid, String article, String current, String... otherVersions) {
        var claims = new ArrayList<ApiClaimValue>();
        claims.add(new ApiClaimValue(current, Map.of(), "preferred"));
        for (String file : otherVersions) claims.add(new ApiClaimValue(file, Map.of(), "normal"));
        return new ApiEntity(qid, "", Map.of("P163", List.of(article)), false, Map.of(), List.of(), false,
                Map.of("P41", List.of(current)), "", Map.of("P41", claims));
    }
}
