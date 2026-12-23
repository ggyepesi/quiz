package domain.datasource.graph;

import domain.datasource.EntityRef;
import domain.datasource.graph.constraint.GraphEvidenceCondition;
import domain.datasource.graph.constraint.GraphRelationReaches;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Authored linear discovery graph. A start source and a node's materialization are
 * independent: configured identities may start a traversal without becoming served
 * population members.
 */
public record GraphDiscoveryConfiguration(String name, StartNode startNode, List<NextNode> nextNodes,
        HierarchyScope hierarchyScope, QualifiedClosureScope qualifiedClosure) {
    public GraphDiscoveryConfiguration(String name, StartNode startNode, List<NextNode> nextNodes,
            HierarchyScope hierarchyScope) {
        this(name, startNode, nextNodes, hierarchyScope, null);
    }

    public GraphDiscoveryConfiguration(String name, StartNode startNode, List<NextNode> nextNodes) {
        this(name, startNode, nextNodes, null);
    }

    /** The resolved hierarchy and its boundaries. A null limit field means exact node identities. */
    public record HierarchyScope(List<EntityRef> roots, Edge limitField, List<EntityRef> limits,
            int depth, List<Edge> entryFields) {
        public HierarchyScope(List<EntityRef> roots, Edge limitField, List<EntityRef> limits, int depth) {
            this(roots, limitField, limits, depth, List.of());
        }

        public HierarchyScope {
            roots = List.copyOf(new LinkedHashSet<>(roots));
            limits = List.copyOf(new LinkedHashSet<>(limits));
            entryFields = List.copyOf(new LinkedHashSet<>(entryFields));
            if (roots.isEmpty() || limits.isEmpty()) {
                throw new IllegalArgumentException("Add at least one start node and one limit.");
            }
            if (depth < MatchExpansion.UNLIMITED) {
                throw new IllegalArgumentException("Choose a non-negative depth or Unlimited.");
            }
        }
    }

    public enum NodeUse {
        INTERMEDIATE_ONLY,
        CLASS_POPULATION
    }
    public enum PopulationOperation { NARROW, ADD }
    public record Edge(GraphRelation property, GraphTraversalDirection direction) {
        public Edge {
            if (property == null || direction == null)
                throw new IllegalArgumentException("Edge property and direction are required");
        }
    }

    /** A saved vocabulary in traversal order, with explicit exceptions to the strict cutoff. */
    public record LevelCutoff(String vocabularyId, boolean reverseOrder,
            boolean includeBeyondCutoff, boolean passUnlistedLevels,
            String firstLevelQid) {
        public LevelCutoff {
            vocabularyId = required(vocabularyId, "Choose a vocabulary for the ordered levels");
            firstLevelQid = firstLevelQid == null ? "" : firstLevelQid.trim();
        }
    }

    public enum MatchOutput {
        MATCHES("Matching nodes"),
        MATCHES_AND_DESCENDANTS("Matching nodes and nodes reached after them");

        private final String label;
        MatchOutput(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** Match exact nodes, or use the node's existing relation condition when entities is empty. */
    public record MatchExpansion(List<EntityRef> entities, int stepsAfterMatch,
                                 MatchOutput keep, boolean keepStart) {
        public static final int UNLIMITED = -1;

        public MatchExpansion {
            entities = entities == null ? List.of() : List.copyOf(new LinkedHashSet<>(entities));
            if (stepsAfterMatch < UNLIMITED) {
                throw new IllegalArgumentException("Choose a non-negative number of steps or Unlimited.");
            }
            if (keep == null) throw new IllegalArgumentException("Choose which matched nodes to keep.");
        }

        public boolean unlimited() { return stepsAfterMatch == UNLIMITED; }
        public String stepsLabel() { return unlimited() ? "Unlimited" : String.valueOf(stepsAfterMatch); }
        public String keepLabel() { return keep + (keepStart ? " and starting nodes" : ""); }
    }

    /**
     * A class start reads QIDs from its currently loaded instances. A population start
     * reads the exact QIDs owned by that saved population selection. The selection is
     * kept by declaration id as well as by name: the name is a readable hint, and the id
     * is what still finds an imported population after its owning model renamed it.
     */
    public record StartNode(String qidSourceClass, String populationSelection, NodeUse use,
            String populationSelectionId) {
        public StartNode(String qidSourceClass, NodeUse use) {
            this(qidSourceClass, "", use);
        }
        public StartNode(String qidSourceClass, String populationSelection, NodeUse use) {
            this(qidSourceClass, populationSelection, use, "");
        }
        /** The same start, bound to the population's current id and name. */
        public StartNode withPopulation(String id, String name) {
            return new StartNode(qidSourceClass, name, use, id);
        }
        public StartNode {
            qidSourceClass = qidSourceClass == null ? "" : qidSourceClass.trim();
            populationSelection = populationSelection == null ? "" : populationSelection.trim();
            if (qidSourceClass.isBlank() == populationSelection.isBlank()) {
                throw new IllegalArgumentException(
                        "Choose exactly one graph start: a loaded class or a saved population");
            }
            use = use == null ? NodeUse.INTERMEDIATE_ONLY : use;
            populationSelectionId = populationSelection.isBlank() || populationSelectionId == null
                    ? "" : populationSelectionId.trim();
        }
    }

    /** One node reached from the preceding node through its single incoming graph edge. */
    public record NextNode(
            GraphRelation property,
            GraphTraversalDirection directionFromPrevious,
            NodeUse use,
            String populationClass,
            GraphEvidenceCondition evidenceCondition,
            List<Edge> alternativeEdges,
            PopulationOperation populationOperation,
            boolean repeatUntilStable,
            String admissionPopulationSelection,
            String admissionPopulationSelectionId,
            GraphRelationReaches repeatStop,
            List<EntityRef> repeatValueOrder,
            LevelCutoff levelCutoff,
            MatchExpansion matchExpansion) {
        public NextNode(GraphRelation property, GraphTraversalDirection directionFromPrevious,
                NodeUse use, String populationClass, GraphEvidenceCondition evidenceCondition) {
            this(property, directionFromPrevious, use, populationClass, evidenceCondition,
                    List.of(), PopulationOperation.NARROW, false, "");
        }
        public NextNode(GraphRelation property, GraphTraversalDirection directionFromPrevious,
                NodeUse use, String populationClass, GraphEvidenceCondition evidenceCondition,
                List<Edge> alternativeEdges, PopulationOperation populationOperation,
                boolean repeatUntilStable) {
            this(property, directionFromPrevious, use, populationClass, evidenceCondition,
                    alternativeEdges, populationOperation, repeatUntilStable, "");
        }
        public NextNode(GraphRelation property, GraphTraversalDirection directionFromPrevious,
                NodeUse use, String populationClass, GraphEvidenceCondition evidenceCondition,
                List<Edge> alternativeEdges, PopulationOperation populationOperation,
                boolean repeatUntilStable, String admissionPopulationSelection) {
            this(property, directionFromPrevious, use, populationClass, evidenceCondition,
                    alternativeEdges, populationOperation, repeatUntilStable,
                    admissionPopulationSelection, "");
        }
        public NextNode(GraphRelation property, GraphTraversalDirection directionFromPrevious,
                NodeUse use, String populationClass, GraphEvidenceCondition evidenceCondition,
                List<Edge> alternativeEdges, PopulationOperation populationOperation,
                boolean repeatUntilStable, String admissionPopulationSelection,
                String admissionPopulationSelectionId) {
            this(property, directionFromPrevious, use, populationClass, evidenceCondition,
                    alternativeEdges, populationOperation, repeatUntilStable,
                    admissionPopulationSelection, admissionPopulationSelectionId, null);
        }
        public NextNode(GraphRelation property, GraphTraversalDirection directionFromPrevious,
                NodeUse use, String populationClass, GraphEvidenceCondition evidenceCondition,
                List<Edge> alternativeEdges, PopulationOperation populationOperation,
                boolean repeatUntilStable, String admissionPopulationSelection,
                String admissionPopulationSelectionId, GraphRelationReaches repeatStop) {
            this(property, directionFromPrevious, use, populationClass, evidenceCondition,
                    alternativeEdges, populationOperation, repeatUntilStable,
                    admissionPopulationSelection, admissionPopulationSelectionId, repeatStop, List.of());
        }
        public NextNode(GraphRelation property, GraphTraversalDirection directionFromPrevious,
                NodeUse use, String populationClass, GraphEvidenceCondition evidenceCondition,
                List<Edge> alternativeEdges, PopulationOperation populationOperation,
                boolean repeatUntilStable, String admissionPopulationSelection, String admissionPopulationSelectionId,
                GraphRelationReaches repeatStop, List<EntityRef> repeatValueOrder) {
            this(property, directionFromPrevious, use, populationClass, evidenceCondition, alternativeEdges,
                    populationOperation, repeatUntilStable, admissionPopulationSelection,
                    admissionPopulationSelectionId, repeatStop, repeatValueOrder, null);
        }
        public NextNode(GraphRelation property, GraphTraversalDirection directionFromPrevious,
                NodeUse use, String populationClass, GraphEvidenceCondition evidenceCondition,
                List<Edge> alternativeEdges, PopulationOperation populationOperation,
                boolean repeatUntilStable, String admissionPopulationSelection, String admissionPopulationSelectionId,
                GraphRelationReaches repeatStop, List<EntityRef> repeatValueOrder, LevelCutoff levelCutoff) {
            this(property, directionFromPrevious, use, populationClass, evidenceCondition, alternativeEdges,
                    populationOperation, repeatUntilStable, admissionPopulationSelection, admissionPopulationSelectionId,
                    repeatStop, repeatValueOrder, levelCutoff, null);
        }
        public NextNode withRepeatStop(EntityRef value) {
            return new NextNode(property, directionFromPrevious, use, populationClass,
                    evidenceCondition, alternativeEdges, populationOperation, repeatUntilStable,
                    admissionPopulationSelection, admissionPopulationSelectionId,
                    new GraphRelationReaches(repeatStop.relation(), repeatStop.direction(), value),
                    repeatValueOrder, levelCutoff, matchExpansion);
        }
        /** The same node, admitting the population by its current id and name. */
        public NextNode withAdmission(String id, String name) {
            return new NextNode(property, directionFromPrevious, use, populationClass,
                    evidenceCondition, alternativeEdges, populationOperation,
                    repeatUntilStable, name, id, repeatStop, repeatValueOrder, levelCutoff, matchExpansion);
        }
        /** The same node, producing its output into {@code className}. */
        public NextNode withPopulationClass(String className) {
            return new NextNode(property, directionFromPrevious, use, className,
                    evidenceCondition, alternativeEdges, populationOperation,
                    repeatUntilStable, admissionPopulationSelection,
                    admissionPopulationSelectionId, repeatStop, repeatValueOrder, levelCutoff, matchExpansion);
        }
        /** The executable node, with its vocabulary resolved to concrete values. */
        public NextNode withResolvedLevels(List<EntityRef> levels) {
            return new NextNode(property, directionFromPrevious, use, populationClass,
                    evidenceCondition, alternativeEdges, populationOperation, repeatUntilStable,
                    admissionPopulationSelection, admissionPopulationSelectionId, repeatStop, levels, levelCutoff,
                    matchExpansion);
        }
        /** Bind the same cutoff to another declaration after copying its vocabulary. */
        public NextNode withLevelVocabulary(String vocabularyId) {
            if (levelCutoff == null || levelCutoff.vocabularyId().equals(vocabularyId)) return this;
            var cutoff = new LevelCutoff(vocabularyId, levelCutoff.reverseOrder(),
                    levelCutoff.includeBeyondCutoff(), levelCutoff.passUnlistedLevels(), levelCutoff.firstLevelQid());
            return new NextNode(property, directionFromPrevious, use, populationClass,
                    evidenceCondition, alternativeEdges, populationOperation, repeatUntilStable,
                    admissionPopulationSelection, admissionPopulationSelectionId, repeatStop, repeatValueOrder, cutoff,
                    matchExpansion);
        }
        public NextNode withMatchExpansion(MatchExpansion match) {
            return new NextNode(property, directionFromPrevious, use, populationClass,
                    evidenceCondition, alternativeEdges, populationOperation, repeatUntilStable,
                    admissionPopulationSelection, admissionPopulationSelectionId, repeatStop, repeatValueOrder,
                    levelCutoff, match);
        }
        public NextNode {
            if (property == null) throw new IllegalArgumentException("Edge property is required");
            if (repeatStop != null && !repeatUntilStable) {
                throw new IllegalArgumentException("A stop condition requires a repeating edge");
            }
            if (levelCutoff != null && repeatStop == null) {
                throw new IllegalArgumentException("An ordered level cutoff requires a stopping property and value");
            }
            if (matchExpansion != null) {
                if (!repeatUntilStable) {
                    throw new IllegalArgumentException("Finding matches requires following the relation repeatedly.");
                }
                boolean matchByIdentity = !matchExpansion.entities().isEmpty();
                if (matchByIdentity == (repeatStop != null)) {
                    throw new IllegalArgumentException("Match by either node QIDs or one property and value.");
                }
                if (levelCutoff != null && levelCutoff.includeBeyondCutoff()) {
                    throw new IllegalArgumentException("A match requires the exact value. Turn off keeping a level beyond the cutoff.");
                }
            }
            repeatValueOrder = repeatValueOrder == null ? List.of() : List.copyOf(repeatValueOrder);
            if (!repeatValueOrder.isEmpty() && (repeatStop == null
                    || !repeatValueOrder.contains(repeatStop.entity()))) {
                throw new IllegalArgumentException("The ordered values must include the stopping value.");
            }
            if (new HashSet<>(repeatValueOrder).size() != repeatValueOrder.size()) {
                throw new IllegalArgumentException("Enter each ordered value only once.");
            }
            if (directionFromPrevious == null) {
                throw new IllegalArgumentException("Edge property direction is required");
            }
            use = use == null ? NodeUse.INTERMEDIATE_ONLY : use;
            populationClass = populationClass == null ? "" : populationClass.trim();
            if (use == NodeUse.CLASS_POPULATION && populationClass.isBlank()) {
                throw new IllegalArgumentException(
                        "Choose the class whose population receives the reached entities");
            }
            if (use == NodeUse.INTERMEDIATE_ONLY) populationClass = "";
            alternativeEdges = alternativeEdges == null ? List.of()
                    : alternativeEdges.stream().filter(java.util.Objects::nonNull).toList();
            populationOperation = populationOperation == null
                    ? PopulationOperation.NARROW : populationOperation;
            admissionPopulationSelection = admissionPopulationSelection == null
                    ? "" : admissionPopulationSelection.trim();
            admissionPopulationSelectionId = admissionPopulationSelection.isBlank()
                    || admissionPopulationSelectionId == null
                    ? "" : admissionPopulationSelectionId.trim();
        }
        public List<Edge> edges() {
            java.util.ArrayList<Edge> result = new java.util.ArrayList<>();
            result.add(new Edge(property, directionFromPrevious));
            result.addAll(alternativeEdges);
            return List.copyOf(result);
        }
    }

    public GraphDiscoveryConfiguration {
        // The name is authored, never defaulted. It IS the identity of the annotation
        // set — the result file is keyed by it — so a default that appears without
        // anyone choosing it silently re-points the constraint at a different set and
        // orphans the one it had. A model saved before constraints were named loads
        // with this blank, which reads as unset everywhere and refuses to run or save
        // until the editor is given a name.
        name = name == null ? "" : name.trim();
        if (startNode == null) throw new IllegalArgumentException("Start node is required");
        nextNodes = nextNodes == null ? List.of() : List.copyOf(nextNodes);
        if (nextNodes.stream().anyMatch(java.util.Objects::isNull)) {
            throw new IllegalArgumentException("Graph nodes cannot contain null");
        }
        if (hierarchyScope != null && (nextNodes.size() != 1
                || !nextNodes.getFirst().repeatUntilStable()
                || nextNodes.getFirst().use() != NodeUse.CLASS_POPULATION)) {
            throw new IllegalArgumentException("A hierarchy scope requires one repeating parent step.");
        }
    }

    private static String required(String value, String message) {
        String clean = value == null ? "" : value.trim();
        if (clean.isBlank()) throw new IllegalArgumentException(message);
        return clean;
    }
}
