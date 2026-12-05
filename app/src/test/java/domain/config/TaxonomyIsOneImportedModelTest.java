package domain.config;

import domain.build.DomainSave;
import domain.build.GraphResults;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration.StartNode;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.execution.GraphDiscoveryExecutor;
import domain.datasource.graph.store.GraphAdjacencyCoverage;
import domain.datasource.graph.store.GraphEdge;
import domain.datasource.graph.store.InMemoryGraphStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Trees and Mammals each held an identical copy of Taxon (fields, group setup and
 * name operations) that differed only in its declaration id. A fix to one copy would
 * not reach the other. Taxon now lives once in the Taxonomy model and the domains
 * import it, so their species classes extend the same declaration.
 */
class TaxonomyIsOneImportedModelTest {
    private static final File DATA = new File("../data/wikidata");

    @ParameterizedTest
    @ValueSource(strings = {"trees/trees.model.json", "mammals/mammals.model.json",
            "cats/cats.model.json", "canidae/canidae.model.json"})
    void aTaxonomyDomainImportsTaxonInsteadOfDeclaringIt(String path) throws Exception {
        var store = new GeneratedProjectModelStore();
        var file = new File(DATA, path);
        var authored = store.loadRaw(file);
        assertNull(authored.findClass("Taxon"), "Taxon is imported, not copied");
        assertTrue(authored.imports().stream().anyMatch(reference ->
                reference.modelName().equals("Taxonomy")
                        && reference.classNames().contains("Taxon")));

        var taxonomy = store.loadRaw(new File(DATA, "taxonomy/taxonomy.model.json"));
        assertTrue(taxonomy.isModel());
        var effective = store.load(file);
        var taxon = effective.findClass("Taxon");
        assertTrue(taxon.isImported());
        assertEquals(taxonomy.findClass("Taxon").declarationId(), taxon.declarationId());
        assertEquals(taxon.declarationId(), effective.rootClass().baseClassId(),
                "the species class extends the imported declaration");
    }

    @Test
    void catsAndCanidaeHaveTheirOwnSpeciesPopulations() throws Exception {
        var store = new GeneratedProjectModelStore();
        var cats = store.load(new File(DATA, "cats/cats.model.json"));
        var canidae = store.load(new File(DATA, "canidae/canidae.model.json"));
        var mammals = store.load(new File(DATA, "mammals/mammals.model.json"));

        var catsSeeds = Set.copyOf(cats.rootClass().seedQids());
        var canidaeSeeds = Set.copyOf(canidae.rootClass().seedQids());
        var mammalsSeeds = Set.copyOf(mammals.rootClass().seedQids());
        assertEquals(46, catsSeeds.size());
        assertEquals(46, cats.rootClass().instanceMapping().limit());
        assertTrue(catsSeeds.contains("Q140"), "Cats includes the lion");
        assertEquals(40, canidaeSeeds.size());
        assertEquals(40, canidae.rootClass().instanceMapping().limit());
        assertTrue(canidaeSeeds.containsAll(Set.of("Q8332", "Q18498", "Q20717272")),
                "Canidae includes red fox, wolf and domestic dog");
        assertEquals(86, mammalsSeeds.size());
        assertEquals(86, mammals.rootClass().instanceMapping().limit());
        var combined = new HashSet<>(catsSeeds);
        combined.addAll(canidaeSeeds);
        assertEquals(mammalsSeeds, combined);
    }

    @ParameterizedTest
    @ValueSource(strings = {"cats", "canidae", "mammals"})
    void buildAdmitsLinkedSubspeciesToTaxonOnly(String key) throws Exception {
        var model = new GeneratedProjectModelStore().load(new File(DATA, key + "/" + key + ".model.json"));
        assertTrue(model.findClass("Taxon").groupSpec().includeMemberBranches());
        var declaration = model.findClass("TaxonDescendantDiscovery");
        assertEquals("Taxonomy", declaration.importedFrom());
        var graph = declaration.graphSource().configurationFor(declaration.className());
        assertEquals("MammalSpecies", graph.startNode().qidSourceClass());
        assertEquals("Taxon", graph.nextNodes().getFirst().populationClass());
        assertEquals(List.of(BuildOperation.Kind.GENERATE_PROJECT, BuildOperation.Kind.RUN_GRAPH_CONSTRAINT,
                        BuildOperation.Kind.APPLY_GRAPH_DECISIONS, BuildOperation.Kind.RUN_GRAPH_CONSTRAINT,
                        BuildOperation.Kind.APPLY_GRAPH_DECISIONS, BuildOperation.Kind.GENERATE_PROJECT,
                        BuildOperation.Kind.SAVE_PROJECT_RESULT),
                model.buildOperations().stream().map(BuildOperation::kind).toList());
        assertEquals(List.of(BuildOperation.Kind.RUN_GRAPH_CONSTRAINT, BuildOperation.Kind.APPLY_GRAPH_DECISIONS),
                model.buildOperations().stream().filter(operation ->
                        declaration.declarationId().equals(operation.targetDeclarationId()))
                        .map(BuildOperation::kind).toList());

        var species = EntityRef.wikidata("Q173651");
        var subspecies = EntityRef.wikidata("Q20907543");
        var lower = EntityRef.wikidata("Q999");
        var directlyBelow = EntityRef.wikidata("Q998");
        var unranked = EntityRef.wikidata("Q997");
        var parent = new GraphRelation("wikidata", "P171");
        var rank = new GraphRelation("wikidata", "P105");
        var edges = List.of(new GraphEdge(subspecies, parent, species, ""),
                new GraphEdge(lower, parent, subspecies, ""),
                new GraphEdge(directlyBelow, parent, species, ""),
                new GraphEdge(lower, parent, directlyBelow, ""),
                new GraphEdge(unranked, parent, species, ""),
                new GraphEdge(species, rank, EntityRef.wikidata("Q7432"), ""),
                new GraphEdge(subspecies, rank, EntityRef.wikidata("Q68947"), ""),
                new GraphEdge(directlyBelow, rank, EntityRef.wikidata("Q767728"), ""));
        try (var store = new InMemoryGraphStore()) {
            var result = GraphDiscoveryExecutor.execute(store, graph, List.of(species), (local, demand) -> {
                var matching = edges.stream().filter(edge -> edge.relation().equals(demand.relation()))
                        .filter(edge -> demand.nodes().contains(edge.entityEndpoint(
                                demand.direction() == GraphTraversalDirection.INCOMING
                                        ? GraphTraversalDirection.OUTGOING : GraphTraversalDirection.INCOMING)))
                        .toList();
                local.commitAdjacency(demand, matching, GraphAdjacencyCoverage.COMPLETE);
            });
            assertEquals(List.of(subspecies), result.nodes().getFirst().accepted());
            assertEquals(List.of(directlyBelow, unranked), result.nodes().getFirst().rejected());
            assertFalse(result.nodes().getFirst().reached().contains(lower));
            assertTrue(result.nodes().getFirst().incomplete().isEmpty());
        }
    }

    @Test
    void localGraphInputsRoundTripWithoutChangingTheSharedTraversal(@TempDir File directory) throws Exception {
        var store = new GeneratedProjectModelStore();
        var model = store.load(new File(DATA, "canidae/canidae.model.json"));
        var graph = model.findClass("TaxonDescendantDiscovery");
        var local = model.importedGraphInputs(graph.declarationId());
        var speciesRank = EntityRef.wikidata("Q7432");
        String generation = DomainSave.signature(model);
        String graphSignature = GraphResults.configurationSignature(model, graph);
        model.bindImportedGraphInputs(new ImportedGraphInputs(graph.declarationId(), local.start(),
                local.startClassId(), speciesRank));
        assertEquals(generation, DomainSave.signature(model), "a graph input edit does not rerun base generation");
        assertNotEquals(graphSignature, GraphResults.configurationSignature(model, graph));
        assertThrows(IllegalArgumentException.class, () -> model.bindImportedGraphInputs(
                new ImportedGraphInputs(graph.declarationId(), local.start(),
                        local.startClassId(), EntityRef.wikidata("Q5"))));
        assertEquals(speciesRank, graph.graphSource().nextNodes().getFirst().repeatStop().entity());

        var selection = new PopulationSelection("Selected species");
        selection.className("MammalSpecies");
        selection.instanceQids(List.of("Q173651"));
        model.addSelection(selection);
        var selectedStart = new StartNode("", selection.name(), local.start().use(), selection.declarationId());
        model.bindImportedGraphInputs(new ImportedGraphInputs(graph.declarationId(), selectedStart, "", speciesRank));
        var output = new File(directory, "canidae.model.json");
        store.save(model, output);
        var authored = store.loadRaw(output);
        assertNull(authored.findClass(graph.className()), "the borrowed path never becomes a local copy");
        var reopened = ModelImportResolver.resolve(authored,
                name -> store.loadRaw(new File(DATA, name.toLowerCase(java.util.Locale.ROOT)
                        + "/" + name.toLowerCase(java.util.Locale.ROOT) + ".model.json")));
        var resolved = reopened.findClass(graph.className()).graphSource();
        assertEquals(selectedStart.populationSelection(), resolved.startNode().populationSelection());
        assertEquals(speciesRank, resolved.nextNodes().getFirst().repeatStop().entity());
        var shared = store.load(new File(DATA, "taxonomy/taxonomy.model.json"));
        assertEquals(EntityRef.wikidata("Q68947"), shared.findClass(graph.className()).graphSource()
                .nextNodes().getFirst().repeatStop().entity());
        var trees = store.load(new File(DATA, "trees/trees.model.json"));
        assertNull(trees.findClass(graph.className()));
        assertTrue(trees.importedGraphInputs().isEmpty());
    }
}
