package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.DomainSave;
import domain.build.GenerateDomainPipeline;
import domain.build.GenerateDomainProcess;
import domain.build.GenerationOperationProcess;
import domain.build.GenerationRecoveryStore;
import domain.build.GenerationRun;
import domain.build.GenerationRuns;
import domain.build.GraphCheckpoint;
import domain.compile.transform.SelfReferenceLedger;
import domain.config.EntityBound;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.GeneratedProjectModel;
import domain.datasource.graph.GraphDiscoveryState;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import objectview.field.FieldSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import process.ProcessOutcome;
import process.ProcessStatus;

import javax.swing.JCheckBox;
import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class GenerationWorkflowsTest {
    @TempDir Path directory;

    @Test void allFourActionsKeepTheirPlansAndExplicitAcceptance() throws Exception {
        var model = model();
        var run = previous(model);
        var events = new ArrayList<String>();
        var accepted = new ArrayList<GenerationRun>();
        var workflows = new GenerationWorkflows(value -> {
            events.add("accept");
            accepted.add(value);
        }, () -> events.add("show"));

        var generateClass = workflows.generateClass(model, model.rootClass(), 3, run, false, classSave(model));
        var generateDomain = workflows.generateDomain(model, GraphDiscoveryState.EMPTY,
                Map.of("Position", List.of("Q2")), DomainStorage.in(directory.toFile()),
                "Expand 1 graph-frontier node(s)", run, file -> fail("Unexpected recovery prompt"));
        var remap = workflows.remap(model, run, GraphDiscoveryState.EMPTY);
        var enrich = workflows.enrich(model, run, GraphDiscoveryState.EMPTY);

        assertEquals("generate-class", generateClass.id());
        assertEquals("Generate class — Position", generateClass.plan().title());
        assertEquals("Scope", generateClass.plan().tabs().getFirst().title());
        assertEquals("Position", scopeValue(generateClass, "Selected class"));
        assertEquals(3, scopeValue(generateClass, "Depth"));
        assertEquals(List.of("generate-class"), phases(generateClass));

        assertEquals("generate-domain", generateDomain.id());
        assertEquals("Generate domain — Expand 1 graph-frontier node(s)", generateDomain.plan().title());
        assertEquals("Generate domain — Positions", generateDomain.logTitle());
        assertEquals("Classes", generateDomain.plan().tabs().getFirst().title());
        assertEquals(1, scopeValue(generateDomain, "Pending QIDs from applied graph results"));
        assertInstanceOf(GenerateDomainProcess.class, generateDomain.process());

        assertEquals("remap", remap.id());
        assertEquals("Remap domain", remap.plan().title());
        assertEquals("Will not run — this run has no pre-reification pool to replay from",
                scopeValue(remap, "Self-reference rule"));
        assertFalse(remap.process().plan().parameters().containsKey("cacheMb"),
                "local remap does not acquire data");

        assertEquals("enrich", enrich.id());
        assertEquals("Enrich domain", enrich.plan().title());
        assertEquals("Scope", enrich.plan().tabs().getFirst().title());
        assertEquals("Whole domain", enrich.process().plan().parameters().get("Scope"));
        assertInstanceOf(GenerationOperationProcess.class, enrich.process());

        var actions = List.of(generateDomain, remap, enrich);
        for (var action : actions) {
            var results = action.results(ProcessOutcome.succeeded(run, "Done"));
            assertEquals("Accept", results.applyVerb());
            assertEquals("Summary", results.tabs().getFirst().title());
            assertSame(run, results.tabs().getFirst().cards().getFirst().decision().get());
            assertEquals("All objects (1)", results.tabs().getLast().title());
            assertNull(results.tabs().getLast().cards().getFirst().decision().get(),
                    "browsing a result instance cannot accept the run");
        }
        for (var action : actions) {
            for (var tab : action.plan().tabs()) {
                if (tab.content() == null) {
                    assertDeclaresWhatItWrites(tab.cards().getFirst());
                }
            }
            assertDeclaresWhatItWrites(action.results(ProcessOutcome.succeeded(run, "Done"))
                    .tabs().getFirst().cards().getFirst().view());
        }
        assertTrue(events.isEmpty(), "planning or displaying a result does not install or reveal it");
        for (var action : actions) {
            action.apply(List.of(run));
            assertEquals("accept", events.getLast());
            action.afterApply();
            assertEquals("show", events.getLast());
        }
        assertEquals(List.of(run, run, run), accepted);
        assertEquals(List.of("accept", "show", "accept", "show", "accept", "show"), events);
    }

    @Test void enrichResultsExplainTheSeparateSaveBeforeAcceptance() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var model = model();
        var run = previous(model);
        var accepted = new ArrayList<GenerationRun>();
        var workflows = new GenerationWorkflows(accepted::add, () -> { });
        var action = workflows.enrich(model, run, GraphDiscoveryState.EMPTY, storage);
        var snapshot = storage.snapshotFile(model.name()).toPath();
        var outcome = ProcessOutcome.succeeded(run, "Enrich complete");

        var results = action.results(outcome);

        assertEquals("Enrich complete\nAccept updates the loaded instances. Choose Save domain to write the snapshot.",
                results.summary());
        assertTrue(accepted.isEmpty());
        assertFalse(Files.exists(snapshot));
        assertEquals("Accept", results.applyVerb());
        action.apply(List.of(results.tabs().getFirst().cards().getFirst().decision().get()));
        assertEquals(List.of(run), accepted);
        assertFalse(Files.exists(snapshot), "Accept leaves saving to Save domain");

        var remap = workflows.remap(model, run, GraphDiscoveryState.EMPTY);
        assertEquals(outcome.summary(), remap.results(outcome).summary());
    }

    @Test void generateClassRootsADetachedCopyAtTheSelectedClassByDeclaration() {
        var model = model();
        var other = model.getOrCreateClass("Holder");
        var rooted = model.copyWithRoot(other);
        assertEquals("Holder", rooted.rootClass().className());
        assertNotSame(other, rooted.rootClass(), "the live class is never generated in place");
        assertEquals(List.of("Position", "Holder"), rooted.classes().stream()
                .map(domain.config.GeneratedClassModel::className).toList());
        assertEquals("Position", model.rootClass().className(), "the live project keeps its root");
    }

    @Test void addingClassicalWorkKeepsCharactersAndUsesTheirLoadedReferences() throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Mythology");
        var character = model.rootClass();
        character.className("Character");
        var work = model.getOrCreateClass("ClassicalWork");
        work.membership(EntityBound.explicit(List.of("Q817383")));
        work.addField("characters", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Character");
        var works = character.addField("works", FieldType.ENTITY, FieldCardinality.COLLECTION);
        works.entityClassName("ClassicalWork");
        works.mapping().productionKind(FieldProductionKind.INVERT);
        works.mapping().inverseField("characters");
        var heracles = new WikidataDynamicObject("Q122248", "Heracles");
        heracles.type("Character");
        var sameQidOtherType = new WikidataDynamicObject("Q817383", "Retained other representation");
        sameQidOtherType.type("Character");
        var loaded = new GenerationRun(model, 1, null, List.of(heracles, sameQidOtherType), null,
                List.of(heracles, sameQidOtherType)).generatedFrom("older-model");
        var otherHeracles = new WikidataDynamicObject("Q122248", "Undesired replacement");
        otherHeracles.type("Character");
        var library = new WikidataDynamicObject("Q817383", "Library");
        library.type("ClassicalWork");
        library.put("characters", List.of(otherHeracles));
        var generated = new GenerationRun(model.copyWithRoot(work), 1, null,
                List.of(library, otherHeracles), null, List.of(library, otherHeracles));
        var combined = GenerationRuns.appendClass(model.copy(), loaded, generated);
        try {
            assertEquals("Character", combined.modelSnapshot().rootClass().className());
            assertEquals("older-model", combined.generatedFromSignature());
            assertEquals(List.of("Character", "Character", "ClassicalWork"),
                    combined.dynamicObjects().stream().map(WikidataDynamicObject::typeKey).toList());
            assertEquals(List.of("Q122248", "Q817383", "Q817383"), combined.dynamicObjects().stream()
                    .map(WikidataDynamicObject::getIdentifier).toList());
            var retainedHeracles = combined.dynamicObjects().getFirst();
            assertEquals("Heracles", retainedHeracles.getDisplayName());
            assertSame(retainedHeracles, ((List<?>) combined.dynamicObjects().getLast()
                    .get("characters")).getFirst());
            assertSame(combined.dynamicObjects().getLast(), ((List<?>) retainedHeracles.get("works")).getFirst(),
                    "adding the new work immediately gives the loaded character its backlink");
            assertNull(heracles.get("works"), "the loaded character is unchanged before acceptance");
            assertSame(otherHeracles, ((List<?>) library.get("characters")).getFirst(),
                    "preparing the result must not mutate the original runs");

        } finally {
            GenerationRuns.handOver(combined, null);
        }
    }

    @Test void aClassSaveRequiresACompleteResultEvenWhenExecutionAllowsPartialResults() throws Exception {
        var projectModel = model();
        var action = new GenerationWorkflows(ignored -> { }, () -> { })
                .generateClass(projectModel, projectModel.rootClass(), 2, null, false, classSave(projectModel));
        String executionValue = action.process().plan().parameters().get("requireComplete");
        SwingUtilities.invokeAndWait(() -> {
            var complete = Arrays.stream(action.executionSettings().getComponents())
                    .filter(JCheckBox.class::isInstance).map(JCheckBox.class::cast)
                    .filter(box -> "Require a complete result".equals(box.getText()))
                    .findFirst().orElseThrow();
            // Inspect the user's saved preference without changing it. The separate
            // settings-panel tests exercise edits against a non-persistent profile.
            assertEquals(Boolean.toString(complete.isSelected()), executionValue);
            assertFalse(action.applyAllowed(ProcessStatus.PARTIAL));
        });
    }

    @Test void reviewingAndSavingAClassKeepsOtherClassesAndCanRetryTheSameResult() throws Exception {
        var model = model();
        var office = model.getOrCreateClass("Office");
        office.addField("positions", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Position");
        var existing = previous(model).dynamicObjects().getFirst();
        var removed = new WikidataDynamicObject("Q3", "Old position");
        removed.type("Position");
        var existingOffice = new WikidataDynamicObject("Q4", "Office");
        existingOffice.type("Office");
        existingOffice.put("positions", List.of(existing));
        var storage = DomainStorage.in(directory.toFile());
        domain.build.ProjectSave.plan(new domain.build.ProjectSave.Input(model,
                new domain.build.ProjectSave.Run(new ArrayList<>(List.of(existing, removed, existingOffice)),
                        List.of(), null, model), null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name()).toPath();
        byte[] before = Files.readAllBytes(snapshot);
        var updated = new WikidataDynamicObject("Q1", "Updated position");
        updated.type("Position");
        var added = new WikidataDynamicObject("Q2", "New position");
        added.type("Position");
        var staged = new GenerationRun(model, 1, null, List.of(updated, added), null, List.of(updated, added));
        var generation = new work.Query<GenerationRun>() {
            @Override public String purpose() { return "Generate the test class"; }
            @Override public String skeleton() { return "Use supplied instance cards"; }
            @Override public Map<String, String> parameters() { return Map.of(); }
            @Override public GenerationRun execute(work.QueryContext context) { return staged; }
            @Override public int rowCount(GenerationRun run) { return run.size(); }
        };
        var query = new GenerationWorkflows.ClassUpdateQuery(generation, model, "Position", null, false, classSave(model));
        var result = query.execute(new work.QueryContext());
        try {
            assertTrue(query.summary(result).startsWith("1 added, 1 removed, 1 updated"), () -> query.summary(result));
            assertArrayEquals(before, Files.readAllBytes(snapshot), "review leaves saved data alone");
            var plan = query.savePlan(result);
            Files.writeString(snapshot, " ", java.nio.file.StandardOpenOption.APPEND);
            assertThrows(domain.persistence.ProjectSaveGuard.Conflict.class, plan::write);
            Files.write(snapshot, before);
            assertEquals(3, plan.write().instancesWritten(), "retry uses the prepared result");
            var reopened = domain.transform.app.DomainCatalog.openProject(snapshot.toFile(), storage.modelFile(model.name()), storage);
            assertEquals(List.of("New position", "Updated position"), reopened.instancesOf("Position").stream()
                    .map(objectview.Viewable::getDisplayName).sorted().toList());
            var retained = reopened.instancesOf("Office").getFirst();
            assertEquals("Office", retained.getDisplayName());
            var links = (List<?>) FieldSet.of(retained).read("positions");
            assertEquals("Updated position", ((objectview.Viewable) links.getFirst()).getDisplayName());
        } finally {
            GenerationRuns.handOver(result, null);
        }
    }

    private GenerationWorkflows.ClassSave classSave(GeneratedProjectModel model) throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        return new GenerationWorkflows.ClassSave(domain.persistence.ProjectSaveGuard.capture(storage, model.name()),
                GraphDiscoveryState.EMPTY, List.of(), List.of(), () -> { }, (run, result) -> { });
    }

    @Test void recoveryChoiceUsesTheExactFileAndCannotOmitPendingGraphInputs() throws Exception {
        var model = model();
        var storage = DomainStorage.in(directory.toFile());
        var run = previous(model);
        var recovery = GenerationRecoveryStore.in(storage, model.name());
        var checkpoint = GraphCheckpoint.finalGraph(run.dynamicObjects(), List.of(),
                GraphDiscoveryState.EMPTY, run.quality(), DomainSave.signature(model));
        recovery.save(model, checkpoint, SelfReferenceLedger.EMPTY);
        var workflows = new GenerationWorkflows(ignored -> { }, () -> { });

        var resumed = workflows.generateDomain(model, GraphDiscoveryState.EMPTY, Map.of(), storage,
                "", null, file -> {
                    assertEquals(recovery.snapshotFile(), file);
                    return GenerationWorkflows.RecoveryChoice.RESUME;
                });
        assertEquals("Resume materialization", resumed.plan().title());
        assertEquals(List.of(GenerateDomainPipeline.MATERIALIZE), phases(resumed));
        assertEquals(recovery.snapshotFile().getPath(), scopeValue(resumed, "Recovery file"));
        assertFalse(resumed.process().plan().parameters().containsKey("cacheMb"));
        assertNull(workflows.generateDomain(model, GraphDiscoveryState.EMPTY, Map.of(), storage,
                "", null, file -> GenerationWorkflows.RecoveryChoice.CANCEL));

        var requested = workflows.generateDomain(model, GraphDiscoveryState.EMPTY, Map.of(), storage,
                "", null, file -> GenerationWorkflows.RecoveryChoice.GENERATE);
        assertInstanceOf(GenerateDomainProcess.class, requested.process());

        var pending = workflows.generateDomain(model, GraphDiscoveryState.EMPTY,
                Map.of("Position", List.of("Q2")), storage, "", null,
                file -> fail("A recovery graph must not be offered over new population inputs"));
        assertInstanceOf(GenerateDomainProcess.class, pending.process());
    }

    /** A runtime card shows only its declared fields (#363), so every written field is declared. */
    private static void assertDeclaresWhatItWrites(objectview.Viewable card) {
        var record = assertInstanceOf(domain.transform.DynamicViewable.class, card);
        var schema = record.dynamicFieldSchema();
        assertNotNull(schema, record.typeName() + " declares its record type");
        var declared = schema.fields().stream().map(objectview.field.FieldRef::name).toList();
        for (String written : record.dynamicFieldValues().keySet()) {
            assertTrue(declared.contains(written), record.typeName() + " declares " + written);
        }
    }

    private static GeneratedProjectModel model() {
        var model = new GeneratedProjectModel();
        model.name("Positions");
        var position = model.rootClass();
        position.className("Position");
        position.membership(EntityBound.relation("P31", List.of("Q4164871"), false));
        position.addField("image", FieldType.IMAGE, FieldCardinality.SINGLE).mapping().propertyPid("P18");
        return model;
    }

    private static GenerationRun previous(GeneratedProjectModel model) {
        var position = new WikidataDynamicObject("Q1", "One");
        position.type("Position");
        return new GenerationRun(model, 1, null, List.of(position), null, List.of(position));
    }

    private static Object scopeValue(GenerationWorkflows.Action action, String field) {
        return FieldSet.of(action.plan().tabs().getFirst().cards().getFirst()).read(field);
    }

    private static List<String> phases(GenerationWorkflows.Action action) {
        return action.pipeline().snapshot().stream().map(state -> state.phase().id()).toList();
    }
}
