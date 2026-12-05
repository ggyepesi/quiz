package domain.build;

import dataset.DomainStorage;
import domain.compile.transform.SelfReferenceLedger;
import domain.config.GeneratedProjectModel;
import domain.config.PopulationSelection;
import domain.datasource.graph.GraphDiscoveryState;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The expensive final graph survives materialization failure, but not model drift. */
class GenerationRecoveryStoreTest {

    @Test void aMatchingModelCanResumeItsFinalGraphAndSuccessClearsIt(@TempDir Path root)
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.name("History");
        WikidataDynamicObject position = new WikidataDynamicObject("Q1", "Position");
        position.type(model.rootClass().className());
        GenerationRun.Quality quality = GenerationRun.Quality.partial(
                List.of("one unavailable label"), List.of("Q2"));
        GraphCheckpoint checkpoint = GraphCheckpoint.finalGraph(
                List.of(position), List.of(), domain.datasource.graph.GraphDiscoveryState.EMPTY,
                quality, DomainSave.signature(model));

        GenerationRecoveryStore store = GenerationRecoveryStore.in(
                DomainStorage.in(root.toFile()), model.name());
        store.save(model, checkpoint,
                domain.compile.transform.SelfReferenceLedger.EMPTY);

        assertTrue(store.canResume(model));
        GenerationRecoveryStore.Recovered recovered = store.load(model);
        assertEquals(List.of("Q1"), recovered.snapshot().objects().stream()
                .map(WikidataDynamicObject::qid).toList());
        assertEquals(quality, recovered.quality());

        GeneratedProjectModel edited = model.copy();
        edited.rootClass().className("DifferentPosition");
        assertFalse(store.canResume(edited));

        store.clear();
        assertFalse(store.canResume(model));
    }

    @Test void changingAnExplicitPublicationInputInvalidatesRecoveryAndTheSavedSnapshot(@TempDir Path root)
            throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Mammals");
        model.rootClass().className("Mammal");
        var taxon = model.getOrCreateClass("Taxon");
        taxon.importedFrom("Taxonomy");
        var population = new PopulationSelection("PublishedTaxa");
        population.className("Taxon");
        population.importedFrom("Taxonomy");
        population.publishInstances(true);
        population.instanceQids(List.of("Q1"));
        model.addSelection(population);

        var mammal = new WikidataDynamicObject("Q2", "Lion");
        mammal.type("Mammal");
        var checkpoint = GraphCheckpoint.finalGraph(List.of(mammal), List.of(), GraphDiscoveryState.EMPTY,
                GenerationRun.Quality.completeQuality(), DomainSave.signature(model));
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(mammal), List.of(), null, model), null, List.of()), storage).write();
        var recovery = GenerationRecoveryStore.in(storage, model.name());
        recovery.save(model, checkpoint, SelfReferenceLedger.EMPTY);

        assertTrue(recovery.canResume(model));
        model.usePopulationInput(population, true);
        assertFalse(DomainSave.signature(model).isBlank());
        assertFalse(recovery.canResume(model));
        assertThrows(IOException.class, () -> recovery.load(model));
        var loaded = ProjectLoad.load(model, storage, storage.snapshotFile(model.name()), ignored -> { });
        try (var runtime = loaded.run().runtime()) {
            assertTrue(loaded.stale());
        }

        model.usePopulationInput(population, false);
        assertTrue(recovery.canResume(model));
    }
}
