package quiz.graph;

import objectview.ViewableAdapter;
import objectview.annotations.Reference;
import objectview.field.FieldPath;
import objectview.field.ViewableContractFieldSet;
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

    @Test void onlyPopulatedSelectedFieldsQualifyAnEndpointAndTheMiddleMayBeBlank() {
        var middle = new Character("Middle");
        var left = new Character("Left");
        left.father = List.of(middle);
        left.clues = List.of("a clue");
        var right = new Character("Right");
        right.father = List.of(middle);
        right.clues = List.of(" ");
        var pool = List.of(left, middle, right);
        var endpoints = List.of(left, right);
        var connections = List.of(FieldPath.of("father"));
        var cards = List.of(FieldPath.of("clues"));

        assertTrue(SixDegreesPaths.rounds(pool, endpoints, connections, ignored -> null,
                ignored -> cards, 10, new Random(1)).isEmpty());

        right.clues = List.of("another clue");
        var found = SixDegreesPaths.rounds(pool, endpoints, connections, ignored -> null,
                ignored -> cards, 10, new Random(1));
        assertEquals(1, found.size());
        assertEquals(middle, found.getFirst().steps().getFirst().to());
    }

    @Test void connectivityUsesShortestPathsOfAnyLengthAndOnlyAnswersNoAcrossComponents() {
        var chain = new ArrayList<Character>();
        for (int i = 0; i < 9; i++) chain.add(new Character("Character " + i));
        for (int i = 0; i < 7; i++) chain.get(i).father = List.of(chain.get(i + 1));
        var endpoints = List.of(chain.getFirst(), chain.get(7), chain.getLast());
        var connections = List.of(FieldPath.of("father"));
        var cards = List.of(FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY));
        var rounds = SixDegreesPaths.connectivityRounds(chain, endpoints, connections, ignored -> null,
                ignored -> cards, 10, new Random(2));

        assertEquals(3, rounds.size());
        assertEquals(3, rounds.stream().map(round -> Set.of(round.start(), round.end())).distinct().count());
        for (var round : rounds) {
            if (round.start() == chain.getLast() || round.end() == chain.getLast()) {
                assertTrue(round.steps().isEmpty());
            } else {
                assertEquals(7, round.steps().size());
                assertEquals(round.start(), round.steps().getFirst().from());
                assertEquals(round.end(), round.steps().getLast().to());
                boolean forward = round.start() == chain.getFirst();
                assertTrue(round.steps().stream().allMatch(step -> step.forward() == forward));
            }
        }

        chain.get(7).mother = chain.getFirst();
        rounds = SixDegreesPaths.connectivityRounds(chain, endpoints, List.of(connections.getFirst(), FieldPath.of("mother")),
                ignored -> null, ignored -> cards, 2, new Random(2));
        assertEquals(List.of(0, 1), rounds.stream().map(round -> round.steps().size()).sorted().toList());
    }

    @Test void connectivityRoundsGiveEveryCardATurnBeforeAnyCardReturns() {
        var parent = new Character("Parent");
        var children = new ArrayList<Character>();
        for (int i = 0; i < 6; i++) {
            var child = new Character("Child " + i);
            child.father = List.of(parent);
            children.add(child);
        }
        var pool = new ArrayList<>(children);
        pool.add(parent);
        var cards = List.of(FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY));

        // Enumerating pairs in order paired the first shuffled child with every other one.
        var three = SixDegreesPaths.connectivityRounds(pool, children, List.of(FieldPath.of("father")),
                ignored -> null, ignored -> cards, 3, new Random(3));
        assertEquals(6, three.stream().flatMap(round -> java.util.stream.Stream.of(round.start(), round.end()))
                .distinct().count());

        var five = SixDegreesPaths.connectivityRounds(pool, children, List.of(FieldPath.of("father")),
                ignored -> null, ignored -> cards, 5, new Random(3));
        assertEquals(5, five.stream().map(round -> Set.of(round.start(), round.end())).distinct().count());
        var uses = new java.util.HashMap<Character, Integer>();
        five.forEach(round -> {
            uses.merge((Character) round.start(), 1, Integer::sum);
            uses.merge((Character) round.end(), 1, Integer::sum);
        });
        assertTrue(uses.values().stream().allMatch(count -> count <= 2), uses.toString());
    }

    private static List<SixDegreesPaths.Round> rounds(List<Character> loaded, List<Character> endpoints,
            String... fields) {
        return SixDegreesPaths.rounds(loaded, endpoints, List.of(fields).stream().map(FieldPath::of).toList(),
                ignored -> null, ignored -> List.of(FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY)),
                10, new Random(1));
    }

    private static class Character extends ViewableAdapter {
        private final String label;
        @Reference private List<Character> father = List.of();
        @Reference private Character mother;
        private List<String> clues = List.of();

        Character(String label) { this.label = label; }

        @Override public String getDisplayName() { return label; }
        @Override public String getIdentifier() { return label; }
        @Override public String typeName() { return "Character"; }
    }
}
