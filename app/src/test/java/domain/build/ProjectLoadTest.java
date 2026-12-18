package domain.build;

import dataset.DomainStorage;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.datasource.schema.FieldType;
import objectview.Viewable;
import objectview.field.FieldSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.runtime.LoadedDeclaration;
import domain.runtime.WikidataDynamicObject;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loading saved instances is an operation with no window in it, and it reads a snapshot
 * the one way Save also reads it.
 *
 * <p>Load lived in the ModelBuilder frame, and Save carried a second copy of its first half
 * for re-saving a snapshot nobody had loaded. Two readings of one file agree only until one
 * of them is changed; the rename fix (#309) had to be made in both.
 */
class ProjectLoadTest {

    @TempDir Path root;

    @Test void aSavedDomainLoadsAsARunWithItsFetchedDeclarations() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        save(model, storage, List.of(new LoadedDeclaration("Star", "label", "P1",
                List.of("Q1", "Q2"))), member("Q1"), member("Q2"));

        ProjectLoad.Loaded loaded = ProjectLoad.load(
                model, storage, storage.snapshotFile(model.name()), null);

        assertEquals(2, loaded.run().instances().size());
        assertEquals(List.of("Star.label:P1"), loaded.run().loadedDeclarations().stream()
                .map(LoadedDeclaration::key).toList());
        assertFalse(loaded.stale(), "loaded through the model that saved it");
        loaded.run().runtime().close();
    }

    @Test void aSavedBareReferenceUsesTheOnlyCompatibleInstanceOfItsQid() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        model.rootClass().addField("parent", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("Star");
        model.rootClass().addField("related", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Star");
        GeneratedClassModel binaryStar = new GeneratedClassModel("BinaryStar");
        binaryStar.baseClassName("Star");
        model.addClass(binaryStar);
        model.addClass(new GeneratedClassModel("Observation"));

        WikidataDynamicObject child = member("Q1");
        WikidataDynamicObject parent = member("Q2");
        parent.type("BinaryStar");
        WikidataDynamicObject observation = new WikidataDynamicObject("Q2", "Observation");
        observation.type("Observation");
        WikidataDynamicObject bare = new WikidataDynamicObject("Q2", "Parent reference");
        WikidataDynamicObject missing = new WikidataDynamicObject("Q3", "Missing reference");
        WikidataDynamicObject ambiguous = new WikidataDynamicObject("Q4", "Ambiguous reference");
        WikidataDynamicObject firstMatch = member("Q4");
        WikidataDynamicObject secondMatch = new WikidataDynamicObject("Q4", "Other star");
        secondMatch.type("BinaryStar");
        child.put("parent", bare);
        child.put("related", List.of(bare, missing, ambiguous, observation, parent));
        save(model, storage, List.of(), child, parent, observation, firstMatch, secondMatch);

        var loaded = ProjectLoad.load(model, storage, storage.snapshotFile(model.name()), null).run();
        try (var runtime = loaded.runtime()) {
            Viewable childCard = instance(loaded, "Star", "Q1");
            Viewable parentCard = instance(loaded, "BinaryStar", "Q2");
            assertSame(parentCard, FieldSet.of(childCard).read("parent"));
            assertEquals(List.of(parentCard), FieldSet.of(childCard).read("related"));
        }
    }

    /** A class renamed since the Save is the same class: its members and its fetched
     *  declarations follow the new name. */
    @Test void aClassRenamedSinceTheSaveKeepsItsMembers() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        save(model, storage, List.of(new LoadedDeclaration("Star", "label", "P1",
                List.of("Q1"))), member("Q1"));

        model.renameClass("Star", "CelestialBody");
        ProjectLoad.Loaded loaded = ProjectLoad.load(
                model, storage, storage.snapshotFile(model.name()), null);

        assertTrue(loaded.run().dynamicObjects().getFirst().directClassNames()
                .contains("CelestialBody"));
        assertEquals("CelestialBody", loaded.run().loadedDeclarations().getFirst().className());
        loaded.run().runtime().close();
    }

    /** The registry records the model a served snapshot came from; loading it through a
     *  changed model says so, as data a headless build can act on. */
    @Test void aSnapshotFromADifferentModelVersionIsReportedStale() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        save(model, storage, List.of(), member("Q1"));

        model.rootClass().generationDepth(model.rootClass().generationDepth() + 1);
        ProjectLoad.Loaded loaded = ProjectLoad.load(
                model, storage, storage.snapshotFile(model.name()), null);

        assertTrue(loaded.stale());
        assertTrue(loaded.staleWarning().contains(storage.snapshotFile(model.name()).getPath()));
        loaded.run().runtime().close();
    }

    /**
     * The exact shape of #315: edit the model, load the saved instances, save. The loaded
     * run is mapped through the edited model, but its instances came from the old one, and
     * that is what the save records — so the snapshot reads stale, and a build regenerates.
     */
    @Test void aSaveAfterALoadRecordsTheModelTheInstancesCameFrom() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        save(model, storage, List.of(), member("Q1"));
        String generatedFrom = storage.savedSnapshotSignature(model.name());

        model.rootClass().generationDepth(model.rootClass().generationDepth() + 1);
        GenerationRun loaded = ProjectLoad.load(
                model, storage, storage.snapshotFile(model.name()), null).run();
        ProjectSave resave = ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(loaded.dynamicObjects(), loaded.loadedDeclarations(), null,
                        loaded.modelSnapshot(), loaded.generatedFromSignature()),
                null, List.of()), storage);

        assertEquals(List.of(ProjectSave.Warning.Kind.STALE_INSTANCES),
                resave.warnings().stream().map(ProjectSave.Warning::kind).toList(),
                "the desktop asks before saving instances older than the model");
        resave.write();
        assertEquals(generatedFrom, storage.savedSnapshotSignature(model.name()),
                "not the edited model the instances were merely mapped through");
        loaded.runtime().close();
    }

    /** A snapshot saved before the producer was recorded makes no claim, and loading and
     *  saving it does not invent one. */
    @Test void anUnrecordedProducerStaysUnrecordedThroughLoadAndSave() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        save(model, storage, List.of(), member("Q1"));
        storage.reconcileConstructs(model.name(),
                domain.config.ConstructInventory.of(model), "");

        GenerationRun loaded = ProjectLoad.load(
                model, storage, storage.snapshotFile(model.name()), null).run();
        assertEquals("", loaded.generatedFromSignature());
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(loaded.dynamicObjects(), loaded.loadedDeclarations(), null,
                        loaded.modelSnapshot(), loaded.generatedFromSignature()),
                null, List.of()), storage).write();

        assertEquals("", storage.savedSnapshotSignature(model.name()));
        loaded.runtime().close();
    }

    /** Save with nothing loaded writes back exactly what Load reads. */
    @Test void saveAndLoadReadTheSnapshotTheSameWay() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = domain();
        save(model, storage, List.of(), member("Q1"), member("Q2"));
        model.renameClass("Star", "CelestialBody");

        ProjectSave resave = ProjectSave.plan(
                new ProjectSave.Input(model, null, null, List.of()), storage);
        ProjectLoad.Projection read =
                ProjectLoad.project(model, storage, storage.snapshotFile(model.name()));

        assertEquals(2, resave.instances());
        assertEquals(2, read.objects().size());
    }

    private static void save(GeneratedProjectModel model, DomainStorage storage,
                             List<LoadedDeclaration> declarations,
                             WikidataDynamicObject... members) throws Exception {
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(members), declarations, null, model.copy()),
                null, List.of()), storage).write();
    }

    private static Viewable instance(GenerationRun run, String type, String id) {
        return run.instances().stream().filter(value -> type.equals(value.typeName())
                && id.equals(value.getIdentifier())).findFirst().orElseThrow();
    }

    private static GeneratedProjectModel domain() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.name("Stars");
        model.rootClass().className("Star");
        return model;
    }

    private static WikidataDynamicObject member(String qid) {
        WikidataDynamicObject value = new WikidataDynamicObject(qid, "Star " + qid);
        value.type("Star");
        return value;
    }
}
