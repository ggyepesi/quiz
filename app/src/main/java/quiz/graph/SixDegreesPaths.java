package quiz.graph;

import objectview.Viewable;
import objectview.field.FieldAccess;
import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import objectview.field.ValuePresence;
import org.jgrapht.Graph;
import org.jgrapht.alg.connectivity.ConnectivityInspector;
import org.jgrapht.graph.SimpleGraph;
import org.jgrapht.traverse.BreadthFirstIterator;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;
import java.util.stream.Stream;

/** Connection quizzes over one loaded class. A group can restrict the endpoints. */
public final class SixDegreesPaths {
    private static final int MIN_STEPS = 2;
    private static final int MAX_STEPS = 6;

    private SixDegreesPaths() { }

    public record Step(Viewable from, Viewable to, String relationship, boolean forward) { }
    public record Round(Viewable start, Viewable end, List<Step> steps) { }

    private record Identity(String type, String id) {
        static Identity of(Viewable value) {
            return new Identity(value.identityTypeName(), value.getIdentifier());
        }
    }

    /** An undirected edge for the search, with the original statement's direction. */
    private record Edge(Identity subject, Identity object, String relationship) { }
    private record Board(Map<Identity, Viewable> instances, List<Identity> candidates, Graph<Identity, Edge> graph) { }
    private record Pair(Identity start, Identity end) { }

    public static boolean connectionField(FieldRef field) {
        return field != null && !field.structural() && (field.reference() || field.annotatedReference());
    }

    public static List<Round> rounds(Collection<? extends Viewable> loaded,
            Collection<? extends Viewable> endpoints, List<FieldPath> connections,
            Function<Viewable, FieldSchema> schemas, Function<Viewable, List<FieldPath>> cardFields,
            int count, Random random) {
        if (count < 1 || connections.isEmpty()) return List.of();
        Board board = board(loaded, endpoints, connections, schemas, cardFields, random);
        var candidates = board.candidates();
        Map<Identity, Integer> order = new HashMap<>();
        for (int i = 0; i < candidates.size(); i++) order.put(candidates.get(i), i);

        List<Round> rounds = new ArrayList<>();
        List<Round> additional = new ArrayList<>();
        for (int i = 0; i < candidates.size() - 1; i++) {
            Identity start = candidates.get(i);
            if (board.graph().degreeOf(start) == 0) continue;
            var search = new BreadthFirstIterator<>(board.graph(), start);
            boolean firstForStart = true;
            while (search.hasNext()) {
                Identity end = search.next();
                int steps = search.getDepth(end);
                if (steps > MAX_STEPS) break;
                if (steps < MIN_STEPS || order.getOrDefault(end, -1) <= i) continue;
                if (firstForStart) {
                    rounds.add(round(search, board.instances(), start, end));
                    firstForStart = false;
                    if (rounds.size() == count) return List.copyOf(rounds);
                } else {
                    if (additional.size() == count) break;
                    additional.add(round(search, board.instances(), start, end));
                }
            }
        }
        rounds.addAll(additional.subList(0, Math.min(count - rounds.size(), additional.size())));
        return List.copyOf(rounds);
    }

    /** Mix connected and disconnected pairs where the endpoint population allows it. */
    public static List<Round> connectivityRounds(Collection<? extends Viewable> loaded,
            Collection<? extends Viewable> endpoints, List<FieldPath> connections,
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
            List<FieldPath> connections, Function<Viewable, FieldSchema> schemas,
            Function<Viewable, List<FieldPath>> cardFields, Random random) {
        Map<Identity, Viewable> instances = new LinkedHashMap<>();
        loaded.stream().filter(value -> value.getIdentifier() != null && !value.getIdentifier().isBlank())
                .forEach(value -> instances.putIfAbsent(Identity.of(value), value));
        List<Identity> candidates = new ArrayList<>(endpoints.stream().map(Identity::of)
                .distinct().filter(key -> instances.containsKey(key)
                        && hasCardValue(instances.get(key), cardFields, schemas)).toList());
        Collections.shuffle(candidates, random);
        return new Board(instances, candidates, candidates.size() < 2 ? null : graph(instances, connections, schemas));
    }

    private static boolean hasCardValue(Viewable value,
            Function<Viewable, List<FieldPath>> cardFields, Function<Viewable, FieldSchema> schemas) {
        return cardFields.apply(value).stream().anyMatch(path -> !path.isRoot()
                && ValuePresence.isPresent(FieldAccess.getPathValues(value, path, schemas)));
    }

    private static Graph<Identity, Edge> graph(Map<Identity, Viewable> instances,
            List<FieldPath> connections, Function<Viewable, FieldSchema> schemas) {
        var graph = new SimpleGraph<Identity, Edge>(null, null, false);
        instances.keySet().forEach(graph::addVertex);
        instances.forEach((source, value) -> {
            var fields = FieldSet.of(value, schemas.apply(value));
            for (var path : connections) {
                if (path.size() != 1) continue;
                var field = fields.field(path.leaf());
                if (!connectionField(field)) continue;
                targets(fields.read(field.name())).filter(target -> !target.navigationOnly()).forEach(target -> {
                    var identity = Identity.of(target);
                    if (!source.equals(identity) && instances.containsKey(identity) && !graph.containsEdge(source, identity)) {
                        graph.addEdge(source, identity, new Edge(source, identity, field.label()));
                    }
                });
            }
        });
        return graph;
    }

    private static Stream<Viewable> targets(Object value) {
        if (value instanceof Viewable target) return Stream.of(target);
        if (value instanceof Collection<?> values) return values.stream().flatMap(SixDegreesPaths::targets);
        if (value instanceof Object[] values) return Stream.of(values).flatMap(SixDegreesPaths::targets);
        if (value instanceof Map<?, ?> values) return values.values().stream().flatMap(SixDegreesPaths::targets);
        return Stream.empty();
    }

    private static Round round(BreadthFirstIterator<Identity, Edge> search, Map<Identity, Viewable> instances,
            Identity start, Identity end) {
        List<Step> steps = new ArrayList<>();
        for (Identity to = end; !to.equals(start); ) {
            Identity from = search.getParent(to);
            Edge edge = search.getSpanningTreeEdge(to);
            steps.add(new Step(instances.get(from), instances.get(to), edge.relationship(), edge.subject().equals(from)));
            to = from;
        }
        Collections.reverse(steps);
        return new Round(instances.get(start), instances.get(end), List.copyOf(steps));
    }
}
