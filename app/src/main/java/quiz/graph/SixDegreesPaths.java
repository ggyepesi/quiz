package quiz.graph;

import objectview.Viewable;
import objectview.field.FieldAccess;
import objectview.field.FieldPath;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import objectview.field.ValuePresence;
import org.jgrapht.Graph;
import org.jgrapht.alg.connectivity.ConnectivityInspector;
import org.jgrapht.graph.SimpleGraph;
import org.jgrapht.graph.MaskSubgraph;
import org.jgrapht.traverse.BreadthFirstIterator;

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
    /** One undirected edge for the search, retaining every reason the cards are connected. */
    private static final class Edge {
        private final Map<Explanation, LinkedHashSet<Identity>> evidence = new LinkedHashMap<>();
    }
    private record SharedValue(ConnectionRule rule, Object key) { }
    private record SharedMembers(Explanation explanation, LinkedHashSet<Identity> members) { }
    private record Board(PlayGraph playGraph, List<Identity> candidates) {
        Map<Identity, Viewable> instances() { return playGraph.instances; }
        Graph<Identity, Edge> graph() { return playGraph.graph; }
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
                var search = new BreadthFirstIterator<>(board.graph(), start);
                var destinations = new ArrayList<Identity>();
                while (search.hasNext()) {
                    Identity end = search.next();
                    int steps = search.getDepth(end);
                    if (steps > MAX_STEPS) break;
                    if (steps >= MIN_STEPS && candidates.contains(end) && !usedPairs.contains(new Pair(start, end))) {
                        destinations.add(end);
                    }
                }
                if (destinations.isEmpty()) {
                    remaining.remove();
                    continue;
                }
                if (destinations.size() > 1) destinations.remove(previousDestination);
                Collections.shuffle(destinations, random);
                Identity end = Collections.min(destinations,
                        Comparator.comparingInt(destination -> destinationUses.getOrDefault(destination, 0)));
                rounds.add(round(search, board.instances(), start, end));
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
        private final Graph<Identity, Edge> graph;

        private PlayGraph(Map<Identity, Viewable> instances, List<ConnectionRule> connections,
                Function<Viewable, FieldSchema> schemas, boolean playable) {
            this.instances = instances;
            instances.forEach((identity, card) -> keys.put(nodeKey(card), identity));
            graph = playable ? SixDegreesPaths.graph(instances, connections, schemas) : null;
        }

        /** Apply a guess or suggest one step along a shortest continuation of the current path. */
        public Step next(List<String> travelled, String destination, String guess) {
            if (travelled == null || travelled.isEmpty() || travelled.size() > instances.size()) {
                throw new IllegalArgumentException("The current path is unavailable. Restart this round.");
            }
            var visited = new HashSet<Identity>();
            Identity from = null;
            for (String key : travelled) {
                Identity current = keys.get(key);
                if (current == null || !visited.add(current) || from != null && !graph.containsEdge(from, current)) {
                    throw new IllegalArgumentException("The current path is unavailable. Restart this round.");
                }
                from = current;
            }
            Identity goal = keys.get(destination);
            if (goal == null || visited.contains(goal)) {
                throw new IllegalArgumentException("The current path has no next node.");
            }
            if (guess != null) {
                Identity to = keys.get(guess);
                if (to == null) throw new IllegalArgumentException("Choose a card from the list.");
                if (visited.contains(to)) throw new IllegalArgumentException("That card is already on your path.");
                Edge edge = graph.getEdge(from, to);
                if (edge == null) throw new IllegalArgumentException("That card is not connected to the current node.");
                return step(instances, from, to, edge);
            }
            // Search back from the destination. The current node's parent is the
            // next node to visit, and the earlier guesses are excluded from the search.
            visited.remove(from);
            var search = new BreadthFirstIterator<>(new MaskSubgraph<>(graph, visited::contains, ignored -> false), goal);
            while (search.hasNext()) {
                if (search.next().equals(from)) {
                    return step(instances, from, search.getParent(from), search.getSpanningTreeEdge(from));
                }
            }
            return null;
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

        var components = new ConnectivityInspector<>(board.graph()).connectedSets();
        Map<Identity, Integer> componentByVertex = new HashMap<>();
        for (int index = 0; index < components.size(); index++) {
            for (Identity vertex : components.get(index)) componentByVertex.put(vertex, index);
        }
        var candidates = board.candidates();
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
        var search = new BreadthFirstIterator<>(board.graph(), pair.start());
        while (search.hasNext()) {
            if (search.next().equals(pair.end())) {
                return round(search, board.instances(), pair.start(), pair.end());
            }
        }
        throw new IllegalStateException("No path inside a connected component");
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

    private static Graph<Identity, Edge> graph(Map<Identity, Viewable> instances,
            List<ConnectionRule> connections, Function<Viewable, FieldSchema> schemas) {
        var graph = new SimpleGraph<Identity, Edge>(null, null, false);
        instances.keySet().forEach(graph::addVertex);
        Map<SharedValue, SharedMembers> shared = new LinkedHashMap<>();
        instances.forEach((source, value) -> {
            var fields = FieldSet.of(value, schemas.apply(value));
            for (var rule : connections) {
                if (rule.field().size() != 1) continue;
                var field = fields.field(rule.field().leaf());
                if (!rule.supports(field)) continue;
                var values = elements(fields.read(field.name()));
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
        });
        for (var group : shared.values()) {
            var members = List.copyOf(group.members());
            for (int i = 0; i < members.size() - 1; i++) {
                for (int j = i + 1; j < members.size(); j++) {
                    connect(graph, members.get(i), members.get(j), group.explanation(), null);
                }
            }
        }
        return graph;
    }

    private static void connect(Graph<Identity, Edge> graph, Identity from, Identity to,
                                Explanation explanation, Identity subject) {
        var edge = graph.getEdge(from, to);
        if (edge == null) {
            edge = new Edge();
            graph.addEdge(from, to, edge);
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

    private static Round round(BreadthFirstIterator<Identity, Edge> search, Map<Identity, Viewable> instances,
            Identity start, Identity end) {
        List<Step> steps = new ArrayList<>();
        for (Identity to = end; !to.equals(start); ) {
            Identity from = search.getParent(to);
            Edge edge = search.getSpanningTreeEdge(to);
            steps.add(step(instances, from, to, edge));
            to = from;
        }
        Collections.reverse(steps);
        return new Round(instances.get(start), instances.get(end), List.copyOf(steps));
    }

    private static Step step(Map<Identity, Viewable> instances, Identity from, Identity to, Edge edge) {
        return new Step(instances.get(from), instances.get(to), reasons(edge, from));
    }

    private static List<Reason> reasons(Edge edge, Identity from) {
        return edge.evidence.entrySet().stream().map(entry -> {
            var explanation = entry.getKey();
            var sources = entry.getValue();
            return new Reason(explanation.relationship(), sources.contains(from),
                    explanation.rule().kind() == ConnectionRule.Kind.SHARED_VALUE || sources.size() > 1);
        }).toList();
    }
}
