package domain.build;


import domain.datasource.graph.GraphDiscoveryConfiguration;
import dataset.DomainStorage;
import domain.runtime.WikidataDynamicObject;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GraphClassSource;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * The completed annotation set of every graph class in the project — the run results Save
 * writes, Show instances shows, and the next Generate reads pending additions from.
 *
 * <p>It lived in a private map on the graph EDITOR, so a project's run results were owned
 * by a Swing panel: Save and Load reached them through two pass-through layers, detaching
 * the editor cleared them, opening the editor was one of two load paths, and a rerun
 * cleared the held result before the new one existed — losing it to a cancelled run and
 * leaving the manual decisions it carried nothing to be copied from. Results now belong to
 * the project the way its instances do; the editor records into this and reads from it.
 *
 * <p>Keyed by declaration id, so a result stays its class's through a rename; the names it
 * recorded are restamped to the current ones before it is handed out.
 */
public final class GraphResults {

    /** Reads a graph class's saved annotation file; a seam so a test need not write one. */
    @FunctionalInterface
    public interface SavedResultLoader {
        GraphDiscoveryResultStore.Artifact load(GeneratedClassModel graphClass) throws Exception;
    }

    private final GeneratedProjectModel model;
    private final DomainStorage storage;
    private final Map<String, GraphDiscoveryResultStore.Artifact> held = new LinkedHashMap<>();

    public GraphResults(GeneratedProjectModel model, DomainStorage storage) {
        this.model = Objects.requireNonNull(model, "model");
        this.storage = Objects.requireNonNull(storage, "storage");
    }

    /** The result held for one graph class under the names it has now, or null. */
    public GraphDiscoveryResultStore.Artifact of(GeneratedClassModel graphClass) {
        if (graphClass == null) return null;
        String key = key(graphClass);
        GraphDiscoveryResultStore.Artifact result = held.get(key);
        if (result == null) return null;
        GraphDiscoveryResultStore.Artifact current = GraphDiscoveryResultStore.renamed(
                result, model.name(), graphClass.className(),
                graphClass.graphSource() == null
                        ? null : graphClass.graphSource().outputClassName());
        if (current != result) held.put(key, current);
        return current;
    }

    /** Every held result whose graph class still exists, in the project's class order. */
    public List<GraphDiscoveryResultStore.Artifact> all() {
        return model.graphClasses().stream().map(this::of).filter(Objects::nonNull).toList();
    }

    /** Results eligible for reuse. Older annotations remain available to carry manual decisions into a rerun. */
    List<GraphDiscoveryResultStore.Artifact> current() {
        return all().stream().filter(result ->
                matchesConfiguration(model, model.findClass(result.type()), result)).toList();
    }

    static boolean matchesConfiguration(GeneratedProjectModel model, GeneratedClassModel graph,
            GraphDiscoveryResultStore.Artifact result) {
        if (graph == null || graph.graphSource() == null) return false;
        try {
            return result.configurationSignature().equals(configurationSignature(model, graph));
        } catch (IllegalArgumentException invalidScope) {
            return false;
        }
    }

    /**
     * Holds a completed run as its class's result. The manual decisions on the result it
     * replaces are carried onto the entities both share: a decision is the modeller's, and
     * rerunning the graph is not a reason to forget it.
     */
    public void record(GeneratedClassModel graphClass, GraphDiscoveryResultStore.Artifact result) {
        if (graphClass == null || result == null) return;
        prepare(model, graphClass, of(graphClass), result);
        keep(graphClass, result);
    }

    /** Prepare a result for review without replacing the project's current result. */
    public static void prepare(GeneratedProjectModel model, GeneratedClassModel graphClass,
            GraphDiscoveryResultStore.Artifact previous, GraphDiscoveryResultStore.Artifact result) {
        preserveManualDecisions(previous, result);
        String signature = configurationSignature(model, graphClass);
        result.instances().forEach(value -> value.put(
                GraphDiscoveryResultStore.CONFIGURATION_SIGNATURE, signature));
    }

    /** Keep the reviewed result as-is, including decisions made during that review. */
    public void keep(GeneratedClassModel graphClass, GraphDiscoveryResultStore.Artifact result) {
        held.put(key(graphClass), result);
    }

    /** Records the explicit Apply on the result and holds the applied set. */
    public GraphDiscoveryResultStore.Artifact markApplied(
            GeneratedClassModel graphClass, GraphDiscoveryResultStore.Artifact result) {
        GraphDiscoveryResultStore.Artifact applied = GraphDiscoveryResultStore.applied(result);
        if (graphClass != null && applied != null) held.put(key(graphClass), applied);
        return applied;
    }

    /** Forgets a class's result because its configuration changed. Nothing else does. */
    public void invalidate(GeneratedClassModel graphClass) {
        if (graphClass != null) held.remove(key(graphClass));
    }

    /** Forgets every result, for a project loaded in place of this one. */
    public void clear() {
        held.clear();
    }

    /**
     * Restores every graph class's saved result not already held. Its own annotation file
     * can contain decisions made since the snapshot was built. The pool supplies older
     * annotations only when that file is missing. Each file read and each failure is named.
     */
    public void restore(Collection<WikidataDynamicObject> loadedObjects, Consumer<String> report) {
        restore(loadedObjects, this::readSaved, report);
    }

    public void restore(Collection<WikidataDynamicObject> loadedObjects, SavedResultLoader loader,
                 Consumer<String> report) {
        Consumer<String> say = report == null ? ignored -> { } : report;
        for (GeneratedClassModel graphClass : model.graphClasses()) {
            try {
                restore(graphClass, loadedObjects, loader, say);
            } catch (Exception error) {
                say.accept("Could not load graph annotations \"" + graphClass.className()
                        + "\" from " + destination(graphClass).getPath() + ": " + error.getMessage());
            }
        }
    }

    /** Loads just one saved annotation set when its review is explicitly opened. */
    public GraphDiscoveryResultStore.Artifact restore(
            GeneratedClassModel graphClass, Consumer<String> report) throws Exception {
        return restore(graphClass, List.of(), this::readSaved, report == null ? ignored -> { } : report);
    }

    public java.io.File destination(GeneratedClassModel graphClass) {
        return GraphDiscoveryResultStore.destination(storage, model.name(), graphClass.className());
    }

    private GraphDiscoveryResultStore.Artifact restore(
            GeneratedClassModel graphClass, Collection<WikidataDynamicObject> loadedObjects,
            SavedResultLoader loader, Consumer<String> report) throws Exception {
        var current = of(graphClass);
        if (current != null || graphClass.graphSource() == null) return current;
        var restored = loader == null ? null : loader.load(graphClass);
        if (restored != null) {
            report.accept("Loaded " + restored.instances().size() + " graph annotations \""
                    + graphClass.className() + "\" from " + destination(graphClass).getPath() + ".");
        } else if (loadedObjects != null && !loadedObjects.isEmpty()) {
            restored = GraphDiscoveryResultStore.restore(model.name(), graphClass.className(),
                    graphClass.graphSource().outputClassName(), loadedObjects);
        }
        if (restored != null) held.put(key(graphClass), restored);
        return restored;
    }

    /**
     * Accepted identities of applied additive results that the generated pool does not
     * yet hold as members of the output class, by output class. The annotation set is the
     * persisted fact; the next Generate projects this into its supplemental population.
     */
    public Map<String, List<String>> pendingPopulationAdditions(
            Collection<WikidataDynamicObject> generated) {
        return pendingPopulationAdditions(current(), generated);
    }

    /**
     * Missing graph-output identities keyed by the ordinary class generation must
     * acquire. A produced subclass is not itself a datasource population: acquire its
     * transformation input/base carrier, then let the configured transformation and
     * graph application decide the output membership.
     */
    public Map<String, List<String>> pendingPopulationAcquisitions(
            Collection<WikidataDynamicObject> generated) {
        return pendingPopulationAcquisitions(model, current(), generated);
    }

    public static Map<String, List<String>> pendingPopulationAcquisitions(
            GeneratedProjectModel model,
            Collection<GraphDiscoveryResultStore.Artifact> results,
            Collection<WikidataDynamicObject> generated) {
        Map<String, LinkedHashSet<String>> byCarrier = new LinkedHashMap<>();
        pendingPopulationAdditions(results, generated).forEach((outputClass, qids) ->
                byCarrier.computeIfAbsent(
                        GraphPopulationCarrier.className(model, outputClass),
                        ignored -> new LinkedHashSet<>()).addAll(qids));
        Map<String, List<String>> acquisitions = new LinkedHashMap<>();
        byCarrier.forEach((className, qids) -> {
            if (!className.isBlank() && !qids.isEmpty()) {
                acquisitions.put(className, List.copyOf(qids));
            }
        });
        return Map.copyOf(acquisitions);
    }

    public static Map<String, List<String>> pendingPopulationAdditions(
            Collection<GraphDiscoveryResultStore.Artifact> results,
            Collection<WikidataDynamicObject> generated) {
        Map<String, LinkedHashSet<String>> pending = new LinkedHashMap<>();
        for (GraphDiscoveryResultStore.Artifact result : results == null
                ? List.<GraphDiscoveryResultStore.Artifact>of() : results) {
            if (!result.applied() || result.populationOperation()
                    != GraphDiscoveryConfiguration.PopulationOperation.ADD
                    || result.outputClass().isBlank()) continue;
            pending.computeIfAbsent(result.outputClass(), ignored -> new LinkedHashSet<>())
                    .addAll(result.acceptedIdentities());
        }
        if (generated != null) {
            pending.forEach((className, qids) -> {
                Set<String> generatedIds = generated.stream().filter(Objects::nonNull)
                        .filter(value -> value.directClassNames().contains(className))
                        .map(WikidataDynamicObject::getIdentifier).filter(Objects::nonNull)
                        .collect(Collectors.toSet());
                qids.removeAll(generatedIds);
            });
        }
        Map<String, List<String>> additions = new LinkedHashMap<>();
        pending.forEach((className, qids) -> {
            if (!qids.isEmpty()) additions.put(className, List.copyOf(qids));
        });
        return Map.copyOf(additions);
    }

    /** Reads the saved result without changing the result held by the open project. */
    public GraphDiscoveryResultStore.Artifact readSaved(GeneratedClassModel graphClass)
            throws Exception {
        domain.config.GraphClassSource source = graphClass.graphSource();
        if (source == null || source.outputClassName().isBlank()) return null;
        return GraphDiscoveryResultStore.load(model.name(), graphClass.className(),
                source.outputClassName(), populationOperation(source), storage);
    }

    /** Whether applying {@code source}'s result narrows or adds to its output class: the
     *  operation of its last class-population node. */
    public static GraphDiscoveryConfiguration.PopulationOperation populationOperation(
            domain.config.GraphClassSource source) {
        return source == null ? GraphDiscoveryConfiguration.PopulationOperation.NARROW
                : source.nextNodes().stream()
                .filter(node -> node.use() == GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION)
                .map(GraphDiscoveryConfiguration.NextNode::populationOperation)
                .reduce((first, second) -> second)
                .orElse(GraphDiscoveryConfiguration.PopulationOperation.NARROW);
    }

    /**
     * What a graph result depends on besides its input instances: the graph as configured,
     * and the members of every population it names. A change to either makes a recorded
     * result stale.
     */
    public static String configurationSignature(GeneratedProjectModel model,
                                                GeneratedClassModel graphClass) {
        GraphClassSource source =
                graphClass == null ? null : graphClass.graphSource();
        if (source == null) return "";
        var scoped = source.hierarchyScope() == null ? null : source.configurationFor(model, graphClass.className());
        var start = scoped == null ? source.startNode() : scoped.startNode();
        var nodes = scoped == null ? source.nextNodes() : scoped.nextNodes();
        StringBuilder text = new StringBuilder()
                .append(start).append('\n').append(nodes.stream()
                        .map(node -> signatureText(model, node))
                        .collect(java.util.stream.Collectors.joining(", ", "[", "]")));
        if (scoped != null) {
            var scope = scoped.hierarchyScope();
            // Existing scopes with direct entry keep the identity of their saved result.
            text.append("\nHierarchyScope[roots=").append(scope.roots())
                    .append(", limitField=").append(scope.limitField())
                    .append(", limits=").append(scope.limits())
                    .append(", depth=").append(scope.depth());
            if (!scope.entryFields().isEmpty()) text.append(", entryFields=").append(scope.entryFields());
            text.append(']');
        }
        java.util.Set<String> populations = new java.util.TreeSet<>();
        if (source.startNode() != null) populations.add(source.startNode().populationSelection());
        source.nextNodes().forEach(node -> populations.add(node.admissionPopulationSelection()));
        for (String name : populations) {
            if (name == null || name.isBlank()) continue;
            if (model.findSelection(name) instanceof domain.config.PopulationSelection p) {
                text.append('\n').append(name).append('=').append(p.instanceQids());
            }
        }
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder("graph-v1:");
            for (byte b : hash) out.append(String.format("%02x", b));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * The original components keep their recorded form so non-repeating graphs keep
     * their checkpoints.
     */
    private static String signatureText(GeneratedProjectModel model, GraphDiscoveryConfiguration.NextNode node) {
        String cutoff = "";
        if (node.levelCutoff() != null) {
            cutoff = ", levelCutoff=" + node.levelCutoff() + ", levelOrder=";
            try {
                cutoff += GraphClassSource.levelOrder(model, node);
            } catch (IllegalArgumentException invalidOrder) {
                cutoff += invalidOrder.getMessage();
            }
        }
        return "NextNode[property=" + node.property()
                + ", directionFromPrevious=" + node.directionFromPrevious()
                + ", use=" + node.use() + ", populationClass=" + node.populationClass()
                + ", evidenceCondition=" + node.evidenceCondition()
                + ", alternativeEdges=" + node.alternativeEdges()
                + ", populationOperation=" + node.populationOperation()
                + ", repeatUntilStable=" + node.repeatUntilStable()
                + ", admissionPopulationSelection=" + node.admissionPopulationSelection()
                + ", admissionPopulationSelectionId=" + node.admissionPopulationSelectionId()
                + (node.repeatStop() == null ? "" : ", repeatStop=" + node.repeatStop())
                + (node.repeatValueOrder().isEmpty() ? "" : ", repeatValueOrder=" + node.repeatValueOrder())
                + cutoff
                + (node.matchExpansion() == null ? "" : ", matchExpansion=" + node.matchExpansion())
                // Earlier repeating runs could cache a result after dropping an unread branch.
                + (node.repeatUntilStable() ? ", requireCompleteCoverage=true" : "") + "]";
    }

    private static void preserveManualDecisions(
            GraphDiscoveryResultStore.Artifact previous,
            GraphDiscoveryResultStore.Artifact replacement) {
        if (previous == null || replacement == null || previous == replacement
                || !previous.type().equals(replacement.type())) return;
        Map<String, Object> decisions = new LinkedHashMap<>();
        for (WikidataDynamicObject value : previous.instances()) {
            Object decision = value.get(GraphDiscoveryResultStore.MANUAL_DECISION);
            if (decision != null) decisions.put(value.getIdentifier(), decision);
        }
        for (WikidataDynamicObject value : replacement.instances()) {
            Object decision = decisions.get(value.getIdentifier());
            if (decision != null) {
                GraphDiscoveryResultStore.manualDecision(value, String.valueOf(decision));
            }
        }
    }

    private static String key(GeneratedClassModel graphClass) {
        String id = graphClass.declarationId();
        return id.isBlank() ? graphClass.className() : id;
    }
}
