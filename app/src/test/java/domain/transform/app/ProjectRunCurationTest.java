package domain.transform.app;

import dataset.DomainStorage;
import domain.build.GenerationRuns;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.Curatable;
import domain.curation.CuratedInstance;
import domain.curation.ManualCuration;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.runtime.WikidataDynamicObjectJsonStore.GroupRootBinding;
import domain.runtime.SnapshotDomain;
import domain.transform.EditableGroup;
import domain.transform.FilterCondition;
import domain.transform.OperationGroup;
import domain.transform.ui.ProjectBacking;
import domain.transform.ui.TransformController;
import objectview.Viewable;
import objectview.viewconfig.DomainGroupRoot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectRunCurationTest {
    @TempDir Path temporary;

    @Test void aClassRenameProjectsBothViewsAndKeepsItsSavedGroup() throws Exception {
        var storage = DomainStorage.in(temporary.toFile());
        var model = new GeneratedProjectModel();
        model.name("Example");
        model.rootClass().className("Character");
        model.rootClass().seedQids().add("Q1");
        model.rootClass().addField("description", FieldType.TEXT, FieldCardinality.SINGLE);
        var one = character("Q1", "One", "Generated description");
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(one), List.of(), null, model.copy()),
                null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());

        var group = new EditableGroup("Selected characters");
        group.replaceMembers(List.of(one));
        var schema = new SnapshotDomain(List.of(one));
        var converted = ViewableToWdo.convertDomain(List.of(one),
                List.of(new DomainGroupRoot("Character", group)), schema);
        new WikidataDynamicObjectJsonStore().saveWithGroupRootBindings(converted.memberRoots(),
                converted.groupRootBindings().stream()
                        .map(binding -> new GroupRootBinding(binding.memberType(), binding.root())).toList(),
                snapshot, schema);

        var curation = ManualCuration.forSnapshot(snapshot);
        curation.put("Q1", "description", "Accepted description");
        curation.save();
        model.renameClass("Character", "Person");
        new GeneratedProjectModelStore().save(model, modelFile);

        var opened = DomainCatalog.openRun(snapshot, modelFile, storage, ignored -> { });
        var run = opened.loaded().run();
        try {
            assertEquals(List.of("Person"), run.instances().stream().map(Viewable::typeName).toList());
            var view = opened.domain();
            assertEquals(List.of("Person"), view.memberRoots().stream().map(Viewable::typeName).toList());
            var viewed = view.memberRoots().iterator().next();
            assertNotSame(run.dynamicObjects().getFirst(), viewed);
            assertEquals("Accepted description", value(view.memberRoots(), "Q1"));
            assertEquals("Generated description", value(run.dynamicObjects(), "Q1"));
            var binding = view.groupRootBindings().getFirst();
            assertEquals("Person", binding.memberType());
            assertEquals("Selected characters", binding.root().getDisplayName());
            assertSame(viewed, binding.root().getMembers().iterator().next());
            assertEquals("Character", new WikidataDynamicObjectJsonStore().load(snapshot).getFirst().typeName(),
                    "opening a renamed model never rewrites its snapshot");
        } finally {
            GenerationRuns.handOver(run, null);
        }
    }

    @Test void typedCurationFollowsRenamedOwnersAndTargetsBeforeAndAfterSave() throws Exception {
        var storage = DomainStorage.in(temporary.toFile());
        var model = new GeneratedProjectModel();
        model.name("Example");
        var character = model.rootClass();
        character.className("Character");
        character.seedQids().addAll(List.of("Q1", "Q2"));
        character.addField("description", FieldType.TEXT, FieldCardinality.SINGLE);
        character.addField("friends", FieldType.ENTITY, FieldCardinality.COLLECTION);
        character.fields().getLast().entityClassName("Character");
        var unrelated = new GeneratedClassModel("Office");
        unrelated.addField("description", FieldType.TEXT, FieldCardinality.SINGLE);
        model.addClass(unrelated);
        var office = new WikidataDynamicObject("Q1", "Same Wikidata ID, different type");
        office.type("Office");
        office.put("description", "Office description");
        ProjectSave.plan(new ProjectSave.Input(model, new ProjectSave.Run(List.of(
                        character("Q1", "One", "Generated description"),
                        character("Q2", "Two", "Other description"), office),
                List.of(), null, model.copy()), null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        var curation = ManualCuration.forSnapshot(snapshot);
        curation.put("Character", "Q1", "description", "Accepted description", Correction.MANUAL, null);
        curation.put("Character", "Q1", "friends", List.of(Map.of("type", "Character", "id", "Q2")),
                Correction.MANUAL, Correction.REFERENCE_COLLECTION, CorrectionPolicy.REPLACE, null);
        curation.putInstance(new CuratedInstance("Character", "character:accepted", "Accepted character",
                List.of(CuratedInstance.FieldValue.references("friends",
                        List.of(new CuratedInstance.Reference("Character", "Q2")))), null));
        curation.save();
        String written = Files.readString(curation.file().toPath());

        model.renameClass("Character", "Person");
        new GeneratedProjectModelStore().save(model, modelFile);
        var reopened = DomainCatalog.openRun(snapshot, modelFile, storage, ignored -> { });
        var run = reopened.loaded().run();
        try {
            assertTypedCuration(reopened.domain());
            assertEquals(written, Files.readString(curation.file().toPath()), "opening never writes curation");
            assertEquals("Generated description", value(run.dynamicObjects().stream()
                    .filter(object -> object.typeName().equals("Person")).toList(), "Q1"));
            ProjectSave.plan(new ProjectSave.Input(model, new ProjectSave.Run(run.dynamicObjects(),
                            run.loadedDeclarations(), null, run.modelSnapshot()), null, List.of()), storage,
                    reopened.domain().capability(ProjectBacking.class).saveGuard()).write();
        } finally {
            GenerationRuns.handOver(run, null);
        }
        var again = DomainCatalog.open(snapshot, modelFile, storage);
        assertTypedCuration(again);
        assertEquals("Person", ManualCuration.forSnapshot(snapshot).corrections().getFirst().type());
        var editableCuration = again.capability(Curatable.class).curation();
        editableCuration.remove("Person", "Q1", "description");
        editableCuration.save();
        assertEquals("Generated description", value(
                DomainCatalog.open(snapshot, modelFile, storage).instancesOf("Person"), "Q1"));
    }

    @Test void aSavedFilterStillProducesATransformedClassAfterItsInputIsRenamed() throws Exception {
        var storage = DomainStorage.in(temporary.toFile());
        var model = new GeneratedProjectModel();
        model.name("Example");
        model.rootClass().className("Character");
        model.rootClass().seedQids().add("Q1");
        model.rootClass().addField("description", FieldType.TEXT, FieldCardinality.SINGLE);
        var oldMember = character("Q1", "One", "A match");
        ProjectSave.plan(new ProjectSave.Input(model, new ProjectSave.Run(List.of(oldMember),
                List.of(), null, model.copy()), null, List.of()), storage).write();
        var root = new EditableGroup("All characters");
        root.replaceMembers(List.of(oldMember));
        var filter = new OperationGroup("With descriptions", "Character",
                new FilterCondition(new domain.DomainField("Character", "description", false, false),
                        domain.transform.FilterOperator.IS_NOT_EMPTY, null, null));
        filter.reproduce(root.getMembers());
        root.addGroup(filter);
        var schema = new SnapshotDomain(List.of(oldMember));
        var converted = ViewableToWdo.convertDomain(List.of(oldMember),
                List.of(new DomainGroupRoot("Character", root)), schema);
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        new WikidataDynamicObjectJsonStore().saveWithGroupRootBindings(converted.memberRoots(),
                converted.groupRootBindings().stream().map(binding ->
                        new GroupRootBinding(binding.memberType(), binding.root())).toList(), snapshot, schema);

        model.renameClass("Character", "Person");
        new GeneratedProjectModelStore().save(model, modelFile);
        assertFilterCanProducePersonSubclass(DomainCatalog.open(snapshot, modelFile, storage), "A match");
        assertEquals("Character", ProjectLoad.read(snapshot).groupRootBindings().getFirst().memberType(),
                "opening never writes the saved group");

        // A fresh run must save the new instance, not the old copy reached through the group.
        var fresh = character("Q1", "One", "New generated description");
        fresh.type("Person");
        fresh.removeClass("Character");
        ProjectSave.plan(new ProjectSave.Input(model, new ProjectSave.Run(List.of(fresh),
                List.of(), null, model.copy()), null, List.of()), storage).write();
        assertFilterCanProducePersonSubclass(DomainCatalog.open(snapshot, modelFile, storage),
                "New generated description");
    }

    private static void assertTypedCuration(domain.DomainModel view) {
        var people = view.instancesOf("Person");
        assertEquals("Accepted description", value(people, "Q1"));
        assertEquals("Office description", value(view.instancesOf("Office"), "Q1"));
        Viewable two = byId(people, "Q2");
        for (String id : List.of("Q1", "character:accepted")) {
            Object friends = objectview.field.FieldSet.of(byId(people, id)).read("friends");
            assertSame(two, ((List<?>) friends).getFirst(), "the reference uses the renamed target");
        }
    }

    private static void assertFilterCanProducePersonSubclass(domain.DomainModel view, String description) {
        var editor = new TransformController(view, null);
        var filter = (OperationGroup) editor.groupRoot("Person").getChildren().iterator().next();
        assertEquals(description, value(filter.getMembers(), "Q1"));
        assertSame(byId(view.memberRoots(), "Q1"), byId(filter.getMembers(), "Q1"));
        assertEquals("Person", editor.declareTransformedClass("SelectedPerson", filter).baseClassName());
    }

    @Test void savingAnAcceptedRunNeverMakesItsCurationPermanent() throws Exception {
        var storage = DomainStorage.in(temporary.toFile());
        var model = new GeneratedProjectModel();
        model.name("Example");
        model.rootClass().className("Character");
        model.rootClass().seedQids().addAll(List.of("Q1", "Q2"));
        model.rootClass().addField("description", FieldType.TEXT, FieldCardinality.SINGLE);
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        new GeneratedProjectModelStore().save(model, modelFile);
        var one = character("Q1", "One", "Generated description");
        var two = character("Q2", "Two", "Other generated description");
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(one, two), snapshot, model);
        var curation = ManualCuration.forSnapshot(snapshot);
        curation.put("Q1", "description", "Accepted description");
        curation.putMerge("Character", "Q1", "Q2", java.util.Map.of());
        curation.putInstance(new CuratedInstance("Character", "character:accepted", "Accepted character",
                List.of(), null));
        curation.save();

        var opened = DomainCatalog.openRun(snapshot, modelFile, storage, ignored -> { });
        var run = opened.loaded().run();
        var view = opened.domain();
        assertEquals("Accepted description", value(view.instances(), "Q1"));
        assertTrue(view.instances().stream().anyMatch(v -> v.getIdentifier().equals("character:accepted")));
        assertFalse(view.instances().stream().anyMatch(v -> v.getIdentifier().equals("Q2")));
        assertEquals("Generated description", value(run.dynamicObjects(), "Q1"));
        assertEquals("Other generated description", value(run.dynamicObjects(), "Q2"));
        assertFalse(run.dynamicObjects().stream().anyMatch(v -> v.getIdentifier().equals("character:accepted")));
        assertEquals("Accepted description",
                value(DomainCatalog.inspectRun(snapshot, model, run, storage).instances(), "Q1"));

        var raw = new ProjectSave.Run(run.dynamicObjects(), run.loadedDeclarations(),
                run.selfReferenceAudit().ledger(), run.modelSnapshot(), run.generatedFromSignature());
        var guard = view.capability(ProjectBacking.class).saveGuard();
        ProjectSave.plan(new ProjectSave.Input(model, raw, opened.loaded().projection().graphDiscovery(),
                List.of()), storage, guard).write();
        assertEquals("Generated description", value(
                ProjectLoad.load(model, storage, snapshot, ignored -> { }).run().dynamicObjects(), "Q1"));

        curation = ManualCuration.forSnapshot(snapshot);
        curation.remove("Q1", "description");
        curation.removeMerge("Character", "Q2");
        curation.removeInstance("Character", "character:accepted");
        curation.save();
        var reopened = DomainCatalog.openRun(snapshot, modelFile, storage, ignored -> { });
        assertEquals("Generated description", value(reopened.domain().instances(), "Q1"));
        assertEquals("Other generated description", value(reopened.domain().instances(), "Q2"));
        assertFalse(reopened.domain().instances().stream()
                .anyMatch(v -> v.getIdentifier().equals("character:accepted")));
    }

    private static Object value(Iterable<? extends objectview.Viewable> values, String id) {
        return objectview.field.FieldSet.of(byId(values, id)).read("description");
    }

    private static Viewable byId(Iterable<? extends Viewable> values, String id) {
        for (var value : values) {
            if (value.getIdentifier().equals(id)) return value;
        }
        throw new AssertionError("Missing " + id);
    }

    private static WikidataDynamicObject character(String qid, String name, String description) {
        var object = new WikidataDynamicObject(qid, name);
        object.type("Character");
        object.put("description", description);
        return object;
    }
}
