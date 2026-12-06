package domain.config;

import domain.build.GenerationPipeline;
import domain.build.GraphDiscoveryResultStore;
import domain.build.GraphResults;
import domain.build.ProjectBuild;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.execution.GraphAdjacencyAcquirer;
import domain.datasource.graph.execution.GraphDiscoveryExecutor;
import domain.datasource.graph.store.GraphAdjacencyCoverage;
import domain.datasource.graph.store.GraphAdjacencyDemand;
import domain.datasource.graph.store.GraphEdge;
import domain.datasource.graph.store.InMemoryGraphStore;
import dataset.DomainStorage;
import domain.runtime.WikidataDynamicObject;
import wikidata.api.WikidataApiClient;
import wikidata.query.core.WikidataAccess;
import wikidata.WikidataSparqlClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import wikidata.explore.query.logical.ConfiguredGraphDiscoveryQuery;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreesHierarchyScopeTest {
    private static final File DATA = new File("../data/wikidata");
    private static final String ANCESTORS = "AncestorTaxonDiscovery";
    private static final String FILTER = "TaxonDescendantDiscovery";
    private static final GraphRelation PARENT = new GraphRelation("wikidata", "P171");
    private static final GraphRelation RANK = new GraphRelation("wikidata", "P105");
    private static final EntityRef ROOT = q("Q27133");
    private static final EntityRef SPECIES_RANK = q("Q7432");
    private static final EntityRef SUBSPECIES_RANK = q("Q68947");
    private static final EntityRef GENUS = q("Q101");
    private static final EntityRef SPECIES = q("Q102");
    private static final EntityRef SUBSPECIES = q("Q103");
    private static final EntityRef SECOND_STEP = q("Q104");
    private static final EntityRef THIRD_STEP = q("Q105");
    private static final EntityRef OUTSIDE = q("Q106");
    private static final EntityRef ANOTHER_BRANCH = q("Q107");
    private static final EntityRef ABOVE_ROOT = q("Q108");
    private static final EntityRef NON_CANDIDATE = q("Q109");
    private static final List<EntityRef> CANDIDATES = List.of(
            GENUS, SPECIES, SUBSPECIES, SECOND_STEP, THIRD_STEP, OUTSIDE, ANOTHER_BRANCH);
    private static final List<GraphEdge> FACTS = List.of(
            parent(GENUS, ROOT), parent(ROOT, ABOVE_ROOT), parent(SPECIES, GENUS),
            parent(SUBSPECIES, SPECIES), parent(SECOND_STEP, SUBSPECIES), parent(THIRD_STEP, SECOND_STEP),
            parent(OUTSIDE, ABOVE_ROOT), parent(ANOTHER_BRANCH, GENUS),
            parent(SECOND_STEP, THIRD_STEP), parent(NON_CANDIDATE, SPECIES),
            rank(SPECIES, SPECIES_RANK), rank(SUBSPECIES, SUBSPECIES_RANK), rank(OUTSIDE, SPECIES_RANK));

    @Test
    @Timeout(10)
    void theShippedRuleReadsCandidatePathsAndSuppliesOnlyInScopeMembership(@TempDir File directory)
            throws Exception {
        var model = load();
        var validation = GeneratedProjectModelValidator.validate(model);
        assertTrue(validation.valid(), validation.format());
        var plan = ProjectBuild.plan(model, DomainStorage.in(directory));
        assertEquals(7, plan.size());
        assertTrue(plan.stream().allMatch(ProjectBuild.Step::runs), plan.toString());
        assertEquals(List.of("Q10884"), model.rootClass().membership().qids());
        assertEquals(BuildOperation.Kind.LOAD_GRAPH_ADDITIONS, model.buildOperations().get(3).kind());
        assertEquals("P279", model.rootClass().membership().relationPid());
        assertTrue(model.rootClass().membership().includeDescendants());
        assertEquals(List.of(ROOT.id()), model.rootClass().populationAncestorQids());
        assertEquals(SubclassCondition.Kind.NONE, model.rootClass().subclassCondition().kind());
        var treePopulation = new GenerationPipeline().plan(model);
        assertEquals("Q10884", treePopulation.sourceQid());
        assertTrue(treePopulation.additionalSourceQids().isEmpty());

        var ancestors = configuration(model, ANCESTORS);
        var filter = configuration(model, FILTER);
        assertEquals(ancestors.hierarchyScope(), filter.hierarchyScope());
        assertEquals(List.of(ROOT), filter.hierarchyScope().roots());
        assertEquals(List.of(SPECIES_RANK), filter.hierarchyScope().limits());
        assertEquals(2, filter.hierarchyScope().depth());
        assertEquals(PARENT, filter.nextNodes().getFirst().property());
        assertEquals(RANK, filter.hierarchyScope().limitField().property());
        assertEquals(PopulationOperation.NARROW, filter.nextNodes().getFirst().populationOperation());
        assertEquals(PopulationOperation.ADD, ancestors.nextNodes().getFirst().populationOperation());

        var requests = new ArrayList<EntityRef>();
        try (var store = new InMemoryGraphStore()) {
            var acquirer = fixture(requests, null);
            var paths = GraphDiscoveryExecutor.execute(store, ancestors, CANDIDATES, acquirer);
            var artifact = GraphDiscoveryResultStore.artifact(model.name(), ANCESTORS,
                    new ConfiguredGraphDiscoveryQuery.Result(paths, Map.of(), 0));
            var additions = GraphResults.pendingPopulationAcquisitions(
                    model, List.of(GraphDiscoveryResultStore.applied(artifact)), List.of());
            assertEquals(Set.of("Taxon"), additions.keySet());
            // The additional parent of the second step is retained because it too leads to the root.
            assertEquals(Set.of(ROOT.id(), GENUS.id(), SPECIES.id(), SUBSPECIES.id(), SECOND_STEP.id(),
                    THIRD_STEP.id()), Set.copyOf(additions.get("Taxon")));
            var accepted = GraphDiscoveryExecutor.execute(store, filter, CANDIDATES,
                    (local, demand) -> { throw new AssertionError("The ancestry and rank facts are already loaded"); });
            assertEquals(List.of(SPECIES, SUBSPECIES, SECOND_STEP), accepted.nodes().getFirst().accepted());
            var narrowed = GraphDiscoveryResultStore.artifact(model.name(), FILTER,
                    new ConfiguredGraphDiscoveryQuery.Result(accepted, Map.of(), 0));
            assertEquals(Set.of(SPECIES.id(), SUBSPECIES.id(), SECOND_STEP.id()), narrowed.acceptedIdentities());
            assertFalse(requests.contains(ROOT), "Do not follow the root's parent");
            assertFalse(requests.contains(NON_CANDIDATE), "Do not enumerate descendant branches");
        }
    }

    @Test
    void multipleLimitsExplicitNodesUnlimitedDepthAndReopenShareOneConfiguration(@TempDir File directory)
            throws Exception {
        var model = load();
        var owner = model.findClass(ANCESTORS);
        var filter = model.findClass(FILTER);
        var local = model.importedGraphInputs(owner.declarationId());
        var initial = GraphResults.configurationSignature(model, filter);
        var scope = local.hierarchy();
        model.bindImportedGraphInputs(local.withHierarchy(new HierarchyGraphInputs(scope.parentClassId(),
                scope.parentField(), scope.limitField(), List.of(SPECIES_RANK, SUBSPECIES_RANK), 0)));
        assertNotEquals(initial, GraphResults.configurationSignature(model, filter));
        assertEquals(List.of(SPECIES, SUBSPECIES), accepted(model));
        model.bindImportedGraphInputs(local.withHierarchy(new HierarchyGraphInputs(scope.parentClassId(),
                scope.parentField(), "", List.of(SUBSPECIES, ANOTHER_BRANCH), -1)));
        assertEquals(List.of(SUBSPECIES, SECOND_STEP, THIRD_STEP, ANOTHER_BRANCH), accepted(model));
        var file = new File(directory, "trees.model.json");
        var store = new GeneratedProjectModelStore();
        store.save(model, file);
        var raw = store.loadRaw(file);
        assertNull(raw.findClass(ANCESTORS));
        assertNull(raw.importedGraphInputs(filter.declarationId()).hierarchy());
        assertTrue(model.renameClass("Tree", "WoodyPlant"));
        assertEquals("WoodyPlant", configuration(model, FILTER).nextNodes().getFirst().populationClass());
        var reopened = ModelImportResolver.resolve(raw, name ->
                store.loadRaw(new File(DATA, "taxonomy/taxonomy.model.json")));
        assertEquals(configuration(model, FILTER).hierarchyScope(), configuration(reopened, FILTER).hierarchyScope());
        assertEquals(List.of(SUBSPECIES, SECOND_STEP, THIRD_STEP, ANOTHER_BRANCH), accepted(reopened));
    }

    @Test
    void bothPassesReadTheCurrentPopulationAncestorsAndSavingKeepsThatSetting(@TempDir File directory)
            throws Exception {
        var model = load();
        var filter = model.findClass(FILTER);
        var initial = GraphResults.configurationSignature(model, filter);
        var scopes = List.of(ROOT, ABOVE_ROOT);
        model.findClass("Tree").populationAncestorQids(scopes.stream().map(EntityRef::id).toList());
        assertEquals(scopes, configuration(model, ANCESTORS).hierarchyScope().roots());
        assertEquals(scopes, configuration(model, FILTER).hierarchyScope().roots());
        assertNotEquals(initial, GraphResults.configurationSignature(model, filter));
        assertTrue(accepted(model).contains(OUTSIDE), "Changing the population admits the other branch");

        var file = new File(directory, "trees.model.json");
        var store = new GeneratedProjectModelStore();
        store.save(model, file);
        var raw = store.loadRaw(file);
        var reopened = ModelImportResolver.resolve(raw, name ->
                store.loadRaw(new File(DATA, "taxonomy/taxonomy.model.json")));
        assertEquals(scopes.stream().map(EntityRef::id).toList(), reopened.findClass("Tree").populationAncestorQids());
        assertEquals(scopes, configuration(reopened, ANCESTORS).hierarchyScope().roots());
        assertEquals(scopes, configuration(reopened, FILTER).hierarchyScope().roots());
        assertFalse(Files.readString(file.toPath()).contains("\"roots\""));

        reopened.findClass("Tree").populationAncestorQids(List.of());
        var validation = GeneratedProjectModelValidator.validate(reopened);
        assertFalse(validation.valid());
        assertTrue(validation.format().contains("Set at least one valid ancestor QID in Tree's population."));
    }

    @Test
    void bothGraphStepsUseTheCurrentFieldDeclarations() throws Exception {
        var model = load();
        var filter = model.findClass(FILTER);
        var signature = GraphResults.configurationSignature(model, filter);
        var shared = model.findClass("Taxon");
        shared.fields().stream().filter(field -> "taxonomicRanks".equals(field.name()))
                .findFirst().orElseThrow().mapping().propertyPid("P123");
        shared.fields().stream().filter(field -> "parentTaxa".equals(field.name()))
                .findFirst().orElseThrow().mapping().propertyPid("P456");
        assertNotEquals(signature, GraphResults.configurationSignature(model, filter));
        for (String stage : List.of(ANCESTORS, FILTER)) {
            var graph = configuration(model, stage);
            assertEquals("P456", graph.nextNodes().getFirst().property().relationId());
            assertEquals("P123", graph.hierarchyScope().limitField().property().relationId());
        }
    }

    @Test
    void anUnreadParentOrLimitingFieldMakesTheResultIncomplete() throws Exception {
        var model = load();
        var config = configuration(model, FILTER);
        for (var relation : List.of(PARENT, RANK)) {
            try (var store = new InMemoryGraphStore()) {
                var result = GraphDiscoveryExecutor.execute(store, config, CANDIDATES,
                        fixture(new ArrayList<>(), relation));
                assertTrue(result.unreadEntities().contains(SPECIES));
                assertTrue(new ConfiguredGraphDiscoveryQuery.Result(result, Map.of(), 0)
                        .incompletePopulationMessage().contains(SPECIES.id()));
            }
        }
    }

    @Test
    void buildFiltersGeneratedMembershipsAndShowsAcceptedTreesThatWereRenderedAsTaxa(
            @TempDir File directory) throws Exception {
        var model = load();
        var storage = DomainStorage.in(directory);
        var plan = model.buildOperations();
        // Supply all ancestor records up front so the real Build can apply the
        // ancestor result without another Generate. Applying it makes Taxon the
        // concrete view of the species, while the pool still has its Tree membership.
        model.buildOperations(List.of(plan.get(1), plan.get(2), plan.get(4), plan.get(5), plan.get(6)));
        var objects = new ArrayList<WikidataDynamicObject>();
        CANDIDATES.forEach(candidate -> objects.add(typed(candidate, "Tree")));
        objects.add(typed(ROOT, "Taxon"));
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(objects, List.of(), null, model.copy()), null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        var bytes = Files.readString(snapshot.toPath());

        try (var sparql = new WikidataSparqlClient("hierarchy-test", 1)) {
            var incomplete = ProjectBuild.run(model, storage,
                    WikidataAccess.of(sparql, api(true)).bind(), null);
            assertEquals(ProjectBuild.State.INCOMPLETE, incomplete.outcome(), incomplete.toString());
            assertEquals(BuildOperation.Kind.RUN_GRAPH_CONSTRAINT, incomplete.steps().get(2).planned().operation().kind());
            assertEquals(FILTER, incomplete.steps().get(2).planned().operation().target(model).className());
            assertTrue(incomplete.steps().get(2).detail().contains(SPECIES.id()));
            assertEquals(bytes, Files.readString(snapshot.toPath()));
            assertFalse(GraphDiscoveryResultStore.destination(storage, model.name(), FILTER).exists());

            var success = ProjectBuild.run(model, storage, WikidataAccess.of(sparql, api(false)).bind(), null);
            assertEquals(ProjectBuild.State.CURRENT, success.outcome(), success.toString());
        }
        var saved = ProjectLoad.read(snapshot).objects();
        assertEquals(Set.of(SPECIES.id(), SUBSPECIES.id(), SECOND_STEP.id()), saved.stream()
                .filter(object -> object.directClassNames().contains("Tree"))
                .map(WikidataDynamicObject::getIdentifier).collect(Collectors.toSet()));
        var species = saved.stream().filter(object -> SPECIES.id().equals(object.getIdentifier())).findFirst().orElseThrow();
        assertEquals("Tree", species.typeName());
        assertTrue(model.isSameOrSubclass(species.typeName(), "Taxon"));
        var genus = saved.stream().filter(object -> GENUS.id().equals(object.getIdentifier())).findFirst().orElseThrow();
        assertEquals(Set.of("Taxon"), genus.directClassNames());
        assertTrue(saved.stream().anyMatch(object ->
                ROOT.id().equals(object.getIdentifier()) && object.directClassNames().contains("Taxon")));
        var rendered = ProjectLoad.load(model, storage, snapshot, null).run();
        try (var runtime = rendered.runtime()) {
            assertEquals(Set.of(SPECIES.id(), SUBSPECIES.id(), SECOND_STEP.id()),
                    Set.copyOf(ConfiguredGraphDiscoveryQuery.loadedQids(rendered.instances(), "Tree")));
        }
    }

    private static WikidataApiClient api(boolean failSpeciesRank) {
        return new WikidataApiClient("hierarchy-test") {
            private int speciesRankReads;

            @Override
            public PartialStatements getStatementsByPropertyPartial(List<String> qids,
                    List<String> properties, BatchLog log, StatementBatchCommitter committer) throws Exception {
                boolean readingSpeciesRank = properties.contains(RANK.relationId()) && qids.contains(SPECIES.id());
                if (readingSpeciesRank) speciesRankReads++;
                boolean incomplete = failSpeciesRank && readingSpeciesRank && speciesRankReads == 2;
                var answered = qids.stream().filter(qid -> !incomplete || !qid.equals(SPECIES.id())).toList();
                var statements = new LinkedHashMap<String, Map<String, List<ApiStatement>>>();
                for (String property : properties) {
                    var claims = new LinkedHashMap<String, List<ApiStatement>>();
                    for (String id : answered) {
                        var values = FACTS.stream().filter(edge -> id.equals(edge.source().id())
                                && property.equals(edge.relation().relationId()))
                                .map(edge -> new ApiStatement("", ((EntityRef) edge.target()).id(), Map.of())).toList();
                        if (!values.isEmpty()) claims.put(id, values);
                    }
                    statements.put(property, claims);
                }
                committer.commit(answered, statements);
                return new PartialStatements(statements, incomplete ? 1 : 0,
                        incomplete ? List.of(SPECIES.id()) : List.of());
            }

            @Override
            public Map<String, ApiEntity> getEntities(List<String> qids, List<String> properties, BatchLog log) {
                return qids.stream().collect(Collectors.toMap(id -> id,
                        id -> new ApiEntity(id, "Taxon " + id, Map.of())));
            }
        };
    }

    private static WikidataDynamicObject typed(EntityRef entity, String type) {
        var object = new WikidataDynamicObject(entity.id(), "Taxon " + entity.id());
        object.type(type);
        return object;
    }

    private static List<EntityRef> accepted(GeneratedProjectModel model) throws Exception {
        try (var store = new InMemoryGraphStore()) {
            return GraphDiscoveryExecutor.execute(store, configuration(model, FILTER),
                    CANDIDATES, fixture(new ArrayList<>(), null)).nodes().getFirst().accepted();
        }
    }

    private static GraphAdjacencyAcquirer fixture(List<EntityRef> requests, GraphRelation unread) {
        return (store, demand) -> {
            assertEquals(GraphTraversalDirection.OUTGOING, demand.direction());
            if (PARENT.equals(demand.relation())) requests.addAll(demand.nodes());
            for (var entity : demand.nodes()) {
                boolean incomplete = entity.equals(SPECIES) && demand.relation().equals(unread);
                var edges = FACTS.stream().filter(edge -> edge.source().equals(entity)
                        && edge.relation().equals(demand.relation())).toList();
                store.commitAdjacency(new GraphAdjacencyDemand(
                                List.of(entity), demand.relation(), demand.direction()),
                        incomplete ? List.of() : edges,
                        incomplete ? GraphAdjacencyCoverage.UNAVAILABLE : GraphAdjacencyCoverage.COMPLETE);
            }
        };
    }

    private static GraphDiscoveryConfiguration configuration(GeneratedProjectModel model, String name) {
        return model.findClass(name).graphSource().configurationFor(model, name);
    }

    private static GeneratedProjectModel load() throws Exception {
        return new GeneratedProjectModelStore().load(new File(DATA, "trees/trees.model.json"));
    }

    private static EntityRef q(String id) { return EntityRef.wikidata(id); }
    private static GraphEdge parent(EntityRef child, EntityRef parent) { return new GraphEdge(child, PARENT, parent, ""); }
    private static GraphEdge rank(EntityRef item, EntityRef rank) { return new GraphEdge(item, RANK, rank, ""); }
}
