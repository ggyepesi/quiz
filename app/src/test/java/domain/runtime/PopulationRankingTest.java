package domain.runtime;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PopulationRankingTest {
    @Test void displayedUnitsDoNotChangeTheNumericOrder() {
        var lower = new WikidataDynamicObject("Q1", "Lower");
        lower.put("temperature", new Quantity(2, "K"));
        var higher = new WikidataDynamicObject("Q2", "Higher");
        higher.put("temperature", 1500);

        assertEquals(List.of(higher, lower), PopulationRanking.descending(
                List.of(lower, higher), "temperature", ignored -> null));
    }
}
