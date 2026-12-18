package domain.datasource.discovery.ui;

import domain.datasource.wikipedia.WikipediaCategoryMatchQuery.Candidate;
import domain.datasource.wikipedia.WikipediaCategoryMatchQuery.Match;
import domain.datasource.wikipedia.WikipediaCategoryMatchQuery.Outcome;
import domain.datasource.wikipedia.WikipediaCategoryMatchQuery.Target;
import domain.runtime.WikidataDynamicObject;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import org.junit.jupiter.api.Test;
import wikidata.explore.wikiproject.WikiProjectArticle;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class WikipediaCategoryMatchPanelTest {
    @Test void theReviewCardKeepsTheLoadedInstanceAndLinksEachImageVersion() {
        var dominica = new WikidataDynamicObject("Q784", "Dominica");
        dominica.type("Country");
        var article = new WikiProjectArticle("Flag of Dominica", "", 42, "Category:Flags displaying animals");
        var candidate = new Candidate(new Target(dominica, "Q784", List.of("Current.svg")),
                List.of("Current.svg", "Previous.svg"));
        var match = new Match(article, List.of(candidate), Outcome.REVIEW, "Several image versions.");

        var fields = FieldSet.of(WikipediaCategoryMatchPanel.card(match));
        assertSame(dominica, ((List<?>) fields.read("Loaded instances")).getFirst());
        assertEquals(List.of(article.wikipediaUrl()), ((LinkedTextSequence) fields.read("Wikipedia article")).urls());
        assertEquals(List.of("https://commons.wikimedia.org/wiki/Special:FilePath/Current.svg",
                        "https://commons.wikimedia.org/wiki/Special:FilePath/Previous.svg"),
                ((List<?>) fields.read("Images recorded in Wikidata")).stream()
                        .map(LinkedTextSequence.class::cast).flatMap(sequence -> sequence.urls().stream()).toList());
        assertEquals("Several image versions.", fields.read("Finding"));
    }
}
