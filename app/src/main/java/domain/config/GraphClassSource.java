package domain.config;

import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;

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
            List<GraphDiscoveryConfiguration.NextNode> nextNodes) {
        private Value {
            nextNodes = nextNodes == null ? List.of() : nextNodes.stream()
                    .filter(java.util.Objects::nonNull).toList();
        }
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    private Value value = new Value(null, List.of());
    @com.fasterxml.jackson.annotation.JsonIgnore
    private Value bound;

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
        value = new Value(startNode, value.nextNodes());
    }

    @com.fasterxml.jackson.annotation.JsonProperty("nextNodes")
    private List<GraphDiscoveryConfiguration.NextNode> authoredNodes() { return value.nextNodes(); }
    public List<GraphDiscoveryConfiguration.NextNode> nextNodes() { return current().nextNodes(); }
    @com.fasterxml.jackson.annotation.JsonProperty("nextNodes")
    public void nextNodes(List<GraphDiscoveryConfiguration.NextNode> nextNodes) {
        value = new Value(value.startNode(), nextNodes);
    }

    private Value current() { return bound == null ? value : bound; }

    public boolean acceptsStopInput() {
        return value.nextNodes().stream().filter(node -> node.repeatStop() != null).count() == 1;
    }

    public boolean acceptsStopInput(EntityRef stopAt) {
        return stopAt == null || acceptsStopInput() && value.nextNodes().stream()
                .filter(node -> node.repeatStop() != null)
                .allMatch(node -> node.repeatValueOrder().isEmpty() || node.repeatValueOrder().contains(stopAt));
    }

    void bindInputs(GraphDiscoveryConfiguration.StartNode start, EntityRef stopAt, String outputClass) {
        if (start == null) {
            bound = null;
            return;
        }
        List<GraphDiscoveryConfiguration.NextNode> nodes = value.nextNodes().stream().map(node -> {
            var boundNode = node.repeatStop() == null || stopAt == null ? node : node.withRepeatStop(stopAt);
            return outputClass.isEmpty() || node.use() != GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION
                    ? boundNode : boundNode.withPopulationClass(outputClass);
        }).toList();
        bound = new Value(start, nodes);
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
        return new GraphDiscoveryConfiguration(className, startNode(), nextNodes());
    }

    public GraphClassSource copy() {
        var copy = new GraphClassSource(value);
        copy.bound = bound;
        return copy;
    }

    @Override public boolean equals(Object other) {
        return other instanceof GraphClassSource source && value.equals(source.value);
    }

    @Override public int hashCode() {
        return value.hashCode();
    }
}
