package domain.build;

import dataset.DomainStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.runtime.WikidataDynamicObject;
import domain.config.ClassPopulationMode;
import domain.config.BuildOperation;
import domain.config.EntityBound;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.config.PopulationSelection;
import domain.config.TransformationClassSource;
import domain.config.TransformationStep;
import domain.config.ConstructInventory;
import domain.compile.transform.MaterializedPopulationStore;
import domain.compile.transform.SnapshotEntityKindClassifier;
import domain.compile.transform.ModelInverts;
import domain.transform.app.ConfiguredGroups;
import domain.compile.transform.ProductCompiler;
import domain.datasource.Datasources;
import domain.transform.FilterOperator;
import objectview.Viewable;
import work.QueryContext;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An importer reads exactly what a population selection published. The publication used to
 * overwrite the transformation's own output under the transformation's signature, so one
 * file had two producers: after a graph expansion added predecessor positions, the file that
 * claimed to be the holder-count filter's output held members the filter never kept.
 */
class ImportedMaterializedPopulationInputsTest {
    @TempDir Path root;

    @Test void mammalsBuildsItsDependencyAndUsesThePublishedTaxonLinks() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var repo = DomainStorage.in(new File("../data/wikidata"));
        var store = new GeneratedProjectModelStore();
        var taxonomy = store.load(repo.modelFile("Taxonomy"));
        var publication = (PopulationSelection) taxonomy.findSelection("Felidae and Canidae taxonomy");
        taxonomy.buildOperations(taxonomy.buildOperations().stream()
                .filter(op -> op.kind() == BuildOperation.Kind.PUBLISH_POPULATION
                        || op.kind() == BuildOperation.Kind.SAVE_PROJECT_RESULT).toList());
        var genus = new WikidataDynamicObject("Q12061410", "Lycaon");
        var species = new WikidataDynamicObject("Q173651", "African wild dog");
        var subspecies = new WikidataDynamicObject("Q20907543", "Cape wild dog");
        for (var taxon : List.of(genus, species, subspecies)) taxon.type("Taxon");
        genus.put("taxonomicRanks", List.of(new WikidataDynamicObject("Q34740", "genus")));
        species.put("taxonomicRanks", List.of(new WikidataDynamicObject("Q7432", "species")));
        subspecies.put("taxonomicRanks", List.of(new WikidataDynamicObject("Q68947", "subspecies")));
        species.put("parentTaxa", List.of(genus));
        subspecies.put("parentTaxa", List.of(species));
        var dusicyon = taxon("Q2896244", "Dusicyon", "Q34740", null);
        var wolf = taxon("Q205935", "Falkland Islands wolf", "Q7432", dusicyon);
        var speothos = taxon("Q2898113", "Speothos", "Q34740", null);
        var bushDog = taxon("Q191737", "Bush dog", "Q7432", speothos);
        var bushDogSubspecies = List.of("Q20907554", "Q20907555", "Q20907556").stream()
                .map(qid -> taxon(qid, "Bush dog subspecies " + qid, "Q68947", bushDog)).toList();
        var taxa = new java.util.ArrayList<>(List.of(genus, species, subspecies, dusicyon, wolf, speothos, bushDog));
        taxa.addAll(bushDogSubspecies);
        ModelInverts.apply(taxonomy, taxa, null);
        var run = new ProjectSave.Run(taxa, List.of(), null, taxonomy);
        ProjectSave.plan(new ProjectSave.Input(taxonomy, run, null, List.of()), storage).write();
        for (String imported : List.of("Person", "Discovery")) {
            var file = storage.modelFile(imported).toPath();
            Files.createDirectories(file.getParent());
            Files.copy(repo.modelFile(imported).toPath(), file);
        }
        var mammalFile = storage.modelFile("Mammals").toPath();
        Files.createDirectories(mammalFile.getParent());
        Files.copy(repo.modelFile("Mammals").toPath(), mammalFile);
        var mammal = store.load(mammalFile.toFile());
        var sourcePlan = ModelSourceExecutionPlan.compileStored(mammal, Datasources.standard());
        assertFalse(PopulationSourceExecution.resolve(mammal, mammal.rootClass(), sourcePlan).requiresRootQuery(),
                "the named family roots belong to Taxon; Mammal admits only the configured ranks");
        var dependency = mammal.buildOperations().getFirst();
        assertEquals(ProjectBuild.State.READY, ProjectBuild.plan(mammal, storage).getFirst().state());
        assertEquals(BuildOperation.Kind.BUILD_DEPENDENCY, dependency.kind());
        assertEquals("Taxonomy", dependency.targetProjectName());
        var dependencyOnly = mammal.copy();
        dependencyOnly.buildOperations(List.of(dependency));
        var report = ProjectBuild.run(dependencyOnly, storage, new QueryContext(), null);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report.steps().toString());
        assertEquals(ProjectBuild.Action.RAN, report.steps().getFirst().action());
        assertEquals(ProjectBuild.State.READY, ProjectBuild.plan(mammal, storage).getFirst().state());
        assertTrue(storage.publishedPopulationFile(taxonomy.name(), publication.declarationId()).isFile());

        var inputs = ImportedMaterializedPopulationInputs.resolve(mammal, storage);
        var resolution = PopulationSourceExecution.resolve(mammal, mammal.findClass("Taxon"), null, inputs);
        assertTrue(resolution.importedMaterialized());
        assertTrue(resolution.qidsRequiringAcquisition().isEmpty());
        var pool = resolution.materializedObjects();
        assertEquals(7, SnapshotEntityKindClassifier.apply(mammal, pool, pool, null).classified());
        var domain = ProductCompiler.compile(mammal, pool);
        assertEquals(Set.of("Q173651", "Q20907543", "Q205935", "Q191737", "Q20907554", "Q20907555", "Q20907556"),
                domain.instancesOf("Mammal").stream()
                .map(Viewable::getIdentifier).collect(java.util.stream.Collectors.toSet()));
        var tree = ConfiguredGroups.materialize(mammal, domain.instances()).stream()
                .filter(group -> group.groupClass().equals("Taxon")).findFirst().orElseThrow().root();
        var lycaonGroup = tree.getChildren().stream()
                .filter(group -> "Q12061410".equals(group.getIdentifier())).findFirst().orElseThrow();
        var speciesGroup = lycaonGroup.getChildren().iterator().next();
        assertEquals("Q173651", speciesGroup.getIdentifier());
        assertEquals(List.of("Q20907543"), speciesGroup.getMembers().stream().map(Viewable::getIdentifier).toList());
        var dusicyonGroup = tree.getChildren().stream()
                .filter(group -> "Q2896244".equals(group.getIdentifier())).findFirst().orElseThrow();
        assertEquals(List.of("Q205935"), dusicyonGroup.getMembers().stream().map(Viewable::getIdentifier).toList());
        var speothosGroup = tree.getChildren().stream()
                .filter(group -> "Q2898113".equals(group.getIdentifier())).findFirst().orElseThrow();
        var bushDogBranch = speothosGroup.getChildren().iterator().next();
        assertEquals("Q191737", bushDogBranch.getIdentifier());
        assertEquals(Set.of("Q20907554", "Q20907555", "Q20907556"), bushDogBranch.getMembers().stream()
                .map(Viewable::getIdentifier).collect(java.util.stream.Collectors.toSet()));

        var before = ImportedMaterializedPopulationInputs.fingerprints(mammal, storage);
        species.put("parentTaxa", List.of());
        var savedOwner = store.load(storage.modelFile(taxonomy.name()));
        MaterializedPopulationStore.publish(savedOwner, publication, savedOwner.rootClass(),
                taxa, storage, storage.savedSnapshotSignature(taxonomy.name()));
        org.junit.jupiter.api.Assertions.assertNotEquals(before,
                ImportedMaterializedPopulationInputs.fingerprints(mammal, storage),
                "changing only a parent link must change the dependency input");
    }

    private static WikidataDynamicObject taxon(String qid, String label, String rank, WikidataDynamicObject parent) {
        var taxon = new WikidataDynamicObject(qid, label);
        taxon.type("Taxon");
        taxon.put("taxonomicRanks", List.of(new WikidataDynamicObject(rank, rank)));
        if (parent != null) taxon.put("parentTaxa", List.of(parent));
        return taxon;
    }

    @Test void consumerLoadsOnlyPublishedTypedArtifactNotOwnersSnapshot() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel owner = new GeneratedProjectModel();
        owner.name("Positions");
        owner.rootClass().className("Position");
        GeneratedClassModel output = new GeneratedClassModel("PositionWithHolders");
        output.baseClassName("Position");
        output.populationMode(ClassPopulationMode.MATERIALIZED_TRANSFORM);
        owner.addClass(output);
        TransformationClassSource transformation = new TransformationClassSource();
        transformation.inputClassReference(owner.rootClass().declarationId(), "Position");
        transformation.addStep(TransformationStep.filter(
                "holderCount", FilterOperator.GREATER_THAN, 0, null));
        output.transformationSource(transformation);
        PopulationSelection published = new PopulationSelection("PositionsForHistory");
        published.className(output.className());
        published.instanceQids(List.of("Q1"));
        owner.addSelection(published);
        new GeneratedProjectModelStore().save(owner, storage.modelFile(owner.name()));
        storage.reconcileConstructs(owner.name(), ConstructInventory.of(owner), "input");

        WikidataDynamicObject typed = new WikidataDynamicObject("Q1", "one");
        typed.assignClass("PositionWithHolders");
        typed.put("holderCount", 7);
        MaterializedPopulationStore.publish(owner, published, output, List.of(typed), storage,
                "input");

        GeneratedProjectModel consumer = new GeneratedProjectModel();
        consumer.name("History");
        consumer.rootClass().className("OfficeHolding");
        consumer.rootClass().membership(EntityBound.vocabulary("PositionsForHistory"));
        GeneratedClassModel imported = output.copy();
        imported.importedFrom(owner.name());
        consumer.addClass(imported);
        PopulationSelection importedSelection = published.copy();
        importedSelection.importedFrom(owner.name());
        importedSelection.instanceQids(List.of("Q2"));
        consumer.addSelection(importedSelection);

        ImportedMaterializedPopulationInputs inputs =
                ImportedMaterializedPopulationInputs.resolve(consumer, storage);
        PopulationSourceExecution.Resolution resolution = PopulationSourceExecution.resolve(
                consumer, imported, null, inputs);

        assertTrue(resolution.importedMaterialized());
        assertEquals(1, resolution.materializedObjects().size());
        assertEquals(7, resolution.materializedObjects().getFirst().get("holderCount"));
        assertEquals(List.of("Q1"), resolution.qids(),
                "a dependency rebuilt in this run supplies its current published boundary");
    }

    @Test void aPublicationCarriesExpandedMembersWithoutRewritingTheTransformationOutput()
            throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel owner = new GeneratedProjectModel();
        owner.name("Positions");
        owner.rootClass().className("Position");
        GeneratedClassModel output = new GeneratedClassModel("PositionWithHolders");
        output.baseClassName("Position");
        output.populationMode(ClassPopulationMode.MATERIALIZED_TRANSFORM);
        owner.addClass(output);
        TransformationClassSource transformation = new TransformationClassSource();
        transformation.inputClassReference(owner.rootClass().declarationId(), "Position");
        transformation.addStep(TransformationStep.filter(
                "holderCount", FilterOperator.GREATER_THAN, 0, null));
        output.transformationSource(transformation);
        PopulationSelection published = new PopulationSelection("PositionsForHistory");
        published.className(output.className());
        published.instanceQids(List.of("Q1", "Q3"));
        owner.addSelection(published);
        new GeneratedProjectModelStore().save(owner, storage.modelFile(owner.name()));
        storage.reconcileConstructs(owner.name(), ConstructInventory.of(owner), "input");

        WikidataDynamicObject held = position("Q1", 7);
        WikidataDynamicObject predecessor = position("Q3", 0); // reached by the expansion
        MaterializedPopulationStore.save(owner, output, List.of(held), storage, "input");
        MaterializedPopulationStore.publish(owner, published, output,
                List.of(held, predecessor), storage, "input");

        assertEquals(List.of("Q1"), MaterializedPopulationStore.load(owner, output, storage)
                        .stream().map(WikidataDynamicObject::getIdentifier).toList(),
                "the transformation's output is still only what its filter kept");
        GeneratedProjectModel consumer = new GeneratedProjectModel();
        consumer.name("History");
        consumer.rootClass().className("OfficeHolding");
        consumer.rootClass().membership(EntityBound.vocabulary("PositionsForHistory"));
        GeneratedClassModel imported = output.copy();
        imported.importedFrom(owner.name());
        consumer.addClass(imported);
        PopulationSelection importedSelection = published.copy();
        importedSelection.importedFrom(owner.name());
        consumer.addSelection(importedSelection);

        ImportedMaterializedPopulationInputs inputs =
                ImportedMaterializedPopulationInputs.resolve(consumer, storage);

        assertEquals(List.of("Q1", "Q3"), inputs.membersFor("PositionWithHolders").stream()
                        .map(WikidataDynamicObject::getIdentifier).toList(),
                "the importer receives the expanded publication");
    }

    @Test void anUnpublishedPopulationIsRefusedEvenWhenTheTransformationRan() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel owner = new GeneratedProjectModel();
        owner.name("Positions");
        owner.rootClass().className("Position");
        GeneratedClassModel output = new GeneratedClassModel("PositionWithHolders");
        output.baseClassName("Position");
        output.populationMode(ClassPopulationMode.MATERIALIZED_TRANSFORM);
        owner.addClass(output);
        TransformationClassSource transformation = new TransformationClassSource();
        transformation.inputClassReference(owner.rootClass().declarationId(), "Position");
        transformation.addStep(TransformationStep.filter(
                "holderCount", FilterOperator.GREATER_THAN, 0, null));
        output.transformationSource(transformation);
        PopulationSelection published = new PopulationSelection("PositionsForHistory");
        published.className(output.className());
        published.instanceQids(List.of("Q1"));
        owner.addSelection(published);
        new GeneratedProjectModelStore().save(owner, storage.modelFile(owner.name()));
        storage.reconcileConstructs(owner.name(), ConstructInventory.of(owner), "input");
        MaterializedPopulationStore.save(owner, output, List.of(position("Q1", 7)), storage,
                "input");
        GeneratedProjectModel consumer = new GeneratedProjectModel();
        consumer.name("History");
        consumer.rootClass().className("OfficeHolding");
        consumer.rootClass().membership(EntityBound.vocabulary("PositionsForHistory"));
        GeneratedClassModel imported = output.copy();
        imported.importedFrom(owner.name());
        consumer.addClass(imported);
        PopulationSelection importedSelection = published.copy();
        importedSelection.importedFrom(owner.name());
        consumer.addSelection(importedSelection);

        IllegalStateException refused = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalStateException.class,
                () -> ImportedMaterializedPopulationInputs.resolve(consumer, storage));
        assertTrue(refused.getMessage().contains("has not been published"),
                refused.getMessage());
    }

    /** A publication is the selection's typed payload, not a larger cache from which an
     *  importer may silently take a subset. After a selection shrinks, the old artifact
     *  must be refused until its owner republishes it. */
    @Test void extraPublishedRootsAreRefusedAfterTheSelectionShrinks() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel owner = new GeneratedProjectModel();
        owner.name("Positions");
        owner.rootClass().className("Position");
        GeneratedClassModel output = new GeneratedClassModel("PositionWithHolders");
        output.baseClassName("Position");
        output.populationMode(ClassPopulationMode.MATERIALIZED_TRANSFORM);
        owner.addClass(output);
        TransformationClassSource transformation = new TransformationClassSource();
        transformation.inputClassReference(owner.rootClass().declarationId(), "Position");
        transformation.addStep(TransformationStep.filter(
                "holderCount", FilterOperator.GREATER_THAN, 0, null));
        output.transformationSource(transformation);
        PopulationSelection published = new PopulationSelection("PositionsForHistory");
        published.className(output.className());
        published.instanceQids(List.of("Q1"));
        owner.addSelection(published);
        new GeneratedProjectModelStore().save(owner, storage.modelFile(owner.name()));
        storage.reconcileConstructs(owner.name(), ConstructInventory.of(owner), "input");
        MaterializedPopulationStore.publish(owner, published, output,
                List.of(position("Q1", 7), position("Q2", 3)), storage, "input");

        GeneratedProjectModel consumer = new GeneratedProjectModel();
        consumer.name("History");
        consumer.rootClass().className("OfficeHolding");
        consumer.rootClass().membership(EntityBound.vocabulary("PositionsForHistory"));
        GeneratedClassModel imported = output.copy();
        imported.importedFrom(owner.name());
        consumer.addClass(imported);
        PopulationSelection importedSelection = published.copy();
        importedSelection.importedFrom(owner.name());
        consumer.addSelection(importedSelection);

        IllegalStateException refused = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalStateException.class,
                () -> ImportedMaterializedPopulationInputs.resolve(consumer, storage));

        assertTrue(refused.getMessage().contains("does not exactly match"),
                refused.getMessage());
        assertTrue(refused.getMessage().contains("extra 1 (first: Q2)"),
                refused.getMessage());
    }

    private static WikidataDynamicObject position(String qid, int holders) {
        WikidataDynamicObject value = new WikidataDynamicObject(qid, qid);
        value.assignClass("PositionWithHolders");
        value.put("holderCount", holders);
        return value;
    }
}
