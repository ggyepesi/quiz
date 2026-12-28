package domain.datasource.discovery.ui;

import domain.datasource.text.CitedGroupDiscovery.Identity;
import domain.datasource.text.MuseumRosterMembers.Member;
import domain.transform.DynamicViewable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MuseumRosterReviewPanelTest {
    @Test void onlyExplicitMissingChoicesAreAcceptedAndNamesakesCannotBothBeSelected() {
        String passage = "The members of The Circle (Ada River, Bela Lake)";
        var document = new domain.datasource.evidence.SourceDocument("cited-web-record", "", "Museum roster",
                "https://museum.example/roster", "", domain.datasource.evidence.ContentDigest.sha256(passage),
                "2026-12-28T00:00:00Z");
        var roster = new domain.datasource.text.CitedGroupDiscovery.RosterReview(new Identity("Q9", "The Circle", ""),
                new domain.datasource.evidence.EvidenceFragment(document, "", 0, passage.length(), passage, List.of()),
                List.of("Ada River", "Bela Lake"), false, List.of());
        var source = new domain.datasource.text.MuseumRosterMembers.Citation(roster, "Ada River");
        var first = new Identity("Q1", "Ada River", "artist");
        var second = new Identity("Q2", "Ada River", "writer");
        var member = new Member("Ada River", List.of(first, second), List.of(source));
        var artist = new DynamicViewable("artist", "Ada River");
        var writer = new DynamicViewable("writer", "Ada River");
        var existing = new DynamicViewable("existing", "Bela Lake");
        var options = Map.of("artist", new MuseumRosterReviewPanel.Option(member, first),
                "writer", new MuseumRosterReviewPanel.Option(member, second));
        assertTrue(MuseumRosterReviewPanel.selected(List.of(existing), options).isEmpty());
        assertTrue(MuseumRosterReviewPanel.selected(List.of(artist, writer), options).isEmpty());
        assertEquals(Map.of("Q1", List.of(source)),
                MuseumRosterReviewPanel.selected(List.of(artist, existing), options));
        var admitted = MuseumRosterReviewPanel.admissions("decl:ranked-creators",
                MuseumRosterReviewPanel.selected(List.of(artist), options));
        assertEquals(1, admitted.size());
        assertEquals("decl:ranked-creators", admitted.getFirst().member().declaration());
        assertEquals("Q1", admitted.getFirst().member().id());
        assertEquals(document.url(), admitted.getFirst().citation().url());
        assertEquals(passage, admitted.getFirst().citation().citedPassage());
    }
}
