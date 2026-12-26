package domain.build;

import dataset.DomainStorage;
import domain.persistence.ProjectSaveGuard;
import domain.provenance.WikidataRelationRouteMatch;
import domain.provenance.WikidataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedClassModel;
import domain.config.FieldCardinality;
import domain.config.GroupTemplate;
import domain.curation.CuratedInstance;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.ManualCuration;
import domain.datasource.schema.FieldType;
import domain.transform.EditableGroup;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.TransformController;
import objectview.Viewable;
import objectview.field.FieldSet;
import objectview.group.ViewableGroup;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Saving a project is an operation with no window in it: it plans every file before
 * writing, the plan names exactly what the write produces, and a caller decides about
 * the warnings. The desktop Save is one caller; a headless build is another.
 */
class ProjectSaveTest {

    @TempDir Path root;

    @Test void templateGroupsKeepTheirDirectLinksAndSharedNodesWhenSavedAndReopened() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        var descriptionClass = new GeneratedClassModel("ConstellationGroup");
        descriptionClass.addField("stars", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Star");
        descriptionClass.addField("children", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName(descriptionClass.className());
        model.addClass(descriptionClass);
        var template = new GroupTemplate("constellations", "Constellations", descriptionClass.declarationId(),
                "", "stars", "children", true, List.of());
        model.putGroupTemplate(template);

        var star = member("Q1");
        var otherStar = member("Q4");
        var left = describedGroup("Q2", "Left", descriptionClass);
        var child = describedGroup("Q1", "Shared", descriptionClass);
        left.put("children", List.of(child));
        child.put("stars", List.of(star));
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        var curation = ManualCuration.forSnapshot(snapshot);
        curation.putInstance(new CuratedInstance(descriptionClass.className(), "curated:right", "Right",
                List.of(CuratedInstance.FieldValue.references("children",
                        List.of(new CuratedInstance.Reference(descriptionClass.className(), "Q1")))), null));
        curation.save();
        ProjectSave.plan(new ProjectSave.Input(model, run(model, star, otherStar, left, child), null, List.of()),
                storage).write();

        var saved = ProjectLoad.read(snapshot).templateGroups().getFirst();
        assertEquals(3, saved.nodes().size());
        assertEquals(List.of(), saved.nodes().stream().filter(node -> node.label().equals("Left"))
                .findFirst().orElseThrow().members(), "Only direct members are saved");

        // Change the ordinary source field separately from the already published group.
        var loaded = ProjectLoad.load(model, storage, snapshot, null).run();
        var newSourceMember = loaded.dynamicObjects().stream().filter(value -> "Q4".equals(value.getIdentifier()))
                .findFirst().orElseThrow();
        loaded.dynamicObjects().stream().filter(value -> "Shared".equals(value.getDisplayName()))
                .findFirst().orElseThrow().put("stars", List.of(newSourceMember));
        var loadedRun = new ProjectSave.Run(loaded.dynamicObjects(), loaded.loadedDeclarations(),
                loaded.selfReferenceAudit().ledger(), loaded.modelSnapshot(), loaded.generatedFromSignature(),
                loaded.templateGroups());
        ProjectSave.plan(new ProjectSave.Input(model, loadedRun, null, List.of()), storage).write();

        var reopened = DomainCatalog.openProject(snapshot, modelFile, storage);
        var outline = ConfiguredGroups.presentationBindings(reopened).getFirst().root();
        var savedLeft = group(outline, "Left");
        var savedRight = group(outline, "Right");
        var savedChild = group(savedLeft, "Shared");
        assertSame(savedChild, group(savedRight, "Shared"));
        var stars = reopened.instancesOf("Star");
        var savedStar = stars.stream().filter(value -> "Q1".equals(value.getIdentifier())).findFirst().orElseThrow();
        var otherSavedStar = stars.stream().filter(value -> "Q4".equals(value.getIdentifier())).findFirst().orElseThrow();
        assertSame(savedStar, savedChild.getMembers().iterator().next());
        assertSame(savedChild.getMembers().iterator().next(), savedLeft.getMembers().iterator().next());
        assertEquals("Shared", savedChild.description().getDisplayName());
        assertEquals(List.of(otherSavedStar), FieldSet.of(savedChild.description()).read("stars"));
    }

    @Test void oneDescriptionUnitesSourceRecordsAndItsRemovalAlsoRemovesTheSavedOutline() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        var source = model.getOrCreateClass("SourceRow");
        source.addField("subject", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Star");
        source.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Star");
        var template = new GroupTemplate("Stars by description", source, "subject", "members", "");
        model.putGroupTemplate(template);
        var description = member("Q1");
        var first = member("Q2");
        var second = member("Q3");
        var firstRow = describedGroup("Q4", "First source", source);
        var secondRow = describedGroup("Q5", "Second source", source);
        firstRow.put("subject", description);
        secondRow.put("subject", description);
        firstRow.put("members", List.of(first));
        secondRow.put("members", List.of(second));
        ProjectSave.plan(new ProjectSave.Input(model,
                run(model, description, first, second, firstRow, secondRow), null, List.of()), storage).write();

        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        var saved = ProjectLoad.read(snapshot).templateGroups().getFirst().nodes();
        assertEquals(1, saved.size());
        assertEquals(model.rootClass().declarationId() + "/Q1", saved.getFirst().id());
        var reopened = DomainCatalog.openProject(snapshot, modelFile, storage);
        var node = ConfiguredGroups.presentationBindings(reopened).getFirst().root().getChildren().iterator().next();
        assertEquals(List.of("Q2", "Q3"), node.getMembers().stream().map(Viewable::getIdentifier).toList());
        assertSame(node, ConfiguredGroups.membershipTarget(reopened, "SourceRow", "Q5", "members").group());

        assertTrue(model.removeGroupTemplate(template.id()));
        ProjectSave.plan(new ProjectSave.Input(model, null, null, List.of()), storage).write();
        assertTrue(ProjectLoad.read(snapshot).templateGroups().isEmpty());
        assertTrue(ConfiguredGroups.presentationBindings(DomainCatalog.openProject(snapshot, modelFile, storage)).isEmpty());
    }

    @Test void textDescriptionsShareMembershipOnlyWithinTheirParentScope() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        var rows = model.getOrCreateClass("SourceRow");
        rows.addField("caption", FieldType.STRING, FieldCardinality.SINGLE);
        rows.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Star");
        rows.addField("subgroups", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("SourceRow");
        model.putGroupTemplate(new GroupTemplate("Names by region", rows, "caption", "members", "subgroups"));
        var first = member("Q1");
        var second = member("Q2");
        var third = member("Q3");
        var west = describedGroup("Q4", "West source record", rows);
        var east = describedGroup("Q5", "East source record", rows);
        west.put("caption", "West");
        east.put("caption", "East");
        var westEnglish = describedGroup("Q6", "First western record", rows);
        var westAlsoEnglish = describedGroup("Q7", "Second western record", rows);
        var eastEnglish = describedGroup("Q8", "Eastern record", rows);
        for (var row : List.of(westEnglish, westAlsoEnglish, eastEnglish)) row.put("caption", "English");
        westEnglish.put("members", List.of(first));
        westAlsoEnglish.put("members", List.of(second));
        eastEnglish.put("members", List.of(third));
        west.put("subgroups", List.of(westEnglish, westAlsoEnglish));
        east.put("subgroups", List.of(eastEnglish));
        var snapshot = storage.snapshotFile(model.name());
        ProjectSave.plan(new ProjectSave.Input(model,
                run(model, first, second, third, west, east, westEnglish, westAlsoEnglish, eastEnglish),
                null, List.of()), storage).write();

        var domain = DomainCatalog.openProject(snapshot, storage.modelFile(model.name()), storage);
        var rootGroup = ConfiguredGroups.presentationBindings(domain).getFirst().root();
        var westNode = group(rootGroup, "West");
        var western = group(westNode, "English");
        var eastern = group(group(rootGroup, "East"), "English");
        assertEquals(1, westNode.getChildren().size(), "same caption and parent produce one child");
        assertEquals(List.of("Q1", "Q2"), western.getMembers().stream().map(Viewable::getIdentifier).toList());
        assertEquals(List.of("Q3"), eastern.getMembers().stream().map(Viewable::getIdentifier).toList());
        assertFalse(western.getIdentifier().equals(eastern.getIdentifier()));
        assertNull(western.description(), "text is a caption with no instance card");
        assertSame(western, ConfiguredGroups.membershipTarget(domain, "SourceRow", "Q7", "members").group());
    }

    @Test void aPreviouslyAcceptedSourceCorrectionAlsoReachesItsSavedGroup() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        var source = model.getOrCreateClass("Constellation");
        source.addField("stars", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Star");
        model.putGroupTemplate(new GroupTemplate("Constellations", source, "", "stars", ""));
        var first = member("Q1");
        var second = member("Q2");
        var row = describedGroup("Q3", "Orion", source);
        row.put("stars", List.of(first));
        var snapshot = storage.snapshotFile(model.name());
        ProjectSave.plan(new ProjectSave.Input(model, run(model, first, second, row), null, List.of()), storage).write();

        var curation = ManualCuration.forSnapshot(snapshot);
        curation.put("Constellation", "Q3", "stars", "Q2", Correction.MANUAL, Correction.REFERENCE_COLLECTION,
                CorrectionPolicy.ADD_TO_COLLECTION, null, "Star");
        curation.save();

        var reopened = DomainCatalog.openProject(snapshot, storage.modelFile(model.name()), storage);
        var savedGroup = group(ConfiguredGroups.presentationBindings(reopened).getFirst().root(), "Orion");
        assertEquals(List.of("Q1", "Q2"), savedGroup.getMembers().stream().map(Viewable::getIdentifier).toList());
    }

    private static ViewableGroup<?> group(ViewableGroup<?> parent, String label) {
        return parent.getChildren().stream().filter(child -> label.equals(child.getDisplayName()))
                .findFirst().orElseThrow();
    }

    private static WikidataDynamicObject describedGroup(String id, String label, GeneratedClassModel type) {
        var value = new WikidataDynamicObject(id, label);
        value.type(type.className());
        return value;
    }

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

    @Test void acceptingAnEmptyClassResultClearsTheLastSavedMembers() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = domain();
        ProjectSave.plan(new ProjectSave.Input(model, run(model, member("Q1")), null, List.of()), storage).write();
        var recovery = recovery(storage, model, DomainSave.signature(model));
        ProjectSave.planClassUpdate(new ProjectSave.Input(model, run(model, member("Q2")), null, List.of()),
                storage, ProjectSaveGuard.capture(storage, model.name())).write();
        assertTrue(recovery.canResume(model), "a class save leaves the domain generation recovery available");
        var plan = ProjectSave.planClassUpdate(new ProjectSave.Input(model, run(model), null, List.of()),
                storage, ProjectSaveGuard.capture(storage, model.name()));
        var snapshot = storage.snapshotFile(model.name());
        assertTrue(plan.planLines().stream().anyMatch(line -> line.startsWith("Instances: 0 -> ")
                && line.endsWith(snapshot.getPath())));
        assertEquals(0, plan.write().instancesWritten());
        assertTrue(new WikidataDynamicObjectJsonStore().load(snapshot).isEmpty());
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
        var star = member("Q1");
        var proof = new WikidataRelationRouteMatch("Star", "companions", "companion", "Has companion",
                new WikidataSource("Q2", "Companion"), WikidataRelationRouteMatch.Status.RETAINED, List.of("Q1$1"));
        star.addWikidataRelationRouteMatch(proof);
        ProjectSave.plan(new ProjectSave.Input(model, run(model, star, member("Q2")),
                null, List.of()), storage).write();

        model.renameClass("Star", "CelestialBody");
        ProjectSave.Result result = ProjectSave.plan(
                new ProjectSave.Input(model, null, null, List.of()), storage).write();

        assertEquals(2, result.instancesWritten());
        var loaded = new WikidataDynamicObjectJsonStore().load(storage.snapshotFile(model.name()));
        assertTrue(loaded.stream().allMatch(value -> value.directClassNames().contains("CelestialBody")));
        var renamed = loaded.stream().filter(value -> "Q1".equals(value.qid())).findFirst().orElseThrow();
        assertEquals(List.of(proof.withOwnerClass("CelestialBody")),
                renamed.wikidataRelationRouteMatches("CelestialBody", "companions"));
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
