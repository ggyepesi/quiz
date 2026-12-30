package domain.datasource.wikipedia.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.LinkedExample;
import domain.enrichment.WikimediaEntityLookup;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;
import wikidata.api.FactDemand;
import wikidata.api.WikidataApiClient;
import wikipedia.WikipediaArticleClient;
import work.QueryContext;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class WikipediaMembershipSuggestionTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void aSuggestionUsesVerifiedEvidenceAndTheOrdinarySamplePreview() throws Exception {
        var card = new WikidataDynamicObject("Q683135", "Dezső Czigány");
        card.enwikiTitle("Dezső Czigány");
        var articleReads = new AtomicInteger();
        var articles = new WikipediaArticleClient(uri -> {
            articleReads.incrementAndGet();
            return JSON.writeValueAsString(Map.of("parse", Map.of(
                    "title", "Dezső Czigány", "revid", 1366071714,
                    "text", "<p>He was one of <a href='/wiki/The_Eight_(Nyolcak)'>The Eight</a>.</p>")));
        });
        var ids = Map.of("Dezső Czigány", "Q683135", "The Eight (Nyolcak)", "Q652003");
        var titles = new WikimediaEntityLookup(uri -> {
            var pages = List.of(argument(uri, "titles").split("\\|")).stream()
                    .map(title -> Map.of("title", title, "pageprops", Map.of("wikibase_item", ids.get(title))))
                    .toList();
            return JSON.writeValueAsString(Map.of("query", Map.of("pages", pages)));
        });
        var items = Map.of(
                "Q652003", new WikidataApiClient.ApiEntity("Q652003", "The Eight", Map.of("P31", List.of("Q4502119")),
                        false, Map.of(), List.of(), false, Map.of(), "The Eight (painters)", Map.of()),
                "Q4502119", new WikidataApiClient.ApiEntity("Q4502119", "Art group", Map.of()));
        var api = new WikidataApiClient("suggestion fixture") {
            @Override public PartialEntities getEntitiesBestEffort(List<String> qids, List<String> claims,
                    Collection<FactDemand.EntityMetadata> metadata, BatchLog log) {
                return new PartialEntities(qids.stream().collect(Collectors.toMap(id -> id, items::get)), 0);
            }
        };
        var discovery = new WikipediaMembershipDiscovery(articles, titles, uri -> {
            throw new AssertionError("The preview should reuse the sampled article.");
        });
        var context = new QueryContext().with(WikidataApiClient.class, api);
        var calls = new AtomicInteger();

        var assistant = new WikipediaMembershipSuggestion(discovery);
        var question = assertInstanceOf(WikipediaMembershipSuggestion.Clarification.class,
                assistant.suggest(List.of(card), "Find groups", List.of(), WikipediaMembershipSuggestion.Provider.CLAUDE,
                        "test-model", (model, input) -> {
                            calls.incrementAndGet();
                            assertFalse(input.has("clarifications"));
                            return new WikipediaMembershipSuggestion.Answer("test-model", JSON.readTree("""
                                    {"phrases":[],"group_type":"","examples":[],
                                     "clarification_question":"Do you mean artist groups?"}
                                    """));
                        }).execute(context));
        assertEquals("Do you mean artist groups?", question.question());

        var suggestion = assertInstanceOf(WikipediaMembershipSuggestion.Suggestion.class, assistant.suggest(List.of(card),
                "Find groups", List.of(new WikipediaMembershipSuggestion.Exchange(question.question(), "Yes, artist groups.")),
                WikipediaMembershipSuggestion.Provider.CLAUDE, "test-model", (model, input) -> {
                    calls.incrementAndGet();
                    assertEquals("test-model", model);
                    assertEquals("Find groups", input.path("goal").asText());
                    assertEquals(question.question(), input.at("/clarifications/0/question").asText());
                    assertEquals("Yes, artist groups.", input.at("/clarifications/0/reply").asText());
                    assertEquals("Art group", input.at("/examples/0/directTypes/Q4502119").asText());
                    assertEquals("He was one of The Eight.", input.at("/examples/0/sentence").asText());
                    return new WikipediaMembershipSuggestion.Answer("fallback-model",
                            JSON.readTree("""
                                    {"phrases":["one of"],"group_type":"Q4502119","examples":[0],"clarification_question":""}
                                    """));
                }).execute(context));

        assertEquals(WikipediaMembershipSuggestion.Provider.CLAUDE, suggestion.provider());
        assertEquals("fallback-model", suggestion.model(), "the suggestion names the model that answered");

        assertEquals("Art group", suggestion.typeLabel());
        assertEquals(List.of("one of"), suggestion.settings().phrases());
        assertTrue(suggestion.dropped().isEmpty());
        assertEquals("1366071714", suggestion.evidence().getFirst().document().revision());
        assertNull(card.wikipediaArticle());
        assertEquals(List.of("Q652003"), discovery.groups(List.of(card), suggestion.settings()).execute(context)
                .groups().stream().map(WikipediaMembershipDiscovery.Group::qid).toList());
        assertEquals(1, articleReads.get());
        assertEquals(2, calls.get(), "sample Preview uses Discovery without asking the provider again");
    }

    @Test void inventedTypesPhrasesAndCitationsCannotBecomeSettings() throws Exception {
        var source = new SourceDocument("Wikipedia (English)", "Example Artist", "Example Artist",
                "https://en.wikipedia.org/wiki/Example_Artist", "23", null, "2026-12-29T00:00:00Z");
        var examples = List.of(new LinkedExample("the Example Circle", "Q2", "The painter was one of ",
                EvidenceFragment.excerpt(source, "Introduction", "The painter was one of the Example Circle."),
                Map.of("Q3", "Artist group")));
        for (var entry : Map.of(
                "{\"phrases\":[\"one of\"],\"group_type\":\"Q9\",\"examples\":[0]}", "Discovery requires direct type Q9",
                "{\"phrases\":[\"founder of\"],\"group_type\":\"Q3\",\"examples\":[0]}", "[founder of]",
                "{\"phrases\":[\"one of\"],\"group_type\":\"Q3\",\"examples\":[1]}", "Citation 1 identifies no sample link")
                .entrySet()) {
            var answer = JSON.readTree(entry.getKey());
            var problem = assertThrows(IOException.class,
                    () -> WikipediaMembershipSuggestion.validate(
                            WikipediaMembershipSuggestion.Provider.OPENAI, "test-model", answer, examples));
            assertTrue(problem.getMessage().contains("No suggested phrase had a valid citation."));
            assertTrue(problem.getMessage().contains(entry.getValue()), problem.getMessage());
        }
        var rejected = JSON.readTree("{\"phrases\":[\"founder of\"],\"group_type\":\"Q9\",\"examples\":[0]}");
        var logged = WikipediaMembershipSuggestion.proposalDetails(rejected, examples);
        assertTrue(logged.contains("Proposed phrases: [\"founder of\"]"));
        assertTrue(logged.contains("Proposed group type: Q9"));
        assertTrue(logged.contains("Citation 0 links to the Example Circle"));
    }

    @Test void aRelatedPersonIsDroppedAndTheSupportedGroupSuggestionRemains() throws Exception {
        var source = new SourceDocument("Wikipedia (English)", "Dezső Czigány", "Dezső Czigány",
                "https://en.wikipedia.org/wiki/Dezső_Czigány", "1366071714", null, "2026-12-30T00:00:00Z");
        var group = new LinkedExample("The Eight", "Q652003", "He was one of ",
                EvidenceFragment.excerpt(source, "Introduction", "He was one of The Eight."), Map.of("Q4502119", "art group"));
        var poet = new LinkedExample("Endre Ady", "Q211392", "They were part of an art scene associated with ",
                EvidenceFragment.excerpt(source, "Introduction", "They were part of an art scene associated with Endre Ady."),
                Map.of("Q5", "human"));
        var answer = JSON.readTree("""
                {"phrases":["He was one of","They were part of"],"group_type":"Q4502119","examples":[0,1,99]}
                """);
        var examples = List.of(group, poet);
        var suggestion = WikipediaMembershipSuggestion.validate(
                WikipediaMembershipSuggestion.Provider.OPENAI, "test-model", answer, examples);
        assertEquals(List.of("He was one of"), suggestion.settings().phrases());
        assertEquals("Q4502119", suggestion.settings().groupType());
        assertEquals(List.of(group.evidence()), suggestion.evidence());
        assertEquals(3, suggestion.dropped().size());
        var problem = suggestion.dropped().getFirst();
        assertTrue(problem.contains("Citation 1 points to Endre Ady (Q211392)"));
        assertTrue(problem.contains("art group (Q4502119)"));
        assertTrue(problem.contains("human (Q5)"));
        assertTrue(problem.contains("does not immediately follow any proposed phrase"));
        assertTrue(problem.contains("Wikipedia introduction for “Dezső Czigány”"));
        assertTrue(problem.contains("oldid=1366071714"));
        assertTrue(problem.contains(poet.evidence().excerpt()));
        assertEquals("Citation 99 identifies no sample link.", suggestion.dropped().get(1));
        assertEquals("Phrase “They were part of” does not immediately precede any valid cited link.", suggestion.dropped().get(2));
        var log = WikipediaMembershipSuggestion.proposalDetails(answer, examples);
        assertTrue(log.contains("Citation 1 links to Endre Ady (Q211392). Direct types: human (Q5)"));
        assertTrue(log.contains(poet.evidence().excerpt()));
    }

    private static String argument(URI uri, String name) {
        for (String part : uri.getRawQuery().split("&")) {
            if (part.startsWith(name + "=")) {
                return URLDecoder.decode(part.substring(name.length() + 1), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError(name);
    }
}
