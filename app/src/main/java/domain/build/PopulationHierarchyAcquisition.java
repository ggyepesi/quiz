package domain.build;

import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.datasource.EntityRef;
import domain.datasource.graph.execution.GraphAdjacencyAcquirer;
import domain.datasource.graph.execution.GraphDiscoveryExecutor;
import domain.datasource.graph.store.GraphStoreProvider;
import domain.datasource.graph.store.InMemoryGraphStore;
import domain.datasource.graph.store.LocalGraphStore;
import domain.runtime.GenerationLog;
import domain.runtime.RankedLookupRecovery;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;
import domain.runtime.WikidataObjectRegistry;
import wikidata.WikidataSparqlClient;
import wikidata.api.FactDemandPlan;
import wikidata.api.WikidataApiClient;
import wikidata.explore.query.logical.ConfiguredGraphDiscoveryQuery;
import work.CancellationToken;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Applies the scope declared on a population to its generated members. */
public final class PopulationHierarchyAcquisition {
    private PopulationHierarchyAcquisition() { }

    public record Result(String summary, boolean complete, Map<String, Set<String>> members,
            Map<String, Set<String>> ancestors) {
        public Result {
            members = Map.copyOf(members);
            ancestors = Map.copyOf(ancestors);
        }

        /** A later semantic pass can stamp a referent. It cannot change an applied scope. */
        public void preserveMembership(List<WikidataDynamicObject> pool) {
            members.forEach((name, ids) -> GenerationRuns.narrowedTo(pool, name, ids));
        }
    }

    static List<GeneratedClassModel> configured(GeneratedProjectModel model) {
        return model.classes().stream()
                .filter(clazz -> !clazz.isImported() && clazz.populationHierarchy() != null).toList();
    }

    public static boolean hasScopes(GeneratedProjectModel model) {
        return !configured(model).isEmpty();
    }

    public record LoadedAncestors(int count, boolean complete) { }

    /** Load only the chosen ancestor identities, using the ordinary class extractor and fields. */
    public static LoadedAncestors loadAncestors(PipelineContext context, Result scope,
            List<WikidataDynamicObject> pool, WikidataSparqlClient sparql, FactDemandPlan factDemand,
            GenerationQualityTracker quality) throws Exception {
        return loadAncestors(context, scope, pool, sparql, factDemand, quality, null);
    }

    public static LoadedAncestors loadAncestors(PipelineContext context, Result scope,
            List<WikidataDynamicObject> pool, WikidataSparqlClient sparql, FactDemandPlan factDemand,
            GenerationQualityTracker quality, RankedLookupRecovery.Step recovery) throws Exception {
        if (!scope.complete() || scope.ancestors().isEmpty()) return new LoadedAncestors(0, scope.complete());
        var model = context.run().request().model();
        var pipeline = new GenerationPipeline();
        var shared = new WikidataObjectRegistry();
        var present = Collections.newSetFromMap(new IdentityHashMap<WikidataDynamicObject, Boolean>());
        present.addAll(pool);
        WikidataObjectGraph.reachable(pool).stream().filter(object -> !object.isPart() && !object.isValueObject())
                .forEach(shared::adoptIfAbsent);
        int count = 0;
        boolean complete = true;
        for (String name : scope.ancestors().keySet().stream().sorted().toList()) {
            var existing = Set.copyOf(ConfiguredGraphDiscoveryQuery.loadedQids(pool, name));
            var missing = scope.ancestors().get(name).stream().filter(id -> !existing.contains(id)).sorted().toList();
            if (missing.isEmpty()) continue;
            var target = model.findClass(name);
            var rule = PopulationSourceExecution.applyExact(pipeline.plan(model.copyWithRoot(target)), missing);
            var existingTypes = new IdentityHashMap<WikidataDynamicObject, String>();
            for (String id : missing) {
                var existingObject = shared.get(id);
                if (existingObject != null && existingObject.hasTypeStamp()) {
                    existingTypes.put(existingObject, existingObject.typeName());
                }
            }
            context.log().message("Load " + missing.size() + " selected ancestors as " + name + " instances.\n");
            var fetched = pipeline.extractResult(sparql, rule, target.generationDepth(), context.log(),
                    shared, context.cancellation(), context.entityApi(), factDemand.forClass(name), recovery);
            // Ancestor loading adds a role to an already generated instance.
            existingTypes.forEach(WikidataDynamicObject::type);
            var supplied = Set.copyOf(ConfiguredGraphDiscoveryQuery.loadedQids(fetched.objects(), name));
            var unread = missing.stream().filter(id -> !supplied.contains(id)).toList();
            if (fetched.childQueryFailures() > 0) {
                quality.failed("hierarchy-ancestor-fields:" + target.declarationId(),
                        "Could not finish loading fields for the selected " + name + " ancestors");
                complete = false;
            }
            if (!unread.isEmpty()) {
                quality.failed("hierarchy-ancestors:" + target.declarationId(),
                        "Could not load all selected " + name + " ancestors", unread);
                complete = false;
            }
            fetched.objects().stream().filter(present::add).forEach(pool::add);
            count += missing.size() - unread.size();
        }
        return new LoadedAncestors(count, complete);
    }

    /** Local replay keeps the last generated scope decision, including after kind stamping. */
    static void preserveMembership(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            List<WikidataDynamicObject> previous) {
        for (var clazz : configured(model)) {
            String name = clazz.className();
            var accepted = Set.copyOf(ConfiguredGraphDiscoveryQuery.loadedQids(previous, name));
            GenerationRuns.narrowedTo(pool, name, accepted);
        }
    }

    public static Result apply(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            GraphStoreProvider stores, WikidataApiClient api, WikidataSparqlClient sparql,
            GenerationQualityTracker quality, GenerationLog log, CancellationToken token) throws Exception {
        var scopes = configured(model);
        if (scopes.isEmpty()) return new Result("", true, Map.of(), Map.of());
        var acquirer = new WikidataGraphAdjacencyAcquisition(api, sparql, log, token);
        try (LocalGraphStore store = stores == null ? new InMemoryGraphStore() : stores.open()) {
            return apply(model, pool, store, acquirer, quality, log == null ? GenerationLog.NOOP : log);
        }
    }

    static Result apply(GeneratedProjectModel model, List<WikidataDynamicObject> pool, LocalGraphStore store,
            GraphAdjacencyAcquirer acquirer, GenerationQualityTracker quality, GenerationLog log) throws Exception {
        var summaries = new ArrayList<String>();
        var members = new LinkedHashMap<String, Set<String>>();
        var ancestors = new LinkedHashMap<String, Set<String>>();
        boolean complete = true;
        for (var clazz : configured(model)) {
            String name = clazz.className();
            var candidates = ConfiguredGraphDiscoveryQuery.loadedQids(pool, name).stream()
                    .map(EntityRef::wikidata).toList();
            var scope = clazz.populationHierarchy();
            var configuration = scope.configurationFor(model, clazz);
            var result = GraphDiscoveryExecutor.execute(store, configuration, candidates, acquirer);
            String summary;
            if (result.unreadEntities().isEmpty()) {
                var accepted = result.nodes().getFirst().accepted().stream().map(EntityRef::id)
                        .collect(Collectors.toUnmodifiableSet());
                members.put(name, accepted);
                var narrowed = GenerationRuns.narrowedTo(pool, name, accepted);
                if (scope.populateAncestors()) {
                    var target = model.findClassById(scope.parentClassId()).className();
                    var ids = ancestors.computeIfAbsent(target, ignored -> new LinkedHashSet<>());
                    result.hierarchyAncestors().stream().map(EntityRef::id).forEach(ids::add);
                }
                summary = "Kept " + narrowed.kept().size() + " of " + candidates.size() + " " + name
                        + " candidates within the hierarchy scope";
            } else {
                complete = false;
                summary = "Could not finish the hierarchy scope for " + name
                        + " because some Wikidata relationships were unread";
                quality.failed("hierarchy-scope:" + clazz.declarationId(), summary,
                        result.unreadEntities().stream().map(EntityRef::id).toList());
            }
            log.message(summary + ".\n");
            summaries.add(summary);
        }
        ancestors.replaceAll((ignored, ids) -> Set.copyOf(ids));
        return new Result(String.join(". ", summaries), complete, members, ancestors);
    }
}
