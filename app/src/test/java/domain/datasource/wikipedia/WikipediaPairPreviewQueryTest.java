package domain.datasource.wikipedia;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.wikipedia.WikipediaPairPreviewQuery.Outcome;
import domain.DomainModel;
import domain.enrichment.WikimediaEntityLookup.Claim;
import domain.enrichment.WikimediaEntityLookup.EntityRecord;
import domain.enrichment.WikimediaEntityLookup.TypedValue;
import domain.runtime.WikidataDynamicObject;
import domain.transform.EditableGroup;
import objectview.Viewable;
import objectview.field.FieldSchema;
import objectview.viewconfig.DomainGroupRoot;
import org.junit.jupiter.api.Test;
import wikipedia.WikipediaArticleClient;
import work.QueryContext;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikipediaPairPreviewQueryTest {
    @Test void comparesAuthoredRowsWithSavedGroupsAndKeepsLoadedCardIdentities() throws Exception {
        var a = character("Q1", "A");
        var b = character("Q2", "B");
        var c = character("Q3", "C");
        var alternate = character("Q3", "Other C");
        alternate.type("OtherCharacter");
        List<Viewable> loaded = List.of(a, b, c);

        var root = new EditableGroup("All Character");
        var savedPair = new EditableGroup("A and B");
        savedPair.setKeyRef(new WikidataDynamicObject("Q10", "A and B"));
        var savedA = character("Q1", "A");
        var savedB = character("Q2", "B");
        var savedC = character("Q3", "C");
        savedPair.replaceMembers(List.of(savedA, savedB));
        root.addGroup(savedPair);
        var widerGroup = new EditableGroup("A and B and C");
        widerGroup.replaceMembers(List.of(savedA, savedB, savedC));
        root.addGroup(widerGroup);
        var saved = new DomainModel() {
            @Override public List<String> types() { return List.of("Character"); }
            @Override public FieldSchema fieldSchema(String type) { return null; }
            @Override public List<Viewable> instances() { return List.of(savedA, savedB, savedC); }
            @Override public Class<? extends Viewable> universe() { return Viewable.class; }

            @Override public List<DomainGroupRoot> groupRootBindings() {
                return List.of(new DomainGroupRoot("Character", root));
            }
        };
        String html = """
                <div class="mw-parser-output"><ul>
                <li><a href="/wiki/A_and_B">A and B</a> (<a href="/wiki/Greek_mythology">Greek</a>)</li>
                <li><a href="/wiki/A">A</a> and <a href="/wiki/C">C</a> (<a href="/wiki/Greek_mythology">Greek</a>)</li>
                <li><a href="/wiki/C">C</a> and <a href="/wiki/A">A</a> (<a href="/wiki/Greek_mythology">Greek</a>)</li>
                <li><a href="/wiki/A">A</a> or <a href="/wiki/B">B</a> with <a href="/wiki/C">C</a> (<a href="/wiki/Greek_mythology">Greek</a>)</li>
                <li><a href="/wiki/B">B</a> and <a href="/wiki/Unloaded">Unloaded</a> (<a href="/wiki/Greek_mythology">Greek</a>)</li>
                <li>A and <a href="/wiki/C_index">C</a> (<a href="/wiki/Greek_mythology">Greek</a>)</li>
                <li><a href="/wiki/A">A</a> and <a href="/wiki/B">B</a> (<a href="/wiki/Norse_mythology">Norse</a>)</li>
                </ul></div>""";
        var json = new ObjectMapper().writeValueAsString(Map.of("parse",
                Map.of("title", "List of pairs", "pageid", 1, "revid", 42, "text", html)));
        var article = new WikipediaArticleClient(uri -> json).structuredByTitle("List of pairs")
                .execute(new QueryContext()).article().structuredArticle();
        var titles = Map.of("A and B", "Q10", "A", "Q1", "B", "Q2", "C", "Q3", "Unloaded", "Q4", "C index", "Q90");
        var parts = List.of("Q2", "Q3").stream().map(qid -> new Claim("P527", "normal",
                new TypedValue("wikibase-item", Map.of("id", qid)), Map.of())).toList();
        var index = new EntityRecord("Q90", "C", "Several figures with the same name", List.of(), Map.of(),
                Map.of("P527", parts));
        var records = Map.of(index.qid(), index);

        var result = WikipediaPairPreviewQuery.compare(article, List.of("Greek mythology"),
                "Character", loaded, saved, titles, records);

        assertEquals(List.of(Outcome.SAVED, Outcome.MISSING, Outcome.DUPLICATE,
                        Outcome.REVIEW, Outcome.REVIEW, Outcome.REVIEW),
                result.pairs().stream().map(WikipediaPairPreviewQuery.Pair::outcome).toList());
        assertEquals("https://en.wikipedia.org/wiki/Special:PermanentLink/42", result.sourceUrl());
        assertEquals("A and C", result.pairs().get(1).caption());
        assertSame(a, result.pairs().get(1).members().getFirst());
        assertSame(c, result.pairs().get(1).members().getLast());
        assertTrue(result.pairs().get(0).members().stream().anyMatch(card -> card == b));
        assertEquals(List.of(a, b, c), result.pairs().get(3).members());
        assertEquals(List.of(b), result.pairs().get(4).members());
        assertTrue(result.pairs().get(4).explanation().contains("Unloaded"));
        assertEquals(List.of(b, c), result.pairs().get(5).members());

        var ambiguous = WikipediaPairPreviewQuery.compare(article, List.of("Greek mythology"),
                "Character", List.of(a, b, c, alternate), saved, titles, records);
        assertEquals(Outcome.REVIEW, ambiguous.pairs().get(1).outcome());
        assertTrue(ambiguous.pairs().get(1).members().contains(alternate));
        assertEquals(List.of(savedA, savedB), List.copyOf(savedPair.getMembers()));
    }

    @Test void acceptsEnglishWikipediaArticleUrlsAndOrdinaryTitles() {
        assertEquals("List of mythological pairs", new WikipediaPairPreviewQuery.Selection(
                "https://en.wikipedia.org/wiki/List_of_mythological_pairs", List.of()).title());
        assertEquals("List of pairs", new WikipediaPairPreviewQuery.Selection(" List of pairs ", List.of()).title());
        assertThrows(IllegalArgumentException.class, () -> new WikipediaPairPreviewQuery.Selection(
                "https://example.com/wiki/List_of_pairs", List.of()));
    }

    private static WikidataDynamicObject character(String qid, String label) {
        var value = new WikidataDynamicObject(qid, label);
        value.type("Character");
        return value;
    }
}
