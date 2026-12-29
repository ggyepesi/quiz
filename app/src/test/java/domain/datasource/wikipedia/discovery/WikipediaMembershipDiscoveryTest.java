package domain.datasource.wikipedia.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.enrichment.WikimediaEntityLookup;
import domain.datasource.evidence.ArticleIntroduction;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.evidence.WikipediaArticle;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;
import wikidata.api.FactDemand;
import wikidata.api.WikidataApiClient;
import wikipedia.WikipediaArticleClient;
import work.QueryContext;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class WikipediaMembershipDiscoveryTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void biographyDiscoversTheEightAndSeparateGroupReadFindsAllEightCitedMembers() throws Exception {
        var qids = Map.of("Dezső Czigány", "Q683135", "The Eight (Nyolcak)", "Q652003", "The Eight (painters)", "Q652003",
                "Róbert Berény", "Q718722", "Béla Czóbel", "Q900177", "Károly Kernstok", "Q556067",
                "Ödön Márffy", "Q111827", "Dezső Orbán", "Q1225201", "Bertalan Pór", "Q933502", "Lajos Tihanyi", "Q856707");
        var reads = new ArrayList<String>();
        var introductionRequests = new AtomicInteger();
        var articles = new WikipediaArticleClient(uri -> {
            String title = argument(uri, "page");
            reads.add(title);
            return switch (title) {
                case "Dezső Czigány" -> document(title, 1366071714, """
                        <p>He was one of <a href="/wiki/The_Eight_(Nyolcak)" title="The Eight (Nyolcak)">The Eight</a>.</p>
                        """);
                case "The Eight (painters)" -> document(title, 1362193601, """
                        <p>The members of The Eight, %s, were inspired by <a href="/wiki/Henri_Matisse" title="Henri Matisse">Matisse</a>.</p>
                        """.formatted(List.of("Róbert Berény", "Dezső Czigány", "Béla Czóbel",
                        "Károly Kernstok", "Ödön Márffy", "Dezső Orbán", "Bertalan Pór", "Lajos Tihanyi")
                        .stream().map(t -> "<a href='/wiki/" + t.replace(' ', '_') + "' title='" + t + "'>" + t + "</a>")
                        .collect(Collectors.joining(", "))));
                default -> throw new AssertionError(title);
            };
        });
        var titles = new WikimediaEntityLookup(uri -> {
            var pages = new ArrayList<Map<String, Object>>();
            for (var title : argument(uri, "titles").split("\\|")) {
                if (qids.containsKey(title)) pages.add(Map.of("title", title, "pageprops",
                        Map.of("wikibase_item", qids.get(title))));
            }
            return JSON.writeValueAsString(Map.of("query", Map.of("pages", pages)));
        });
        var discovery = new WikipediaMembershipDiscovery(articles, titles, uri -> {
            introductionRequests.incrementAndGet();
            return """
                    {"query":{"pages":[
                      {"title":"Dezső Czigány","pageprops":{"wikibase_item":"Q683135"},"lastrevid":1366071714,
                        "extract":"<p>He was one of The Eight.</p>"},
                      {"title":"Unrelated","pageprops":{"wikibase_item":"Q42"},"lastrevid":9,
                        "extract":"<p>A different biography.</p>"},
                      {"title":"Wrong identity","pageprops":{"wikibase_item":"Q100"},"lastrevid":10,
                        "extract":"<p>A different biography.</p>"}
                    ]}}
                    """;
        });
        var api = new WikidataApiClient("offline preview test") {
            @Override public PartialEntities getEntitiesBestEffort(List<String> ids, List<String> claims,
                    Collection<FactDemand.EntityMetadata> metadata, BatchLog log) {
                assertEquals(List.of("Q652003"), ids);
                assertEquals(List.of("P31"), claims);
                var entity = new ApiEntity("Q652003", "The Eight", Map.of("P31", List.of("Q4502119")),
                        false, Map.of(), List.of(), false, Map.of(), "The Eight (painters)", Map.of());
                return new PartialEntities(Map.of("Q652003", entity), 0);
            }
        };
        var context = new QueryContext().with(WikidataApiClient.class, api);
        var query = discovery.groups(List.of(card("Q683135", "Dezső Czigány"), card("Q42", "Unrelated"),
                card("Q43", "Wrong identity"), new WikidataDynamicObject("Q44", "No article")),
                new WikipediaMembershipDiscovery.Settings(List.of("one of"), "Q4502119"));
        var result = query.execute(context);
        assertEquals(2, result.checked());
        assertEquals(1, result.noArticle());
        assertEquals(1, result.problems().size());
        var group = result.groups().getFirst();
        assertEquals("Q652003", group.qid());
        assertEquals(List.of("Dezső Czigány"), reads);
        assertEquals("1366071714", group.mentions().getFirst().evidence().document().revision());

        var passage = discovery.members(group, "The members of").execute(context).getFirst();
        assertEquals(List.of("Q718722", "Q683135", "Q900177", "Q556067", "Q111827",
                "Q1225201", "Q933502", "Q856707"), passage.members().stream().map(WikipediaMembershipDiscovery.Member::qid).toList());
        assertEquals(List.of("Dezső Czigány", "The Eight (painters)"), reads);
        assertEquals(java.util.stream.IntStream.range(0, 8).boxed().toList(),
                passage.members().stream().map(WikipediaMembershipDiscovery.Member::linkIndex).toList());
        assertTrue(passage.evidence().excerpt().contains("Matisse"),
                "the full citation still supplies context for the selected links");
        var cited = WikipediaMembershipDiscovery.admission("decl:painters", "Q556067",
                group.qid(), "has member", passage.evidence());
        assertEquals("https://en.wikipedia.org/w/index.php?oldid=1362193601", cited.source().recordUrl());
        assertTrue(cited.citation().citedPassage().contains("Károly Kernstok"));
        query.execute(context);
        discovery.members(group, "The members of").execute(context);
        assertEquals(1, introductionRequests.get());
        assertEquals(2, reads.size());
    }

    @Test void retainedDocumentsUseOneTitleBatchAndNeverAssumeTheirCardsOwnTheArticles() throws Exception {
        var retainedArticle = card("Q1", "Retained article");
        retainedArticle.wikipediaArticleEvidence(new WikipediaArticle(source("Retained article"),
                "No member claim.", List.of(), List.of()), true);
        var wrongIntroduction = card("Q2", "Wrong introduction");
        wrongIntroduction.articleIntroductionEvidence(
                new ArticleIntroduction("No member claim.", source("Wrong introduction")), true);
        var otherIntroduction = card("Q3", "Declared title");
        otherIntroduction.articleIntroductionEvidence(
                new ArticleIntroduction("No member claim.", source("Other introduction")), true);
        var soundIntroduction = card("Q4", "Valid introduction");
        soundIntroduction.articleIntroductionEvidence(
                new ArticleIntroduction("No member claim.", source("Valid introduction")), true);
        var untitled = new WikidataDynamicObject("Q5", "No usable title");
        untitled.wikipediaArticleEvidence(new WikipediaArticle(source(""), "", List.of(), List.of()), true);
        var batches = new ArrayList<List<String>>();
        var titles = new WikimediaEntityLookup(uri -> {
            var requested = List.of(argument(uri, "titles").split("\\|"));
            batches.add(requested);
            var expected = Map.of("Retained article", "Q1", "Wrong introduction", "Q20",
                    "Declared title", "Q3", "Other introduction", "Q30", "Valid introduction", "Q4");
            var pages = requested.stream().map(title -> Map.of("title", title, "pageprops",
                    Map.of("wikibase_item", expected.get(title)))).toList();
            return JSON.writeValueAsString(Map.of("query", Map.of("pages", pages)));
        });
        var discovery = new WikipediaMembershipDiscovery(new WikipediaArticleClient(uri -> {
            throw new AssertionError("The scan must reuse retained article text.");
        }), titles, uri -> {
            throw new AssertionError("The scan must reuse retained introduction text.");
        });

        var result = discovery.groups(List.of(retainedArticle, wrongIntroduction, otherIntroduction,
                soundIntroduction, untitled), new WikipediaMembershipDiscovery.Settings(List.of("one of"), "Q4502119"))
                .execute(new QueryContext());

        assertEquals(1, batches.size());
        assertEquals(List.of("Retained article", "Wrong introduction", "Declared title",
                "Other introduction", "Valid introduction"), batches.getFirst());
        assertEquals(2, result.checked());
        assertEquals(1, result.noArticle());
        assertEquals(List.of("Wrong introduction", "Other introduction"),
                result.problems().stream().map(WikipediaMembershipDiscovery.Problem::articleTitle).toList());
        assertTrue(result.problems().getFirst().detail().contains("Q20"));
        assertTrue(result.groups().isEmpty());
    }

    @Test void memberListSkipsGroupLinksAndKeepsNamesSeparatedByLifeDates() throws Exception {
        var titles = new WikimediaEntityLookup(uri -> {
            var requested = List.of(argument(uri, "titles").split("\\|"));
            var expected = Map.of("Example Circle", "Q10", "Example Circle (artists)", "Q10",
                    "First Painter", "Q11", "Second Painter", "Q12", "Third Painter", "Q13", "Influence", "Q14");
            return JSON.writeValueAsString(Map.of("query", Map.of("pages", requested.stream()
                    .map(title -> Map.of("title", title, "pageprops", Map.of("wikibase_item", expected.get(title)))).toList())));
        });
        var discovery = new WikipediaMembershipDiscovery(new WikipediaArticleClient(uri -> document(
                "Example Circle", 123, """
                <p>Their work was exhibited together. The members of <a href="/wiki/Example_Circle_(artists)">the circle</a> were
                <a href="/wiki/First_Painter">First Painter</a> (1873–1940), <a href="/wiki/Second_Painter">Second Painter</a>
                (c. 1880—1952) and <a href="/wiki/Third_Painter">Third Painter</a>, all influenced by <a href="/wiki/Influence">Influence</a>.</p>
                """)), titles, uri -> { throw new AssertionError("Member discovery does not fetch introductions."); });
        var group = new WikipediaMembershipDiscovery.Group("Q10", "Example Circle", "Example Circle", List.of());
        for (String prefix : List.of("The members of", "The members of the circle were")) {
            var passage = discovery.members(group, prefix).execute(new QueryContext()).getFirst();
            assertEquals(List.of("Q11", "Q12", "Q13"),
                    passage.members().stream().map(WikipediaMembershipDiscovery.Member::qid).toList());
            assertEquals(List.of(1, 2, 3),
                    passage.members().stream().map(WikipediaMembershipDiscovery.Member::linkIndex).toList(),
                    "selection refers to the links' positions in the complete sentence");
            assertTrue(passage.evidence().excerpt().contains("Influence"));
        }
    }

    private static SourceDocument source(String title) {
        return new SourceDocument("Wikipedia (English)", title, title,
                "https://en.wikipedia.org/wiki/" + title.replace(' ', '_'), "123", null,
                "2026-12-29T00:00:00Z");
    }

    private static WikidataDynamicObject card(String qid, String title) {
        var card = new WikidataDynamicObject(qid, title);
        card.enwikiTitle(title);
        return card;
    }

    private static String document(String title, int revision, String html) throws Exception {
        return JSON.writeValueAsString(Map.of("parse", Map.of("title", title, "revid", revision, "text", html)));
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
