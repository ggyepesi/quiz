package domain.datasource.graph.execution;

import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphDiscoveryConfiguration.MatchExpansion;
import domain.datasource.graph.GraphExpansionPolicy;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.GraphTraversalStep;
import domain.datasource.graph.constraint.GraphEvidenceCondition;
import domain.datasource.graph.constraint.GraphEvidenceConditionResult;
import domain.datasource.graph.constraint.GraphEvidenceConditions;
import domain.datasource.graph.constraint.GraphPath;
import domain.datasource.graph.constraint.GraphRelationReaches;
import domain.datasource.graph.store.GraphAdjacencyCoverage;
import domain.datasource.graph.store.GraphAdjacencyDemand;
import domain.datasource.graph.store.GraphEdge;
import domain.datasource.graph.store.LocalGraphStore;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Runs an authored linear graph by scheduling the existing local graph waves. */
public final class GraphDiscoveryExecutor {
    private GraphDiscoveryExecutor() { }

    public record NodeResult(
            int index,
            GraphDiscoveryConfiguration.NextNode configuration,
            GraphTraversalStep traversal,
            List<EntityRef> reached,
            List<EntityRef> accepted,
            List<EntityRef> rejected,
            List<EntityRef> review,
            List<GraphEvidenceConditionResult> classifications,
            List<GraphEdge> edges,
            List<EntityRef> incomplete,
            List<EntityRef> unavailable,
            Map<EntityRef, List<EntityRef>> outputPredecessors) {
        public NodeResult(int index, GraphDiscoveryConfiguration.NextNode configuration,
                GraphTraversalStep traversal, List<EntityRef> reached, List<EntityRef> accepted,
                List<EntityRef> rejected, List<EntityRef> review,
                List<GraphEvidenceConditionResult> classifications, List<GraphEdge> edges,
                List<EntityRef> incomplete, List<EntityRef> unavailable) {
            this(index, configuration, traversal, reached, accepted, rejected, review,
                    classifications, edges, incomplete, unavailable, Map.of());
        }

        public NodeResult {
            reached = copy(reached); accepted = copy(accepted); rejected = copy(rejected);
            review = copy(review); edges = edges == null ? List.of() : List.copyOf(edges);
            classifications = classifications == null ? List.of()
                    : List.copyOf(classifications);
            incomplete = copy(incomplete); unavailable = copy(unavailable);
            outputPredecessors = Map.copyOf(outputPredecessors);
        }
        private static <T> List<T> copy(List<T> values) {
            return values == null ? List.of() : List.copyOf(values);
        }
    }

    public record Result(List<EntityRef> start, List<NodeResult> nodes, List<EntityRef> hierarchyAncestors) {
        public Result(List<EntityRef> start, List<NodeResult> nodes) {
            this(start, nodes, List.of());
        }

        public Result {
            start = start == null ? List.of() : List.copyOf(start);
            nodes = nodes == null ? List.of() : List.copyOf(nodes);
            hierarchyAncestors = hierarchyAncestors == null ? List.of() : List.copyOf(hierarchyAncestors);
        }

        public List<EntityRef> unreadEntities() {
            var unread = new LinkedHashSet<EntityRef>();
            for (NodeResult node : nodes) {
                unread.addAll(node.incomplete());
                unread.addAll(node.unavailable());
            }
            return List.copyOf(unread);
        }
    }

    public static Result execute(
            LocalGraphStore store,
            GraphDiscoveryConfiguration configuration,
            List<EntityRef> start,
            GraphAdjacencyAcquirer acquirer) throws Exception {
        return execute(store, configuration, start, acquirer, Map.of());
    }

    /** Runs the graph with exact per-node admission populations. Reached nodes outside
     *  one are retained as rejected boundary results but never become the next frontier. */
    public static Result execute(
            LocalGraphStore store,
            GraphDiscoveryConfiguration configuration,
            List<EntityRef> start,
            GraphAdjacencyAcquirer acquirer,
            Map<Integer, Set<EntityRef>> admissionPopulations) throws Exception {
        if (store == null || configuration == null || acquirer == null) {
            throw new IllegalArgumentException(
                    "Store, graph configuration and adjacency acquirer are required");
        }
        if (configuration.qualifiedClosure() != null) {
            throw new IllegalArgumentException(
                    "Open this qualified closure in the History Graph app to run it with its saved evidence.");
        }
        acquirer.validateRelations(relationsOf(configuration));
        List<EntityRef> initial = distinct(start);
        if (configuration.hierarchyScope() != null) {
            return scopedHierarchy(store, acquirer, configuration, initial);
        }
        List<EntityRef> frontier = initial;
        List<NodeResult> results = new ArrayList<>();
        int index = 0;
        for (GraphDiscoveryConfiguration.NextNode node : configuration.nextNodes()) {
            index++;
            Set<EntityRef> admitted = admissionPopulations == null ? null
                    : admissionPopulations.get(index);
            String admissionName = node.admissionPopulationSelection();
            if (!admissionName.isBlank() && admitted == null) {
                throw new IllegalArgumentException("Admission population \""
                        + admissionName + "\" was not resolved for graph node " + index);
            }
            GraphTraversalStep step = step(configuration, node, index);
            var traversal = new Traversal(store, acquirer, configuration, node, index, admitted);
            var match = node.matchExpansion();
            List<EntityRef> found = traversal.walk(frontier, node.repeatUntilStable() ? MatchExpansion.UNLIMITED : 1,
                    true, List.of());
            List<EntityRef> candidates = found;
            Map<EntityRef, List<EntityRef>> outputPredecessors = Map.of();
            if (match != null) {
                var beforeMatch = traversal.predecessors;
                traversal.predecessors = new LinkedHashMap<>();
                List<EntityRef> below = traversal.walk(List.copyOf(traversal.matches), match.stepsAfterMatch(),
                        false, frontier);
                var kept = new LinkedHashSet<EntityRef>();
                if (match.keepStart()) {
                    kept.addAll(frontier);
                    traversal.excluded.keySet().removeAll(frontier);
                }
                kept.addAll(traversal.matches);
                if (match.keep() == GraphDiscoveryConfiguration.MatchOutput.MATCHES_AND_DESCENDANTS) {
                    kept.addAll(below);
                    traversal.excluded.keySet().removeAll(below);
                }
                // Outside the search boundary remains a reportable rejection. Transit nodes
                // stay in the evidence edges, without becoming output-class candidates.
                found.stream().filter(traversal.excluded::containsKey).forEach(kept::add);
                if (admitted != null) {
                    found.stream().filter(entity -> !admitted.contains(entity)).forEach(kept::add);
                }
                candidates = List.copyOf(kept);
                outputPredecessors = outputPredecessors(frontier, traversal.matches, candidates,
                        beforeMatch, traversal.predecessors);
            }

            List<EntityRef> accepted = new ArrayList<>();
            List<EntityRef> rejected = new ArrayList<>();
            List<EntityRef> review = new ArrayList<>();
            List<GraphEvidenceConditionResult> classifications = new ArrayList<>();
            GraphEvidenceCondition condition = node.evidenceCondition();
            List<EntityRef> eligible = new ArrayList<>();
            for (EntityRef reached : candidates) {
                var exclusion = traversal.excluded.get(reached);
                if (exclusion != null) {
                    rejected.add(reached);
                    classifications.add(new GraphEvidenceConditionResult(
                            GraphEvidenceConditionResult.Decision.REJECTED, reached,
                            "Ordered stopping values", GraphEvidenceCondition.ReviewDisposition.EXCLUDE_AND_REPORT,
                            List.of(), List.of(), List.of(), List.of(), exclusion));
                } else if (admitted != null && !admitted.contains(reached)) {
                    rejected.add(reached);
                    classifications.add(populationClassification(reached, admissionName,
                            GraphEvidenceConditionResult.Decision.REJECTED));
                } else {
                    eligible.add(reached);
                }
            }
            if (condition == null && admitted == null) {
                accepted.addAll(eligible);
            } else if (condition == null) {
                for (EntityRef reached : eligible) {
                    accepted.add(reached);
                    classifications.add(populationClassification(reached, admissionName,
                            GraphEvidenceConditionResult.Decision.ACCEPTED));
                }
            } else {
                acquireEvidence(store, acquirer, eligible, condition);
                for (EntityRef reached : eligible) {
                    GraphEvidenceConditionResult classified =
                            GraphEvidenceConditions.evaluate(store, condition, reached);
                    classifications.add(classified);
                    switch (classified.decision()) {
                        case ACCEPTED -> accepted.add(reached);
                        case REJECTED -> rejected.add(reached);
                        case REVIEW -> review.add(reached);
                    }
                }
            }
            results.add(new NodeResult(index, node, step, candidates, accepted,
                    rejected, review, classifications, List.copyOf(traversal.edges),
                    List.copyOf(traversal.incomplete), List.copyOf(traversal.unavailable), outputPredecessors));
            frontier = condition == null ? List.copyOf(accepted)
                    : classifications.stream()
                            .filter(GraphEvidenceConditionResult::continuesTraversal)
                            .map(GraphEvidenceConditionResult::node).distinct().toList();
        }
        return new Result(initial, results);
    }

    /**
     * Read upwards from the candidates only. Every subsequent walk uses those same
     * edges in memory, including the downward walk that measures distance from a limit.
     */
    private static Result scopedHierarchy(LocalGraphStore store, GraphAdjacencyAcquirer acquirer,
            GraphDiscoveryConfiguration configuration, List<EntityRef> candidates) throws Exception {
        var scope = configuration.hierarchyScope();
        var node = configuration.nextNodes().getFirst();
        var traversal = new Traversal(store, acquirer, configuration, node, 1, null);
        Set<EntityRef> roots = Set.copyOf(scope.roots());
        var entries = hierarchyEntries(candidates, scope.entryFields(), traversal);
        var hierarchyStarts = scope.entryFields().isEmpty() ? candidates
                : entries.values().stream().flatMap(List::stream).distinct().toList();
        var visited = new LinkedHashSet<>(hierarchyStarts);
        // When the roots themselves are the exact limits, proving a longer path
        // cannot change the membership decision.
        int searchDepth = node.populationOperation() == GraphDiscoveryConfiguration.PopulationOperation.NARROW
                && scope.limitField() == null && roots.equals(Set.copyOf(scope.limits()))
                ? scope.depth() : MatchExpansion.UNLIMITED;
        visited.addAll(traversal.walk(hierarchyStarts, searchDepth, false, List.of(), roots));

        var children = traversal.predecessors;
        Set<EntityRef> inScope = connected(scope.roots().stream().filter(visited::contains).toList(),
                children, MatchExpansion.UNLIMITED);
        var parents = new LinkedHashMap<EntityRef, Set<EntityRef>>();
        children.forEach((parent, linked) -> {
            if (!inScope.contains(parent)) return;
            for (var child : linked) parents.computeIfAbsent(child, ignored -> new LinkedHashSet<>()).add(parent);
        });
        var scopedCandidates = hierarchyStarts.stream().filter(inScope::contains).toList();
        var possibleLimits = connected(scopedCandidates, parents, scope.depth());
        List<EntityRef> limits = hierarchyLimits(scope, possibleLimits, traversal);
        Set<EntityRef> belowLimits = connected(limits, children, scope.depth());
        List<EntityRef> accepted = candidates.stream().filter(candidate -> scope.entryFields().isEmpty()
                ? belowLimits.contains(candidate)
                : entries.getOrDefault(candidate, List.of()).stream().anyMatch(belowLimits::contains)).toList();
        List<EntityRef> reached = candidates;
        var kept = Set.copyOf(accepted);
        List<EntityRef> rejected = candidates.stream().filter(candidate -> !kept.contains(candidate)).toList();
        // A candidate is already a member, so its ancestors start at its parents. An entry
        // value is the first hierarchy node on the path and is an ancestor itself.
        List<EntityRef> firstAncestors = (scope.entryFields().isEmpty()
                ? accepted.stream().flatMap(candidate -> roots.contains(candidate) ? Stream.of(candidate)
                        : parents.getOrDefault(candidate, Set.of()).stream())
                : accepted.stream().flatMap(candidate -> entries.getOrDefault(candidate, List.of()).stream()
                        .filter(belowLimits::contains)))
                .distinct().toList();
        var ancestors = List.copyOf(connected(firstAncestors, parents, MatchExpansion.UNLIMITED));
        if (node.populationOperation() == GraphDiscoveryConfiguration.PopulationOperation.ADD) {
            reached = ancestors;
            accepted = reached;
            rejected = List.of();
        }
        // Each identity has already passed the whole scope. Intermediate taxa and other
        // candidates are evidence, not prerequisite decisions in the output population.
        var predecessors = new LinkedHashMap<EntityRef, List<EntityRef>>();
        reached.forEach(entity -> predecessors.put(entity, List.of()));
        return new Result(candidates, List.of(new NodeResult(1, node,
                step(configuration, node, 1), reached, accepted, rejected, List.of(), List.of(),
                List.copyOf(traversal.edges), List.copyOf(traversal.incomplete),
                List.copyOf(traversal.unavailable), predecessors)), ancestors);
    }

    private static Map<EntityRef, List<EntityRef>> hierarchyEntries(List<EntityRef> candidates,
            List<GraphDiscoveryConfiguration.Edge> entryFields, Traversal traversal) throws Exception {
        var entries = new LinkedHashMap<EntityRef, List<EntityRef>>();
        List<EntityRef> pending = candidates;
        for (var field : entryFields) {
            if (pending.isEmpty()) break;
            var targets = hierarchyValues(pending, field, traversal);
            List<EntityRef> empty = new ArrayList<>();
            for (var candidate : pending) {
                var values = targets.get(candidate);
                if (values == null) continue;
                if (values.isEmpty()) empty.add(candidate);
                else entries.put(candidate, values);
            }
            pending = empty;
        }
        return entries;
    }

    private static List<EntityRef> hierarchyLimits(GraphDiscoveryConfiguration.HierarchyScope scope,
            Set<EntityRef> possibleLimits,
            Traversal traversal) throws Exception {
        var field = scope.limitField();
        if (field == null) return scope.limits().stream().filter(possibleLimits::contains).toList();
        if (possibleLimits.isEmpty()) return List.of();
        Set<EntityRef> values = Set.copyOf(scope.limits());
        return hierarchyValues(List.copyOf(possibleLimits), field, traversal).entrySet().stream()
                .filter(entry -> entry.getValue().stream().anyMatch(values::contains))
                .map(Map.Entry::getKey).toList();
    }

    /** Complete answers include an empty list. Unread nodes are omitted and reported. */
    private static Map<EntityRef, List<EntityRef>> hierarchyValues(List<EntityRef> owners,
            GraphDiscoveryConfiguration.Edge field, Traversal traversal) throws Exception {
        var store = traversal.store;
        var demand = new GraphAdjacencyDemand(owners, field.property(), field.direction());
        acquireMissing(store, traversal.acquirer, demand);
        var answers = new LinkedHashMap<EntityRef, List<EntityRef>>();
        for (var owner : owners) {
            var coverage = store.adjacencyKnowledge(owner, demand);
            if (coverage == GraphAdjacencyCoverage.UNAVAILABLE) traversal.unavailable.add(owner);
            else if (coverage != GraphAdjacencyCoverage.COMPLETE) traversal.incomplete.add(owner);
            else answers.put(owner, new ArrayList<>());
        }
        var reverse = field.direction() == GraphTraversalDirection.OUTGOING
                ? GraphTraversalDirection.INCOMING : GraphTraversalDirection.OUTGOING;
        for (var edge : store.adjacent(demand).edges()) {
            var targets = answers.get(edge.entityEndpoint(reverse));
            var target = edge.entityEndpoint(field.direction());
            if (targets != null && target != null) {
                traversal.edges.add(edge);
                targets.add(target);
            }
        }
        return answers;
    }

    private static Set<EntityRef> connected(List<EntityRef> seeds, Map<EntityRef, Set<EntityRef>> neighbors,
            int depth) {
        Set<EntityRef> seen = new LinkedHashSet<>(seeds);
        List<EntityRef> frontier = seeds;
        while (!frontier.isEmpty() && depth != 0) {
            if (depth > 0) depth--;
            List<EntityRef> next = new ArrayList<>();
            for (var entity : frontier) {
                neighbors.getOrDefault(entity, Set.of()).stream().filter(seen::add).forEach(next::add);
            }
            frontier = next;
        }
        return seen;
    }

    /** One walk for ordinary repetition, search up to a match, and the bounded walk after it. */
    private static final class Traversal {
        private final LocalGraphStore store;
        private final GraphAdjacencyAcquirer acquirer;
        private final GraphDiscoveryConfiguration.NextNode node;
        private final List<GraphTraversalStep> steps;
        private final Set<EntityRef> admitted;
        private final Set<EntityRef> exactMatches;
        private final Set<GraphEdge> edges = new LinkedHashSet<>();
        private final Set<EntityRef> incomplete = new LinkedHashSet<>();
        private final Set<EntityRef> unavailable = new LinkedHashSet<>();
        private final Map<EntityRef, String> excluded = new LinkedHashMap<>();
        private final Set<EntityRef> matches = new LinkedHashSet<>();
        private Map<EntityRef, Set<EntityRef>> predecessors = new LinkedHashMap<>();

        Traversal(LocalGraphStore store, GraphAdjacencyAcquirer acquirer,
                GraphDiscoveryConfiguration graph, GraphDiscoveryConfiguration.NextNode node,
                int index, Set<EntityRef> admitted) {
            this.store = store;
            this.acquirer = acquirer;
            this.node = node;
            this.admitted = admitted;
            exactMatches = node.matchExpansion() == null ? Set.of() : Set.copyOf(node.matchExpansion().entities());
            steps = node.edges().stream().map(edge -> step(graph,
                    new GraphDiscoveryConfiguration.NextNode(edge.property(), edge.direction(),
                            node.use(), node.populationClass(), node.evidenceCondition()), index)).toList();
        }

        List<EntityRef> walk(List<EntityRef> start, int stepsToTake, boolean seekMatch,
                List<EntityRef> alreadyVisited) throws Exception {
            return walk(start, stepsToTake, seekMatch, alreadyVisited, Set.of());
        }

        List<EntityRef> walk(List<EntityRef> start, int stepsToTake, boolean seekMatch,
                List<EntityRef> alreadyVisited, Set<EntityRef> boundaries) throws Exception {
            var reached = new ArrayList<EntityRef>();
            Set<EntityRef> seen = new LinkedHashSet<>(start);
            seen.addAll(alreadyVisited);
            List<EntityRef> frontier = start;
            int remaining = stepsToTake;
            while (!frontier.isEmpty() && remaining != 0) {
                if (remaining > 0) remaining--;
                if (seekMatch && node.repeatStop() != null) {
                    frontier = beforeStop(store, acquirer, frontier, node, excluded, incomplete, unavailable, matches);
                } else if (seekMatch && !exactMatches.isEmpty()) {
                    frontier.stream().filter(exactMatches::contains).forEach(matches::add);
                    frontier = frontier.stream().filter(entity -> !exactMatches.contains(entity)).toList();
                }
                if (!boundaries.isEmpty()) {
                    frontier = frontier.stream().filter(entity -> !boundaries.contains(entity)).toList();
                }
                if (frontier.isEmpty()) break;
                Set<EntityRef> next = new LinkedHashSet<>();
                if (steps.size() > 1) {
                    var missing = new ArrayList<GraphAdjacencyDemand>();
                    for (var step : steps) {
                        var wave = GraphWave.evaluate(store, step, frontier);
                        if (wave.requiresAcquisition()) missing.add(wave.missingDemand());
                    }
                    acquirer.acquireAll(store, missing);
                }
                for (GraphTraversalStep step : steps) {
                    GraphWaveResult wave = GraphWave.evaluate(store, step, frontier);
                    if (steps.size() == 1 && wave.requiresAcquisition()) {
                        acquirer.acquire(store, wave.missingDemand());
                        wave = GraphWave.evaluate(store, step, frontier);
                    }
                    next.addAll(wave.reached());
                    edges.addAll(wave.edges());
                    incomplete.addAll(wave.incomplete());
                    unavailable.addAll(wave.unavailable());
                    if (node.matchExpansion() != null || !boundaries.isEmpty()) {
                        rememberPredecessors(step, wave, predecessors);
                    }
                }
                next.removeAll(seen);
                reached.addAll(next);
                seen.addAll(next);
                frontier = admitted == null ? List.copyOf(next) : next.stream().filter(admitted::contains).toList();
            }
            return reached;
        }
    }

    private static void rememberPredecessors(GraphTraversalStep step, GraphWaveResult wave,
            Map<EntityRef, Set<EntityRef>> predecessors) {
        var direction = step.direction();
        var reverse = direction == GraphTraversalDirection.INCOMING
                ? GraphTraversalDirection.OUTGOING : GraphTraversalDirection.INCOMING;
        for (GraphEdge edge : wave.edges()) {
            var reached = edge.entityEndpoint(direction);
            var previous = edge.entityEndpoint(reverse);
            if (reached != null && previous != null && !reached.equals(previous)) {
                predecessors.computeIfAbsent(reached, ignored -> new LinkedHashSet<>()).add(previous);
            }
        }
    }

    /** Project through transit before the match, keeping the post-match paths separate. */
    private static Map<EntityRef, List<EntityRef>> outputPredecessors(List<EntityRef> start,
            Set<EntityRef> matches, List<EntityRef> output,
            Map<EntityRef, Set<EntityRef>> beforeMatch, Map<EntityRef, Set<EntityRef>> afterMatch) {
        Set<EntityRef> roots = Set.copyOf(start);
        Map<EntityRef, List<EntityRef>> predecessors = new LinkedHashMap<>();
        for (EntityRef entity : output) {
            if (roots.contains(entity)) {
                predecessors.put(entity, List.of());
            } else if (afterMatch.containsKey(entity) && !matches.contains(entity)) {
                predecessors.put(entity, List.copyOf(afterMatch.get(entity)));
            } else {
                var pending = new ArrayDeque<>(beforeMatch.getOrDefault(entity, Set.of()));
                var seen = new LinkedHashSet<EntityRef>();
                var startingNodes = new LinkedHashSet<EntityRef>();
                while (!pending.isEmpty()) {
                    EntityRef previous = pending.removeFirst();
                    if (!seen.add(previous)) continue;
                    if (roots.contains(previous)) startingNodes.add(previous);
                    else pending.addAll(beforeMatch.getOrDefault(previous, Set.of()));
                }
                predecessors.put(entity, List.copyOf(startingNodes));
            }
        }
        return predecessors;
    }

    /**
     * The frontier entities a repeating node may still expand. A boundary keeps the entity
     * it was reached as but is not expanded. An ordered boundary also excludes out-of-range
     * entities from the result. Unread boundary relations still make the run incomplete.
     */
    private static List<EntityRef> beforeStop(LocalGraphStore store, GraphAdjacencyAcquirer acquirer,
            List<EntityRef> frontier, GraphDiscoveryConfiguration.NextNode node,
            Map<EntityRef, String> excluded, Set<EntityRef> incomplete, Set<EntityRef> unavailable,
            Set<EntityRef> matches) throws Exception {
        var stop = node.repeatStop();
        var order = node.repeatValueOrder();
        var cutoff = node.levelCutoff();
        if (cutoff != null && order.isEmpty()) {
            throw new IllegalArgumentException("Resolve the ordered level vocabulary before running the graph.");
        }
        GraphAdjacencyDemand demand = new GraphAdjacencyDemand(frontier, stop.relation(), stop.direction());
        acquireMissing(store, acquirer, demand);
        var opposite = stop.direction() == GraphTraversalDirection.OUTGOING
                ? GraphTraversalDirection.INCOMING : GraphTraversalDirection.OUTGOING;
        Set<EntityRef> boundaries = new LinkedHashSet<>();
        int cutoffIndex = order.indexOf(stop.entity());
        boolean ordered = cutoffIndex >= 0;
        boolean passUnlisted = cutoff != null && cutoff.passUnlistedLevels();
        boolean includeBeyond = cutoff != null && cutoff.includeBeyondCutoff();
        Set<EntityRef> withListedValue = new LinkedHashSet<>();
        Set<EntityRef> withRejectedValue = new LinkedHashSet<>();
        for (var edge : store.adjacent(demand).edges()) {
            var entity = edge.entityEndpoint(opposite);
            if (entity == null) continue;
            if (stop.matches(edge)) boundaries.add(entity);
            if (ordered) {
                var target = edge.entityEndpoint(stop.direction());
                int level = target == null ? -1 : order.indexOf(target);
                if (level >= 0) withListedValue.add(entity);
                if ((level < 0 && !passUnlisted) || (level > cutoffIndex && !includeBeyond)) {
                    withRejectedValue.add(entity);
                }
                if (level > cutoffIndex && includeBeyond) boundaries.add(entity);
            }
        }
        List<EntityRef> expandable = new ArrayList<>();
        for (EntityRef entity : frontier) {
            if (!ordered && boundaries.contains(entity)) {
                matches.add(entity);
                continue;
            }
            GraphAdjacencyCoverage known = store.adjacencyKnowledge(entity, demand);
            if (known == GraphAdjacencyCoverage.COMPLETE) {
                // In match mode the order prunes the search. An exact match already
                // found remains a match when an entity also has another level claim.
                if (node.matchExpansion() != null && boundaries.contains(entity)) {
                    matches.add(entity);
                } else if (ordered && (withRejectedValue.contains(entity)
                        || (!passUnlisted && !withListedValue.contains(entity)))) {
                    excluded.put(entity, "Its value is missing or outside the configured range.");
                } else if (boundaries.contains(entity)) {
                    matches.add(entity);
                } else {
                    expandable.add(entity);
                }
            } else if (known == GraphAdjacencyCoverage.UNAVAILABLE) {
                unavailable.add(entity);
            } else {
                incomplete.add(entity);
            }
            if (ordered && known != GraphAdjacencyCoverage.COMPLETE) {
                excluded.put(entity, "The stopping relation could not be read.");
            }
        }
        return expandable;
    }

    private static GraphEvidenceConditionResult populationClassification(
            EntityRef node, String population,
            GraphEvidenceConditionResult.Decision decision) {
        String name = population == null ? "" : population.trim();
        return new GraphEvidenceConditionResult(decision, node,
                "Population " + name,
                GraphEvidenceCondition.ReviewDisposition.EXCLUDE_AND_REPORT,
                List.of(), List.of(), List.of(), List.of(),
                decision == GraphEvidenceConditionResult.Decision.REJECTED
                        ? "Not in " + name : "");
    }

    /** Every relation this run could ask for: each edge, and each node's evidence
     *  paths and tests. Collected whole so the plan is checked before it is paid for. */
    private static List<domain.datasource.graph.GraphRelation> relationsOf(
            GraphDiscoveryConfiguration configuration) {
        LinkedHashSet<domain.datasource.graph.GraphRelation> relations = new LinkedHashSet<>();
        var scope = configuration.hierarchyScope();
        if (scope != null) {
            if (scope.limitField() != null) relations.add(scope.limitField().property());
            scope.entryFields().forEach(edge -> relations.add(edge.property()));
        }
        for (GraphDiscoveryConfiguration.NextNode node : configuration.nextNodes()) {
            relations.add(node.property());
            node.alternativeEdges().forEach(edge -> relations.add(edge.property()));
            if (node.repeatStop() != null) relations.add(node.repeatStop().relation());
            GraphEvidenceCondition condition = node.evidenceCondition();
            if (condition == null) continue;
            condition.evidencePaths().forEach(path -> relations.add(path.relation()));
            condition.tests().forEach(test -> {
                relations.add(test.relation());
                // The generalising relation is asked for too, so an acquirer that cannot
                // supply it says so before the run is paid for rather than mid-way.
                if (test instanceof domain.datasource.graph.constraint.GraphRelationReachesUnder under) {
                    relations.add(under.via());
                } else if (test instanceof domain.datasource.graph.constraint.GraphNodeIsUnder under) {
                    relations.add(under.via());
                }
            });
        }
        return List.copyOf(relations);
    }

    private static void acquireEvidence(
            LocalGraphStore store,
            GraphAdjacencyAcquirer acquirer,
            List<EntityRef> candidates,
            GraphEvidenceCondition condition) throws Exception {
        LinkedHashSet<EntityRef> evidenceNodes = new LinkedHashSet<>();
        List<GraphAdjacencyDemand> evidenceDemands = condition.evidencePaths().stream()
                .map(path -> new GraphAdjacencyDemand(
                        candidates, path.relation(), path.direction()))
                .map(demand -> missingDemand(store, demand))
                .filter(java.util.Objects::nonNull)
                .toList();
        acquirer.acquireAll(store, evidenceDemands);
        for (GraphPath path : condition.evidencePaths()) {
            GraphAdjacencyDemand demand = new GraphAdjacencyDemand(
                    candidates, path.relation(), path.direction());
            store.adjacent(demand).edges().stream()
                    .map(edge -> edge.entityEndpoint(path.direction()))
                    .filter(java.util.Objects::nonNull)
                    .forEach(evidenceNodes::add);
        }
        List<EntityRef> evidence = List.copyOf(evidenceNodes);
        List<GraphAdjacencyDemand> testDemands = condition.tests().stream()
                .map(test -> new GraphAdjacencyDemand(
                        evidence, test.relation(), test.direction()))
                .distinct()
                .map(demand -> missingDemand(store, demand))
                .filter(java.util.Objects::nonNull)
                .toList();
        acquirer.acquireAll(store, testDemands);
        acquireGeneralisations(store, acquirer, condition, evidence);
    }

    /**
     * Fetches the generalisation hops a {@code reaches-under} test will walk.
     *
     * <p>The evaluator answers only from what the store holds, and treats an unfetched
     * hop as UNKNOWN rather than as a refusal — so without this every such test would
     * report REVIEW forever. One wave per hop, each asking only for what the previous
     * wave newly reached, bounded by the test's own depth.
     */
    private static void acquireGeneralisations(
            LocalGraphStore store,
            GraphAdjacencyAcquirer acquirer,
            GraphEvidenceCondition condition,
            List<EntityRef> evidence) throws Exception {
        for (var test : condition.tests()) {
            domain.datasource.graph.GraphRelation via;
            int maximumDepth;
            List<EntityRef> frontier;
            LinkedHashSet<EntityRef> seen = new LinkedHashSet<>();
            if (test instanceof domain.datasource.graph.constraint.GraphRelationReachesUnder under) {
                via = under.via();
                maximumDepth = under.maximumDepth();
                frontier = new java.util.ArrayList<>();
                GraphAdjacencyDemand reached = new GraphAdjacencyDemand(
                        evidence, under.relation(), under.direction());
                store.adjacent(reached).edges().stream()
                        .map(edge -> edge.entityEndpoint(under.direction()))
                        .filter(java.util.Objects::nonNull)
                        .filter(seen::add)
                        .forEach(frontier::add);
            } else if (test instanceof domain.datasource.graph.constraint.GraphNodeIsUnder under) {
                via = under.via();
                maximumDepth = under.maximumDepth();
                frontier = evidence.stream().filter(seen::add)
                        .collect(java.util.stream.Collectors.toCollection(
                                java.util.ArrayList::new));
            } else {
                continue;
            }
            for (int hop = 0; hop < maximumDepth && !frontier.isEmpty(); hop++) {
                GraphAdjacencyDemand demand = new GraphAdjacencyDemand(
                        frontier, via, GraphTraversalDirection.OUTGOING);
                acquireMissing(store, acquirer, demand);
                List<EntityRef> next = new java.util.ArrayList<>();
                for (GraphEdge edge : store.adjacent(demand).edges()) {
                    EntityRef value = edge.entityEndpoint(GraphTraversalDirection.OUTGOING);
                    if (value != null && seen.add(value)) next.add(value);
                }
                frontier = next;
            }
        }
    }

    private static void acquireMissing(
            LocalGraphStore store,
            GraphAdjacencyAcquirer acquirer,
            GraphAdjacencyDemand demand) throws Exception {
        GraphAdjacencyDemand missing = missingDemand(store, demand);
        if (missing != null) acquirer.acquire(store, missing);
    }

    private static GraphAdjacencyDemand missingDemand(
            LocalGraphStore store,
            GraphAdjacencyDemand demand) {
        List<EntityRef> missing = store.adjacent(demand).missingNodes();
        return missing.isEmpty() ? null : new GraphAdjacencyDemand(
                missing, demand.relation(), demand.direction());
    }

    private static GraphTraversalStep step(
            GraphDiscoveryConfiguration graph,
            GraphDiscoveryConfiguration.NextNode node,
            int index) {
        String source = index == 1
                ? (graph.startNode().populationSelection().isBlank()
                        ? graph.startNode().qidSourceClass()
                        : graph.startNode().populationSelection())
                : "Graph node " + (index - 1);
        String target = node.use() == GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION
                ? node.populationClass() : "Graph node " + index;
        return new GraphTraversalStep("configured-graph-" + index, source, target,
                "Configured graph", node.property(), node.directionFromPrevious(),
                GraphExpansionPolicy.CURATED);
    }

    private static List<EntityRef> distinct(List<EntityRef> values) {
        return values == null ? List.of() : List.copyOf(new LinkedHashSet<>(values));
    }
}
