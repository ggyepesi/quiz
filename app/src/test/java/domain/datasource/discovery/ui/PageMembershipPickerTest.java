package domain.datasource.discovery.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.evidence.ContentDigest;
import domain.datasource.text.PageMembershipDiscovery;
import domain.datasource.text.PageMembershipDiscovery.Mark;
import domain.datasource.text.PageMembershipDiscovery.Marks;
import domain.datasource.text.PageMembershipDiscovery.MemberList;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery;
import domain.enrichment.WikimediaEntityLookup;
import org.junit.jupiter.api.Test;
import wikidata.api.WikidataApiClient;
import wikidata.api.WikidataApiClient.SearchResult;
import wikidata.query.core.WikidataAccess;
import wikipedia.WikipediaArticleClient;
import work.QueryContext;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

public class PageMembershipPickerTest {
    private static final String TITLE = "The Eight (painters)";
    private static final String URL = WikipediaArticleClient.pageUrl(TITLE);
    private static final List<String> NAMES = List.of("Róbert Berény", "Dezső Czigány", "Béla Czóbel",
            "Károly Kernstok", "Ödön Márffy", "Dezső Orbán", "Bertalan Pór", "Lajos Tihanyi");
    private static final List<String> IDS = List.of("Q718722", "Q683135", "Q900177", "Q556067",
            "Q111827", "Q1225201", "Q933502", "Q856707");

    @Test void markedBoundsFindTheEightWithTheirCitationAndLeaveInfluencesOut() throws Exception {
        var discovery = fixture();
        var page = discovery.open(URL).execute(new QueryContext());
        var title = page.blocks().getFirst();
        var sentence = page.blocks().stream().filter(block -> block.text().startsWith("The members included"))
                .findFirst().orElseThrow();
        var chosen = new AtomicReference<Marks>();
        SwingUtilities.invokeAndWait(() -> {
            var picker = new PageMembershipPicker(page, null, chosen::set);
            assertFalse(button(picker, "Preview matches").isEnabled());
            picker.setGroup(new Mark(title, 0, title.text().length()));
            picker.addMember(mark(sentence, NAMES.getFirst()));
            picker.addMember(mark(sentence, NAMES.getLast()));
            assertNull(chosen.get());
            button(picker, "Preview matches").doClick(0);
        });

        var result = discovery.preview(chosen.get(), ignored -> null, ignored -> null).execute(new QueryContext());
        assertEquals("Q652003", result.group().qid());
        assertTrue(result.pattern().startsWith("Linked names from"));
        var passage = result.passages().getFirst();
        assertEquals(NAMES, passage.members().stream().map(WikipediaMembershipDiscovery.Member::label).toList());
        assertEquals(IDS, passage.members().stream().map(WikipediaMembershipDiscovery.Member::qid).toList());
        assertTrue(passage.evidence().excerpt().contains("Cézanne"));
        assertEquals("https://en.wikipedia.org/w/index.php?oldid=1362193601",
                WikipediaMembershipDiscovery.revisionUrl(passage.evidence()));
    }

    @Test void markedPlainNamesKeepTheSourceAndOnlyKnownSavedIdentities() throws Exception {
        String text = "Example group included Ari North and Drew West.";
        var source = new SourceDocument("cited-web-record", "members", "Example members", "https://example.test/members",
                "", ContentDigest.sha256(text), "2026-12-30T00:00:00Z");
        var block = new PageMembershipDiscovery.TextBlock(EvidenceFragment.excerpt(source, "Members", text), List.of());
        var marks = new Marks(mark(block, "Example group"), List.of(mark(block, "Ari North"), mark(block, "Drew West")));

        var result = fixture().preview(marks, ignored -> null, Map.of("Ari North", "Q1")::get)
                .execute(nameSearch(Map.of(), new ArrayList<>()));

        assertNull(result.group().qid());
        assertEquals("Names marked in the source passages", result.pattern());
        var passage = result.passages().getFirst();
        assertEquals("Q1", passage.members().getFirst().qid());
        assertNull(passage.members().getLast().qid());
        assertEquals(source.url(), WikipediaMembershipDiscovery.revisionUrl(passage.evidence()));
    }

    @Test void plainEightStaysUnresolvedEvenWhenOneOfTheTwoMatchingGroupsIsSaved() throws Exception {
        String text = "Eight includes Dezső Czigány and Róbert Berény.";
        var source = new SourceDocument("cited-web-record", "members", "Example members", "https://example.test/members",
                "", ContentDigest.sha256(text), "2026-12-30T00:00:00Z");
        var fragment = EvidenceFragment.excerpt(source, "Members", text);
        var block = new PageMembershipDiscovery.TextBlock(fragment, List.of());
        var marks = new Marks(mark(block, "Eight"), List.of(mark(block, "Dezső Czigány"), mark(block, "Róbert Berény")));
        var requested = new ArrayList<String>();
        var hungarian = new SearchResult("Q652003", "The Eight", "Hungarian group", "", "Eight");
        var american = new SearchResult("Q999999991", "The Eight", "American group in this fixture", "", "Eight");
        var czigany = new SearchResult("Q683135", "Dezső Czigány", "Hungarian painter", "");
        var similarName = new SearchResult("Q718722", "Róbert Berény", "Hungarian painter", "");

        var result = fixture().preview(marks, ignored -> "Q652003", ignored -> null).execute(nameSearch(Map.of(
                "Eight", List.of(hungarian, american), "Dezső Czigány", List.of(czigany),
                "Róbert Berény", List.of(similarName)), requested));

        assertEquals(List.of("Eight", "Dezső Czigány", "Róbert Berény"), requested);
        assertNull(result.group().qid());
        assertEquals(List.of(hungarian, american), result.nameMatches().getFirst().candidates());
        assertTrue(result.nameMatches().getFirst().group());
        assertTrue(result.nameMatches().stream().allMatch(match -> match.evidence().equals(fragment)));
        assertEquals(Arrays.asList(null, null), result.passages().getFirst().members().stream()
                .map(WikipediaMembershipDiscovery.Member::qid).toList(),
                "a single exact Wikidata label match is a candidate, not an identity");
        assertEquals(List.of(List.of(czigany), List.of(similarName)), result.nameMatches().subList(1, 3).stream()
                .map(PageMembershipDiscovery.NameMatch::candidates).toList());
    }

    @Test void aNameIsIdentifiedByItsOneSavedCardWhenWikidataOffersNoOtherExactMatch() throws Exception {
        String text = "Members: Dezső Czigány.";
        var source = new SourceDocument("cited-web-record", "members", "Example members", "https://example.test/members",
                "", ContentDigest.sha256(text), "2026-12-30T00:00:00Z");
        var block = new PageMembershipDiscovery.TextBlock(EvidenceFragment.excerpt(source, "Members", text), List.of());
        var czigany = new SearchResult("Q683135", "Dezső Czigány", "Hungarian painter", "");
        var marks = new Marks(mark(block, "Members"), List.of(mark(block, "Dezső Czigány")));

        var result = fixture().preview(marks, ignored -> null,
                name -> name.equals("Dezső Czigány") ? "Q683135" : null)
                .execute(nameSearch(Map.of("Members", List.of(), "Dezső Czigány", List.of(czigany)), new ArrayList<>()));

        assertEquals("Q683135", result.passages().getFirst().members().getFirst().qid());
        assertNull(result.group().qid());
    }

    @Test void failedNameSearchStaysUnresolvedAndKeepsTheSavedCandidate() throws Exception {
        var source = new SourceDocument("cited-web-record", "group", "Example", "https://example.test/group",
                "", ContentDigest.sha256("Example"), "2026-12-30T00:00:00Z");
        var block = new PageMembershipDiscovery.TextBlock(EvidenceFragment.excerpt(source, "Title", "Example"), List.of());
        var context = WikidataAccess.of(null, new WikidataApiClient("QuizProject test") {
            @Override public List<SearchResult> searchEntities(String query, int limit) throws IOException {
                throw new IOException("HTTP 503");
            }
        }).bind();
        var result = fixture().preview(new Marks(mark(block, "Example"), List.of()), ignored -> "Q1", ignored -> null)
                .execute(context);

        assertNull(result.group().qid());
        assertEquals("HTTP 503", result.nameMatches().getFirst().lookupError());
        assertEquals("Q1", result.nameMatches().getFirst().candidates().getFirst().qid());
    }

    @Test void oneSelectedMembersListFindsTheEightAndShowsItsPatternAndSource() throws Exception {
        var discovery = fixture();
        var page = discovery.open(URL).execute(new QueryContext());
        var chosen = new AtomicReference<Marks>();
        SwingUtilities.invokeAndWait(() -> {
            var picker = new PageMembershipPicker(page, null, chosen::set);
            var title = page.blocks().getFirst();
            picker.setGroup(new Mark(title, 0, title.text().length()));
            var article = article(picker);
            String text = article.getText();
            int start = text.indexOf(NAMES.getFirst());
            int end = text.indexOf(NAMES.getLast()) + NAMES.getLast().length();
            article.select(start, end - 1);
            assertThrows(IllegalArgumentException.class, () -> MemberList.fromSelection(picker.selection()));
            article.select(start, text.indexOf("Matisse") + "Matisse".length());
            assertThrows(IllegalArgumentException.class, () -> MemberList.fromSelection(picker.selection()));
            article.select(start, end);
            assertTrue(button(picker, "Mark selection…").isEnabled());
            picker.addMembersList(picker.selection());
            button(picker, "Preview matches").doClick(0);
        });

        var result = discovery.preview(chosen.get(), ignored -> null, ignored -> null).execute(new QueryContext());
        assertEquals("Q652003", result.group().qid());
        assertEquals("Linked names in the selected members list from “Róbert Berény” through “Lajos Tihanyi”",
                result.pattern());
        var passage = result.passages().getFirst();
        assertEquals(NAMES, passage.members().stream().map(WikipediaMembershipDiscovery.Member::label).toList());
        assertEquals(IDS, passage.members().stream().map(WikipediaMembershipDiscovery.Member::qid).toList());
        assertTrue(passage.evidence().excerpt().contains("Cézanne and Matisse"));
        assertEquals("https://en.wikipedia.org/w/index.php?oldid=1362193601",
                WikipediaMembershipDiscovery.revisionUrl(passage.evidence()));
    }

    @Test void aSelectionCanCoverPlainNamesAcrossSeveralListItems() throws Exception {
        var source = new SourceDocument("cited-web-record", "members", "Example group", "https://example.test/members",
                "", ContentDigest.sha256("Ari North and Drew West"), "2026-12-30T00:00:00Z");
        var blocks = List.of("Example group", "Ari North", "Drew West").stream().map(text ->
                new PageMembershipDiscovery.TextBlock(EvidenceFragment.excerpt(source, "Members", text), List.of())).toList();
        var chosen = new AtomicReference<Marks>();
        SwingUtilities.invokeAndWait(() -> {
            var picker = new PageMembershipPicker(new PageMembershipDiscovery.Page(source, blocks), null, chosen::set);
            picker.setGroup(mark(blocks.getFirst(), "Example group"));
            var article = article(picker);
            article.select(article.getText().indexOf("Ari North"), article.getText().indexOf("Drew West") + "Drew West".length());
            picker.addMembersList(picker.selection());
            button(picker, "Preview matches").doClick(0);
        });
        var result = fixture().preview(chosen.get(), ignored -> null, ignored -> null)
                .execute(nameSearch(Map.of(), new ArrayList<>()));
        assertEquals(List.of("Ari North", "Drew West"), result.passages().stream()
                .flatMap(passage -> passage.members().stream()).map(WikipediaMembershipDiscovery.Member::label).toList());
        assertTrue(result.passages().stream().allMatch(passage -> passage.evidence().document().equals(source)));
    }

    public static JComponent layoutFixture() throws Exception {
        var page = fixture().open(URL).execute(new QueryContext());
        return new PageMembershipPicker(page, null, ignored -> { });
    }

    private static Mark mark(PageMembershipDiscovery.TextBlock block, String name) {
        int start = block.text().indexOf(name);
        return new Mark(block, start, start + name.length());
    }

    private static QueryContext nameSearch(Map<String, List<SearchResult>> matches, List<String> requested) {
        return WikidataAccess.of(null, new WikidataApiClient("QuizProject test") {
            @Override public List<SearchResult> searchEntities(String query, int limit) {
                requested.add(query);
                return matches.getOrDefault(query, List.of());
            }
        }).bind();
    }

    private static PageMembershipDiscovery fixture() throws Exception {
        var json = new ObjectMapper();
        var anchors = NAMES.stream().map(name -> "<a href='/wiki/" + name.replace(' ', '_') + "'>" + name + "</a>").toList();
        String article = "<div class='mw-parser-output'><p>The members included "
                + String.join(", ", anchors.subList(0, 7)) + " and " + anchors.getLast()
                + ", who drew on <a href='/wiki/Paul_Cézanne'>Cézanne</a> and "
                + "<a href='/wiki/Henri_Matisse'>Matisse</a>.</p></div>";
        String response = json.writeValueAsString(Map.of("parse",
                Map.of("title", TITLE, "pageid", 1, "revid", 1362193601, "text", article)));
        var pages = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < NAMES.size(); i++) {
            pages.add(Map.of("title", NAMES.get(i), "pageprops", Map.of("wikibase_item", IDS.get(i))));
        }
        pages.add(Map.of("title", TITLE, "pageprops", Map.of("wikibase_item", "Q652003")));
        String lookup = json.writeValueAsString(Map.of("query", Map.of("pages", pages)));
        return new PageMembershipDiscovery(new WikipediaArticleClient(uri -> response),
                new WikimediaEntityLookup(uri -> lookup));
    }

    private static JButton button(Container panel, String text) {
        for (Component child : panel.getComponents()) {
            if (child instanceof JButton candidate && text.equals(candidate.getText())) return candidate;
            if (child instanceof Container nested) {
                var matching = button(nested, text);
                if (matching != null) return matching;
            }
        }
        return null;
    }

    private static JTextPane article(Container panel) {
        for (Component child : panel.getComponents()) {
            if (child instanceof JTextPane editor && "page-membership.article".equals(editor.getName())) return editor;
            if (child instanceof Container nested) {
                var matching = article(nested);
                if (matching != null) return matching;
            }
        }
        return null;
    }
}
