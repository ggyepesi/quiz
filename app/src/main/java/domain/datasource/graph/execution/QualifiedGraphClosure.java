package domain.datasource.graph.execution;

import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.GraphTraversalStep;
import domain.datasource.graph.QualifiedClosureScope;
import domain.datasource.graph.constraint.GraphPeriod;
import domain.datasource.graph.constraint.GraphPeriod.Days;
import domain.datasource.graph.constraint.GraphPeriod.Overlap;
import domain.datasource.graph.store.GraphAdjacencyDemand;
import domain.datasource.graph.store.GraphEdge;
import domain.datasource.graph.store.LocalGraphStore;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static domain.datasource.graph.GraphTraversalDirection.OUTGOING;

/** Follows qualified holdings, opening the holders of each accepted place–office pair once. */
public final class QualifiedGraphClosure {
    public interface Evidence {
        LocalGraphStore store();
        List<GraphEdge> indexedIncoming(EntityRef office, GraphRelation relation);
        List<GraphEdge> dates(EntityRef item, GraphRelation relation);
        List<Days> qualifiers(GraphEdge statement, GraphRelation relation);
        Days date(GraphEdge statement);
    }

    public record Pair(EntityRef realm, EntityRef office) {
        public Pair { Objects.requireNonNull(office); }
    }

    public enum Decision {
        ELIGIBLE("Eligible"), REVIEW("Review"), DEFERRED("Deferred"), SET_ASIDE("Set aside");
        private final String label;
        Decision(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public record Candidate(Pair pair, Decision decision, String reason, Pair reachedFrom, List<GraphEdge> evidence) {
        public Candidate { evidence = List.copyOf(new LinkedHashSet<>(evidence)); }
    }

    public record Result(Map<Pair, Candidate> candidates, List<Pair> expanded, Set<EntityRef> rulers) {
        public Result {
            candidates = Collections.unmodifiableMap(new LinkedHashMap<>(candidates));
            expanded = List.copyOf(expanded);
            rulers = Set.copyOf(rulers);
        }
    }

    private final Evidence evidence;
    private final QualifiedClosureScope scope;
    private final GraphTraversalStep holdersStep;
    private final GraphTraversalStep officesStep;
    private final Map<EntityRef, List<EntityRef>> realms = new LinkedHashMap<>();

    public QualifiedGraphClosure(GraphDiscoveryConfiguration graph, Evidence evidence) {
        this.evidence = Objects.requireNonNull(evidence);
        scope = Objects.requireNonNull(graph.qualifiedClosure(), "Configure the qualified closure scope");
        if (graph.nextNodes().size() != 2 || graph.nextNodes().stream().anyMatch(node ->
                !node.alternativeEdges().isEmpty() || node.evidenceCondition() != null || node.repeatUntilStable()
                        || !node.admissionPopulationSelection().isEmpty())
                || graph.nextNodes().getFirst().directionFromPrevious() != GraphTraversalDirection.INCOMING
                || graph.nextNodes().getLast().directionFromPrevious() != OUTGOING) {
            throw new IllegalArgumentException("Configure the incoming holding step and the outgoing other-offices step.");
        }
        var holder = graph.nextNodes().getFirst();
        var office = graph.nextNodes().getLast();
        if (!holder.property().equals(office.property())) {
            throw new IllegalArgumentException("Both steps must use the same holding relation.");
        }
        holdersStep = new GraphTraversalStep(graph.name() + " holders", office.populationClass(),
                "Holder", holder.property().relationId(), holder.property(), holder.directionFromPrevious(), null);
        officesStep = new GraphTraversalStep(graph.name() + " offices", "Holder",
                office.populationClass(), office.property().relationId(), office.property(), office.directionFromPrevious(), null);
    }

    public Result run(Collection<EntityRef> seedOffices) {
        if (seedOffices.isEmpty()) throw new IllegalArgumentException("The selected starting population is empty.");
        var queue = new ArrayDeque<Pair>();
        var scheduled = new LinkedHashSet<Pair>();
        var rows = new LinkedHashMap<Pair, Candidate>();
        var expanded = new ArrayList<Pair>();
        var rulers = new LinkedHashSet<EntityRef>();
        for (EntityRef office : seedOffices) {
            var seed = new Pair(scope.startRealm(), office);
            if (scopeExclusion(seed) != null) {
                throw new IllegalArgumentException("The starting pair is outside the configured scope.");
            }
            if (scheduled.add(seed)) queue.add(seed);
        }
        while (!queue.isEmpty()) {
            Pair pair = queue.removeFirst();
            var holders = matchingHolders(pair);
            if (!rows.containsKey(pair)) {
                if (holders.isEmpty()) throw new IllegalArgumentException("The starting pair has no eligible holdings.");
                rows.put(pair, new Candidate(pair, Decision.ELIGIBLE, "Starting pair with eligible holdings",
                        null, holders.values().iterator().next().evidence()));
            }
            expanded.add(pair);
            rulers.addAll(holders.keySet());
            for (GraphEdge holding : GraphWave.evaluate(evidence.store(), officesStep, List.copyOf(holders.keySet())).edges()) {
                if (!(holding.target() instanceof EntityRef office)) continue;
                for (EntityRef realm : realms.computeIfAbsent(office, this::candidateRealms)) {
                    var next = new Pair(realm, office);
                    if (next.equals(pair)) continue;
                    Candidate row = assess(next, holding, pair);
                    Candidate before = rows.get(next);
                    if (before == null || row.decision().compareTo(before.decision()) < 0) rows.put(next, row);
                    if (row.decision() == Decision.ELIGIBLE && scheduled.add(next)) queue.add(next);
                }
            }
        }
        return new Result(rows, expanded, rulers);
    }

    private Map<EntityRef, Candidate> matchingHolders(Pair pair) {
        var holders = new LinkedHashMap<EntityRef, Candidate>();
        for (GraphEdge edge : GraphWave.evaluate(evidence.store(), holdersStep, List.of(pair.office())).edges()) {
            Candidate candidate = assess(pair, edge, null);
            if (candidate.decision() == Decision.ELIGIBLE) holders.putIfAbsent(edge.source(), candidate);
        }
        return holders;
    }

    private List<EntityRef> candidateRealms(EntityRef office) {
        var relations = scope.relations();
        List<GraphEdge> direct = adjacent(office, relations.jurisdiction());
        if (direct.isEmpty()) direct = adjacent(office, relations.country());
        var values = new LinkedHashSet<EntityRef>();
        direct.forEach(edge -> { if (edge.target() instanceof EntityRef ref) values.add(ref); });
        evidence.indexedIncoming(office, relations.headOfState()).forEach(edge -> values.add(edge.source()));
        return values.isEmpty() ? Collections.singletonList(null)
                : values.stream().sorted(Comparator.comparing(EntityRef::qualifiedId)).toList();
    }

    private Candidate assess(Pair pair, GraphEdge holding, Pair from) {
        Candidate excluded = scopeExclusion(pair);
        if (excluded != null) return withHolding(excluded, holding, from);
        if (pair.realm() == null) return candidate(pair, missing(), "No realm identified for this office", from, List.of(holding));

        var r = scope.relations();
        List<GraphEdge> named = adjacent(pair.realm(), r.headOfState());
        List<GraphEdge> heads = named.stream().filter(edge -> pair.office().equals(edge.target())).toList();
        List<GraphEdge> sovereign = adjacent(pair.realm(), r.type()).stream()
                .filter(edge -> scope.types().sovereign().equals(edge.target())).toList();

        var links = new ArrayList<GraphEdge>();
        links.add(holding);
        adjacent(pair.office(), r.jurisdiction()).stream().filter(e -> pair.realm().equals(e.target())).forEach(links::add);
        adjacent(pair.office(), r.country()).stream().filter(e -> pair.realm().equals(e.target())).forEach(links::add);
        GraphPeriod realm = lifetime(pair.realm(), links);
        GraphPeriod office = lifetime(pair.office(), links);
        links.addAll(heads.isEmpty() ? named : heads);
        links.addAll(sovereign);
        GraphPeriod tenure = statementPeriod(holding);

        var existence = new ArrayList<GraphPeriod>();
        existence.add(tenure);
        if (!realm.equals(GraphPeriod.UNKNOWN)) existence.add(realm);
        if (!office.equals(GraphPeriod.UNKNOWN)) existence.add(office);
        if (GraphPeriod.overlap(existence) == Overlap.DISJOINT) {
            return candidate(pair, Decision.SET_ASIDE, "Holding falls outside the recorded realm or office lifetime", from, links);
        }
        if (heads.isEmpty()) {
            if (named.stream().map(this::statementPeriod)
                    .anyMatch(period -> period.equals(GraphPeriod.UNKNOWN)
                            || GraphPeriod.overlap(List.of(tenure, period)) == Overlap.CONFIRMED)) {
                return candidate(pair, Decision.SET_ASIDE, "The realm names a different head-of-state office", from, links);
            }
            return named.isEmpty()
                    ? candidate(pair, missing(), "No head-of-state office recorded for the realm", from, links)
                    : candidate(pair, Decision.REVIEW, "The recorded head-of-state office does not settle this holding", from, links);
        }
        if (sovereign.isEmpty()) {
            return candidate(pair, Decision.REVIEW, "No sovereign-state classification recorded for the realm", from, links);
        }
        boolean uncertain = false;
        for (GraphEdge head : heads) {
            GraphPeriod appointment = statementPeriod(head);
            for (GraphEdge statement : sovereign) {
                GraphPeriod sovereignty = statementPeriod(statement);
                var periods = new ArrayList<>(existence);
                periods.add(sovereignty.equals(GraphPeriod.UNKNOWN) ? realm : sovereignty);
                if (!appointment.equals(GraphPeriod.UNKNOWN)) periods.add(appointment);
                Overlap overlap = GraphPeriod.overlap(periods);
                if (overlap == Overlap.CONFIRMED) {
                    return candidate(pair, Decision.ELIGIBLE,
                            "The holding overlaps a recorded sovereign period and the named office fits", from, links);
                }
                uncertain |= overlap == Overlap.UNKNOWN;
            }
        }
        return uncertain
                ? candidate(pair, Decision.REVIEW, "The available dates leave overlap uncertain", from, links)
                : candidate(pair, Decision.SET_ASIDE, "Holding falls outside the recorded sovereign or head-of-state period", from, links);
    }

    private Candidate scopeExclusion(Pair pair) {
        var types = scope.types();
        var r = scope.relations();
        List<GraphEdge> heir = typePath(pair.office(), types.heirs());
        if (heir != null) return stopped(pair, "Heir to the throne", heir);
        List<GraphEdge> governing = typePath(pair.office(), types.governingBodies());
        var organizations = new ArrayList<>(adjacent(pair.office(), r.directs()));
        if (governing != null) organizations.addAll(adjacent(pair.office(), r.partOf()));
        for (GraphEdge edge : organizations) {
            if (!(edge.target() instanceof EntityRef target)) continue;
            List<GraphEdge> dynasty = typePath(target, types.dynasties());
            if (dynasty != null) {
                var links = new ArrayList<GraphEdge>();
                if (edge.relation().equals(r.partOf()) && governing != null) links.addAll(governing);
                links.add(edge);
                links.addAll(dynasty);
                return stopped(pair, "Head of a dynasty", links);
            }
        }
        List<GraphEdge> named = adjacent(pair.realm(), r.headOfState()).stream()
                .filter(edge -> pair.office().equals(edge.target())).toList();
        if (!named.isEmpty()) {
            List<GraphEdge> excluded = typePath(pair.office(), types.excludedHeadTypes());
            if (excluded != null) {
                var links = new ArrayList<>(named);
                links.addAll(excluded);
                return stopped(pair, "Head-of-state office matches an excluded type", links);
            }
            if (adjacent(pair.realm(), r.type()).stream().anyMatch(edge -> types.sovereign().equals(edge.target()))) {
                return null;
            }
        }
        List<GraphEdge> office = typePath(pair.office(), types.municipalOffices());
        List<GraphEdge> realm = typePath(pair.realm(), types.municipalRealms());
        if (office != null && realm != null) {
            var links = new ArrayList<>(office);
            links.addAll(realm);
            return stopped(pair, "Municipal office and realm", links);
        }
        if (office != null) return stopped(pair, "Municipal office", office);
        if (realm != null) return stopped(pair, "Municipal realm", realm);
        return null;
    }

    private List<GraphEdge> typePath(EntityRef item, List<EntityRef> roots) {
        if (item == null || roots.isEmpty()) return null;
        if (roots.contains(item)) return List.of();
        var r = scope.relations();
        var direct = new ArrayList<>(adjacent(item, r.type()));
        direct.addAll(adjacent(item, r.superclass()));
        for (GraphEdge edge : direct) {
            if (edge.target() instanceof EntityRef next) {
                List<GraphEdge> path = superclassPath(next, roots, scope.types().superclassDepth(), List.of(edge));
                if (path != null) return path;
            }
        }
        return null;
    }

    private List<GraphEdge> superclassPath(EntityRef item, List<EntityRef> roots, int remaining, List<GraphEdge> path) {
        if (roots.contains(item)) return path;
        if (remaining == 0) return null;
        for (GraphEdge edge : adjacent(item, scope.relations().superclass())) {
            if (edge.target() instanceof EntityRef next) {
                var extended = new ArrayList<>(path);
                extended.add(edge);
                List<GraphEdge> found = superclassPath(next, roots, remaining - 1, extended);
                if (found != null) return found;
            }
        }
        return null;
    }

    private GraphPeriod lifetime(EntityRef item, List<GraphEdge> links) {
        var r = scope.relations();
        List<GraphEdge> starts = evidence.dates(item, r.inception());
        List<GraphEdge> ends = evidence.dates(item, r.dissolution());
        links.addAll(starts);
        links.addAll(ends);
        return new GraphPeriod(span(starts), span(ends));
    }

    private Days span(List<GraphEdge> links) {
        return GraphPeriod.spanning(links.stream().map(evidence::date).filter(Objects::nonNull).toList());
    }

    private GraphPeriod statementPeriod(GraphEdge statement) {
        var r = scope.relations();
        return new GraphPeriod(GraphPeriod.spanning(evidence.qualifiers(statement, r.startDate())),
                GraphPeriod.spanning(evidence.qualifiers(statement, r.endDate())));
    }

    private List<GraphEdge> adjacent(EntityRef item, GraphRelation relation) {
        return item == null ? List.of() : evidence.store()
                .adjacent(new GraphAdjacencyDemand(List.of(item), relation, OUTGOING)).edges();
    }

    private Decision missing() { return scope.types().deferUnidentifiedPairs() ? Decision.DEFERRED : Decision.REVIEW; }

    private static Candidate stopped(Pair pair, String reason, List<GraphEdge> links) {
        return candidate(pair, Decision.SET_ASIDE, reason, null, links);
    }

    private static Candidate candidate(Pair pair, Decision decision, String reason, Pair from, List<GraphEdge> links) {
        return new Candidate(pair, decision, reason, from, links);
    }

    private static Candidate withHolding(Candidate excluded, GraphEdge holding, Pair from) {
        var links = new ArrayList<GraphEdge>();
        links.add(holding);
        links.addAll(excluded.evidence());
        return candidate(excluded.pair(), excluded.decision(), excluded.reason(), from, links);
    }
}
