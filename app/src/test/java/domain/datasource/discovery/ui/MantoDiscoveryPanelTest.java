package domain.datasource.discovery.ui;

import domain.datasource.manto.MantoArgonautsQuery;
import domain.transform.DynamicViewable;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MantoDiscoveryPanelTest {
    @Test void roleLinksKeepSourceIdentityAndOnlyOfferUnambiguousLoadedInstancesOfAnyClass() {
        String url = "https://scaife.perseus.org/reader/urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:1.9.24-1.9.26";
        var assertion = new MantoArgonautsQuery.Assertion("42", "travels",
                List.of(new MantoArgonautsQuery.Citation("99", "Library 1.9.24–26", url, true)),
                List.of(), List.of(
                        role("Subject", "1", "Iason"),
                        role("with", "2", "Athene"),
                        role("from", "3", "Colchis"),
                        role("near", "4", "No published mapping"),
                        role("using", "5", "Entity not read"),
                        role("indirect object", "6", "Duplicate identity")), List.of("Data uncertain"));
        var jason = character("Q176758", "Jason");
        var result = new MantoArgonautsQuery.Result(List.of(assertion), Map.of(
                "1", List.of("Q176758"), "2", List.of("Q37122", "Q126916"),
                "3", List.of("Q183150"), "4", List.of(), "6", List.of("Q10")), List.of());
        var rendered = MantoDiscoveryPanel.cards(result, List.of(jason,
                character("Q37122", "Athena"), character("Q10", "First"), character("Q10", "Second")));

        var card = rendered.cards().getFirst();
        assertEquals(1, rendered.matched());
        assertEquals("Data uncertain", card.get("Source notes"));
        LinkedTextSequence citation = (LinkedTextSequence) card.get("Ancient citations");
        assertEquals(url, citation.parts().getFirst().url());
        assertTrue(citation.toString().contains("overlapping range"));
        LinkedTextSequence roles = (LinkedTextSequence) card.get("Roles and candidate links");
        assertTrue(roles.toString().contains("Subject: Iason"));
        assertTrue(roles.toString().contains("ambiguous MANTO mapping"));
        assertTrue(roles.toString().contains("no loaded instance"));
        assertTrue(roles.toString().contains("no published QID"));
        assertTrue(roles.toString().contains("entity not read"));
        assertTrue(roles.toString().contains("ambiguous loaded instances"));
        assertTrue(roles.toString().contains("→ candidate: Jason (Character)"), roles.toString());
        var references = roles.parts().stream().map(LinkedTextSequence.Part::reference)
                .filter(java.util.Objects::nonNull).toList();
        assertEquals(1, references.size());
        assertSame(jason, references.getFirst(), "navigation opens the original loaded card");
    }

    private static MantoArgonautsQuery.Role role(String role, String id, String label) {
        return new MantoArgonautsQuery.Role(role, List.of(new MantoArgonautsQuery.Participant(id, label)));
    }

    private static Viewable character(String id, String name) {
        var value = new DynamicViewable(id, name);
        value.type("Character");
        return value;
    }
}
