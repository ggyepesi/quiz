package domain.runtime;

import domain.runtime.TemplateGroupSnapshot.ReviewEntry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Accepting a Wikipedia list entry for a template that expects two members per entry let the
 * reader press OK with one of three candidates selected; the save was then refused and the
 * selection lost. The dialog now asks the entry the same question the saved choice must pass,
 * before it closes.
 */
class ListEntryReviewSelectionTest {

    private static ReviewEntry entry(Integer expected) {
        return new ReviewEntry("text:1", "Alfa and Beta", "Three candidates", null, List.of(), List.of(), expected, "key");
    }

    @Test void anEntryExpectingTwoMembersRefusesAnyOtherSelectedCount() {
        assertEquals("Select exactly 2 members. 1 selected.", entry(2).selectionProblem(1));
        assertEquals("Select exactly 2 members. 3 selected.", entry(2).selectionProblem(3));
        assertNull(entry(2).selectionProblem(2));
    }

    @Test void anEntryWithoutAnExpectedCountAcceptsAnyNonEmptySelection() {
        assertEquals("Select the members to accept.", entry(null).selectionProblem(0));
        assertNull(entry(null).selectionProblem(1));
        assertNull(entry(null).selectionProblem(5));
    }
}
