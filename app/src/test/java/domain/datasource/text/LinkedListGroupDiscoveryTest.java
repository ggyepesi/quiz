package domain.datasource.text;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery;
import domain.enrichment.WikimediaEntityLookup;
import org.junit.jupiter.api.Test;
import wikidata.api.FactDemand;
import wikidata.api.WikidataApiClient;
import wikipedia.WikipediaArticleClient;
import work.QueryContext;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class LinkedListGroupDiscoveryTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String WEB = "https://example.test/";

    @Test void aMalformedOrMissingSelectorIsReportedAsAnInputProblem() {
        var groups = new WikipediaMembershipDiscovery.Settings(java.util.List.of("a member of"), "Q4502119");
        var malformed = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new LinkedListGroupDiscovery.Settings("https://example.org/list", "a[", "a", groups, "The members of", null));
        org.junit.jupiter.api.Assertions.assertTrue(malformed.getMessage().startsWith("Entry link selector is not a valid CSS selector"),
                malformed.getMessage());
        var missing = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new LinkedListGroupDiscovery.Settings("https://example.org/list", "a", " ", groups, "The members of", null));
        org.junit.jupiter.api.Assertions.assertEquals("Enter the Wikipedia link selector.", missing.getMessage());
    }

    @Test void oneListCanSupportDistinctGroupsWithoutTurningAProfileOrAnAssociateIntoAMember() throws Exception {
        var titles = Map.of("Ari North", "Q1", "Bela South", "Q2", "Casey Visitor", "Q3",
                "Eda East", "Q4", "Fay West", "Q5", "Ward Hall", "Q10", "Other Ward", "Q2", "A. North", "Q1",
                "Casey Circle", "Q11");
        var identity = new WikimediaEntityLookup(uri -> {
            var pages = List.of(argument(uri, "titles").split("\\|")).stream().filter(titles::containsKey)
                    .map(title -> Map.of("title", title, "pageprops", Map.of("wikibase_item", titles.get(title)))).toList();
            return JSON.writeValueAsString(Map.of("query", Map.of("pages", pages)));
        });
        var societies = new WikidataApiClient("linked list fixture") {
            @Override public PartialEntities getEntitiesBestEffort(List<String> qids, List<String> claims,
                    Collection<FactDemand.EntityMetadata> metadata, BatchLog log) {
                var items = Map.of("Q10", entity("Q10", "Ward Hall", "Ward Hall", "Q99"),
                        "Q2", entity("Q2", "Bela South", "Bela South", "Q5"),
                        "Q11", entity("Q11", "Casey Circle", "Casey Circle", "Q99"));
                return new PartialEntities(qids.stream().collect(Collectors.toMap(id -> id, items::get)), 0);
            }
        };
        var articleHtml = Map.of("Ari North", "<p>Ari was a member of " + link("Ward Hall") + ".</p>",
                "Bela South", "<p>Bela was a member of " + link("Other Ward") + ".</p>",
                "Casey Visitor", "<p>Casey was a member of " + link("Casey Circle") + ".</p>",
                "Casey Circle", "<p>This group held regular meetings.</p>",
                "Ward Hall", "<p>The members are " + link("Ari North") + " and " + link("Eda East") + ".</p>");
        var articles = new WikipediaArticleClient(uri -> {
            String title = argument(uri, "page");
            return JSON.writeValueAsString(Map.of("parse", Map.of("title", title, "revid", 87, "text", articleHtml.get(title))));
        });
        var wikipedia = new WikipediaMembershipDiscovery(articles, identity, uri -> {
            var pages = List.of(argument(uri, "titles").split("\\|")).stream().map(title -> Map.of("title", title,
                    "pageprops", Map.of("wikibase_item", titles.get(title)), "lastrevid", 87, "extract", articleHtml.get(title))).toList();
            return JSON.writeValueAsString(Map.of("query", Map.of("pages", pages)));
        });
        var listPages = Map.of(WEB + "list", """
                <nav><a href='/ignored'>Ignore</a></nav>
                <ul class='list'><li><a href='/ari'>Ari N.</a></li><li><a href='/bela'>Bela</a></li>
                <li><a href='/visitor'>Casey</a></li><li><a href='/ambiguous'>Unclear</a></li></ul>
                """, WEB + "ari", profile("Ari North"), WEB + "bela", profile("Bela South"),
                WEB + "visitor", profile("Casey Visitor"), WEB + "ambiguous", profile("Ari North") + profile("Bela South"),
                WEB + "minutes", "<main><p>Members recorded: Bela South, A. North, and Fay West. Guest: Casey Visitor.</p></main>");
        var settings = new LinkedListGroupDiscovery.Settings(WEB + "list", ".list a", ".wiki[href]",
                new WikipediaMembershipDiscovery.Settings(List.of("a member of"), "Q99"), "The members are",
                new LinkedListGroupDiscovery.CitedList("West Society", WEB + "minutes", "Members recorded:", ". Guest:"));
        var query = new LinkedListGroupDiscovery(settings,
                url -> listPages.get(url).getBytes(StandardCharsets.UTF_8), identity, wikipedia);

        var result = query.execute(new QueryContext().with(WikidataApiClient.class, societies));

        assertEquals(4, result.entries());
        assertEquals(List.of("Ward Hall", "West Society"), result.groups().stream()
                .map(LinkedListGroupDiscovery.Candidate::name).toList());
        var hall = result.groups().getFirst();
        assertEquals("Q10", hall.qid());
        assertEquals(List.of("Q1", "Q4"), hall.members().stream().map(LinkedListGroupDiscovery.Member::qid).toList());
        assertEquals(WEB + "ari", hall.members().getFirst().matches().getFirst().url());
        assertTrue(hall.members().getLast().matches().isEmpty());
        assertEquals("87", hall.sources().getFirst().document().revision());
        assertEquals("Ari N.", hall.mentions().getFirst().name());
        var west = result.groups().getLast();
        assertNull(west.qid(), "the person returned by the redirect is not the group's identity");
        assertEquals(List.of("Q2", "Q1", "Q5"), west.members().stream().map(LinkedListGroupDiscovery.Member::qid).toList());
        assertEquals(List.of(WEB + "bela", WEB + "ari"), west.members().stream()
                .flatMap(row -> row.matches().stream()).map(LinkedListGroupDiscovery.Entry::url).toList());
        assertEquals(WEB + "minutes", west.sources().getFirst().document().url());
        assertEquals(List.of("Unclear", "Casey Circle", "Casey"), result.review().stream()
                .map(LinkedListGroupDiscovery.Review::name).toList());
    }

    private static WikidataApiClient.ApiEntity entity(String qid, String label, String title, String type) {
        return new WikidataApiClient.ApiEntity(qid, label, Map.of("P31", List.of(type)), false,
                Map.of(), List.of(), false, Map.of(), title, Map.of());
    }

    private static String link(String title) {
        return "<a href='/wiki/" + title.replace(' ', '_') + "' title='" + title + "'>" + title + "</a>";
    }

    private static String profile(String title) {
        return "<a class='wiki' href='https://en.wikipedia.org/wiki/" + title.replace(' ', '_') + "'>Wikipedia</a>";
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
