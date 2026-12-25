package quiz.graph;

import objectview.ViewableAdapter;
import objectview.annotations.Reference;
import objectview.field.FieldPath;
import objectview.field.ViewableContractFieldSet;
import org.junit.jupiter.api.Test;
import quiz.graph.SixDegreesPaths.MoveMode;
import quiz.graph.SixDegreesPaths.MoveStatus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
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
        assertEquals(List.of(true, false), path.steps().stream().map(step -> step.reasons().getFirst().forward()).toList());
        assertEquals(Set.of("father", "mother"), Set.copyOf(path.steps().stream()
                .map(step -> step.reasons().getFirst().relationship()).toList()));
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
        var connections = List.of(relation("father"));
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
        var connections = List.of(relation("father"));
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
                assertTrue(round.steps().stream().allMatch(step -> step.reasons().getFirst().forward() == forward));
            }
        }

        chain.get(7).mother = chain.getFirst();
        rounds = SixDegreesPaths.connectivityRounds(chain, endpoints, List.of(connections.getFirst(), relation("mother")),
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
        var three = SixDegreesPaths.connectivityRounds(pool, children, List.of(relation("father")),
                ignored -> null, ignored -> cards, 3, new Random(3));
        assertEquals(6, three.stream().flatMap(round -> java.util.stream.Stream.of(round.start(), round.end()))
                .distinct().count());

        var five = SixDegreesPaths.connectivityRounds(pool, children, List.of(relation("father")),
                ignored -> null, ignored -> cards, 5, new Random(3));
        assertEquals(5, five.stream().map(round -> Set.of(round.start(), round.end())).distinct().count());
        var uses = new java.util.HashMap<Character, Integer>();
        five.forEach(round -> {
            uses.merge((Character) round.start(), 1, Integer::sum);
            uses.merge((Character) round.end(), 1, Integer::sum);
        });
        assertTrue(uses.values().stream().allMatch(count -> count <= 2), uses.toString());
    }

    @Test void matchingCurrenciesAndDirectLinksGiveOneStepWithBothReasons() {
        var austria = new Country("Austria", new Currency("Euro", "EUR"));
        var france = new Country("France", new Currency("Euro", "EUR"), new Currency("CFP franc", "XPF"));
        var newCaledonia = new Country("New Caledonia", new Currency("CFP franc", "XPF"));
        var lookalike = new Country("Lookalike", new Currency("Euro", "different currency"));
        austria.neighbours = List.of(france);
        france.neighbours = List.of(austria);
        var countries = List.of(austria, france, newCaledonia, lookalike);
        var endpoints = List.of(austria, newCaledonia, lookalike);
        var cards = List.of(FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY));
        var sharedCurrency = new ConnectionRule(FieldPath.of("currency"), ConnectionRule.Kind.SHARED_VALUE);
        var rules = List.of(relation("neighbours"), sharedCurrency);
        var rounds = SixDegreesPaths.rounds(countries, endpoints, rules, ignored -> null, ignored -> cards,
                10, new Random(2));
        assertEquals(1, rounds.size());
        var steps = rounds.getFirst().steps();
        assertEquals(2, steps.size());
        assertEquals(france, steps.getFirst().to());
        var reasons = steps.stream().flatMap(step -> step.reasons().stream()).toList();
        assertEquals(3, reasons.size());
        assertEquals(Set.of("neighbours", "Shared currency (Euro)", "Shared currency (CFP franc)"),
                Set.copyOf(reasons.stream().map(SixDegreesPaths.Reason::relationship).toList()));
        assertTrue(reasons.stream().allMatch(SixDegreesPaths.Reason::undirected));

        assertTrue(SixDegreesPaths.rounds(countries, endpoints, List.of(relation("currency")),
                ignored -> null, ignored -> cards, 10, new Random(2)).isEmpty());
        var yesNo = SixDegreesPaths.connectivityRounds(countries, endpoints, List.of(sharedCurrency),
                ignored -> null, ignored -> cards, 10, new Random(2));
        assertEquals(List.of(0, 0, 2), yesNo.stream().map(round -> round.steps().size()).sorted().toList());
    }

    /**
     * A shared value linked every pair of cards that had it, so a value on 20,000 cards — a
     * Yes/No field on a large class — needed about 200 million edges and ran the server out of
     * memory. The value is now kept once with its members, and two members are still one step apart.
     */
    @Test void aValueSharedByTwentyThousandCardsStaysOneStepWithoutPairingEveryCard() {
        var countries = new ArrayList<LanguageCountry>();
        for (int i = 0; i < 20_000; i++) countries.add(new LanguageCountry("English " + i, "English"));
        var bridge = new LanguageCountry("Bridge", "English", "Greek");
        var greek = new LanguageCountry("Greek only", "Greek");
        countries.add(bridge);
        countries.add(greek);
        var start = countries.getFirst();
        var sharedLanguage = new ConnectionRule(FieldPath.of("languages"), ConnectionRule.Kind.SHARED_VALUE);
        var cards = List.of(FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY));

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            var game = SixDegreesPaths.game(countries, List.of(start, greek), List.of(sharedLanguage),
                    ignored -> null, ignored -> cards, 1, new Random(2));
            assertEquals(1, game.rounds().size());
            var steps = game.rounds().getFirst().steps();
            assertEquals(List.of(bridge, greek), steps.stream().map(SixDegreesPaths.Step::to).toList(),
                    steps.toString());
            assertEquals(List.of(new SixDegreesPaths.Reason("Shared languages (English)", false, true)),
                    steps.getFirst().reasons());

            // Any other English card is one step from the start, and the hint still leads through the bridge.
            var path = List.of(SixDegreesPaths.nodeKey(start));
            var other = game.playGraph().next(path, SixDegreesPaths.nodeKey(greek),
                    SixDegreesPaths.nodeKey(countries.get(19_999)));
            assertEquals(countries.get(19_999), other.to());
            assertEquals(bridge, game.playGraph().next(path, SixDegreesPaths.nodeKey(greek), null).to());
            assertThrows(IllegalArgumentException.class, () -> game.playGraph().next(path,
                    SixDegreesPaths.nodeKey(greek), SixDegreesPaths.nodeKey(greek)));
        });
    }

    @Test void sharedLanguageRoundsVaryTheirDestinationsWhenSeveralAreReachable() {
        var countries = List.of(
                new LanguageCountry("English A", "English"), new LanguageCountry("English B", "English"),
                new LanguageCountry("English C", "English"), new LanguageCountry("English D", "English"),
                new LanguageCountry("Greek A", "Greek"), new LanguageCountry("Greek B", "Greek"),
                new LanguageCountry("Greek C", "Greek"), new LanguageCountry("Greek D", "Greek"),
                new LanguageCountry("Bilingual", "English", "Greek"));
        var sharedLanguage = new ConnectionRule(FieldPath.of("languages"), ConnectionRule.Kind.SHARED_VALUE);
        var cards = List.of(FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY));

        var rounds = SixDegreesPaths.rounds(countries, countries, List.of(sharedLanguage), ignored -> null,
                ignored -> cards, 5, new Random(2));
        assertEquals(5, rounds.size());
        assertEquals(5, rounds.stream().map(SixDegreesPaths.Round::end).distinct().count(), rounds.toString());

        var all = SixDegreesPaths.rounds(countries, countries, List.of(sharedLanguage), ignored -> null,
                ignored -> cards, 20, new Random(2));
        assertEquals(16, all.size());
        assertEquals(16, all.stream().map(round -> Set.of(round.start(), round.end())).distinct().count());
        assertTrue(all.stream().allMatch(round -> round.steps().size() == 2));
    }

    @Test void guessesCanDetourAndHintsAvoidTheNodesAlreadyOnThePath() {
        var start = new Character("Start");
        var goal = new Character("Goal");
        var shortRoute = new Character("Short route");
        var deadEnd = new Character("Dead end");
        var detour = new Character("Detour");
        var continuation = new Character("Continuation");
        start.father = List.of(shortRoute, deadEnd, detour);
        shortRoute.father = List.of(goal);
        detour.father = List.of(continuation);
        continuation.father = List.of(goal);
        var graph = SixDegreesPaths.playGraph(List.of(start, goal, shortRoute, deadEnd, detour, continuation),
                List.of(relation("father")), ignored -> null);

        var first = SixDegreesPaths.nodeKey(start);
        var last = SixDegreesPaths.nodeKey(goal);
        var dead = SixDegreesPaths.nodeKey(deadEnd);
        assertEquals(2, graph.position(List.of(first), last, MoveMode.LIST).stepsRemaining());
        assertThrows(IllegalArgumentException.class, () -> graph.move(List.of(first), last, last, MoveMode.LIST));
        var failed = graph.move(List.of(first), last, dead, MoveMode.LIST);
        assertEquals(deadEnd, failed.step().to());
        assertEquals(MoveStatus.DEAD_END, failed.position().status());
        assertNull(failed.position().stepsRemaining());
        assertTrue(failed.position().choices().isEmpty());
        assertNull(graph.move(List.of(first, dead), last, null, MoveMode.LIST).step());
        assertThrows(IllegalArgumentException.class, () -> graph.move(List.of(first, dead), last, first, MoveMode.LIST));
        assertEquals(shortRoute, graph.move(List.of(first), last, null, MoveMode.LIST).step().to());

        var detourKey = SixDegreesPaths.nodeKey(detour);
        var rerouted = graph.move(List.of(first), last, detourKey, MoveMode.LIST);
        assertEquals(detour, rerouted.step().to());
        assertEquals(MoveStatus.PLAYING, rerouted.position().status());
        assertEquals(2, rerouted.position().stepsRemaining(), "the detour leaves two more steps from the new card");
        assertEquals(List.of(SixDegreesPaths.nodeKey(continuation)), rerouted.position().choices().stream()
                .map(SixDegreesPaths.Choice::key).toList());
        assertEquals(continuation, graph.move(List.of(first, detourKey), last, null, MoveMode.LIST).step().to());
        var complete = graph.move(List.of(first, detourKey, SixDegreesPaths.nodeKey(continuation)),
                last, null, MoveMode.LIST);
        assertEquals(goal, complete.step().to());
        assertEquals(0, complete.position().stepsRemaining());
    }

    @Test void fourChoicesExcludeTheOtherShortestMovesAndCanFailImmediately() {
        var start = new Character("Start");
        var goal = new Character("Goal");
        var bridge = new Character("Bridge");
        var twin = new Character("Equal route");
        var leaves = List.of(new Character("Leaf A"), new Character("Leaf B"), new Character("Leaf C"));
        start.father = List.of(bridge, twin, leaves.get(0), leaves.get(1), leaves.get(2));
        bridge.father = List.of(goal);
        twin.father = List.of(goal);
        var loaded = new ArrayList<>(List.of(start, goal, bridge, twin));
        loaded.addAll(leaves);
        var graph = SixDegreesPaths.playGraph(loaded, List.of(relation("father")), ignored -> null);
        var travelled = List.of(SixDegreesPaths.nodeKey(start));
        String target = SixDegreesPaths.nodeKey(goal);

        var options = graph.position(travelled, target, MoveMode.ABCD).choices();
        assertEquals(4, options.size());
        var moves = options.stream().map(choice -> graph.move(travelled, target, choice.key(), MoveMode.ABCD)).toList();
        assertEquals(1, moves.stream().filter(SixDegreesPaths.Move::shortest).count());
        assertEquals(3, moves.stream().filter(move -> move.position().status() == MoveStatus.DEAD_END).count());
        assertEquals(options, graph.position(travelled, target, MoveMode.ABCD).choices(), "Undo restores the same choices");
    }

    @Test void sparseStepsKeepTheirAvailableChoicesAndDoNotRemoveTheRound() {
        var start = new Character("Start");
        var bridge = new Character("Bridge");
        var goal = new Character("Goal");
        var deadEnd = new Character("Dead end");
        start.father = List.of(bridge, deadEnd);
        bridge.father = List.of(goal);
        var loaded = List.of(start, bridge, goal, deadEnd);
        var game = SixDegreesPaths.game(loaded, List.of(start, goal), List.of(relation("father")),
                ignored -> null, ignored -> List.of(FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY)),
                1, new Random(2));
        var round = game.rounds().getFirst();
        assertEquals(2, round.steps().size());
        var graph = game.playGraph();
        var path = List.of(SixDegreesPaths.nodeKey(start));
        String target = SixDegreesPaths.nodeKey(goal);
        var options = graph.position(path, target, MoveMode.ABCD).choices();
        assertEquals(Set.of("Bridge", "Dead end", "Goal"), options.stream().map(SixDegreesPaths.Choice::label)
                .collect(java.util.stream.Collectors.toSet()));
        var disconnectedGuess = graph.move(path, target, target, MoveMode.ABCD);
        assertNull(disconnectedGuess.step());
        assertEquals(MoveStatus.PLAYING, disconnectedGuess.position().status());
        assertEquals(options, disconnectedGuess.position().choices());
        var first = graph.move(path, target, SixDegreesPaths.nodeKey(bridge), MoveMode.ABCD);
        assertTrue(first.shortest());
        assertEquals(Set.of(target, SixDegreesPaths.nodeKey(deadEnd)), first.position().choices().stream()
                .map(SixDegreesPaths.Choice::key).collect(java.util.stream.Collectors.toSet()));
        assertEquals(MoveStatus.COMPLETE,
                graph.move(List.of(path.getFirst(), SixDegreesPaths.nodeKey(bridge)), target, target, MoveMode.ABCD)
                        .position().status());
    }

    @Test void sharedCurrenciesReadEveryRelationshipAndIgnoreItsStatus() {
        var dollar = new Currency("US dollar", "Q4917");
        var rand = new Currency("Rand", "Q181907");
        var left = new QualifiedCountry("Left", new CurrencyUse(dollar, "de jure"));
        var bridge = new QualifiedCountry("Bridge", new CurrencyUse(dollar, "de facto"),
                new CurrencyUse(rand, "de facto"));
        var right = new QualifiedCountry("Right", new CurrencyUse(rand, "de jure"));
        var connection = new ConnectionRule(FieldPath.parse("currency.currency"), ConnectionRule.Kind.SHARED_VALUE);
        var rounds = SixDegreesPaths.rounds(List.of(left, bridge, right), List.of(left, right),
                List.of(connection), ignored -> null, ignored -> List.of(FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY)),
                1, new Random(2));
        assertEquals(2, rounds.getFirst().steps().size());
        assertEquals(bridge, rounds.getFirst().steps().getFirst().to());
    }

    private static List<SixDegreesPaths.Round> rounds(List<Character> loaded, List<Character> endpoints,
            String... fields) {
        return SixDegreesPaths.rounds(loaded, endpoints, List.of(fields).stream().map(SixDegreesPathsTest::relation).toList(),
                ignored -> null, ignored -> List.of(FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY)),
                10, new Random(1));
    }

    private static ConnectionRule relation(String field) {
        return new ConnectionRule(FieldPath.of(field), ConnectionRule.Kind.RELATION);
    }

    private static class Country extends ViewableAdapter {
        private final String label;
        @Reference private final List<Currency> currency;
        @Reference private List<Country> neighbours = List.of();

        Country(String label, Currency... currency) {
            this.label = label;
            this.currency = List.of(currency);
        }

        @Override public String getDisplayName() { return label; }
        @Override public String getIdentifier() { return label; }
    }

    private static class QualifiedCountry extends ViewableAdapter {
        private final String label;
        @Reference private final List<CurrencyUse> currency;

        QualifiedCountry(String label, CurrencyUse... currency) {
            this.label = label;
            this.currency = List.of(currency);
        }

        @Override public String getDisplayName() { return label; }
        @Override public String getIdentifier() { return label; }
    }

    private static class CurrencyUse extends ViewableAdapter {
        @Reference private final Currency currency;
        private final String status;

        CurrencyUse(Currency currency, String status) {
            this.currency = currency;
            this.status = status;
        }

        @Override public String getDisplayName() { return currency.getDisplayName(); }
        @Override public String getIdentifier() { return currency.getIdentifier() + ":" + status; }
    }

    private static class LanguageCountry extends ViewableAdapter {
        private final String label;
        private final List<String> languages;

        LanguageCountry(String label, String... languages) {
            this.label = label;
            this.languages = List.of(languages);
        }

        @Override public String getDisplayName() { return label; }
        @Override public String getIdentifier() { return label; }
    }

    private static class Currency extends ViewableAdapter {
        private final String label;
        private final String identifier;

        Currency(String label, String identifier) {
            this.label = label;
            this.identifier = identifier;
        }

        @Override public String getDisplayName() { return label; }
        @Override public String getIdentifier() { return identifier; }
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
