package domain.datasource.text;

import org.junit.jupiter.api.Test;
import wikidata.WikidataBinding;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A selected museum record yields cited candidates, including ambiguity for shared names. */
class CitedGroupDiscoveryTest {
    @Test void matchesNamesAndAliasesInArticleTextAndCountsEachRecordOnce() throws Exception {
        var first = CitedGroupDiscovery.paragraphs("https://museum.example/exhibition", """
                <title>Painting exhibition</title>
                <nav><p>Navigation Club</p></nav>
                <main>
                  <h1>River Painters</h1>
                  <p>This exhibition presents the art of the Shore Circle.</p>
                  <p>The River Painters appear throughout the exhibition and display their work.</p>
                </main>
                """.getBytes(StandardCharsets.UTF_8));
        var second = CitedGroupDiscovery.paragraphs("https://museum.example/collection", """
                <title>Painting collection</title>
                <article><p>Paintings by the River Painters and the Shore Circle.</p></article>
                """.getBytes(StandardCharsets.UTF_8));
        var passages = java.util.stream.Stream.concat(first.stream(), second.stream()).toList();
        var result = CitedGroupDiscovery.match(List.of(
                name("Q91", "River Painters", ""),
                name("Q92", "Coastal Art Society", "Shore Circle"),
                name("Q93", "Shore Circle", ""),
                name("Q94", "Navigation Club", ""),
                name("Q95", "display", "")), passages, List.of(), 2);
        assertEquals(List.of("Q91"), result.candidates().stream().map(candidate -> candidate.group().qid()).toList());
        assertEquals(List.of("https://museum.example/exhibition", "https://museum.example/collection"),
                result.candidates().getFirst().mentions().stream().map(hit -> hit.document().url()).toList());
        assertTrue(result.candidates().getFirst().mentions().stream().allMatch(hit -> hit.excerpt().equals("River Painters")));
        assertEquals(3, result.ambiguous().size());
        assertEquals(2, result.ambiguous().stream().filter(hit -> hit.options().stream()
                .map(CitedGroupDiscovery.Identity::qid).toList().equals(List.of("Q92", "Q93"))).count());
        assertTrue(result.ambiguous().stream().anyMatch(hit -> hit.phrase().equals("display")
                && hit.reason().startsWith("Single-word match")));
    }

    @Test void overlapDistinguishesSharedGroupNamesAndKeepsTheFullMuseumRoster() throws Exception {
        var passages = new ArrayList<>(CitedGroupDiscovery.paragraphs("https://museum.example/modern", """
                <main>
                  <h1>The Circle</h1>
                  <p>The Circle (including Ada River, Béla Lake, Clara Moss and Dean Marsh) showed their work
                     alongside another group (Edna Woods and Fred Pines).</p>
                </main>
                """.getBytes(StandardCharsets.UTF_8)));
        passages.addAll(CitedGroupDiscovery.paragraphs("https://museum.example/circle", """
                <main>
                  <h1>The Circle</h1>
                  <p>The members of The Circle (Gina Shore, Ada River, Béla Lake, Clara Moss,
                     Dean Marsh, Helen Glen, Ian Brook, and Julia Valley) exhibited together.</p>
                  <p>They invited Edna Woods to the exhibition.</p>
                </main>
                """.getBytes(StandardCharsets.UTF_8)));
        var result = CitedGroupDiscovery.match(List.of(name("Q91", "The Circle", ""), name("Q92", "The Circle", "")),
                passages, List.of(
                        member("Q91", "Q21", "Ada River", "", "P463"),
                        member("Q91", "Q22", "Bela Lake", "Béla Lake", "P527"),
                        member("Q91", "Q23", "Gina Shore", "", "P463"),
                        member("Q92", "Q24", "Edna Woods", "", "P463")), 2);
        assertTrue(result.ambiguous().isEmpty());
        assertEquals(List.of("Q91"), result.candidates().stream().map(candidate -> candidate.group().qid()).toList());
        var candidate = result.candidates().getFirst();
        assertEquals(2, candidate.mentions().size());
        assertEquals(List.of(4, 8), candidate.rosters().stream().map(ledger -> ledger.names().size()).toList());
        assertEquals(List.of(true, false), candidate.rosters().stream().map(CitedGroupDiscovery.RosterReview::partial).toList());
        assertEquals(List.of("Gina Shore", "Ada River", "Béla Lake", "Clara Moss", "Dean Marsh", "Helen Glen",
                "Ian Brook", "Julia Valley"), candidate.rosters().getLast().names());
        assertEquals("https://museum.example/circle", candidate.rosters().getLast().evidence().document().url());
        assertTrue(candidate.rosters().getLast().evidence().excerpt().startsWith("members of The Circle (Gina Shore"));
        assertEquals(List.of("Ada River", "Béla Lake"),
                candidate.rosters().getFirst().matches().stream().map(CitedGroupDiscovery.MemberMatch::name).toList());
        assertEquals(List.of("Gina Shore", "Ada River", "Béla Lake"),
                candidate.rosters().getLast().matches().stream().map(CitedGroupDiscovery.MemberMatch::name).toList());
        assertEquals(List.of("https://www.wikidata.org/wiki/Q91#P527"),
                candidate.rosters().getFirst().matches().getLast().statements());
        assertEquals(List.of("https://www.wikidata.org/wiki/Q21#P463"),
                candidate.rosters().getFirst().matches().getFirst().statements());
    }

    @Test void keepsChoicesWhenSeveralGroupsOverlapOrPeopleWithTheSameNameCannotBeDistinguished() throws Exception {
        var passages = CitedGroupDiscovery.paragraphs("https://museum.example/circle", """
                <main><p>The members of The Circle (Ada River, Bela Lake) showed their work.</p></main>
                """.getBytes(StandardCharsets.UTF_8));
        var groups = List.of(name("Q91", "The Circle", ""), name("Q92", "The Circle", ""));
        var members = List.of(member("Q91", "Q21", "Ada River", "", "P463"),
                member("Q91", "Q22", "Ada River", "", "P463"),
                member("Q91", "Q23", "Bela Lake", "", "P463"),
                member("Q92", "Q24", "Ada River", "", "P463"));
        var result = CitedGroupDiscovery.match(groups, passages, members, 1);
        assertTrue(result.candidates().isEmpty());
        var unresolved = result.ambiguous().getFirst();
        assertEquals(List.of("Q91", "Q92"), unresolved.options().stream().map(CitedGroupDiscovery.Identity::qid).toList());
        assertEquals(List.of("Bela Lake", "Ada River"), unresolved.rosters().stream()
                .flatMap(review -> review.matches().stream()).map(CitedGroupDiscovery.MemberMatch::name).toList());
        assertTrue(unresolved.reason().contains("more than one"));
        var noOverlap = CitedGroupDiscovery.match(groups, passages, members.subList(0, 2), 1);
        assertTrue(noOverlap.candidates().isEmpty());
        assertTrue(noOverlap.ambiguous().getFirst().rosters().stream().allMatch(review -> review.matches().isEmpty()));
    }

    @Test void rosterReviewKeepsUnmatchedNamesAndAttachesEveryMuseumCitation() throws Exception {
        var first = CitedGroupDiscovery.paragraphs("https://museum.example/a", """
                <main><p>The Circle (including Ada River and Béla Lake) exhibited together.</p></main>
                """.getBytes(StandardCharsets.UTF_8));
        var second = CitedGroupDiscovery.paragraphs("https://museum.example/b", """
                <main><p>The members of The Circle (Ada River, Béla Lake, and Clara Moss) exhibited.</p></main>
                """.getBytes(StandardCharsets.UTF_8));
        var passages = java.util.stream.Stream.concat(first.stream(), second.stream()).toList();
        var group = CitedGroupDiscovery.match(List.of(name("Q91", "The Circle", "")), passages,
                List.of(member("Q91", "Q21", "Ada River", "", "P463")), 2).candidates().getFirst();
        var rows = MuseumRosterMembers.match(group, List.of(
                new WikidataBinding(Map.of("museumName", "Béla Lake", "person", "Q22", "label", "Bela Lake")),
                new WikidataBinding(Map.of("museumName", "Béla Lake", "person", "Q23", "label", "Béla Lake",
                        "description", "writer")),
                new WikidataBinding(Map.of("museumName", "Other Person", "person", "Q24"))));
        assertEquals(List.of("Ada River", "Béla Lake", "Clara Moss"),
                rows.stream().map(MuseumRosterMembers.Member::name).toList());
        assertEquals(List.of("Q21"), rows.getFirst().choices().stream()
                .map(CitedGroupDiscovery.Identity::qid).toList());
        assertEquals(List.of("Q22", "Q23"), rows.get(1).choices().stream()
                .map(CitedGroupDiscovery.Identity::qid).toList());
        assertEquals(List.of("https://museum.example/a", "https://museum.example/b"),
                rows.get(1).citations().stream().map(MuseumRosterMembers.Citation::url).toList());
        assertTrue(rows.getLast().choices().isEmpty());
        assertTrue(rows.getLast().citations().getFirst().roster().evidence().excerpt().contains("Clara Moss"));
    }

    private static WikidataBinding name(String id, String label, String alias) {
        return new WikidataBinding(Map.of("item", id, "label", label, "alias", alias));
    }

    private static WikidataBinding member(String group, String person, String label, String alias, String property) {
        return new WikidataBinding(Map.of("group", group, "person", person, "label", label, "alias", alias,
                "property", property));
    }
}
