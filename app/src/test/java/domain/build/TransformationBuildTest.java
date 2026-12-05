package domain.build;

import dataset.DomainStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.transform.FilterOperator;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.build.GraphDiscoveryResultStore;
import domain.build.GraphResults;
import domain.build.ProjectSave;
import domain.config.BuildOperation;
import domain.config.ClassKind;
import domain.config.ClassPopulationMode;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GraphClassSource;
import domain.config.PopulationSelection;
import domain.config.TransformationClassSource;
import domain.config.TransformationStep;
import domain.compile.transform.MaterializedPopulationStore;
import work.QueryContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransformationBuildTest {
    @TempDir Path root;

    @Test void aBuildTransformsAndPublishesItsSavedInstanceInput() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = model();
        WikidataDynamicObject one = position("Q1", 2);
        WikidataDynamicObject two = position("Q2", 0);
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(one, two), List.of(), null, model.copy()),
                null, List.of()), storage).write();

        ProjectBuild.Report report = ProjectBuild.run(
                model, storage, new QueryContext(), null);

        assertEquals(ProjectBuild.State.CURRENT, report.outcome());
        assertEquals(List.of(ProjectBuild.Action.RAN, ProjectBuild.Action.RAN, ProjectBuild.Action.RAN),
                report.steps().stream().map(ProjectBuild.Done::action).toList());
        PopulationSelection published = (PopulationSelection)
                model.findSelection("PositionWithHoldersPopulation");
        assertEquals(List.of("Q1"), published.instanceQids());
        assertTrue(storage.materializedPopulationFile(
                model.name(), model.findClass("PositionWithHolders").declarationId()).isFile());
        assertTrue(storage.publishedPopulationFile(
                model.name(), published.declarationId()).isFile(),
                "the publication is the selection's own artifact");
        GeneratedProjectModel saved = new GeneratedProjectModelStore().load(
                storage.modelFile(model.name()));
        assertEquals(List.of("Q1"), ((PopulationSelection) saved.findSelection(
                "PositionWithHoldersPopulation")).instanceQids());
        assertEquals(storage.savedSnapshotSignature(model.name()),
                domain.build.DomainSave.signature(saved),
                "the publication output must not invalidate its producer snapshot");
        assertTrue(ProjectBuild.plan(saved, storage).stream().allMatch(ProjectBuild.Step::runs));
    }

    @Test void dependencyBuildRefreshesTheOwningModelBeforeTheConsumer() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel owner = model();
        ProjectSave.plan(new ProjectSave.Input(owner,
                new ProjectSave.Run(List.of(position("Q1", 2), position("Q2", 0)), List.of(), null,
                        owner.copy()), null, List.of()), storage).write();
        ProjectBuild.run(owner, storage, new QueryContext(), null);

        GeneratedProjectModel changed = new GeneratedProjectModelStore().load(
                storage.modelFile(owner.name()));
        changed.findClass("PositionWithHolders").transformationSource().steps(List.of(
                TransformationStep.filter(
                        "holderCount", FilterOperator.GREATER_THAN, 1, null)));
        new GeneratedProjectModelStore().save(changed, storage.modelFile(changed.name()));

        GeneratedProjectModel consumer = new GeneratedProjectModel();
        consumer.name("History");
        consumer.buildOperations(List.of(BuildOperation.dependency(owner.name())));
        java.util.List<String> log = new java.util.ArrayList<>();
        ProjectBuild.Report report = ProjectBuild.run(
                consumer, storage, new QueryContext(), log::add);

        assertEquals(ProjectBuild.State.CURRENT, report.outcome(), log.toString());
        assertEquals(ProjectBuild.Action.RAN, report.steps().getFirst().action());
        GeneratedProjectModel rebuilt = new GeneratedProjectModelStore().load(
                storage.modelFile(owner.name()));
        GeneratedClassModel rebuiltOutput = rebuilt.findClass("PositionWithHolders");
        assertEquals(MaterializedPopulationStore.signature(
                        rebuiltOutput),
                MaterializedPopulationStore.metadata(rebuilt,
                        rebuiltOutput, storage)
                        .transformationSignature());
    }

    /** Publishing is prepared by its build step but crosses the import boundary only when
     *  Save project succeeds. A later save refusal must leave the previous complete
     *  publication and saved selection together. */
    @Test void aRefusedSaveDoesNotReplaceTheLastCompletePublication() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = model();
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(position("Q1", 2), position("Q2", 0)),
                        List.of(), null, model.copy()), null, List.of()), storage).write();
        assertEquals(ProjectBuild.State.CURRENT, ProjectBuild.run(
                model, storage, new QueryContext(), null).outcome());
        PopulationSelection population = (PopulationSelection)
                model.findSelection("PositionWithHoldersPopulation");

        List<WikidataDynamicObject> changedSnapshot = new java.util.ArrayList<>(
                new WikidataDynamicObjectJsonStore().load(
                        storage.snapshotFile(model.name())));
        WikidataDynamicObject addedAfterTheLastPublication = position("Q3", 4);
        addedAfterTheLastPublication.assignClass("PositionWithHolders");
        changedSnapshot.add(addedAfterTheLastPublication);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(
                changedSnapshot, storage.snapshotFile(model.name()), model);

        model.findClass("PositionWithHolders").transformationSource().steps(List.of(
                TransformationStep.filter(
                        "holderCount", FilterOperator.GREATER_THAN, 1, null)));
        model.rootClass().seedQids().add("Q99");
        BuildOperation transform = model.buildOperations().stream()
                .filter(operation -> operation.kind()
                        == BuildOperation.Kind.RUN_TRANSFORMATION)
                .findFirst().orElseThrow();
        BuildOperation publish = model.buildOperations().stream()
                .filter(operation -> operation.kind()
                        == BuildOperation.Kind.PUBLISH_POPULATION)
                .findFirst().orElseThrow();
        BuildOperation save = model.buildOperations().stream()
                .filter(operation -> operation.kind()
                        == BuildOperation.Kind.SAVE_PROJECT_RESULT)
                .findFirst().orElseThrow();
        model.buildOperations(List.of(transform, publish, save));

        ProjectBuild.Report refused = ProjectBuild.run(
                model, storage, new QueryContext(), null);

        assertEquals(ProjectBuild.State.FAILED, refused.outcome());
        assertEquals(List.of(ProjectBuild.Action.RAN, ProjectBuild.Action.RAN,
                        ProjectBuild.Action.STOPPED),
                refused.steps().stream().map(ProjectBuild.Done::action).toList());
        assertEquals(List.of("Q1"), MaterializedPopulationStore.loadPublished(
                        model, population, storage).stream()
                        .map(WikidataDynamicObject::getIdentifier).toList(),
                "Q3 was only staged; the refused save did not publish it");
        GeneratedProjectModel saved = new GeneratedProjectModelStore().load(
                storage.modelFile(model.name()));
        assertEquals(List.of("Q1"), ((PopulationSelection) saved.findSelection(
                "PositionWithHoldersPopulation")).instanceQids(),
                "the saved selection still describes the last complete publication");
    }

    @Test void previousTransformationMetadataDoesNotBlockAFreshBuild() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = model();
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(position("Q1", 2), position("Q2", 0)), List.of(), null, model.copy()),
                null, List.of()), storage).write();
        var output = model.findClass("PositionWithHolders");
        var metadata = storage.materializedPopulationMetadataFile(model.name(), output.declarationId());
        Files.writeString(metadata.toPath(), "{ not json");

        var report = ProjectBuild.run(model, storage, new QueryContext(), null);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report.toString());
        assertEquals(List.of("Q1"), MaterializedPopulationStore.load(model, output, storage).stream()
                .map(WikidataDynamicObject::getIdentifier).toList());
    }

    @Test void aPopulationIsWrittenWithoutLeavingTemporaryFiles() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = model();
        GeneratedClassModel output = model.findClass("PositionWithHolders");

        List<String> written = MaterializedPopulationStore.save(
                model, output, List.of(position("Q1", 2)), storage, "input");

        assertEquals(List.of("Q1"), MaterializedPopulationStore.load(model, output, storage)
                .stream().map(WikidataDynamicObject::getIdentifier).toList());
        assertEquals("input", MaterializedPopulationStore.metadata(model, output, storage)
                .inputSnapshotSignature());
        for (String path : written) {
            assertTrue(!new java.io.File(path + ".tmp").exists(), path + ".tmp is left behind");
        }
    }

    private static GeneratedProjectModel model() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.name("Positions");
        model.rootClass().className("Position");
        model.rootClass().seedQids().addAll(List.of("Q1", "Q2"));
        GeneratedClassModel output = new GeneratedClassModel("PositionWithHolders");
        output.baseClassName("Position");
        output.populationMode(ClassPopulationMode.MATERIALIZED_TRANSFORM);
        model.addClass(output);
        TransformationClassSource transformation = new TransformationClassSource();
        transformation.inputClassReference(model.rootClass().declarationId(), "Position");
        transformation.addStep(TransformationStep.filter(
                "holderCount", FilterOperator.GREATER_THAN, 0, null));
        output.transformationSource(transformation);
        PopulationSelection population = new PopulationSelection(
                "PositionWithHoldersPopulation");
        population.className(output.className());
        model.addSelection(population);
        model.buildOperations(List.of(
                new BuildOperation(BuildOperation.Kind.RUN_TRANSFORMATION,
                        output.declarationId()),
                new BuildOperation(BuildOperation.Kind.PUBLISH_POPULATION,
                        population.declarationId()),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        return model;
    }

    private static WikidataDynamicObject position(String qid, int holders) {
        WikidataDynamicObject value = new WikidataDynamicObject(qid, qid);
        value.type("Position");
        value.put("holderCount", holders);
        return value;
    }

    private static GraphResults appliedNarrowing(
            GeneratedProjectModel model, DomainStorage storage, GeneratedClassModel graph,
            WikidataDynamicObject accepted, WikidataDynamicObject rejected) throws Exception {
        WikidataDynamicObject yes = annotation(graph.className(), accepted, "Accepted");
        WikidataDynamicObject no = annotation(graph.className(), rejected, "Rejected");
        List<WikidataDynamicObject> annotations = List.of(yes, no);
        GraphDiscoveryResultStore.Artifact plain =
                new GraphDiscoveryResultStore.Artifact(model.name(), graph.className(),
                        "Position", annotations, List.of(accepted, rejected),
                        new SnapshotDomain(annotations,
                                GraphDiscoveryResultStore.fieldGraph(
                                        graph.className(), "Position", annotations)));
        GraphResults results = new GraphResults(model, storage);
        results.record(graph, GraphDiscoveryResultStore.applied(plain));
        return results;
    }

    private static WikidataDynamicObject annotation(
            String graphClass, WikidataDynamicObject value, String decision) {
        WikidataDynamicObject annotation = new WikidataDynamicObject(
                value.getIdentifier(), value.getDisplayName());
        annotation.type(graphClass);
        annotation.put(GraphDiscoveryResultStore.GRAPH_DECISION, decision);
        annotation.put(GraphDiscoveryResultStore.ANNOTATED_INSTANCE, value);
        return annotation;
    }
}
