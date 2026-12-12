package quiz.graph;

import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import org.jgrapht.Graph;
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
import java.util.function.Predicate;
import java.util.stream.Stream;

/** Shortest playable paths in one loaded class. A group can restrict the endpoints. */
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

    public static boolean connectionField(FieldRef field) {
        return field != null && !field.structural() && (field.reference() || field.annotatedReference());
    }

    public static List<Round> rounds(Collection<? extends Viewable> loaded,
            Collection<? extends Viewable> endpoints, List<FieldPath> connections,
            Function<Viewable, FieldSchema> schemas, Predicate<Viewable> hasCard, int count, Random random) {
        if (count < 1 || connections.isEmpty()) return List.of();

        Map<Identity, Viewable> instances = new LinkedHashMap<>();
        loaded.stream().filter(value -> value.getIdentifier() != null && !value.getIdentifier().isBlank())
                .forEach(value -> instances.putIfAbsent(Identity.of(value), value));
        List<Identity> candidates = new ArrayList<>(endpoints.stream().map(Identity::of)
                .distinct().filter(key -> instances.containsKey(key) && hasCard.test(instances.get(key))).toList());
        if (candidates.size() < 2) return List.of();

        Graph<Identity, Edge> graph = graph(instances, connections, schemas);
        Collections.shuffle(candidates, random);
        Map<Identity, Integer> order = new HashMap<>();
        for (int i = 0; i < candidates.size(); i++) order.put(candidates.get(i), i);

        List<Round> rounds = new ArrayList<>();
        List<Round> additional = new ArrayList<>();
        for (int i = 0; i < candidates.size() - 1; i++) {
            Identity start = candidates.get(i);
            if (graph.degreeOf(start) == 0) continue;
            var search = new BreadthFirstIterator<>(graph, start);
            boolean firstForStart = true;
            while (search.hasNext()) {
                Identity end = search.next();
                int steps = search.getDepth(end);
                if (steps > MAX_STEPS) break;
                if (steps < MIN_STEPS || order.getOrDefault(end, -1) <= i) continue;
                if (firstForStart) {
                    rounds.add(round(search, instances, start, end));
                    firstForStart = false;
                    if (rounds.size() == count) return List.copyOf(rounds);
                } else {
                    if (additional.size() == count) break;
                    additional.add(round(search, instances, start, end));
                }
            }
        }
        rounds.addAll(additional.subList(0, Math.min(count - rounds.size(), additional.size())));
        return List.copyOf(rounds);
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
