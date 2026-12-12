package quiz.graph;

import objectview.ViewableAdapter;
import objectview.annotations.Reference;
import objectview.field.FieldPath;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SixDegreesPathsTest {
    @Test void onlyEndpointsBelongToTheGroupAndEveryStepKeepsTheOriginalLinkDirection() {
        var left = new Character("Left");
        var right = new Character("Right");
        var parent = new Character("Parent");
        left.father = List.of(parent);
        right.mother = parent;
        left.mother = right;

        var pool = List.of(left, right, parent);
        var endpoints = List.of(left, right);
        // A direct link is shorter than the common-parent route.
        assertTrue(rounds(pool, endpoints, "father", "mother").isEmpty());
        left.mother = null;
        var found = rounds(pool, endpoints, "father", "mother");
        assertEquals(1, found.size());
        var path = found.getFirst();
        assertEquals(Set.of(left, right), Set.of(path.start(), path.end()));
        assertEquals(parent, path.steps().getFirst().to());
        assertEquals(parent, path.steps().getLast().from());
        assertEquals(List.of(true, false), path.steps().stream().map(SixDegreesPaths.Step::forward).toList());
        assertEquals(Set.of("father", "mother"), Set.copyOf(path.steps().stream()
                .map(SixDegreesPaths.Step::relationship).toList()));
        assertTrue(rounds(pool, endpoints, "father").isEmpty());
    }

    @Test void onlyExistingTypedCardsCanConnectEndpointsAndSevenStepsAreOutsideTheGame() {
        var chain = new ArrayList<Character>();
        for (int i = 0; i < 8; i++) chain.add(new Character("Character " + i));
        for (int i = 0; i < 7; i++) chain.get(i).father = List.of(chain.get(i + 1));
        assertEquals(6, rounds(chain, List.of(chain.getFirst(), chain.get(6)), "father")
                .getFirst().steps().size());
        assertTrue(rounds(chain, List.of(chain.getFirst(), chain.getLast()), "father").isEmpty());

        var imported = new Character(chain.get(1).getIdentifier()) {
            @Override public String typeName() { return "Unrelated"; }
        };
        var external = new Character(chain.get(1).getIdentifier()) {
            @Override public boolean navigationOnly() { return true; }
        };
        chain.getFirst().father = List.of(imported, external, chain.getFirst());
        assertTrue(rounds(chain, List.of(chain.getFirst(), chain.get(2)), "father").isEmpty());
    }

    private static List<SixDegreesPaths.Round> rounds(List<Character> loaded, List<Character> endpoints,
            String... fields) {
        return SixDegreesPaths.rounds(loaded, endpoints, List.of(fields).stream().map(FieldPath::of).toList(),
                ignored -> null, ignored -> true, 10, new Random(1));
    }

    private static class Character extends ViewableAdapter {
        private final String label;
        @Reference private List<Character> father = List.of();
        @Reference private Character mother;

        Character(String label) { this.label = label; }

        @Override public String getDisplayName() { return label; }
        @Override public String getIdentifier() { return label; }
        @Override public String typeName() { return "Character"; }
    }
}
