package domain.config;

import dataset.DomainStorage;
import domain.build.DomainSave;
import domain.build.GenerationPipeline;
import domain.build.GraphDiscoveryResultStore;
import domain.build.GraphResults;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.compile.rule.RuleIncludedField;
import domain.compile.transform.ProductCompiler;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration.StartNode;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.execution.GraphDiscoveryExecutor;
import domain.datasource.graph.store.GraphAdjacencyCoverage;
import domain.datasource.graph.store.GraphEdge;
import domain.datasource.graph.store.InMemoryGraphStore;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.ConfiguredGroups;
import objectview.group.ViewableGroup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import wikidata.explore.query.logical.ConfiguredGraphDiscoveryQuery;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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

    @Test void mammalsBuildsGroupChildrenFromInScopeParentsAndMembersFromItsOwnSource(@TempDir File directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(new File(DATA, "mammals/mammals.model.json"));
        var template = model.groupTemplates().getFirst();
        assertEquals("Felidae and Canidae taxonomy", template.population(model).name());
        assertEquals("parentTaxa", template.parentField());
        assertEquals("childTaxa", template.membersField());
        assertEquals("Mammal", template.memberClass(model).className());

        var outside = record("Q1", "Taxon", "Outside the published population");
        var order = record("Q25306", "Taxon", "Carnivora");
        var family = record("Q25324", "Taxon", "Canidae");
        var genus = record("Q12061410", "Taxon", "Lycaon");
        var species = record("Q173651", "Mammal", "African wild dog");
        var subspecies = record("Q20907543", "Mammal", "Cape wild dog");
        order.put("parentTaxa", List.of(outside));
        family.put("parentTaxa", List.of(order));
        genus.put("parentTaxa", List.of(family));
        species.put("parentTaxa", List.of(genus));
        subspecies.put("parentTaxa", List.of(species, genus));
        genus.put("childTaxa", List.of(species, family));
        species.put("childTaxa", List.of(subspecies));
        var pool = List.of(outside, order, family, genus, species, subspecies);

        var domain = ProductCompiler.compile(model, pool);
        var binding = ConfiguredGroups.presentationBindings(domain).getFirst();
        assertEquals("Mammal", binding.memberClass());
        var orderGroup = child(binding.root(), "Carnivora");
        assertEquals(1, binding.root().getChildren().size(), "The named population bounds the tree");
        var genusGroup = child(child(orderGroup, "Canidae"), "Lycaon");
        var speciesGroup = child(genusGroup, "African wild dog");
        assertSame(child(genusGroup, "Cape wild dog"), child(speciesGroup, "Cape wild dog"));
        assertEquals(List.of(species), List.copyOf(genusGroup.getMembers()),
                "A Taxon-only value and a child link cannot add Mammal members");
        assertEquals(List.of(subspecies), List.copyOf(speciesGroup.getMembers()));

        var storage = DomainStorage.in(directory);
        var run = new ProjectSave.Run(pool, List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, run, null, List.of()), storage).write();
        var saved = ProjectLoad.read(storage.snapshotFile(model.name())).templateGroups().getFirst();
        var savedGenus = saved.nodes().stream().filter(node -> "Lycaon".equals(node.label())).findFirst().orElseThrow();
        assertEquals(2, savedGenus.children().size());
        assertEquals(List.of("Q173651"), savedGenus.members().stream().map(member -> member.id()).toList());
        assertFalse(saved.nodes().stream().anyMatch(node -> "Q1".equals(node.description().id())));
    }

    @Test void descriptionClassCannotBeClaimedByTwoGroupTemplates() {
        var model = new GeneratedProjectModel();
        var source = model.rootClass();
        source.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName(source.className());
        var first = new GroupTemplate("First", source, "", "members", "");
        var second = new GroupTemplate("Second", source, "", "members", "");
        model.putGroupTemplate(first);
        assertTrue(second.problems(model).stream().anyMatch(message -> message.startsWith("Only one group template")));
    }

    /** Membership acquisition and curation find a class's template by its group records, so a
     *  second template over the same records is refused even when it describes them differently. */
    @Test void groupRecordsCannotBeClaimedByTwoGroupTemplates() {
        var model = new GeneratedProjectModel();
        var source = model.rootClass();
        source.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName(source.className());
        var detail = new GeneratedClassModel("Detail");
        model.addClass(detail);
        source.addField("detail", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Detail");
        var first = new GroupTemplate("First", source, "", "members", "");
        var second = new GroupTemplate("Second", source, "detail", "members", "");
        model.putGroupTemplate(first);
        assertEquals(List.of("Only one group template can use " + source.className() + " for its group records."),
                second.problems(model));
        assertSame(first, GroupTemplate.forSource(model, source));
    }

    private static ViewableGroup<?> child(ViewableGroup<?> parent, String label) {
        return parent.getChildren().stream().filter(group -> label.equals(group.getDisplayName()))
                .findFirst().orElseThrow();
    }

    private static WikidataDynamicObject record(String id, String type, String label) {
        var record = new WikidataDynamicObject(id, label);
        record.type(type);
        return record;
    }

    @ParameterizedTest
    @ValueSource(strings = {"trees/trees.model.json", "mammals/mammals.model.json",
            "cats/cats.model.json", "canidae/canidae.model.json"})
    void aTaxonomyDomainInheritsTaxonAndItsWikidataImageField(String path) throws Exception {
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
        assertFalse(authored.rootClass().fields().stream().anyMatch(field -> "image".equals(field.name())),
                "the species class uses Taxon's declaration");
        var image = taxon.fields().stream().filter(field -> "image".equals(field.name()))
                .findFirst().orElseThrow();
        assertSame(image, effective.rootClass().effectiveFields(effective).stream()
                .filter(field -> "image".equals(field.name())).findFirst().orElseThrow());
        var acquiredImages = new GenerationPipeline().plan(effective).includedFields().stream()
                .filter(field -> "image".equals(field.fieldName())).toList();
        assertEquals(1, acquiredImages.size());
        var acquiredImage = acquiredImages.getFirst();
        assertEquals("P18", acquiredImage.propertyPid());
        assertEquals(RuleIncludedField.FieldKind.MEDIA, acquiredImage.kind());
        assertTrue(acquiredImage.collection());
        assertTrue(acquiredImage.optional());
    }

    @Test
    void catsAndCanidaeHaveTheirOwnSpeciesPopulations() throws Exception {
        var store = new GeneratedProjectModelStore();
        var cats = store.load(new File(DATA, "cats/cats.model.json"));
        var canidae = store.load(new File(DATA, "canidae/canidae.model.json"));
        var catsSeeds = Set.copyOf(cats.rootClass().seedQids());
        var canidaeSeeds = Set.copyOf(canidae.rootClass().seedQids());
        assertEquals(46, catsSeeds.size());
        assertEquals(46, cats.rootClass().instanceMapping().limit());
        assertTrue(catsSeeds.contains("Q140"), "Cats includes the lion");
        assertEquals(40, canidaeSeeds.size());
        assertEquals(40, canidae.rootClass().instanceMapping().limit());
        assertTrue(canidaeSeeds.containsAll(Set.of("Q8332", "Q18498", "Q20717272")),
                "Canidae includes red fox, wolf and domestic dog");
    }

    @ParameterizedTest
    @ValueSource(strings = {"cats", "canidae", "taxonomy"})
    void buildAdmitsLinkedSubspeciesToTheConfiguredOutputClass(String key) throws Exception {
        var model = new GeneratedProjectModelStore().load(new File(DATA, key + "/" + key + ".model.json"));
        // The taxon outline declares which taxa are its members; a subclass is no longer
        // inferred from which records are direct Taxon instances.
        assertEquals("taxonomy".equals(key) ? "Taxon" : "MammalSpecies",
                model.groupTemplates().getFirst().memberClass(model).className());
        var declaration = model.findClass("TaxonDescendantDiscovery");
        boolean owner = "taxonomy".equals(key);
        assertEquals(owner ? "" : "Taxonomy", declaration.importedFrom());
        var graph = declaration.graphSource().configurationFor(model, declaration.className());
        var root = model.rootClass();
        assertEquals(owner ? "Taxon" : "MammalSpecies", root.className());
        if (owner) {
            assertEquals("Felidae and Canidae starting taxa", graph.startNode().populationSelection());
            var ancestorStart = model.findClass("AncestorTaxonDiscovery").graphSource().startNode();
            assertEquals(root.membership().selectionId(), graph.startNode().populationSelectionId());
            assertEquals(graph.startNode(), ancestorStart);
        } else {
            assertEquals(root.className(), graph.startNode().qidSourceClass());
        }
        String output = "Taxon";
        assertEquals(output, graph.nextNodes().getFirst().populationClass());
        assertTrue(GeneratedProjectModelValidator.validate(model).valid(),
                GeneratedProjectModelValidator.validate(model).format());
        var steps = new java.util.ArrayList<>(List.of(BuildOperation.Kind.GENERATE_PROJECT,
                        BuildOperation.Kind.RUN_GRAPH_CONSTRAINT,
                        BuildOperation.Kind.APPLY_GRAPH_DECISIONS, BuildOperation.Kind.RUN_GRAPH_CONSTRAINT,
                        BuildOperation.Kind.APPLY_GRAPH_DECISIONS, BuildOperation.Kind.GENERATE_PROJECT));
        if (owner) steps.add(BuildOperation.Kind.PUBLISH_POPULATION);
        steps.add(BuildOperation.Kind.SAVE_PROJECT_RESULT);
        assertEquals(steps,
                model.buildOperations().stream().map(BuildOperation::kind).toList());
        assertEquals(List.of(BuildOperation.Kind.RUN_GRAPH_CONSTRAINT, BuildOperation.Kind.APPLY_GRAPH_DECISIONS),
                model.buildOperations().stream().filter(operation ->
                        declaration.declarationId().equals(operation.targetDeclarationId()))
                        .map(BuildOperation::kind).toList());

        var species = EntityRef.wikidata("Q173651");
        var subspecies = EntityRef.wikidata("Q20907543");
        var lower = EntityRef.wikidata("Q999");
        var twoStepsBelowMatch = EntityRef.wikidata("Q995");
        var threeStepsBelowMatch = EntityRef.wikidata("Q994");
        var directlyBelow = EntityRef.wikidata("Q998");
        var unranked = EntityRef.wikidata("Q997");
        var canidae = EntityRef.wikidata("Q25324");
        var felidae = EntityRef.wikidata("Q25265");
        var lycaon = EntityRef.wikidata("Q12061410");
        var pantherinae = EntityRef.wikidata("Q230177");
        var panthera = EntityRef.wikidata("Q127960");
        var lion = EntityRef.wikidata("Q140");
        var carnivora = EntityRef.wikidata("Q25306");
        var outside = EntityRef.wikidata("Q996");
        var parent = new GraphRelation("wikidata", "P171");
        var rank = new GraphRelation("wikidata", "P105");
        var familyRank = EntityRef.wikidata("Q35409");
        var genusRank = EntityRef.wikidata("Q34740");
        var speciesRank = EntityRef.wikidata("Q7432");
        var edges = List.of(new GraphEdge(canidae, parent, carnivora, ""),
                new GraphEdge(outside, parent, carnivora, ""),
                new GraphEdge(lycaon, parent, canidae, ""),
                new GraphEdge(species, parent, lycaon, ""),
                new GraphEdge(pantherinae, parent, felidae, ""),
                new GraphEdge(panthera, parent, pantherinae, ""),
                new GraphEdge(lion, parent, panthera, ""),
                new GraphEdge(subspecies, parent, species, ""),
                new GraphEdge(lower, parent, subspecies, ""),
                new GraphEdge(twoStepsBelowMatch, parent, lower, ""),
                new GraphEdge(threeStepsBelowMatch, parent, twoStepsBelowMatch, ""),
                new GraphEdge(directlyBelow, parent, species, ""),
                new GraphEdge(lower, parent, directlyBelow, ""),
                new GraphEdge(unranked, parent, species, ""),
                new GraphEdge(felidae, rank, familyRank, ""),
                new GraphEdge(canidae, rank, familyRank, ""),
                new GraphEdge(lycaon, rank, genusRank, ""),
                new GraphEdge(pantherinae, rank, EntityRef.wikidata("Q164280"), ""),
                new GraphEdge(panthera, rank, genusRank, ""),
                new GraphEdge(species, rank, speciesRank, ""),
                new GraphEdge(lion, rank, speciesRank, ""),
                new GraphEdge(subspecies, rank, EntityRef.wikidata("Q68947"), ""),
                new GraphEdge(directlyBelow, rank, EntityRef.wikidata("Q767728"), ""));
        var start = List.of(species);
        if (owner) {
            var selection = (PopulationSelection) model.resolveSelection(
                    graph.startNode().populationSelectionId(), graph.startNode().populationSelection());
            start = selection.instanceQids().stream().map(EntityRef::wikidata).toList();
            assertEquals(Set.of(canidae, felidae), Set.copyOf(start));
        }
        Set<EntityRef> accepted = Set.of(subspecies);
        if (owner) accepted = Set.of(pantherinae, panthera, lion, lycaon, species, subspecies);
        try (var store = new InMemoryGraphStore()) {
            var result = GraphDiscoveryExecutor.execute(store, graph, start, (local, demand) -> {
                var matching = edges.stream().filter(edge -> edge.relation().equals(demand.relation()))
                        .filter(edge -> demand.nodes().contains(edge.entityEndpoint(
                                demand.direction() == GraphTraversalDirection.INCOMING
                                        ? GraphTraversalDirection.OUTGOING : GraphTraversalDirection.INCOMING)))
                        .toList();
                local.commitAdjacency(demand, matching, GraphAdjacencyCoverage.COMPLETE);
            });
            assertEquals(accepted, Set.copyOf(result.nodes().getFirst().accepted()));
            assertEquals(List.of(directlyBelow, unranked), result.nodes().getFirst().rejected());
            assertFalse(result.nodes().getFirst().reached().contains(threeStepsBelowMatch));
            assertFalse(result.nodes().getFirst().reached().contains(outside));
            assertTrue(result.nodes().getFirst().incomplete().isEmpty());
            var artifact = GraphDiscoveryResultStore.artifact(model.name(), declaration.className(),
                    new ConfiguredGraphDiscoveryQuery.Result(result, Map.of(), 0));
            var pending = GraphResults.pendingPopulationAcquisitions(
                    model, List.of(GraphDiscoveryResultStore.applied(artifact)), List.of());
            assertEquals(Set.of(output), pending.keySet());
            assertEquals(accepted.stream().map(EntityRef::id).collect(Collectors.toSet()),
                    Set.copyOf(pending.get(output)));
        }
    }

    @Test
    void aLocalOutputBindingFollowsTheClassThroughRenameAndReopen(@TempDir File directory) throws Exception {
        var store = new GeneratedProjectModelStore();
        var model = store.load(new File(DATA, "canidae/canidae.model.json"));
        var graph = model.findClass("TaxonDescendantDiscovery");
        var shared = store.loadRaw(new File(DATA, "taxonomy/taxonomy.model.json"));
        var local = model.importedGraphInputs(graph.declarationId());
        model.bindImportedGraphInputs(new ImportedGraphInputs(graph.declarationId(), local.start(),
                local.startClassId(), local.stopAt(), model.rootClass().declarationId()));
        assertTrue(model.renameClass("MammalSpecies", "MammalCard"));
        assertEquals("MammalCard", graph.graphSource().outputClassName());
        assertThrows(IllegalArgumentException.class, () -> model.bindImportedGraphInputs(
                new ImportedGraphInputs(graph.declarationId(), local.start(), local.startClassId(),
                        local.stopAt(), graph.declarationId())));
        assertEquals("MammalCard", graph.graphSource().outputClassName());
        var file = new File(directory, "mammals.model.json");
        store.save(model, file);
        var reopened = ModelImportResolver.resolve(store.loadRaw(file),
                name -> store.loadRaw(new File(DATA, name.toLowerCase(java.util.Locale.ROOT) + "/"
                        + name.toLowerCase(java.util.Locale.ROOT) + ".model.json")));
        assertEquals("MammalCard", reopened.findClass(graph.className()).graphSource().outputClassName());
        assertEquals("Taxon", shared.findClass(graph.className()).graphSource().outputClassName());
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
    }

    @Test void aRankBoundedGraphAscendsThroughUnlistedLevelsAndStopsAtOrBeyondClass() throws Exception {
        var model = boundedAncestorFixture();
        var source = model.findClass("BoundedAncestorTaxonDiscovery");
        assertEquals("Taxonomy", source.importedFrom());
        assertTrue(GeneratedProjectModelValidator.validate(model).valid(),
                GeneratedProjectModelValidator.validate(model).format());
        var graph = source.graphSource().configurationFor(model, source.className());
        assertEquals("Tree", graph.startNode().qidSourceClass());
        var node = graph.nextNodes().getFirst();
        var parent = node.property();
        var rank = node.repeatStop().relation();
        var species = EntityRef.wikidata("Q1");
        var genus = EntityRef.wikidata("Q2");
        var unranked = EntityRef.wikidata("Q3");
        var classTaxon = EntityRef.wikidata("Q4");
        var division = EntityRef.wikidata("Q5");
        var unread = EntityRef.wikidata("Q6");
        var outside = EntityRef.wikidata("Q7");
        var edges = List.of(new GraphEdge(species, parent, genus, ""),
                new GraphEdge(genus, parent, unranked, ""), new GraphEdge(genus, parent, division, ""),
                new GraphEdge(unranked, parent, classTaxon, ""), new GraphEdge(unranked, parent, genus, ""),
                new GraphEdge(genus, parent, unread, ""),
                new GraphEdge(classTaxon, parent, outside, ""), new GraphEdge(division, parent, outside, ""),
                new GraphEdge(unread, parent, outside, ""),
                new GraphEdge(species, rank, EntityRef.wikidata("Q7432"), ""),
                new GraphEdge(genus, rank, EntityRef.wikidata("Q34740"), ""),
                new GraphEdge(classTaxon, rank, EntityRef.wikidata("Q37517"), ""),
                new GraphEdge(division, rank, EntityRef.wikidata("Q334460"), ""));
        var expanded = new java.util.ArrayList<EntityRef>();
        try (var store = new InMemoryGraphStore()) {
            var result = GraphDiscoveryExecutor.execute(store, graph, List.of(species), (local, demand) -> {
                if (demand.relation().equals(parent)) expanded.addAll(demand.nodes());
                for (var requested : demand.nodes()) {
                    var matching = edges.stream().filter(edge -> edge.relation().equals(demand.relation())
                            && edge.source().equals(requested)).toList();
                    local.commitAdjacency(new domain.datasource.graph.store.GraphAdjacencyDemand(
                            List.of(requested), demand.relation(), demand.direction()), matching,
                            requested.equals(unread) ? GraphAdjacencyCoverage.UNAVAILABLE : GraphAdjacencyCoverage.COMPLETE);
                }
            });
            assertEquals(GraphTraversalDirection.OUTGOING, node.directionFromPrevious());
            assertEquals(Set.of(genus, unranked, classTaxon, division), Set.copyOf(result.nodes().getFirst().accepted()));
            assertEquals(List.of(unread), result.nodes().getFirst().rejected());
            assertEquals(List.of(unread), result.unreadEntities());
            assertEquals(List.of(species, genus, unranked), expanded);
        }
    }

    @Test void aRenamedVocabularyStillResolvesAndReorderingItInvalidatesResults(@TempDir File directory)
            throws Exception {
        var store = new GeneratedProjectModelStore();
        var taxonomy = store.loadRaw(new File(DATA, "taxonomy/taxonomy.model.json"));
        var trees = boundedAncestorFixture();
        var graph = trees.findClass("BoundedAncestorTaxonDiscovery");
        var cutoff = graph.graphSource().nextNodes().getFirst().levelCutoff();
        var signature = GraphResults.configurationSignature(trees, graph);
        assertTrue(taxonomy.renameSelection("Taxonomic rank order", "Renamed taxonomic ranks"));
        var file = new File(directory, "trees.model.json");
        store.save(trees, file);
        var authored = store.loadRaw(file);
        assertNull(authored.findSelectionById(cutoff.vocabularyId()));
        var reopened = ModelImportResolver.resolve(authored, name -> taxonomy);
        assertEquals("Renamed taxonomic ranks", reopened.findSelectionById(cutoff.vocabularyId()).name());
        assertEquals(signature, GraphResults.configurationSignature(reopened, reopened.findClass(graph.className())));

        var vocabulary = (VocabularySelection) taxonomy.findSelectionById(cutoff.vocabularyId());
        var reordered = new java.util.ArrayList<>(vocabulary.valueQids());
        java.util.Collections.swap(reordered, 0, 1);
        vocabulary.valueQids(reordered);
        var changed = ModelImportResolver.resolve(authored, name -> taxonomy);
        assertNotEquals(signature, GraphResults.configurationSignature(changed, changed.findClass(graph.className())));
    }
    private static GeneratedProjectModel boundedAncestorFixture() throws Exception {
        var store = new GeneratedProjectModelStore();
        var authored = store.loadRaw(new File(DATA, "trees/trees.model.json"));
        var model = new GeneratedProjectModel();
        model.name(authored.name());
        var candidate = authored.rootClass().copy();
        // This fixture uses the rank-bounded graph instead of the Trees hierarchy scope.
        candidate.populationAncestorQids(List.of());
        candidate.populationHierarchy(null);
        model.rootClass(candidate);
        var taxonomy = store.loadRaw(new File(DATA, "taxonomy/taxonomy.model.json"));
        model.addImport(new ModelImport("Taxonomy", List.of("Taxon", "BoundedAncestorTaxonDiscovery")));
        model = ModelImportResolver.resolve(model, name -> taxonomy);
        var graph = model.findClass("BoundedAncestorTaxonDiscovery");
        var start = new StartNode("Tree", graph.graphSource().startNode().use());
        model.bindImportedGraphInputs(new ImportedGraphInputs(graph.declarationId(), start,
                model.rootClass().declarationId(), EntityRef.wikidata("Q37517")));
        return model;
    }
}
