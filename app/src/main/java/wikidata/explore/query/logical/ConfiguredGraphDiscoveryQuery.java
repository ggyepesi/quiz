package wikidata.explore.query.logical;

import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.execution.GraphDiscoveryExecutor;
import domain.datasource.graph.store.GraphStoreProvider;
import domain.datasource.graph.store.InMemoryGraphStore;
import domain.datasource.graph.store.LocalGraphStore;
import domain.datasource.persistence.PersistentGraphStore;
import wikidata.WikidataIds;
import wikidata.api.WikidataEntityLabelResolver;
import domain.build.WikidataGraphAdjacencyAcquisition;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.PopulationSelection;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.Query;
import work.QueryContext;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Collection;
import java.util.Set;

/** Explicit, read-only execution of the graph saved in ModelBuilder configuration. */
public final class ConfiguredGraphDiscoveryQuery
        implements Query<ConfiguredGraphDiscoveryQuery.Result> {
    private static final int LABEL_LIMIT = 1_000;

    public record Result(
            GraphDiscoveryExecutor.Result graph,
            Map<String, String> labels,
            int labelledEntities) {
        public Result {
            labels = labels == null ? Map.of() : Map.copyOf(labels);
        }
        public String label(EntityRef entity) {
            return entity == null ? "" : labels.getOrDefault(entity.id(), entity.id());
        }

        /** A repeating traversal cannot establish its population until every branch is read. */
        public String incompletePopulationMessage() {
            if (graph.nodes().stream().noneMatch(node -> node.configuration().repeatUntilStable())) {
                return "";
            }
            List<EntityRef> unread = graph.unreadEntities();
            if (unread.isEmpty()) return "";
            String names = unread.stream().limit(10).map(entity -> {
                String name = label(entity);
                return name.equals(entity.id()) ? name : name + " (" + entity.id() + ")";
            }).collect(java.util.stream.Collectors.joining(", "));
            if (unread.size() > 10) names += " and " + (unread.size() - 10) + " more";
            return "Wikidata could not supply all graph relationships for " + names + ".";
        }
    }

    private final GraphDiscoveryConfiguration configuration;
    private final List<EntityRef> start;
    private final String startClass;
    private final Map<Integer, Set<EntityRef>> admissionPopulations;
    private final boolean labelStart;

    /**
     * Runs the graph one class declares.
     *
     * <p>Which graph is a parameter now rather than the project's single one: a project
     * may declare several, and the run is named by the class that declares it — the one
     * place ⟨class, source⟩ becomes a configuration, so the run's name and the class's
     * name cannot be two facts that drift.
     */
    public ConfiguredGraphDiscoveryQuery(
            GeneratedProjectModel model, GeneratedClassModel graphClass,
            Collection<? extends objectview.Viewable> loadedInstances) {
        this(model, configurationOf(model, graphClass), loadedInstances, true);
    }

    /** Run a scoped graph inspection, prioritizing result labels over the loaded input labels. */
    public static ConfiguredGraphDiscoveryQuery preview(GeneratedProjectModel model,
            GraphDiscoveryConfiguration configuration,
            Collection<? extends objectview.Viewable> loadedInstances) {
        return new ConfiguredGraphDiscoveryQuery(model, configuration, loadedInstances, false);
    }

    private static GraphDiscoveryConfiguration configurationOf(
            GeneratedProjectModel model, GeneratedClassModel graphClass) {
        if (model == null || graphClass == null || graphClass.graphSource() == null) {
            throw new IllegalArgumentException("Apply a discovery graph before running it");
        }
        return graphClass.graphSource().configurationFor(model, graphClass.className());
    }

    private ConfiguredGraphDiscoveryQuery(GeneratedProjectModel model,
            GraphDiscoveryConfiguration configuration,
            Collection<? extends objectview.Viewable> loadedInstances, boolean labelStart) {
        this.configuration = configuration;
        this.labelStart = labelStart;
        String selectionName = configuration.startNode().populationSelection();
        List<String> qids;
        if (!selectionName.isBlank()) {
            var selected = model.findSelection(selectionName);
            if (!(selected instanceof PopulationSelection population)) {
                throw new IllegalArgumentException("The graph starts from population selection '"
                        + selectionName + "', which this model no longer has");
            }
            startClass = population.className();
            qids = population.instanceQids();
        } else {
            startClass = configuration.startNode().qidSourceClass();
            if (model.findClass(startClass) == null) {
                throw new IllegalArgumentException("The graph starts from class '"
                        + startClass + "', which this model no longer has");
            }
            qids = loadedQids(loadedInstances, startClass);
        }
        start = qids.stream()
                .filter(WikidataIds::isQid).distinct()
                .map(EntityRef::wikidata).toList();
        if (start.isEmpty()) {
            throw new IllegalArgumentException(
                    selectionName.isBlank()
                            ? "No loaded " + configuration.startNode().qidSourceClass()
                                    + " instance has a Wikidata source QID"
                            : "Population selection '" + selectionName + "' has no instance QIDs");
        }
        Map<Integer, Set<EntityRef>> admissions = new LinkedHashMap<>();
        for (int index = 0; index < configuration.nextNodes().size(); index++) {
            String name = configuration.nextNodes().get(index).admissionPopulationSelection();
            if (name.isBlank()) continue;
            var selected = model.findSelection(name);
            if (!(selected instanceof PopulationSelection population)) {
                throw new IllegalArgumentException("Graph node " + (index + 1)
                        + " admits only population selection '" + name
                        + "', which this model no longer has");
            }
            admissions.put(index + 1, population.instanceQids().stream()
                    .filter(WikidataIds::isQid).map(EntityRef::wikidata)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet()));
        }
        admissionPopulations = Map.copyOf(admissions);
    }

    public static List<String> loadedQids(Collection<? extends objectview.Viewable> instances,
            String className) {
        if (instances == null) return List.of();
        return instances.stream()
                .filter(instance -> instance.directClassNames().contains(className))
                .map(domain.provenance.SourceIdentities::wikidataQid)
                .filter(WikidataIds::isQid).distinct().toList();
    }

    @Override public String purpose() { return "Run configured graph discovery"; }
    @Override public String queryType() { return "Graph"; }
    @Override public String skeleton() {
        return "configured start QIDs -> graph waves -> evidence conditions";
    }
    @Override public String description() {
        return "Runs the saved graph without changing class populations or generation.";
    }
    @Override public Map<String, String> parameters() {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("startClass", startClass);
        parameters.put("populationSelection", configuration.startNode().populationSelection());
        parameters.put("startQids", String.valueOf(start.size()));
        parameters.put("nodes", String.valueOf(configuration.nextNodes().size()));
        var scope = configuration.hierarchyScope();
        if (scope != null) {
            parameters.put("populationAncestors", scope.roots().stream().map(EntityRef::id).toList().toString());
            parameters.put("limitNodes", scope.limits().stream().map(EntityRef::id).toList().toString());
            if (scope.limitField() != null) parameters.put("limitProperty", scope.limitField().property().relationId());
            parameters.put("depthBeyondLimits", scope.depth() < 0 ? "Unlimited" : String.valueOf(scope.depth()));
        }
        for (int index = 0; index < configuration.nextNodes().size(); index++) {
            var node = configuration.nextNodes().get(index);
            String prefix = "node" + (index + 1);
            var match = node.matchExpansion();
            if (match != null) {
                if (!match.entities().isEmpty()) {
                    parameters.put(prefix + "MatchQids", match.entities().stream().map(EntityRef::id).toList().toString());
                }
                parameters.put(prefix + "StepsAfterMatch", match.stepsLabel());
                parameters.put(prefix + "Keep", match.keepLabel());
            }
            if (node.repeatStop() != null) {
                var stop = node.repeatStop();
                parameters.put(prefix + (match == null ? "StopWhen" : "MatchWhen"), stop.relation().relationId()
                        + " " + stop.direction() + " reaches " + stop.entity().id());
                if (!node.repeatValueOrder().isEmpty()) {
                    parameters.put(prefix + "OrderedValues",
                            node.repeatValueOrder().stream().map(EntityRef::id).toList().toString());
                }
                if (node.levelCutoff() != null) {
                    parameters.put(prefix + "Cutoff", node.levelCutoff().includeBeyondCutoff()
                            ? "Keep the first listed level at or beyond the cutoff" : "Exclude levels beyond the cutoff");
                    parameters.put(prefix + "UnlistedLevels", node.levelCutoff().passUnlistedLevels()
                            ? "Continue through missing or unlisted levels" : "Exclude missing or unlisted levels");
                }
            }
            if (!node.admissionPopulationSelection().isBlank()) {
                Set<EntityRef> admitted = admissionPopulations.get(index + 1);
                parameters.put("node" + (index + 1) + "AdmitAndExpand",
                        node.admissionPopulationSelection()
                        + " (" + (admitted == null ? 0 : admitted.size()) + " QIDs)");
            }
        }
        return Map.copyOf(parameters);
    }

    @Override public Result execute(QueryContext context) throws Exception {
        return context.step(purpose(), queryType(), skeleton(), parameters(), step -> {
            var access = WikidataAccess.of(context);
            var api = access.api();
            if (api == null) throw new IllegalStateException(
                    "No Wikidata action API is configured for graph discovery");
            api.cancellation(context.cancellation());
            var log = StepGenerationLog.of(context, step);
            try (WikidataAccess.RequestLogs ignored =
                         WikidataAccess.logRequests(context, log)) {
                var acquisition = new WikidataGraphAdjacencyAcquisition(api,
                        access.sparql(Datasource.WIKIDATA), log, context.cancellation());
                GraphStoreProvider provider = context.optional(GraphStoreProvider.class);
                try (LocalGraphStore store = provider == null
                        ? new InMemoryGraphStore() : provider.open()) {
                    GraphDiscoveryExecutor.Result graph = GraphDiscoveryExecutor.execute(
                            store, configuration, start, acquisition, admissionPopulations);
                    if (store instanceof PersistentGraphStore persistent) {
                        PersistentGraphStore.Statistics cache = persistent.statistics();
                        log.message("Downloaded graph facts: reused "
                                + cache.reusedAnswers() + " cached adjacency answer(s); saved "
                                + cache.savedAnswers() + " new answer(s)."
                                + (cache.discardedJournals() == 0 ? ""
                                : " Dropped the unusable tail of "
                                        + cache.discardedJournals()
                                        + " cached journal(s); that adjacency was"
                                        + " downloaded again.")
                                + "\n");
                    }
                    return result(graph, api, log, step);
                }
            }
        });
    }

    private Result result(
            GraphDiscoveryExecutor.Result graph,
            wikidata.api.WikidataApiClient api,
            domain.runtime.GenerationLog log,
            work.LogStep step) throws Exception {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        if (labelStart) graph.start().forEach(entity -> ids.add(entity.id()));
        if (!labelStart) graph.nodes().forEach(node -> node.accepted()
                .forEach(entity -> ids.add(entity.id())));
        graph.nodes().forEach(node -> node.reached()
                .forEach(entity -> ids.add(entity.id())));
        List<String> labelled = ids.stream().limit(LABEL_LIMIT).toList();
        Map<String, String> labels = labelled.isEmpty() ? Map.of()
                : new WikidataEntityLabelResolver(api).resolve(labelled,
                        WikidataEntityLabelResolver.Execution.SEQUENTIAL,
                        log.batchSink()).labels();
        int accepted = graph.nodes().stream()
                .mapToInt(node -> node.accepted().size()).sum();
        int review = graph.nodes().stream()
                .mapToInt(node -> node.review().size()).sum();
        long nodeCount = java.util.stream.Stream.concat(graph.start().stream(),
                graph.nodes().stream().flatMap(node -> node.reached().stream())).distinct().count();
        step.summary(nodeCount + " distinct node(s); " + accepted
                + " accepted, " + review + " review"
                + (graph.unreadEntities().isEmpty() ? "" : ", " + graph.unreadEntities().size()
                        + " with unread relationships"));
        return new Result(graph, new LinkedHashMap<>(labels), labelled.size());
    }

    @Override public int rowCount(Result result) {
        if (result == null || result.graph() == null) return 0;
        return result.graph().nodes().stream()
                .mapToInt(node -> node.reached().size()).sum();
    }
    @Override public String summary(Result result) {
        return rowCount(result) + " reached graph node(s)";
    }
}
