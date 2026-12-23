package domain.config;

import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphDiscoveryConfiguration.NextNode;
import domain.datasource.graph.QualifiedClosureScope;
import wikidata.WikidataIds;

import java.util.List;

/**
 * Declares a class whose instances are discovered by traversing a configured relation
 * from a start population, and classified by evidence tests.
 *
 * <p>The sibling of {@link StatementClassSource} and {@link AggregateClassSource}: the
 * configuration a class of its kind needs, and nothing else. What it deliberately does
 * NOT hold is a name. A graph constraint used to carry its own, which was simultaneously
 * the identity of its annotation set — the result file is keyed by it — and a free-text
 * field an editor rewrote, so a run saved as PositionFilter came to sit beside a model
 * calling itself GraphConstraint with nothing able to notice. The name is now the class
 * name, which every other construct already holds, and {@code declarationId} is the
 * identity underneath it that a rename does not move.
 *
 * <p>{@link #configurationFor} is the one place ⟨class, source⟩ becomes the record the
 * executor takes, so the run's name and the class's name cannot be two facts.
 */
public final class GraphClassSource {
    /** The complete value, enumerated once so copy/equality cannot drift apart. */
    private record Value(
            GraphDiscoveryConfiguration.StartNode startNode,
            List<GraphDiscoveryConfiguration.NextNode> nextNodes,
            GraphDiscoveryConfiguration.HierarchyScope hierarchyScope) {
        private Value {
            nextNodes = nextNodes == null ? List.of() : nextNodes.stream()
                    .filter(java.util.Objects::nonNull).toList();
        }
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    private Value value = new Value(null, List.of(), null);
    @com.fasterxml.jackson.annotation.JsonIgnore
    private Value bound;
    @com.fasterxml.jackson.annotation.JsonProperty("qualifiedClosure")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private QualifiedClosureScope qualifiedClosure;

    public GraphClassSource() {}

    public GraphClassSource(GraphDiscoveryConfiguration.StartNode startNode,
                            List<GraphDiscoveryConfiguration.NextNode> nextNodes) {
        startNode(startNode);
        nextNodes(nextNodes);
    }

    private GraphClassSource(Value value) {
        this.value = value;
    }

    @com.fasterxml.jackson.annotation.JsonProperty("startNode")
    GraphDiscoveryConfiguration.StartNode authoredStart() { return value.startNode(); }
    public GraphDiscoveryConfiguration.StartNode startNode() { return current().startNode(); }
    @com.fasterxml.jackson.annotation.JsonProperty("startNode")
    public void startNode(GraphDiscoveryConfiguration.StartNode startNode) {
        value = new Value(startNode, value.nextNodes(), null);
    }

    @com.fasterxml.jackson.annotation.JsonProperty("nextNodes")
    private List<GraphDiscoveryConfiguration.NextNode> authoredNodes() { return value.nextNodes(); }
    public List<GraphDiscoveryConfiguration.NextNode> nextNodes() { return current().nextNodes(); }
    @com.fasterxml.jackson.annotation.JsonProperty("nextNodes")
    public void nextNodes(List<GraphDiscoveryConfiguration.NextNode> nextNodes) {
        value = new Value(value.startNode(), nextNodes, null);
    }

    private Value current() { return bound == null ? value : bound; }

    public QualifiedClosureScope qualifiedClosure() { return qualifiedClosure; }

    public void qualifiedClosure(QualifiedClosureScope scope) { qualifiedClosure = scope; }

    public boolean acceptsStopInput() {
        return value.nextNodes().stream().filter(node -> node.repeatStop() != null).count() == 1;
    }

    public boolean acceptsStopInput(GeneratedProjectModel project, EntityRef stopAt) {
        return stopAt == null || acceptsStopInput() && value.nextNodes().stream()
                .filter(node -> node.repeatStop() != null)
                .map(node -> levelOrder(project, node))
                .allMatch(order -> order.isEmpty() || order.contains(stopAt));
    }

    void bindInputs(GraphDiscoveryConfiguration.StartNode start, EntityRef stopAt, String outputClass,
            GraphDiscoveryConfiguration.MatchExpansion match) {
        if (start == null) {
            bound = null;
            return;
        }
        List<GraphDiscoveryConfiguration.NextNode> nodes = value.nextNodes().stream().map(node -> {
            var boundNode = node.repeatStop() == null || stopAt == null ? node : node.withRepeatStop(stopAt);
            if (node.repeatStop() != null && match != null) boundNode = boundNode.withMatchExpansion(match);
            return outputClass.isEmpty() || node.use() != GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION
                    ? boundNode : boundNode.withPopulationClass(outputClass);
        }).toList();
        bound = new Value(start, nodes, null);
    }

    void bindHierarchy(GeneratedProjectModel project, ImportedGraphInputs input,
            ImportedGraphInputs scopeOwner) {
        bound = hierarchyValue(project, input, scopeOwner);
    }

    private Value hierarchyValue(GeneratedProjectModel project, ImportedGraphInputs input,
            ImportedGraphInputs scopeOwner) {
        var scope = scopeOwner.hierarchy();
        var start = scopeOwner.resolvedStart(project);
        boolean filter = !input.filterUsingGraphId().isEmpty();
        var output = input.resolvedOutput(project);
        String outputClass = filter ? start.qidSourceClass()
                : output == null ? authoredOutputClassName() : output.className();
        var node = scope.parentNode(project, outputClass,
                filter ? GraphDiscoveryConfiguration.PopulationOperation.NARROW
                        : GraphDiscoveryConfiguration.PopulationOperation.ADD);
        return new Value(start, List.of(node), scope.resolve(project, start.qidSourceClass()));
    }

    public GraphDiscoveryConfiguration.HierarchyScope hierarchyScope() {
        return current().hierarchyScope();
    }

    public boolean acceptsMatchInput() {
        return acceptsStopInput() && value.nextNodes().stream().filter(node -> node.repeatStop() != null)
                .noneMatch(node -> node.levelCutoff() != null && node.levelCutoff().includeBeyondCutoff());
    }

    /**
     * The class whose population the terminal node produces.
     *
     * <p>Read from the stored {@link GraphDiscoveryConfiguration.NodeUse}, never guessed
     * from a node's label — the fact is stored, so asking anything that merely agrees
     * with it is a second discovery path.
     */
    public String outputClassName() {
        return outputClassName(nextNodes());
    }

    public String authoredOutputClassName() {
        return outputClassName(value.nextNodes());
    }

    private static String outputClassName(List<GraphDiscoveryConfiguration.NextNode> nodes) {
        return nodes.stream()
                .filter(node -> node.use() == GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION)
                .map(GraphDiscoveryConfiguration.NextNode::populationClass)
                .reduce((first, second) -> second)
                .orElse("");
    }

    /** Whether this source has everything a run needs. */
    public boolean configured() {
        return startNode() != null && !nextNodes().isEmpty() && !outputClassName().isBlank();
    }

    /** The record the executor takes, named by the class that declares it. */
    public GraphDiscoveryConfiguration configurationFor(String className) {
        return new GraphDiscoveryConfiguration(className, startNode(), nextNodes(), hierarchyScope(), qualifiedClosure);
    }

    /** Resolve level references once, before the graph reaches the executor. */
    public GraphDiscoveryConfiguration configurationFor(GeneratedProjectModel project, String className) {
        var graph = project.findClass(className);
        var inputs = graph == null ? null : project.importedGraphInputs(graph.declarationId());
        var owner = project.hierarchyInputs(inputs);
        var effective = owner != null && owner.hierarchy() != null
                ? hierarchyValue(project, inputs, owner) : current();
        return new GraphDiscoveryConfiguration(className, effective.startNode(), effective.nextNodes().stream()
                .map(node -> node.levelCutoff() == null ? node : node.withResolvedLevels(levelOrder(project, node)))
                .toList(), effective.hierarchyScope(), qualifiedClosure);
    }

    public static List<EntityRef> levelOrder(GeneratedProjectModel project, NextNode node) {
        var cutoff = node.levelCutoff();
        if (cutoff == null) return node.repeatValueOrder();
        if (!node.repeatValueOrder().isEmpty()) {
            throw new IllegalArgumentException("Use either the saved vocabulary or an inline level order.");
        }
        if (!(project.findSelectionById(cutoff.vocabularyId()) instanceof VocabularySelection vocabulary)) {
            throw new IllegalArgumentException("The ordered level vocabulary is missing.");
        }
        if (vocabulary.valueQids().isEmpty() || !vocabulary.valueTypeQid().isBlank()
                || !vocabulary.valueQids().stream().allMatch(WikidataIds::isQid)) {
            throw new IllegalArgumentException(vocabulary.name() + " must list its levels explicitly in order.");
        }
        List<String> qids = vocabulary.valueQids();
        if (cutoff.reverseOrder()) qids = qids.reversed();
        if (!cutoff.firstLevelQid().isEmpty()) {
            int first = qids.indexOf(cutoff.firstLevelQid());
            if (first < 0) {
                throw new IllegalArgumentException("The first level must be in " + vocabulary.name() + ".");
            }
            qids = qids.subList(first, qids.size());
        }
        return qids.stream().map(EntityRef::wikidata).toList();
    }

    public GraphClassSource copy() {
        var copy = new GraphClassSource(value);
        copy.bound = bound;
        copy.qualifiedClosure = qualifiedClosure;
        return copy;
    }

    @Override public boolean equals(Object other) {
        return other instanceof GraphClassSource source && value.equals(source.value)
                && java.util.Objects.equals(qualifiedClosure, source.qualifiedClosure);
    }

    @Override public int hashCode() {
        return java.util.Objects.hash(value, qualifiedClosure);
    }
}
