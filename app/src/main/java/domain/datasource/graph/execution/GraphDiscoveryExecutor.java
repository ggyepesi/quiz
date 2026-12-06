package domain.datasource.graph.execution;

import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
            List<EntityRef> unavailable) {
        public NodeResult {
            reached = copy(reached); accepted = copy(accepted); rejected = copy(rejected);
            review = copy(review); edges = edges == null ? List.of() : List.copyOf(edges);
            classifications = classifications == null ? List.of()
                    : List.copyOf(classifications);
            incomplete = copy(incomplete); unavailable = copy(unavailable);
        }
        private static <T> List<T> copy(List<T> values) {
            return values == null ? List.of() : List.copyOf(values);
        }
    }

    public record Result(List<EntityRef> start, List<NodeResult> nodes) {
        public Result {
            start = start == null ? List.of() : List.copyOf(start);
            nodes = nodes == null ? List.of() : List.copyOf(nodes);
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
        acquirer.validateRelations(relationsOf(configuration));
        List<EntityRef> initial = distinct(start);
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
            List<EntityRef> reachedAll = new ArrayList<>();
            // Distinct: one wave asks every alternative edge, and a repeat asks them
            // again from the new frontier, so the same edge, the same unfetched
            // adjacency and the same unavailable entity are all reported more than
            // once. A count of what could not be answered must not grow with the
            // number of ways the graph asked.
            LinkedHashSet<GraphEdge> edgesAll = new LinkedHashSet<>();
            LinkedHashSet<EntityRef> incompleteAll = new LinkedHashSet<>();
            LinkedHashSet<EntityRef> unavailableAll = new LinkedHashSet<>();
            Map<EntityRef, String> excludedByStop = new LinkedHashMap<>();
            LinkedHashSet<EntityRef> seen = new LinkedHashSet<>(frontier);
            List<EntityRef> waveFrontier = frontier;
            while (!waveFrontier.isEmpty()) {
                if (node.repeatStop() != null) {
                    waveFrontier = beforeStop(store, acquirer, waveFrontier, node,
                            excludedByStop, incompleteAll, unavailableAll);
                    if (waveFrontier.isEmpty()) break;
                }
                LinkedHashSet<EntityRef> reachedWave = new LinkedHashSet<>();
                for (GraphDiscoveryConfiguration.Edge edge : node.edges()) {
                    GraphDiscoveryConfiguration.NextNode branch =
                            new GraphDiscoveryConfiguration.NextNode(edge.property(), edge.direction(),
                                    node.use(), node.populationClass(), node.evidenceCondition());
                    GraphTraversalStep branchStep = step(configuration, branch, index);
                    GraphWaveResult wave = GraphWave.evaluate(store, branchStep, waveFrontier);
                    if (wave.requiresAcquisition()) {
                        acquirer.acquire(store, wave.missingDemand());
                        wave = GraphWave.evaluate(store, branchStep, waveFrontier);
                    }
                    reachedWave.addAll(wave.reached()); edgesAll.addAll(wave.edges());
                    incompleteAll.addAll(wave.incomplete()); unavailableAll.addAll(wave.unavailable());
                }
                reachedWave.removeAll(seen);
                reachedAll.addAll(reachedWave); seen.addAll(reachedWave);
                if (!node.repeatUntilStable()) break;
                waveFrontier = admitted == null ? List.copyOf(reachedWave)
                        : reachedWave.stream().filter(admitted::contains).toList();
            }

            List<EntityRef> accepted = new ArrayList<>();
            List<EntityRef> rejected = new ArrayList<>();
            List<EntityRef> review = new ArrayList<>();
            List<GraphEvidenceConditionResult> classifications = new ArrayList<>();
            GraphEvidenceCondition condition = node.evidenceCondition();
            List<EntityRef> eligible = new ArrayList<>();
            for (EntityRef reached : reachedAll) {
                var exclusion = excludedByStop.get(reached);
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
            results.add(new NodeResult(index, node, step, reachedAll, accepted,
                    rejected, review, classifications, List.copyOf(edgesAll),
                    List.copyOf(incompleteAll), List.copyOf(unavailableAll)));
            frontier = condition == null ? List.copyOf(accepted)
                    : classifications.stream()
                            .filter(GraphEvidenceConditionResult::continuesTraversal)
                            .map(GraphEvidenceConditionResult::node).distinct().toList();
        }
        return new Result(initial, results);
    }

    /**
     * The frontier entities a repeating node may still expand. A boundary keeps the entity
     * it was reached as but is not expanded. An ordered boundary also excludes out-of-range
     * entities from the result. Unread boundary relations still make the run incomplete.
     */
    private static List<EntityRef> beforeStop(LocalGraphStore store, GraphAdjacencyAcquirer acquirer,
            List<EntityRef> frontier, GraphDiscoveryConfiguration.NextNode node,
            Map<EntityRef, String> excluded, Set<EntityRef> incomplete, Set<EntityRef> unavailable) throws Exception {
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
            if (!ordered && boundaries.contains(entity)) continue;
            GraphAdjacencyCoverage known = store.adjacencyKnowledge(entity, demand);
            if (known == GraphAdjacencyCoverage.COMPLETE) {
                if (ordered && (withRejectedValue.contains(entity)
                        || (!passUnlisted && !withListedValue.contains(entity)))) {
                    excluded.put(entity, "Its value is missing or outside the configured range.");
                } else if (!boundaries.contains(entity)) {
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
