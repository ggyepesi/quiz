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

        var suggestion = new WikipediaMembershipSuggestion(discovery).suggest(List.of(card),
                "Find artist groups", WikipediaMembershipSuggestion.Provider.CLAUDE, "test-model", (model, input) -> {
                    calls.incrementAndGet();
                    assertEquals("test-model", model);
                    assertEquals("Find artist groups", input.path("goal").asText());
                    assertEquals("Art group", input.at("/examples/0/directTypes/Q4502119").asText());
                    assertEquals("He was one of The Eight.", input.at("/examples/0/sentence").asText());
                    return new WikipediaMembershipSuggestion.Answer("fallback-model",
                            JSON.readTree("{\"phrases\":[\"one of\"],\"group_type\":\"Q4502119\",\"examples\":[0]}"));
                }).execute(context);

        assertEquals(WikipediaMembershipSuggestion.Provider.CLAUDE, suggestion.provider());
        assertEquals("fallback-model", suggestion.model(), "the suggestion names the model that answered");

        assertEquals("Art group", suggestion.typeLabel());
        assertEquals(List.of("one of"), suggestion.settings().phrases());
        assertEquals("1366071714", suggestion.evidence().getFirst().document().revision());
        assertNull(card.wikipediaArticle());
        assertEquals(List.of("Q652003"), discovery.groups(List.of(card), suggestion.settings()).execute(context)
                .groups().stream().map(WikipediaMembershipDiscovery.Group::qid).toList());
        assertEquals(1, articleReads.get());
        assertEquals(1, calls.get(), "sample Preview uses Discovery without asking the provider again");
    }

    @Test void inventedTypesPhrasesAndCitationsCannotBecomeSettings() throws Exception {
        var source = new SourceDocument("Wikipedia (English)", "Example Artist", "Example Artist",
                "https://en.wikipedia.org/wiki/Example_Artist", "23", null, "2026-12-29T00:00:00Z");
        var examples = List.of(new LinkedExample("the Example Circle", "The painter was one of ",
                EvidenceFragment.excerpt(source, "Introduction", "The painter was one of the Example Circle."),
                Map.of("Q3", "Artist group")));
        for (String invalid : List.of(
                "{\"phrases\":[\"one of\"],\"group_type\":\"Q9\",\"examples\":[0]}",
                "{\"phrases\":[\"founder of\"],\"group_type\":\"Q3\",\"examples\":[0]}",
                "{\"phrases\":[\"one of\"],\"group_type\":\"Q3\",\"examples\":[1]}",
                "{\"phrases\":[\"one of\",\"member of\"],\"group_type\":\"Q3\",\"examples\":[0]}")) {
            assertThrows(IOException.class,
                    () -> WikipediaMembershipSuggestion.validate(
                            WikipediaMembershipSuggestion.Provider.OPENAI, "test-model", JSON.readTree(invalid), examples),
                    invalid);
        }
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
