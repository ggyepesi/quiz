package wikidata;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which statements a field reads under a qualifier condition: the truthy rule applied
 * AFTER the condition (#395). Wikidata keeps one apparent-magnitude statement per band;
 * an unranked star answers {@code wdt:} with every band, and MIN then picks infrared.
 */
class QualifierConditionTest {

    private static final String V = "Q4892529";
    private static final String K = "Q2520419";
    private static final QualifierCondition V_BAND =
            new QualifierCondition("P1227", List.of(V));

    private record Statement(String value, String band, String rank) {
        Map<String, List<String>> qualifiers() {
            return band == null ? Map.of() : Map.of("P1227", List.of(band));
        }
    }

    private static List<String> read(QualifierCondition condition, Statement... statements) {
        return QualifierCondition.select(List.of(statements), condition,
                Statement::rank, Statement::qualifiers).stream()
                .map(Statement::value).toList();
    }

    @Test void anUnrankedStarReadsOnlyItsVisualBand() {
        assertEquals(List.of("4.1"), read(V_BAND,
                new Statement("2.93", K, "normal"),
                new Statement("4.1", V, "normal")));
    }

    @Test void aStarWithNoVisualBandHasNoValue() {
        // IRAS 20113-2452: K 2.93, nothing in V — it is not a naked-eye star.
        assertEquals(List.of(), read(V_BAND,
                new Statement("2.93", K, "normal"),
                new Statement("9.16", "Q66659648", "normal")));
    }

    @Test void aPreferredStatementInAnotherBandDoesNotHideTheVisualOne() {
        // Taking the truthy statements first would leave only the K band and then
        // nothing — the order is the point.
        assertEquals(List.of("3.58"), read(V_BAND,
                new Statement("1.45", K, "preferred"),
                new Statement("3.58", V, "normal")));
    }

    @Test void aPreferredVisualValueWinsOverANormalOne() {
        assertEquals(List.of("3.58"), read(V_BAND,
                new Statement("3.60", V, "normal"),
                new Statement("3.58", V, "preferred")));
    }

    @Test void deprecatedStatementsNeverCount() {
        assertEquals(List.of(), read(V_BAND, new Statement("3.0", V, "deprecated")));
    }

    @Test void withoutAConditionItIsTheTruthyRule() {
        assertEquals(List.of("1.45"), read(null,
                new Statement("1.45", K, "preferred"),
                new Statement("3.58", V, "normal"),
                new Statement("0.1", V, "deprecated")));
        assertEquals(List.of("2.93", "9.16"), read(null,
                new Statement("2.93", K, "normal"),
                new Statement("9.16", null, "normal")));
    }

    @Test void anAbsentConditionStaysAbsentAndAPartialOneIsIncomplete() {
        assertNull(QualifierCondition.of(" ", List.of()));
        QualifierCondition partial = QualifierCondition.of("P1227", List.of());
        assertFalse(partial.complete());
        assertFalse(QualifierCondition.of("P1227", List.of("V")).complete(),
                "a malformed value is kept so validation can name it");
        assertTrue(V_BAND.complete());
    }

    private record Coach(String value, List<String> endTimes, String rank) {
        Map<String, List<String>> qualifiers() {
            return endTimes.isEmpty() ? Map.of() : Map.of("P582", endTimes);
        }
    }

    private static List<String> current(Coach... coaches) {
        return QualifierCondition.select(List.of(coaches), QualifierCondition.absent("P582"),
                Coach::rank, Coach::qualifiers).stream().map(Coach::value).toList();
    }

    /** Wikidata keeps every former head coach at normal rank, each with an end time. */
    @Test void anAbsentQualifierReadsOnlyTheStatementsWithoutIt() {
        assertEquals(List.of("Reid"), current(
                new Coach("Stram", List.of("+1974"), "normal"),
                new Coach("Reid", List.of(), "normal"),
                new Coach("Vermeil", List.of("+2005"), "normal")));
        assertEquals(List.of(), current(new Coach("Gannon", List.of("+2026"), "normal")),
                "every coach has left, so there is no current one");
    }

    @Test void anUnknownEndTimeIsAnEndAndAnExplicitNoValueIsNot() {
        assertEquals(List.of("Open"), current(
                new Coach("Left", List.of("[somevalue]"), "normal"),
                new Coach("Open", List.of(QualifierCondition.NO_VALUE), "normal")));
    }

    @Test void anAbsentConditionAppliesTheTruthyRuleAfterIt() {
        // A preferred coach who has left must not hide the normal current one.
        assertEquals(List.of("Now"), current(
                new Coach("Before", List.of("+2020"), "preferred"),
                new Coach("Now", List.of(), "normal")));
        assertEquals(List.of("Preferred"), current(
                new Coach("Normal", List.of(), "normal"),
                new Coach("Preferred", List.of(), "preferred")));
    }

    @Test void anAbsentConditionNeedsOnlyItsQualifier() {
        QualifierCondition absent = QualifierCondition.absent("P582");
        assertTrue(absent.complete());
        assertEquals(List.of(), QualifierCondition.of("P582", List.of("Q1"), true).allowedQids());
        assertEquals(absent, QualifierCondition.of("P582", List.of(), true));
        assertFalse(QualifierCondition.absent("end").complete());
        assertEquals("P582 is absent", absent.display());
    }
}
