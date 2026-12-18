package domain.build;

import dataset.DomainStorage;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GeneratedProjectModelValidator;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.execution.GraphAdjacencyAcquirer;
import domain.datasource.graph.store.GraphAdjacencyCoverage;
import domain.datasource.graph.store.GraphAdjacencyDemand;
import domain.datasource.graph.store.GraphEdge;
import domain.datasource.graph.store.InMemoryGraphStore;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.explore.query.logical.ConfiguredGraphDiscoveryQuery;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PopulationHierarchyAcquisitionTest {
    private static final String POSITION = "Position";
    private static final EntityRef SPAIN = q("Q29");
    private static final EntityRef ARAGON = q("Q204920");
    private static final EntityRef OUTSIDE = q("Q28");
    private static final EntityRef REGION = q("Q101");
    private static final EntityRef PROVINCE = q("Q102");
    private static final EntityRef MUNICIPALITY = q("Q103");
    private static final GraphRelation JURISDICTION = relation("P1001");
    private static final GraphRelation COUNTRY = relation("P17");
    private static final GraphRelation LOCATED_IN = relation("P131");
    private static final GraphRelation PART_OF = relation("P361");

    @Test void scopeUsesGeneratedMembershipAndOrderedEntryThenCountsParentLinks(@TempDir File directory)
            throws Exception {
        var model = load();
        var file = new File(directory, "spain.model.json");
        var modelStore = new GeneratedProjectModelStore();
        modelStore.save(model, file);
        var reopened = modelStore.load(file);
        assertEquals(model.rootClass().populationHierarchy(), reopened.rootClass().populationHierarchy());
        var plan = ProjectBuild.plan(reopened, DomainStorage.in(directory));
        assertEquals(List.of("Generate project", "Save project"),
                plan.stream().map(ProjectBuild.Step::description).toList());
        assertTrue(plan.stream().allMatch(ProjectBuild.Step::runs), plan.toString());
        assertTrue(GenerateDomainPipeline.configured(reopened).snapshot().stream()
                .anyMatch(state -> state.phase().id().equals(GenerateDomainPipeline.HIERARCHY_SCOPE)));

        var national = position("Q1");
        var provincial = position("Q2");
        provincial.typeKey("OtherRole");
        provincial.type("OtherRole");
        var municipal = position("Q3");
        var wronglyFallback = position("Q4");
        wronglyFallback.type("OtherRole");
        var withNoEntry = position("Q5");
        var onlyReferenced = new WikidataDynamicObject("Q6", "Referenced entity");
        onlyReferenced.type("Jurisdiction");
        var pool = List.of(national, provincial, municipal, wronglyFallback, withNoEntry, onlyReferenced);
        List<GraphEdge> facts = List.of(
                edge(q("Q1"), COUNTRY, SPAIN),
                edge(q("Q2"), JURISDICTION, OUTSIDE), edge(q("Q2"), JURISDICTION, PROVINCE),
                edge(q("Q3"), JURISDICTION, MUNICIPALITY),
                edge(q("Q4"), JURISDICTION, OUTSIDE), edge(q("Q4"), COUNTRY, SPAIN),
                edge(REGION, PART_OF, ARAGON), edge(PROVINCE, LOCATED_IN, REGION),
                edge(MUNICIPALITY, LOCATED_IN, PROVINCE),
                edge(OUTSIDE, COUNTRY, SPAIN));
        var demands = new ArrayList<GraphAdjacencyDemand>();
        var quality = new GenerationQualityTracker();
        try (var store = new InMemoryGraphStore()) {
            PopulationHierarchyAcquisition.apply(reopened, pool, store, fixture(facts, demands, Set.of()),
                    quality, GenerationLog.NOOP);
        }

        assertTrue(quality.quality().complete());
        assertEquals(List.of("Q1", "Q2"), ConfiguredGraphDiscoveryQuery.loadedQids(pool, POSITION));
        assertTrue(provincial.directClassNames().contains("OtherRole"));
        assertTrue(wronglyFallback.directClassNames().contains("OtherRole"));
        assertFalse(demands.stream().anyMatch(demand -> demand.nodes().contains(q("Q6"))));
        assertEquals(List.of(q("Q1"), q("Q5")), demands.stream().filter(demand -> COUNTRY.equals(demand.relation()))
                .flatMap(demand -> demand.nodes().stream()).toList());
    }

    @Test void unreadJurisdictionDoesNotFallBackOrApplyIncompleteMembership() throws Exception {
        var model = load();
        var unread = position("Q1");
        var resolvedOutside = position("Q2");
        var pool = List.of(unread, resolvedOutside);
        var demands = new ArrayList<GraphAdjacencyDemand>();
        var quality = new GenerationQualityTracker();
        try (var store = new InMemoryGraphStore()) {
            PopulationHierarchyAcquisition.apply(model, pool, store, fixture(List.of(
                    edge(q("Q1"), COUNTRY, SPAIN), edge(q("Q2"), JURISDICTION, OUTSIDE)),
                    demands, Set.of(q("Q1"))), quality, GenerationLog.NOOP);
        }
        assertFalse(quality.quality().complete());
        assertEquals(List.of("Q1"), quality.quality().unavailableQids());
        assertEquals(List.of("Q1", "Q2"), ConfiguredGraphDiscoveryQuery.loadedQids(pool, POSITION));
        assertFalse(demands.stream().anyMatch(demand -> COUNTRY.equals(demand.relation())));
    }

    @Test void offlineRemapPreservesScopeMembershipFromTheCurrentRunAndTheSavedSnapshot(
            @TempDir File directory) throws Exception {
        var model = load();
        var kept = position("Q1");
        var outside = position("Q2");
        outside.retractClassMembership(POSITION);
        var pool = List.of(kept, outside);
        var raw = new GenerationRun.RemapState(List.of(position("Q1"), position("Q2")), Map.of());
        var current = new GenerationRun(model, 1, null, pool, null, List.of(), raw);
        var remapped = new GenerationPipeline().remap(current, model);
        try {
            assertEquals(List.of("Q1"), ConfiguredGraphDiscoveryQuery.loadedQids(remapped.dynamicObjects(), POSITION));
        } finally {
            remapped.runtime().close();
        }

        var file = new File(directory, "spain.snapshot.json");
        var store = new WikidataDynamicObjectJsonStore();
        store.saveWithFieldGraph(pool, file, model);
        var loaded = new GenerationRun(model, 1, null, store.loadAll(file), null, List.of());
        var replay = new GenerationPipeline().remap(loaded, model);
        try {
            assertEquals(List.of("Q1"), ConfiguredGraphDiscoveryQuery.loadedQids(replay.dynamicObjects(), POSITION));
        } finally {
            replay.runtime().close();
        }
    }

    private static GeneratedProjectModel load() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File(
                "../data/wikidata/historicalpositionsspain/historicalpositionsspain.model.json"));
        var validation = GeneratedProjectModelValidator.validate(model);
        assertTrue(validation.valid(), validation.format());
        return model;
    }

    private static GraphAdjacencyAcquirer fixture(List<GraphEdge> facts, List<GraphAdjacencyDemand> demands,
            Set<EntityRef> unavailable) {
        return (store, demand) -> {
            demands.add(demand);
            for (var owner : demand.nodes()) {
                var matching = facts.stream().filter(edge -> edge.source().equals(owner)
                        && edge.relation().equals(demand.relation())).toList();
                store.commitAdjacency(new GraphAdjacencyDemand(List.of(owner), demand.relation(), demand.direction()),
                        matching, unavailable.contains(owner) ? GraphAdjacencyCoverage.UNAVAILABLE
                                : GraphAdjacencyCoverage.COMPLETE);
            }
        };
    }

    private static WikidataDynamicObject position(String id) {
        var object = new WikidataDynamicObject(id, id);
        object.type(POSITION);
        return object;
    }

    private static GraphEdge edge(EntityRef source, GraphRelation relation, EntityRef target) {
        return new GraphEdge(source, relation, target, "");
    }

    private static GraphRelation relation(String id) { return new GraphRelation("wikidata", id); }
    private static EntityRef q(String id) { return EntityRef.wikidata(id); }
}
