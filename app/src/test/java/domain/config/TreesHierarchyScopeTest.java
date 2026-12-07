package domain.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.build.CompiledPipelineRun;
import domain.build.FinalizeStep;
import domain.build.GenerationFactDemandPlan;
import domain.build.GenerationPipeline;
import domain.build.GenerationQualityTracker;
import domain.build.GraphCheckpoint;
import domain.build.PipelineContext;
import domain.build.PipelineExecutor;
import domain.build.PipelineRequest;
import domain.build.PipelineState;
import domain.build.PopulationHierarchyAcquisition;
import domain.build.ProjectBuild;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.build.SemanticConvergence;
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
import objectview.Viewable;
import objectview.field.FieldSet;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import wikidata.api.WikidataApiClient;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import wikidata.explore.query.logical.ConfiguredGraphDiscoveryQuery;
import work.CancellationToken;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreesHierarchyScopeTest {
    private static final File DATA = new File("../data/wikidata");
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
        assertEquals(List.of("Generate project", "Save project"), plan.stream().map(ProjectBuild.Step::description).toList());
        assertTrue(plan.stream().allMatch(ProjectBuild.Step::runs), plan.toString());
        assertEquals(List.of("Q10884"), model.rootClass().membership().qids());
        assertTrue(model.importedGraphInputs().isEmpty());
        assertTrue(model.graphClasses().isEmpty());
        assertTrue(model.rootClass().populationHierarchy().populateAncestors());
        assertEquals("P279", model.rootClass().membership().relationPid());
        assertTrue(model.rootClass().membership().includeDescendants());
        assertEquals(List.of(ROOT.id()), model.rootClass().populationAncestorQids());
        assertEquals(SubclassCondition.Kind.NONE, model.rootClass().subclassCondition().kind());
        var treePopulation = new GenerationPipeline().plan(model);
        assertEquals("Q10884", treePopulation.sourceQid());
        assertTrue(treePopulation.additionalSourceQids().isEmpty());

        var filter = configuration(model);
        assertEquals(List.of(ROOT), filter.hierarchyScope().roots());
        assertEquals(List.of(SPECIES_RANK), filter.hierarchyScope().limits());
        assertEquals(2, filter.hierarchyScope().depth());
        assertEquals(PARENT, filter.nextNodes().getFirst().property());
        assertEquals(RANK, filter.hierarchyScope().limitField().property());
        assertEquals(PopulationOperation.NARROW, filter.nextNodes().getFirst().populationOperation());
        var requests = new ArrayList<EntityRef>();
        try (var store = new InMemoryGraphStore()) {
            var accepted = GraphDiscoveryExecutor.execute(store, filter, CANDIDATES, fixture(requests, null));
            assertEquals(List.of(SPECIES, SUBSPECIES, SECOND_STEP), accepted.nodes().getFirst().accepted());
            // The alternate parent of the second step is retained because it too leads to the root.
            assertEquals(Set.of(ROOT, GENUS, SPECIES, SUBSPECIES, SECOND_STEP, THIRD_STEP),
                    Set.copyOf(accepted.hierarchyAncestors()));
            assertFalse(requests.contains(ROOT), "Do not follow the root's parent");
            assertFalse(requests.contains(NON_CANDIDATE), "Do not enumerate descendant branches");
        }
    }

    @Test
    void multipleLimitsExplicitNodesUnlimitedDepthAndReopenShareOneConfiguration(@TempDir File directory)
            throws Exception {
        var model = load();
        var scope = model.rootClass().populationHierarchy();
        model.rootClass().populationHierarchy(new HierarchyGraphInputs(scope.parentClassId(),
                scope.parentField(), scope.limitField(), List.of(SPECIES_RANK, SUBSPECIES_RANK), 0,
                List.of(), List.of(), true));
        assertEquals(List.of(SPECIES, SUBSPECIES), accepted(model));
        model.rootClass().populationHierarchy(new HierarchyGraphInputs(scope.parentClassId(),
                scope.parentField(), "", List.of(SUBSPECIES, ANOTHER_BRANCH), -1,
                List.of(), List.of(), true));
        var file = new File(directory, "trees.model.json");
        var store = new GeneratedProjectModelStore();
        store.save(model, file);
        var raw = store.loadRaw(file);
        assertNull(raw.findClass("Taxon"));
        assertTrue(raw.importedGraphInputs().isEmpty());
        assertTrue(model.renameClass("Tree", "WoodyPlant"));
        assertEquals("WoodyPlant", configuration(model).nextNodes().getFirst().populationClass());
        var reopened = ModelImportResolver.resolve(raw, name ->
                store.loadRaw(new File(DATA, "taxonomy/taxonomy.model.json")));
        assertEquals(configuration(model).hierarchyScope(), configuration(reopened).hierarchyScope());
        assertEquals(List.of(SUBSPECIES, SECOND_STEP, THIRD_STEP, ANOTHER_BRANCH), accepted(reopened));
    }

    @Test
    void theScopeReadsTheCurrentPopulationAncestorsAndSavingKeepsThatSetting(@TempDir File directory)
            throws Exception {
        var model = load();
        var scopes = List.of(ROOT, ABOVE_ROOT);
        model.findClass("Tree").populationAncestorQids(scopes.stream().map(EntityRef::id).toList());
        assertEquals(scopes, configuration(model).hierarchyScope().roots());
        assertTrue(accepted(model).contains(OUTSIDE), "Changing the population admits the other branch");

        var file = new File(directory, "trees.model.json");
        var store = new GeneratedProjectModelStore();
        store.save(model, file);
        var raw = store.loadRaw(file);
        var reopened = ModelImportResolver.resolve(raw, name ->
                store.loadRaw(new File(DATA, "taxonomy/taxonomy.model.json")));
        assertEquals(scopes.stream().map(EntityRef::id).toList(), reopened.findClass("Tree").populationAncestorQids());
        assertEquals(scopes, configuration(reopened).hierarchyScope().roots());
        assertFalse(Files.readString(file.toPath()).contains("\"roots\""));

        reopened.findClass("Tree").populationAncestorQids(List.of());
        var validation = GeneratedProjectModelValidator.validate(reopened);
        assertFalse(validation.valid());
        assertTrue(validation.format().contains("Set at least one valid ancestor QID in Tree's population."));
    }

    @Test
    void theScopeUsesTheCurrentFieldDeclarations() throws Exception {
        var model = load();
        var shared = model.findClass("Taxon");
        shared.fields().stream().filter(field -> "taxonomicRanks".equals(field.name()))
                .findFirst().orElseThrow().mapping().propertyPid("P123");
        shared.fields().stream().filter(field -> "parentTaxa".equals(field.name()))
                .findFirst().orElseThrow().mapping().propertyPid("P456");
        var graph = configuration(model);
        assertEquals("P456", graph.nextNodes().getFirst().property().relationId());
        assertEquals("P123", graph.hierarchyScope().limitField().property().relationId());
    }

    @Test
    void anUnreadParentOrLimitingFieldMakesTheResultIncomplete() throws Exception {
        var model = load();
        var config = configuration(model);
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
    void theScopeLoadsOnlyMissingAncestorsAndKeepsGeneratedTreeMembership() throws Exception {
        var model = load();
        var objects = new ArrayList<WikidataDynamicObject>();
        CANDIDATES.forEach(candidate -> objects.add(typed(candidate, "Tree")));
        var rooted = typed(ROOT, "Taxon");
        objects.add(rooted);
        objects.get(1).type("Taxon"); // Species is still a generated Tree.
        var quality = new GenerationQualityTracker();
        try (var store = new InMemoryGraphStore()) {
            var fixture = fixture(new ArrayList<>(), null);
            var known = FACTS.stream()
                    .flatMap(edge -> Stream.of(edge.source(), (EntityRef) edge.target())).distinct().toList();
            fixture.acquire(store, new GraphAdjacencyDemand(known, PARENT, GraphTraversalDirection.OUTGOING));
            fixture.acquire(store, new GraphAdjacencyDemand(known, RANK, GraphTraversalDirection.OUTGOING));
            var scope = PopulationHierarchyAcquisition.apply(model, objects,
                    () -> store, null, null, quality, GenerationLog.NOOP, null);
            assertTrue(scope.complete(), scope.summary());
            assertEquals(Set.of(SPECIES.id(), SUBSPECIES.id(), SECOND_STEP.id()), scope.members().get("Tree"));
            assertEquals(Set.of(ROOT.id(), GENUS.id(), SPECIES.id(), SUBSPECIES.id(),
                    SECOND_STEP.id(), THIRD_STEP.id()), scope.ancestors().get("Taxon"));
            var queried = new ArrayList<String>();
            var targets = List.of(GENUS, SUBSPECIES, SECOND_STEP, THIRD_STEP);
            try (var sparql = new WikidataSparqlClient("hierarchy-test", 1) {
                @Override public List<WikidataBinding> query(String query) {
                    queried.add(query);
                    assertFalse(query.contains("Q10884"), query);
                    return targets.stream().filter(entity -> query.contains("wd:" + entity.id()))
                            .map(entity -> new WikidataBinding(Map.of(
                                    "value", "http://www.wikidata.org/entity/" + entity.id(),
                                    "valueLabel", "Taxon " + entity.id())))
                            .toList();
                }
            }) {
                var compiled = CompiledPipelineRun.compile(PipelineRequest.generateDomain(model));
                var context = new PipelineContext(compiled, new WikidataApiClient("hierarchy-test") {
                    @Override
                    protected JsonNode getEntitiesBatchWithRetry(
                            List<String> qids, boolean withClaims, List<String> pids) {
                        var answer = new ObjectMapper().createObjectNode();
                        var entities = answer.putObject("entities");
                        for (String id : qids) entities.putObject(id).put("id", id).putObject("claims");
                        return answer;
                    }
                }, GenerationLog.NOOP, new CancellationToken());
                var loaded = PopulationHierarchyAcquisition.loadAncestors(context, scope, objects, sparql,
                        GenerationFactDemandPlan.compile(model), quality);
                assertEquals(4, loaded.count(), quality.quality().toString());
                assertTrue(loaded.complete());

                var unavailable = new PopulationHierarchyAcquisition.Result("", true, Map.of(),
                        Map.of("Taxon", Set.of(NON_CANDIDATE.id())));
                var failed = PopulationHierarchyAcquisition.loadAncestors(context, unavailable, objects, sparql,
                        GenerationFactDemandPlan.compile(model), quality);
                assertFalse(failed.complete());
                assertEquals(List.of(NON_CANDIDATE.id()), quality.quality().unavailableQids());
            }
            assertTrue(queried.stream().anyMatch(query -> query.contains("VALUES")));
            assertTrue(queried.stream().noneMatch(query -> query.contains("wd:" + ROOT.id())));
            assertTrue(queried.stream().noneMatch(query -> query.contains("wd:" + SPECIES.id())));
            assertEquals(Set.of(SPECIES.id(), SUBSPECIES.id(), SECOND_STEP.id()),
                    Set.copyOf(ConfiguredGraphDiscoveryQuery.loadedQids(objects, "Tree")));
            assertEquals(Set.of(ROOT.id(), GENUS.id(), SPECIES.id(), SUBSPECIES.id(),
                    SECOND_STEP.id(), THIRD_STEP.id()),
                    Set.copyOf(ConfiguredGraphDiscoveryQuery.loadedQids(objects, "Taxon")));
            var subspecies = objects.stream().filter(object -> SUBSPECIES.id().equals(object.qid()))
                    .findFirst().orElseThrow();
            assertEquals("Tree", subspecies.typeName());
            assertEquals(Set.of("Tree", "Taxon"), subspecies.directClassNames());
        }
    }

    @Test
    void fieldDerivedSynonymsSurviveAReplacementBuildSaveAndOfflineRemap(@TempDir File directory)
            throws Exception {
        var model = load();
        var storage = DomainStorage.in(directory);
        var previousSynonym = typed(q("Q201"), "TaxonSynonym");
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(typed(SPECIES, "Tree"), previousSynonym),
                        List.of(), null, model), null, List.of()), storage).write();

        var tree = typed(SPECIES, "Tree");
        tree.put("scientificName", "A tree");
        var ancestor = typed(GENUS, "Taxon");
        ancestor.put("scientificName", "Its genus");
        var formerCandidate = typed(OUTSIDE, "Tree");
        var synonym = new WikidataDynamicObject("Q202", "Alternate name");
        var ancestorSynonym = new WikidataDynamicObject("Q203", "Alternate genus");
        tree.put("synonyms", List.of(synonym));
        ancestor.put("synonyms", List.of(ancestorSynonym));
        var pool = new ArrayList<>(List.of(tree, ancestor, formerCandidate));
        var scope = new PopulationHierarchyAcquisition.Result("", true,
                Map.of("Tree", Set.of(SPECIES.id())), Map.of("Taxon", Set.of(GENUS.id())));
        scope.preserveMembership(pool);
        SemanticConvergence.apply(model, pool, null, null, List.of(), null);
        assertEquals(Set.of("TaxonSynonym"), synonym.directClassNames());
        assertFalse(pool.contains(synonym), "The relation value initially is only a field reference");

        var compiled = CompiledPipelineRun.compile(PipelineRequest.generateDomain(model));
        new PipelineExecutor().with(new FinalizeStep()).run(
                new PipelineContext(compiled, null, null, null),
                PipelineState.over(GraphCheckpoint.Stage.CONSTRUCTED_GRAPH, pool));
        var save = ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model), null, List.of()), storage);
        assertTrue(save.warnings().isEmpty(), save.warnings().toString());
        save.write();

        var snapshot = storage.snapshotFile(model.name());
        var saved = ProjectLoad.read(snapshot);
        assertEquals(Set.of("Q202", "Q203"), Set.copyOf(
                ConfiguredGraphDiscoveryQuery.loadedQids(saved.memberRoots(), "TaxonSynonym")));
        assertEquals(List.of(SPECIES.id()),
                ConfiguredGraphDiscoveryQuery.loadedQids(saved.memberRoots(), "Tree"));
        var savedTree = saved.memberRoots().stream().filter(member -> SPECIES.id().equals(member.qid()))
                .findFirst().orElseThrow();
        var savedSynonym = saved.memberRoots().stream().filter(member -> "Q202".equals(member.qid()))
                .findFirst().orElseThrow();
        assertSame(savedSynonym, ((List<?>) savedTree.get("synonyms")).getFirst());

        var reopened = ProjectLoad.load(model, storage, snapshot, null).run();
        try {
            var remapped = new GenerationPipeline().remap(reopened, model);
            try {
                assertEquals(Set.of("Q202", "Q203"), Set.copyOf(
                        ConfiguredGraphDiscoveryQuery.loadedQids(remapped.dynamicObjects(), "TaxonSynonym")));
                assertEquals(List.of(SPECIES.id()),
                        ConfiguredGraphDiscoveryQuery.loadedQids(remapped.dynamicObjects(), "Tree"));
                var synonymCard = remapped.instances().stream()
                        .filter(value -> "Q202".equals(value.getIdentifier())).findFirst().orElseThrow();
                var fields = FieldSet.of(synonymCard);
                var links = (List<?>) fields.read("synonymOf");
                assertEquals(List.of(SPECIES.id()), links.stream().map(Viewable.class::cast)
                        .map(Viewable::getIdentifier).toList());
                assertTrue(fields.has("englishName"));
                assertTrue(fields.has("hungarianName"));
            } finally {
                remapped.runtime().close();
            }
        } finally {
            reopened.runtime().close();
        }
    }

    /**
     * With an entry field the candidate is not itself a hierarchy node: its entry value is the
     * first node on the path. Loading ancestors used to start at that value's parents, so the
     * value itself (a position's jurisdiction) was never loaded while the rest of its path was.
     */
    @Test
    void anEntryValueIsLoadedAsAnAncestorAndTheCandidateIsNot() throws Exception {
        var entry = new GraphRelation("wikidata", "P1001");
        var holder = q("Q201");
        var outsider = q("Q202");
        var base = configuration(load());
        var scope = base.hierarchyScope();
        var filter = new GraphDiscoveryConfiguration(base.name(), base.startNode(), base.nextNodes(),
                new GraphDiscoveryConfiguration.HierarchyScope(scope.roots(), scope.limitField(),
                        scope.limits(), scope.depth(),
                        List.of(new GraphDiscoveryConfiguration.Edge(entry, GraphTraversalDirection.OUTGOING))));
        var facts = new ArrayList<>(FACTS);
        facts.add(new GraphEdge(holder, entry, SUBSPECIES, ""));
        facts.add(new GraphEdge(outsider, entry, OUTSIDE, ""));
        GraphAdjacencyAcquirer acquirer = (store, demand) -> {
            for (var entity : demand.nodes()) {
                store.commitAdjacency(new GraphAdjacencyDemand(List.of(entity), demand.relation(), demand.direction()),
                        facts.stream().filter(edge -> edge.source().equals(entity)
                                && edge.relation().equals(demand.relation())).toList(),
                        GraphAdjacencyCoverage.COMPLETE);
            }
        };
        try (var store = new InMemoryGraphStore()) {
            var result = GraphDiscoveryExecutor.execute(store, filter, List.of(holder, outsider), acquirer);
            assertEquals(List.of(holder), result.nodes().getFirst().accepted());
            assertEquals(Set.of(SUBSPECIES, SPECIES, GENUS, ROOT), Set.copyOf(result.hierarchyAncestors()));
        }
    }

    private static WikidataDynamicObject typed(EntityRef entity, String type) {
        var object = new WikidataDynamicObject(entity.id(), "Taxon " + entity.id());
        object.type(type);
        return object;
    }

    private static List<EntityRef> accepted(GeneratedProjectModel model) throws Exception {
        try (var store = new InMemoryGraphStore()) {
            return GraphDiscoveryExecutor.execute(store, configuration(model),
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

    private static GraphDiscoveryConfiguration configuration(GeneratedProjectModel model) {
        return model.rootClass().populationHierarchy().configurationFor(model, model.rootClass());
    }

    private static GeneratedProjectModel load() throws Exception {
        return new GeneratedProjectModelStore().load(new File(DATA, "trees/trees.model.json"));
    }

    private static EntityRef q(String id) { return EntityRef.wikidata(id); }
    private static GraphEdge parent(EntityRef child, EntityRef parent) { return new GraphEdge(child, PARENT, parent, ""); }
    private static GraphEdge rank(EntityRef item, EntityRef rank) { return new GraphEdge(item, RANK, rank, ""); }
}
