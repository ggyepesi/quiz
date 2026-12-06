package domain.build;

import dataset.DomainStorage;
import domain.persistence.ProjectSaveGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.config.GeneratedProjectModel;
import domain.curation.CuratedInstance;
import domain.curation.ManualCuration;
import domain.transform.EditableGroup;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.TransformController;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Saving a project is an operation with no window in it: it plans every file before
 * writing, the plan names exactly what the write produces, and a caller decides about
 * the warnings. The desktop Save is one caller; a headless build is another.
 */
class ProjectSaveTest {

    @TempDir Path root;

    @Test void aConfirmedPlanCannotOverwriteASnapshotSavedAfterItWasPrepared() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q1")), null, List.of()),
                storage).write();
        var loaded = ProjectSaveGuard.capture(storage, model.name());
        var pending = ProjectSave.plan(new ProjectSave.Input(
                model, run(model, member("Q2")), null, List.of()), storage, loaded);

        ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q3")), null, List.of()),
                storage).write();
        var snapshot = storage.snapshotFile(model.name()).toPath();
        var config = storage.modelFile(model.name()).toPath();
        var registry = storage.registryFile().toPath();
        String savedSnapshot = Files.readString(snapshot);
        String savedConfig = Files.readString(config);
        String savedRegistry = Files.readString(registry);

        var conflict = assertThrows(ProjectSaveGuard.Conflict.class, pending::write);
        assertTrue(conflict.getMessage().contains(snapshot.toString()));
        assertEquals(savedSnapshot, Files.readString(snapshot));
        assertEquals(savedConfig, Files.readString(config));
        assertEquals(savedRegistry, Files.readString(registry));
    }

    @Test void editedTreesReplaceTheirSavedScopeAndKeepCuratedReferences() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        var other = model.getOrCreateClass("Planet");
        var star = member("Q1");
        var planet = new WikidataDynamicObject("Q2", "Planet");
        planet.type(other.className());
        var run = run(model, star, planet);
        var otherRoot = new EditableGroup("All Planet");
        otherRoot.addGroup(new EditableGroup("Keep this group"));
        ProjectSave.plan(new ProjectSave.Input(model, run, null, List.of(), List.of(),
                List.of(new WikidataDynamicObjectJsonStore.LoadedGroupRoot(other.className(),
                        domain.transform.app.ViewableToWdo.pool(List.of(otherRoot)).getFirst()))),
                storage).write();

        var snapshot = storage.snapshotFile(model.name());
        var curation = ManualCuration.forSnapshot(snapshot);
        curation.putInstance(new CuratedInstance("Star", "table-1", "Curated star", List.of(), null));
        curation.save();

        var modelFile = storage.modelFile(model.name());
        var controller = new TransformController(DomainCatalog.openProject(snapshot, modelFile, storage), null);
        var rootGroup = (EditableGroup) controller.groupRoot("Star");
        var group = controller.addManualGroup(rootGroup, "Selected stars");
        group.replaceMembers(controller.domain().instancesOf("Star"));
        ProjectSave.plan(new ProjectSave.Input(model, null, null, List.of(), List.of(),
                controller.editedGroupRoots(List.of("Star"))), storage).write();

        var saved = ProjectLoad.read(snapshot);
        assertEquals(List.of("Q1", "Q2"), saved.memberRoots().stream()
                .map(WikidataDynamicObject::getIdentifier).sorted().toList());
        assertTrue(saved.objects().stream().filter(value -> "table-1".equals(value.getIdentifier()))
                .noneMatch(WikidataDynamicObject::hasTypeStamp));
        var reloaded = DomainCatalog.openProject(snapshot, modelFile, storage);
        var selected = reloaded.groupRoot("Star").getChildren().stream()
                .filter(value -> "Selected stars".equals(value.getDisplayName())).findFirst().orElseThrow();
        assertEquals(List.of("Q1", "table-1"), selected.getMembers().stream()
                .map(objectview.Viewable::getIdentifier).sorted().toList());
        assertTrue(selected.getMembers().stream().allMatch(value -> reloaded.isInstanceOf(value, "Star")));
        assertTrue(reloaded.groupRoot("Planet").getChildren().stream()
                .anyMatch(value -> "Keep this group".equals(value.getDisplayName())));

        var reloadedController = new TransformController(reloaded, null);
        var reloadedRoot = (EditableGroup) reloadedController.groupRoot("Star");
        assertTrue(reloadedController.removeGroup("Star", (EditableGroup) reloadedRoot.getChild("Selected stars")));
        ProjectSave.plan(new ProjectSave.Input(model, null, null, List.of(), List.of(),
                reloadedController.editedGroupRoots(List.of("Star"))), storage).write();
        var afterRemoval = DomainCatalog.openProject(snapshot, modelFile, storage);
        assertTrue(afterRemoval.groupRoot("Star").getChildren().isEmpty());
        assertEquals(2, afterRemoval.instancesOf("Star").size());
    }

    /** Generation used to delete its recovery graph right after mapping, before the
     *  project save. A save the concurrency guard then refused left a long acquisition
     *  only in memory. The graph now survives until a save of the same model succeeds. */
    @Test void aRefusedSaveKeepsTheRecoveryGraphUntilASaveOfItsModelSucceeds() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q1")), null, List.of()),
                storage).write();
        var stale = ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q2")),
                null, List.of()), storage, ProjectSaveGuard.capture(storage, model.name()));
        ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q3")), null, List.of()),
                storage).write();
        GenerationRecoveryStore recovery = recovery(storage, model, DomainSave.signature(model));

        assertThrows(ProjectSaveGuard.Conflict.class, stale::write);
        assertTrue(recovery.canResume(model), "a refused save keeps the run resumable");

        ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q2")), null, List.of()),
                storage).write();
        assertFalse(recovery.snapshotFile().exists(), "the save that persists the run ends it");
    }

    @Test void aGroupOnlySaveKeepsTheRecoveryGraph() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q1")), null, List.of()),
                storage).write();
        var recovery = recovery(storage, model, DomainSave.signature(model));
        var group = new EditableGroup("All stars");
        group.addGroup(new EditableGroup("Selected stars"));
        var edited = new WikidataDynamicObjectJsonStore.LoadedGroupRoot("Star",
                domain.transform.app.ViewableToWdo.pool(List.of(group)).getFirst());
        ProjectSave.plan(new ProjectSave.Input(model, null, null, List.of(), List.of(),
                List.of(edited)), storage).write();

        assertTrue(recovery.canResume(model));
        assertEquals(1, ProjectLoad.read(storage.snapshotFile(model.name())).groupRootBindings().size());
    }

    @Test void aSaveOfAnotherModelLeavesARecoveryGraphItDidNotProduce() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        GenerationRecoveryStore recovery = recovery(storage, model, "another model signature");

        ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q1")), null, List.of()),
                storage).write();

        assertTrue(recovery.snapshotFile().exists());
    }

    private static GenerationRecoveryStore recovery(DomainStorage storage,
            GeneratedProjectModel model, String signature) throws Exception {
        Files.createDirectories(storage.generationRecoveryFile(model.name()).toPath().getParent());
        Files.writeString(storage.generationRecoveryFile(model.name()).toPath(), "{}");
        Files.writeString(storage.generationRecoveryMetadataFile(model.name()).toPath(),
                "{\"modelSignature\":\"" + signature + "\"}");
        return GenerationRecoveryStore.in(storage, model.name());
    }

    @Test void savingAgainUsesTheVersionThatThisSessionWrote() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        var guard = ProjectSaveGuard.newProject(storage, model.name());
        for (String qid : List.of("Q1", "Q2")) {
            ProjectSave.plan(new ProjectSave.Input(model, run(model, member(qid)), null, List.of()),
                    storage, guard).write();
        }
        assertTrue(new WikidataDynamicObjectJsonStore().load(storage.snapshotFile(model.name()))
                .stream().anyMatch(value -> value.qid().equals("Q2")));
    }

    /** Every line the plan shows names a file the write then produces — the dialog and
     *  the write are one expression, not two that agree. */
    @Test void thePlanNamesExactlyTheFilesTheWriteProduces() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        domain.config.GeneratedClassModel graph = model.getOrCreateClass("StarGraph");
        graph.classKind(domain.config.ClassKind.GRAPH);
        graph.graphSource(new domain.config.GraphClassSource(
                new domain.datasource.graph.GraphDiscoveryConfiguration.StartNode("Star", "",
                        domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(new domain.datasource.graph.GraphDiscoveryConfiguration.NextNode(
                        new domain.datasource.graph.GraphRelation("wikidata", "P31"),
                        domain.datasource.graph.GraphTraversalDirection.OUTGOING,
                        domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                        "Star", null))));
        GraphDiscoveryResultStore.Artifact annotations = annotationSet(model);

        ProjectSave save = ProjectSave.plan(new ProjectSave.Input(model,
                run(model, member("Q1"), member("Q2")), null, List.of(annotations)), storage);
        List<String> planned = save.planLines();
        ProjectSave.Result result = save.write();

        List<File> files = List.of(storage.modelFile(model.name()),
                storage.ruleTreeFile(model.name()), storage.snapshotFile(model.name()),
                storage.registryFile(), storage.countsFile(model.name()),
                GraphDiscoveryResultStore.destination(storage, model.name(), "StarGraph"),
                storage.constructManifestFile(model.name()));
        for (File file : files) {
            assertTrue(file.isFile(), "written: " + file);
            assertTrue(planned.stream().anyMatch(line -> line.contains(file.getPath())),
                    "planned: " + file + " in " + planned);
            assertTrue(result.report().stream().anyMatch(line -> line.contains(file.getPath())),
                    "reported: " + file);
        }
        assertEquals(2, result.instancesWritten());
        assertTrue(save.warnings().isEmpty());
    }

    /** A model's snapshot is local working data: registered so it can be loaded, but not
     *  served. */
    @Test void aModelIsRegisteredButNotServed() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        model.projectKind(GeneratedProjectModel.ProjectKind.MODEL);

        ProjectSave save = ProjectSave.plan(new ProjectSave.Input(model,
                run(model, member("Q1")), null, List.of()), storage);
        save.write();

        assertTrue(save.planLines().stream().anyMatch(line -> line.startsWith("Registry")
                && line.contains("not served")));
        assertFalse(domain.persistence.DatasetRegistry.load(storage.registryFile())
                .datasets().getFirst().served());
        assertTrue(storage.snapshotFile(model.name()).isFile());
    }

    /** A domain turned into a model keeps one registry row, no longer served — the same
     *  state TransformApp's save writes for a model — and keeps its local instances. */
    @Test void changingADomainToAModelStopsServingItWithoutLosingItsRow()
            throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        ProjectSave.plan(new ProjectSave.Input(model,
                run(model, member("Q1")), null, List.of()), storage).write();
        assertTrue(domain.persistence.DatasetRegistry.load(storage.registryFile())
                .datasets().getFirst().served());

        model.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        ProjectSave save = ProjectSave.plan(new ProjectSave.Input(model,
                run(model, member("Q1")), null, List.of()), storage);
        assertTrue(save.planLines().stream().anyMatch(line -> line.contains("not served")),
                save.planLines().toString());
        save.write();

        List<domain.persistence.DatasetRegistry.Dataset> rows =
                domain.persistence.DatasetRegistry.load(storage.registryFile()).datasets();
        assertEquals(1, rows.size());
        assertFalse(rows.getFirst().served());
        assertTrue(storage.snapshotFile(model.name()).isFile(),
                "the model keeps its local working instances");
    }

    /**
     * With nothing loaded, Save writes the saved snapshot again under the current
     * inventory — a class renamed since that Save keeps its members (#309).
     */
    @Test void withNoRunTheSavedSnapshotIsReprojectedAndARenameKeepsItsMembers()
            throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q1"), member("Q2")),
                null, List.of()), storage).write();

        model.renameClass("Star", "CelestialBody");
        ProjectSave.Result result = ProjectSave.plan(
                new ProjectSave.Input(model, null, null, List.of()), storage).write();

        assertEquals(2, result.instancesWritten());
        assertTrue(new WikidataDynamicObjectJsonStore().load(storage.snapshotFile(model.name()))
                .stream().allMatch(value -> value.directClassNames().contains("CelestialBody")));
    }

    /** A headless caller holding a run made before a rename gets the same restamp the
     *  desktop applies; the operation does not rely on the window having done it. */
    @Test void aRunStampedBeforeARenameIsSavedUnderTheNewName() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        ProjectSave.Run run = run(model, member("Q1"));
        model.renameClass("Star", "CelestialBody");

        ProjectSave.Result result = ProjectSave.plan(
                new ProjectSave.Input(model, run, null, List.of()), storage).write();

        assertEquals(1, result.instancesWritten());
    }

    @Test void freshlyGeneratedInstancesOfARenamedClassReplaceTheOldSnapshot() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q1")), null, List.of()), storage).write();

        model.renameClass("Star", "CelestialBody");
        var generated = new WikidataDynamicObject("Q2", "A newly generated body");
        generated.type("CelestialBody");
        var save = ProjectSave.plan(new ProjectSave.Input(model, run(model, generated), null, List.of()), storage);

        assertTrue(save.warnings().isEmpty(), save.warnings().toString());
        assertEquals(1, save.write().instancesWritten());
        assertEquals(List.of("Q2"), ProjectLoad.read(storage.snapshotFile(model.name())).memberRoots()
                .stream().map(WikidataDynamicObject::getIdentifier).toList());
    }

    /** What the desktop asks about is data a headless caller can decide on. */
    @Test void staleInstancesAndDroppedTypesAreWarningsNotDialogs() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        WikidataDynamicObject other = new WikidataDynamicObject("Q9", "Other");
        other.type("Galaxy");
        model.getOrCreateClass("Galaxy");
        ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q1"), other),
                null, List.of()), storage).write();

        GeneratedProjectModel before = model.copy();
        model.rootClass().generationDepth(model.rootClass().generationDepth() + 1);
        ProjectSave save = ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(member("Q1")), List.of(), null, before),
                null, List.of()), storage);

        assertEquals(List.of(ProjectSave.Warning.Kind.STALE_INSTANCES,
                        ProjectSave.Warning.Kind.TYPES_DROPPED),
                save.warnings().stream().map(ProjectSave.Warning::kind).toList());
        assertTrue(save.warnings().get(1).message().contains("Galaxy"));
    }

    @Test void theSaveWarningMatchesTopLevelClassesAfterMergingReferenceCopies() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        model.getOrCreateClass("NamedStar");
        model.getOrCreateClass("Galaxy");
        var previous = member("Q1");
        previous.assignClass("NamedStar");
        var galaxy = new WikidataDynamicObject("Q1", "A galaxy");
        galaxy.type("Galaxy");
        ProjectSave.plan(new ProjectSave.Input(model, run(model, previous, galaxy),
                null, List.of()), storage).write();

        var primary = member("Q1");
        var referenceCopy = member("Q1");
        referenceCopy.assignClass("NamedStar");
        primary.put("related", List.of(referenceCopy, galaxy));

        var save = ProjectSave.plan(new ProjectSave.Input(model, run(model, primary),
                null, List.of()), storage);
        assertEquals(List.of(ProjectSave.Warning.Kind.TYPES_DROPPED),
                save.warnings().stream().map(ProjectSave.Warning::kind).toList());
        String warning = save.warnings().getFirst().message();
        assertTrue(warning.contains("Galaxy"), warning);
        assertFalse(warning.contains("NamedStar"), warning);

        save.write();
        var saved = ProjectLoad.read(storage.snapshotFile(model.name()));
        assertEquals(java.util.Set.of("Star", "NamedStar"),
                DomainSave.stampedTypes(saved.memberRoots()));
        assertTrue(DomainSave.stampedTypes(saved.objects()).contains("Galaxy"));
    }

    @Test void replacingAnOldBaseStampWithItsConcreteSubclassIsNotATypeDrop()
            throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        domain.config.GeneratedClassModel creature =
                new domain.config.GeneratedClassModel("Creature");
        model.addClass(creature);
        domain.config.GeneratedClassModel animal =
                new domain.config.GeneratedClassModel("Animal");
        animal.baseClassName("Creature");
        animal.membership(domain.config.EntityBound.relation(
                "P31", List.of("Q16521"), false));
        model.addClass(animal);
        WikidataDynamicObject old = new WikidataDynamicObject("Q1", "Old creature");
        old.type("Creature");
        ProjectSave.plan(new ProjectSave.Input(model, run(model, old), null, List.of()),
                storage).write();

        WikidataDynamicObject regenerated =
                new WikidataDynamicObject("Q1", "Concrete animal");
        regenerated.type("Animal");
        ProjectSave save = ProjectSave.plan(new ProjectSave.Input(
                model, run(model, regenerated), null, List.of()), storage);

        assertTrue(domain.config.MembershipPattern.schemaOnlyBase(creature, model));
        assertTrue(save.warnings().stream().noneMatch(warning ->
                warning.kind() == ProjectSave.Warning.Kind.TYPES_DROPPED),
                save.warnings().toString());
    }

    private static GeneratedProjectModel domain() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.name("Stars");
        model.rootClass().className("Star");
        return model;
    }

    private static ProjectSave.Run run(GeneratedProjectModel model,
                                       WikidataDynamicObject... members) {
        return new ProjectSave.Run(List.of(members), List.of(), null, model.copy());
    }

    private static WikidataDynamicObject member(String qid) {
        WikidataDynamicObject value = new WikidataDynamicObject(qid, "Star " + qid);
        value.type("Star");
        return value;
    }

    private static GraphDiscoveryResultStore.Artifact annotationSet(GeneratedProjectModel model) {
        WikidataDynamicObject annotation = new WikidataDynamicObject("Q2", "Star Q2");
        annotation.type("StarGraph");
        annotation.put(GraphDiscoveryResultStore.GRAPH_DECISION, "Accepted");
        List<WikidataDynamicObject> annotations = List.of(annotation);
        return new GraphDiscoveryResultStore.Artifact(model.name(), "StarGraph", "Star",
                annotations, List.of(), new SnapshotDomain(annotations,
                        GraphDiscoveryResultStore.fieldGraph("StarGraph", "Star", annotations)));
    }
}
