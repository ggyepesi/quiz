package quiz.graph;

import objectview.Viewable;
import objectview.field.FieldAccess;
import objectview.field.FieldPath;
import objectview.field.FieldSchema;
import objectview.field.ResolvedFieldPath;
import objectview.field.LinkedTextSequence;
import objectview.field.ValuePresence;
import quiz.data.FixedChoiceOptions;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.IntStream;

/** Connection quizzes over one loaded class. A group can restrict the endpoints. */
public final class SixDegreesPaths {
    private static final int MIN_STEPS = 2;
    private static final int MAX_STEPS = 6;

    private SixDegreesPaths() { }

    public record Reason(String relationship, boolean forward, boolean undirected) { }
    public record Step(Viewable from, Viewable to, List<Reason> reasons) { }
    public record Round(Viewable start, Viewable end, List<Step> steps) { }
    public record Game(List<Round> rounds, PlayGraph playGraph) { }

    public record Choice(String key, String label) {
        @Override public String toString() { return label; }
    }

    public enum MoveMode {
        FREE("Type a card"), ABCD("ABCD"), LIST("List");

        private final String label;

        MoveMode(String label) { this.label = label; }

        @Override public String toString() { return label; }
    }

    public enum MoveStatus { PLAYING, COMPLETE, DEAD_END }

    /** A null remaining distance means the destination is unreachable from here. */
    public record Position(MoveStatus status, List<Choice> choices, Integer stepsRemaining) { }
    public record Move(Step step, Position position, boolean shortest) { }

    public static String noRounds() {
        return "No pairs are connected in two to six steps using these fields and group.";
    }

    public static String nodeKey(Viewable value) {
        var type = java.util.Objects.toString(value.identityTypeName(), "");
        return type.length() + ":" + type + value.getIdentifier();
    }

    public static List<Choice> choices(Collection<? extends Viewable> loaded) {
        var names = new LinkedHashMap<String, String>();
        loaded.stream().filter(value -> ValuePresence.isPresent(value.getIdentifier()))
                .forEach(value -> names.putIfAbsent(nodeKey(value), choiceName(value)));
        var used = new HashSet<String>();
        return names.entrySet().stream()
                .sorted(Map.Entry.comparingByValue(String.CASE_INSENSITIVE_ORDER))
                .map(entry -> {
                    String label = entry.getValue();
                    int copy = 2;
                    while (!used.add(label.toLowerCase(java.util.Locale.ROOT))) {
                        label = entry.getValue() + " (" + copy++ + ")";
                    }
                    return new Choice(entry.getKey(), label);
                }).toList();
    }

    private static String choiceName(Viewable value) {
        String label = value.getDisplayName();
        return ValuePresence.isPresent(label) ? label.strip() : value.getIdentifier();
    }

    private record Identity(String type, String id) {
        static Identity of(Viewable value) {
            return new Identity(value.identityTypeName(), value.getIdentifier());
        }
    }

    private record Explanation(ConnectionRule rule, String relationship) { }
    /** The direct links between two cards, each with the cards whose field states it. */
    private static final class Edge {
        private final Map<Explanation, LinkedHashSet<Identity>> evidence = new LinkedHashMap<>();
    }
    private record SharedValue(ConnectionRule rule, Object key) { }
    private record SharedMembers(Explanation explanation, LinkedHashSet<Identity> members) { }

    /**
     * Cards connected by direct links and by shared values. A shared value is kept once with
     * its members rather than as an edge between every pair of them: a value most cards share,
     * such as a Yes/No field, would otherwise need a number of edges that grows with the square
     * of its members. Two members of one shared value are still one step apart.
     */
    private static final class Connections {
        private final Map<Identity, Map<Identity, Edge>> direct = new HashMap<>();
        private final Map<Identity, List<SharedMembers>> shared = new HashMap<>();

        boolean adjacent(Identity from, Identity to) {
            return direct.getOrDefault(from, Map.of()).containsKey(to)
                    || shared.getOrDefault(from, List.of()).stream().anyMatch(group -> group.members().contains(to));
        }

        Stream<Identity> neighbours(Identity node) {
            return Stream.concat(direct.getOrDefault(node, Map.of()).keySet().stream(),
                    shared.getOrDefault(node, List.of()).stream().flatMap(group -> group.members().stream()))
                    .distinct();
        }

        List<Reason> reasons(Identity from, Identity to) {
            var reasons = new ArrayList<Reason>();
            var edge = direct.getOrDefault(from, Map.of()).get(to);
            if (edge != null) {
                edge.evidence.forEach((explanation, sources) -> reasons.add(
                        new Reason(explanation.relationship(), sources.contains(from), sources.size() > 1)));
            }
            for (var group : shared.getOrDefault(from, List.of())) {
                if (group.members().contains(to)) reasons.add(new Reason(group.explanation().relationship(), false, true));
            }
            return List.copyOf(reasons);
        }

        /**
         * Breadth-first distances from {@code root}, skipping excluded cards. Each shared value
         * is expanded once, from the first member the search reaches, so the search stays linear
         * in the stored links and memberships.
         */
        Search search(Identity root, Predicate<Identity> excluded, int maxDepth, Identity stopAt) {
            var search = new Search(new LinkedHashMap<>(), new HashMap<>());
            var expanded = Collections.newSetFromMap(new java.util.IdentityHashMap<SharedMembers, Boolean>());
            var queue = new java.util.ArrayDeque<Identity>();
            search.depth().put(root, 0);
            queue.add(root);
            while (!queue.isEmpty()) {
                Identity node = queue.poll();
                if (node.equals(stopAt)) break;
                int depth = search.depth().get(node);
                if (depth >= maxDepth) continue;
                var reach = new ArrayList<>(direct.getOrDefault(node, Map.of()).keySet());
                for (var group : shared.getOrDefault(node, List.of())) {
                    if (expanded.add(group)) reach.addAll(group.members());
                }
                for (Identity next : reach) {
                    if (search.depth().containsKey(next) || excluded.test(next)) continue;
                    search.depth().put(next, depth + 1);
                    search.parent().put(next, node);
                    queue.add(next);
                }
            }
            return search;
        }

        /** The cards in each connected part of the graph. */
        Map<Identity, Integer> components(Collection<Identity> cards) {
            var component = new HashMap<Identity, Integer>();
            int index = 0;
            for (Identity card : cards) {
                if (component.containsKey(card)) continue;
                for (Identity reached : search(card, ignored -> false, Integer.MAX_VALUE, null).depth().keySet()) {
                    component.put(reached, index);
                }
                index++;
            }
            return component;
        }
    }

    /** Visited cards in breadth-first order with their distance and the card they were reached from. */
    private record Search(LinkedHashMap<Identity, Integer> depth, Map<Identity, Identity> parent) { }

    private record Board(PlayGraph playGraph, List<Identity> candidates) {
        Map<Identity, Viewable> instances() { return playGraph.instances; }
        Connections graph() { return playGraph.graph; }
    }
    private record Pair(Identity start, Identity end) { }

    public static List<Round> rounds(Collection<? extends Viewable> loaded,
            Collection<? extends Viewable> endpoints, List<ConnectionRule> connections,
            Function<Viewable, FieldSchema> schemas, Function<Viewable, List<FieldPath>> cardFields,
            int count, Random random) {
        return game(loaded, endpoints, connections, schemas, cardFields, count, random).rounds();
    }

    public static Game game(Collection<? extends Viewable> loaded,
            Collection<? extends Viewable> endpoints, List<ConnectionRule> connections,
            Function<Viewable, FieldSchema> schemas, Function<Viewable, List<FieldPath>> cardFields,
            int count, Random random) {
        if (count < 1 || connections.isEmpty()) return new Game(List.of(), null);
        Board board = board(loaded, endpoints, connections, schemas, cardFields, random);
        return new Game(rounds(board, count, random), board.playGraph());
    }

    private static List<Round> rounds(Board board, int count, Random random) {
        if (board.candidates().size() < 2) return List.of();
        var candidates = new HashSet<>(board.candidates());
        var starts = new ArrayList<>(board.candidates());
        var usedPairs = new HashSet<Pair>();
        var destinationUses = new HashMap<Identity, Integer>();
        List<Round> rounds = new ArrayList<>();
        Identity previousDestination = null;

        // Give each start a turn per pass. Discovery order must not decide the destination.
        while (rounds.size() < count && !starts.isEmpty()) {
            for (var remaining = starts.iterator(); remaining.hasNext() && rounds.size() < count; ) {
                Identity start = remaining.next();
                var search = board.graph().search(start, ignored -> false, MAX_STEPS, null);
                var destinations = new ArrayList<Identity>();
                search.depth().forEach((end, steps) -> {
                    if (steps >= MIN_STEPS && candidates.contains(end) && !usedPairs.contains(new Pair(start, end))) {
                        destinations.add(end);
                    }
                });
                if (destinations.isEmpty()) {
                    remaining.remove();
                    continue;
                }
                if (destinations.size() > 1) destinations.remove(previousDestination);
                Collections.shuffle(destinations, random);
                Identity end = Collections.min(destinations,
                        Comparator.comparingInt(destination -> destinationUses.getOrDefault(destination, 0)));
                rounds.add(round(search, board.graph(), board.instances(), start, end));
                usedPairs.add(new Pair(start, end));
                usedPairs.add(new Pair(end, start));
                destinationUses.merge(end, 1, Integer::sum);
                previousDestination = end;
            }
        }
        return List.copyOf(rounds);
    }

    public static PlayGraph playGraph(Collection<? extends Viewable> loaded, List<ConnectionRule> connections,
            Function<Viewable, FieldSchema> schemas) {
        return new PlayGraph(instances(loaded), connections, schemas, true);
    }

    /** The same adjacency and relation evidence that selected the quiz's starting pairs. */
    public static final class PlayGraph {
        private final Map<Identity, Viewable> instances;
        private final Map<String, Identity> keys = new HashMap<>();
        private final Map<Identity, Choice> choices = new HashMap<>();
        private final Connections graph;

        private PlayGraph(Map<Identity, Viewable> instances, List<ConnectionRule> connections,
                Function<Viewable, FieldSchema> schemas, boolean playable) {
            this.instances = instances;
            instances.forEach((identity, card) -> keys.put(nodeKey(card), identity));
            SixDegreesPaths.choices(instances.values()).forEach(choice -> choices.put(keys.get(choice.key()), choice));
            graph = playable ? SixDegreesPaths.graph(instances, connections, schemas) : null;
        }

        private record Cursor(Identity from, Identity goal, Set<Identity> visited, Search search) {
            Identity next() { return search.parent().get(from); }
            boolean shortest(Identity to) {
                Integer distance = search.depth().get(from);
                return distance != null && distance > 0
                        && Integer.valueOf(distance - 1).equals(search.depth().get(to));
            }
        }

        public Position position(List<String> travelled, String destination, MoveMode mode) {
            return position(cursor(travelled, destination), mode);
        }

        public Step next(List<String> travelled, String destination, String guess) {
            return move(travelled, destination, guess, MoveMode.FREE).step();
        }

        /** Apply a guess or suggest one step along a shortest continuation of the current path. */
        public Move move(List<String> travelled, String destination, String guess, MoveMode mode) {
            var before = cursor(travelled, destination);
            if (before.from().equals(before.goal())) {
                throw new IllegalArgumentException("The current path has no next node.");
            }
            Identity to = before.next();
            if (guess != null) {
                to = keys.get(guess);
                if (to == null) throw new IllegalArgumentException("Choose a card from the list.");
                if (before.visited().contains(to)) throw new IllegalArgumentException("That card is already on your path.");
                boolean adjacent = graph.adjacent(before.from(), to);
                if (before.next() != null && mode == MoveMode.ABCD) {
                    var offered = position(before, mode);
                    if (offered.choices().stream().noneMatch(choice -> choice.key().equals(guess))) {
                        throw new IllegalArgumentException("Choose one of the offered cards.");
                    }
                    if (!adjacent) return new Move(null, offered, false);
                } else if (!adjacent) {
                    throw new IllegalArgumentException("That card is not connected to the current node.");
                }
            }
            if (before.next() == null) return new Move(null, position(before, mode), false);
            var visited = new HashSet<>(before.visited());
            visited.add(to);
            var after = cursor(to, before.goal(), visited);
            return new Move(step(instances, graph, before.from(), to), position(after, mode), before.shortest(to));
        }

        private Cursor cursor(List<String> travelled, String destination) {
            if (graph == null || travelled == null || travelled.isEmpty() || travelled.size() > instances.size()) {
                throw new IllegalArgumentException("The current path is unavailable. Restart this round.");
            }
            var visited = new HashSet<Identity>();
            Identity from = null;
            for (String key : travelled) {
                Identity current = keys.get(key);
                if (current == null || !visited.add(current) || from != null && !graph.adjacent(from, current)) {
                    throw new IllegalArgumentException("The current path is unavailable. Restart this round.");
                }
                from = current;
            }
            Identity goal = keys.get(destination);
            if (goal == null || visited.contains(goal) && !goal.equals(from)) {
                throw new IllegalArgumentException("The current path has no next node.");
            }
            return cursor(from, goal, visited);
        }

        private Cursor cursor(Identity from, Identity goal, Set<Identity> visited) {
            // Search back from the destination. The current node's parent is the
            // next node to visit, and the earlier guesses are excluded from the search.
            var search = graph.search(goal, node -> !node.equals(from) && visited.contains(node),
                    Integer.MAX_VALUE, from);
            return new Cursor(from, goal, visited, search);
        }

        private Stream<Identity> legalMoves(Cursor cursor) {
            return graph.neighbours(cursor.from()).filter(node -> !cursor.visited().contains(node));
        }

        private Stream<Identity> distractors(Cursor cursor) {
            return legalMoves(cursor).filter(node -> !cursor.shortest(node));
        }

        private Position position(Cursor cursor, MoveMode mode) {
            Integer remaining = cursor.search().depth().get(cursor.from());
            if (remaining == null) return new Position(MoveStatus.DEAD_END, List.of(), null);
            if (remaining == 0) return new Position(MoveStatus.COMPLETE, List.of(), 0);
            if (mode == MoveMode.FREE) return new Position(MoveStatus.PLAYING, List.of(), remaining);
            if (mode == MoveMode.LIST) {
                return new Position(MoveStatus.PLAYING, legalMoves(cursor).map(choices::get)
                        .sorted(Comparator.comparing(Choice::label, String.CASE_INSENSITIVE_ORDER)).toList(), remaining);
            }
            // Stable for the same position, including after Undo and if the web graph is reloaded.
            var decoys = distractors(cursor).map(choices::get).sorted(Comparator.comparing(Choice::key)).toList();
            var shuffle = new Random(java.util.Objects.hash(cursor.from(), cursor.goal(), cursor.visited()));
            var correct = List.of(choices.get(cursor.next()));
            if (decoys.size() >= 3) {
                return new Position(MoveStatus.PLAYING,
                        FixedChoiceOptions.choose(correct, List.of(), decoys, 4, shuffle), remaining);
            }
            var nonNeighbours = choices.entrySet().stream()
                    .filter(entry -> !cursor.visited().contains(entry.getKey())
                            && !graph.adjacent(cursor.from(), entry.getKey()))
                    .map(Map.Entry::getValue).sorted(Comparator.comparing(Choice::key)).toList();
            var options = new ArrayList<>(FixedChoiceOptions.choose(
                    correct, List.of(), nonNeighbours, 4 - decoys.size(), shuffle));
            options.addAll(decoys);
            Collections.shuffle(options, shuffle);
            return new Position(MoveStatus.PLAYING, List.copyOf(options), remaining);
        }
    }

    /** Mix connected and disconnected pairs where the endpoint population allows it. */
    public static List<Round> connectivityRounds(Collection<? extends Viewable> loaded,
            Collection<? extends Viewable> endpoints, List<ConnectionRule> connections,
            Function<Viewable, FieldSchema> schemas, Function<Viewable, List<FieldPath>> cardFields,
            int count, Random random) {
        if (count < 1 || connections.isEmpty()) return List.of();
        Board board = board(loaded, endpoints, connections, schemas, cardFields, random);
        if (board.candidates().size() < 2) return List.of();

        var candidates = board.candidates();
        var componentByVertex = board.graph().components(candidates);
        int[] component = candidates.stream().mapToInt(componentByVertex::get).toArray();
        var connected = pairs(candidates, component, true, count);
        var disconnected = pairs(candidates, component, false, count);
        var rounds = new ArrayList<Round>();
        boolean useConnected = random.nextBoolean();
        int yes = 0;
        int no = 0;
        while (rounds.size() < count && (yes < connected.size() || no < disconnected.size())) {
            if (yes < connected.size() && (useConnected || no == disconnected.size())) {
                rounds.add(connectedRound(board, connected.get(yes++)));
            } else {
                Pair pair = disconnected.get(no++);
                rounds.add(new Round(board.instances().get(pair.start()), board.instances().get(pair.end()), List.of()));
            }
            useConnected = !useConnected;
        }
        Collections.shuffle(rounds, random);
        return List.copyOf(rounds);
    }

    /**
     * Distinct pairs whose endpoints are, or are not, in the same component. Each pass pairs
     * every card at most once, walking the shuffled candidates, so a card returns only after
     * the others have had a turn. Taking pairs in their enumeration order made most rounds
     * share the first candidate.
     */
    private static List<Pair> pairs(List<Identity> candidates, int[] component, boolean connected, int count) {
        var pairs = new ArrayList<Pair>();
        var taken = new java.util.HashSet<Long>();
        int n = candidates.size();
        while (pairs.size() < count) {
            boolean[] used = new boolean[n];
            boolean added = false;
            for (int i = 0; i < n && pairs.size() < count; i++) {
                if (used[i]) continue;
                for (int j = i + 1; j < n; j++) {
                    if (used[j] || (component[i] == component[j]) != connected || !taken.add((long) i * n + j)) continue;
                    pairs.add(new Pair(candidates.get(i), candidates.get(j)));
                    used[i] = used[j] = true;
                    added = true;
                    break;
                }
            }
            if (!added) break;
        }
        return pairs;
    }

    private static Round connectedRound(Board board, Pair pair) {
        var search = board.graph().search(pair.start(), ignored -> false, Integer.MAX_VALUE, pair.end());
        if (!search.depth().containsKey(pair.end())) throw new IllegalStateException("No path inside a connected component");
        return round(search, board.graph(), board.instances(), pair.start(), pair.end());
    }

    private static Board board(Collection<? extends Viewable> loaded, Collection<? extends Viewable> endpoints,
            List<ConnectionRule> connections, Function<Viewable, FieldSchema> schemas,
            Function<Viewable, List<FieldPath>> cardFields, Random random) {
        var instances = instances(loaded);
        List<Identity> candidates = new ArrayList<>(endpoints.stream().map(Identity::of)
                .distinct().filter(key -> instances.containsKey(key)
                        && hasCardValue(instances.get(key), cardFields, schemas)).toList());
        Collections.shuffle(candidates, random);
        return new Board(new PlayGraph(instances, connections, schemas, candidates.size() >= 2), candidates);
    }

    private static Map<Identity, Viewable> instances(Collection<? extends Viewable> loaded) {
        Map<Identity, Viewable> instances = new LinkedHashMap<>();
        loaded.stream().filter(value -> ValuePresence.isPresent(value.getIdentifier()))
                .forEach(value -> instances.putIfAbsent(Identity.of(value), value));
        return instances;
    }

    private static boolean hasCardValue(Viewable value,
            Function<Viewable, List<FieldPath>> cardFields, Function<Viewable, FieldSchema> schemas) {
        return cardFields.apply(value).stream().anyMatch(path -> !path.isRoot()
                && ValuePresence.isPresent(FieldAccess.getPathValues(value, path, schemas)));
    }

    private static Connections graph(Map<Identity, Viewable> instances,
            List<ConnectionRule> connections, Function<Viewable, FieldSchema> schemas) {
        var graph = new Connections();
        Map<SharedValue, SharedMembers> shared = new LinkedHashMap<>();
        instances.forEach((source, value) -> {
            for (var rule : connections) {
                for (var occurrence : ResolvedFieldPath.resolve(value, rule.field(), schemas).occurrences()) {
                    var field = occurrence.field();
                    if (!rule.kind().supports(field)) continue;
                    var values = elements(occurrence.value());
                    switch (rule.kind()) {
                        case RELATION -> values.filter(Viewable.class::isInstance).map(Viewable.class::cast)
                                .filter(target -> !target.navigationOnly()).map(Identity::of).forEach(target -> {
                                    if (!source.equals(target) && instances.containsKey(target)) {
                                        connect(graph, source, target, new Explanation(rule, field.label()), source);
                                    }
                                });
                        case SHARED_VALUE -> values.forEach(member -> {
                            Object key = sharedKey(member);
                            if (key == null) return;
                            shared.computeIfAbsent(new SharedValue(rule, key), ignored -> {
                                String caption = member instanceof Viewable ref ? ref.getDisplayName() : key.toString();
                                String relationship = "Shared " + field.label();
                                if (ValuePresence.isPresent(caption)) relationship += " (" + caption + ")";
                                return new SharedMembers(new Explanation(rule, relationship), new LinkedHashSet<>());
                            }).members().add(source);
                        });
                    }
                }
            }
        });
        for (var group : shared.values()) {
            if (group.members().size() < 2) continue;
            for (Identity member : group.members()) {
                graph.shared.computeIfAbsent(member, ignored -> new ArrayList<>()).add(group);
            }
        }
        return graph;
    }

    private static void connect(Connections graph, Identity from, Identity to,
                                Explanation explanation, Identity subject) {
        var edge = graph.direct.computeIfAbsent(from, ignored -> new HashMap<>()).get(to);
        if (edge == null) {
            edge = new Edge();
            graph.direct.get(from).put(to, edge);
            graph.direct.computeIfAbsent(to, ignored -> new HashMap<>()).put(from, edge);
        }
        edge.evidence.computeIfAbsent(explanation, ignored -> new LinkedHashSet<>()).add(subject);
    }

    private static Stream<?> elements(Object value) {
        if (value instanceof Collection<?> values) return values.stream().flatMap(SixDegreesPaths::elements);
        if (value instanceof Map<?, ?> values) return values.values().stream().flatMap(SixDegreesPaths::elements);
        if (value != null && value.getClass().isArray()) {
            return IntStream.range(0, Array.getLength(value)).mapToObj(index -> Array.get(value, index))
                    .flatMap(SixDegreesPaths::elements);
        }
        return Stream.ofNullable(value);
    }

    private static Object sharedKey(Object value) {
        if (!ValuePresence.isPresent(value)) return null;
        if (value instanceof Viewable ref) {
            return ValuePresence.isPresent(ref.getIdentifier()) ? Identity.of(ref) : null;
        }
        if (value instanceof LinkedTextSequence text) return text.text();
        return value instanceof CharSequence text ? text.toString() : value;
    }

    private static Round round(Search search, Connections graph, Map<Identity, Viewable> instances,
            Identity start, Identity end) {
        List<Step> steps = new ArrayList<>();
        for (Identity to = end; !to.equals(start); ) {
            Identity from = search.parent().get(to);
            steps.add(step(instances, graph, from, to));
            to = from;
        }
        Collections.reverse(steps);
        return new Round(instances.get(start), instances.get(end), List.copyOf(steps));
    }

    private static Step step(Map<Identity, Viewable> instances, Connections graph, Identity from, Identity to) {
        return new Step(instances.get(from), instances.get(to), graph.reasons(from, to));
    }
}
