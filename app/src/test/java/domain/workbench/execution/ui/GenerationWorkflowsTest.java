package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.DomainSave;
import domain.build.GenerateDomainPipeline;
import domain.build.GenerateDomainProcess;
import domain.build.GenerationOperationProcess;
import domain.build.GenerationPipeline;
import domain.build.GenerationRecoveryStore;
import domain.build.GenerationRun;
import domain.build.GenerationRuns;
import domain.build.GraphCheckpoint;
import domain.compile.transform.SelfReferenceLedger;
import domain.config.ClassSourceBindings;
import domain.config.EntityBound;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.GeneratedProjectModel;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.acquisition.PopulationSource;
import domain.datasource.graph.GraphDiscoveryState;
import domain.datasource.schema.FieldType;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.runtime.WikidataDynamicObject;
import objectview.field.FieldSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import process.ProcessOutcome;
import process.ProcessStatus;
import process.swing.workflow.PreparedProcessWorkflowAction;
import process.swing.workflow.ProcessWorkflowPlan;
import process.swing.workflow.ProcessWorkflowResults;
import process.swing.workflow.SwingProcessWorkflow;

import javax.swing.JCheckBox;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class GenerationWorkflowsTest {
    @TempDir Path directory;

    @Test void generateClassToAddAcceptsAClassWithOnlyAnAdditionalPopulationSource() throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Places");
        var settlement = model.rootClass();
        settlement.className("Settlement");
        assertNotNull(GenerationWorkflows.membershipProblem(model, settlement));

        ClassSourceBindings.additionalPopulationSources(settlement, List.of(new SourceRecipe(
                WikidataDatasourceProvider.ID, WikidataDatasourceProvider.SEED_LIST, Map.of("ids", "Q2 Q3"))));

        assertNull(GenerationWorkflows.membershipProblem(model, settlement));
        var action = new GenerationWorkflows(run -> { }, () -> { })
                .generateClass(model, settlement, 1, null, true, resultSave(model));
        assertEquals("generate-class-to-add", action.id());
        assertEquals("Settlement", scopeValue(action, "Selected class"));
        assertEquals("Generate Settlement", action.pipeline().snapshot().getFirst().phase().title());
        assertTrue(settlement.seedQids().isEmpty(), "The plan uses the additional source as configured");
    }

    @Test void allFourActionsKeepTheirPlansAndExplicitAcceptance() throws Exception {
        var model = model();
        var run = previous(model);
        var events = new ArrayList<String>();
        var accepted = new ArrayList<GenerationRun>();
        var workflows = new GenerationWorkflows(value -> {
            events.add("accept");
            accepted.add(value);
        }, () -> events.add("show"));

        var generateClass = workflows.generateClass(model, model.rootClass(), 3, run, false, resultSave(model));
        var generateDomain = workflows.generateDomain(model, GraphDiscoveryState.EMPTY,
                Map.of("Position", List.of("Q2")), DomainStorage.in(directory.toFile()),
                "Expand 1 graph-frontier node(s)", run, file -> fail("Unexpected recovery prompt"));
        var remap = workflows.remap(model, run, GraphDiscoveryState.EMPTY);
        var enrich = workflows.enrich(model, run, resultSave(model));

        assertEquals("generate-class", generateClass.id());
        assertEquals("Generate class — Position", generateClass.plan().title());
        assertEquals("Scope", generateClass.plan().tabs().getFirst().title());
        assertEquals("Position", scopeValue(generateClass, "Selected class"));
        assertEquals(3, scopeValue(generateClass, "Depth"));
        assertEquals(List.of("generate-class"), phases(generateClass));
        assertEquals("Generate Position", generateClass.pipeline().snapshot().getFirst().phase().title());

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
            assertEquals(action == enrich ? "Accept and save" : "Accept", results.applyVerb());
            if (action == remap || action == enrich) {
                assertTrue(results.summary().startsWith("No displayed instance or field values changed."));
                assertSame(run, results.resultDecision().get(), "Accept applies the entire result");
            } else {
                assertEquals("Summary", results.tabs().getFirst().title());
                assertSame(run, results.tabs().getFirst().cards().getFirst().decision().get());
            }
            assertEquals("All objects", results.tabs().getLast().title(),
                    "the result viewer supplies the count");
            assertNull(results.tabs().getLast().cards().getFirst().decision().get(),
                    "browsing a result instance cannot accept the run");
        }
        for (var action : actions) {
            for (var tab : action.plan().tabs()) {
                if (tab.content() == null) {
                    assertDeclaresWhatItWrites(tab.cards().getFirst());
                }
            }
            action.results(ProcessOutcome.succeeded(run, "Done")).tabs().stream()
                    .filter(tab -> tab.title().equals("Summary"))
                    .forEach(tab -> assertDeclaresWhatItWrites(tab.cards().getFirst().view()));
        }
        assertTrue(events.isEmpty(), "planning or displaying a result does not install or reveal it");
        for (var action : List.of(generateDomain, remap)) {
            action.apply(List.of(run));
            assertEquals("accept", events.getLast());
            action.afterApply();
            assertEquals("show", events.getLast());
        }
        assertEquals(List.of(run, run), accepted);
        assertEquals(List.of("accept", "show", "accept", "show"), events);
    }

    @Test void aCompletedEnrichConfirmsFilesAndCanRetrySavingTheSameResult() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var model = model();
        model.rootClass().addField("description", FieldType.TEXT, FieldCardinality.SINGLE);
        var before = previous(model);
        var original = before.dynamicObjects().getFirst();
        domain.build.ProjectSave.plan(new domain.build.ProjectSave.Input(model,
                new domain.build.ProjectSave.Run(new ArrayList<>(List.of(original)), List.of(), null, model),
                GraphDiscoveryState.EMPTY, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name()).toPath();
        byte[] originalBytes = Files.readAllBytes(snapshot);
        var updated = new WikidataDynamicObject("Q1", "One");
        updated.type("Position");
        updated.put("description", "An enriched value");
        var result = new GenerationRun(model, 1, null, List.of(updated), null, List.of(updated));
        var installed = new ArrayList<GenerationRun>();
        var memoryOnly = new ArrayList<GenerationRun>();
        var save = new GenerationWorkflows.ResultSave(
                domain.persistence.ProjectSaveGuard.capture(storage, model.name()),
                GraphDiscoveryState.EMPTY, List.of(), List.of(), () -> { },
                (run, saved) -> installed.add(run));
        var action = new GenerationWorkflows(memoryOnly::add, () -> { }).enrich(model, before, save);
        action.resultSave.prepare(result, save.ledger());

        var review = action.results(ProcessOutcome.succeeded(result, "Enrich complete"));
        assertTrue(review.summary().contains("Scope: Whole domain"));
        assertEquals("Accept and save", review.applyVerb());
        assertTrue(review.resultConfirmation().contains(snapshot.toString()));
        assertTrue(review.resultConfirmation().contains(storage.constructManifestFile(model.name()).getPath()));
        assertArrayEquals(originalBytes, Files.readAllBytes(snapshot));
        assertTrue(installed.isEmpty());
        assertTrue(action.appliesInBackground());

        Files.writeString(snapshot, " ", java.nio.file.StandardOpenOption.APPEND);
        var failure = saveReviewedRun(action, review);
        assertInstanceOf(domain.persistence.ProjectSaveGuard.Conflict.class, failure);
        assertTrue(installed.isEmpty());
        assertTrue(memoryOnly.isEmpty());
        Files.write(snapshot, originalBytes);

        assertNull(saveReviewedRun(action, review));
        action.afterApply();
        assertEquals(List.of(result), installed);
        assertTrue(memoryOnly.isEmpty());
        var reopened = domain.transform.app.DomainCatalog.openProject(
                snapshot.toFile(), storage.modelFile(model.name()), storage);
        assertEquals("An enriched value", FieldSet.of(reopened.instancesOf("Position").getFirst()).read("description"));

        var partial = action.results(ProcessOutcome.partial(result, null, "Incomplete"));
        assertEquals("Accept", partial.applyVerb());
        assertFalse(action.appliesInBackground());
    }

    private static Exception saveReviewedRun(GenerationWorkflows.Action action,
            ProcessWorkflowResults<GenerationRun> review) throws Exception {
        var completion = new java.util.concurrent.CompletableFuture<Exception>();
        SwingUtilities.invokeAndWait(() -> action.apply(List.of(review.resultDecision().get()), completion::complete));
        return completion.get(15, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test void remapPlanAndResultNameTheBlackSeaBacklinkAndWhatAcceptWillApply() throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Waters");
        var water = model.rootClass();
        water.className("BodyOfWater");
        water.addField("image", FieldType.IMAGE, FieldCardinality.SINGLE);
        var harbour = model.getOrCreateClass("Harbour");
        var harbours = water.addField("harbours", FieldType.ENTITY, FieldCardinality.COLLECTION);
        harbours.entityClassName("Harbour");
        harbours.mapping().productionKind(FieldProductionKind.INVERT);
        harbours.mapping().inverseField("waters");
        harbour.addField("waters", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("BodyOfWater");
        var sea = new WikidataDynamicObject("Q166", "Black Sea");
        sea.type("BodyOfWater");
        sea.put("image", new domain.runtime.WikidataMediaValue(
                "Black Sea", "https://example.invalid/black-sea.jpg", false));
        var port = new WikidataDynamicObject("Q1567857", "Port of Varna");
        port.type("Harbour");
        port.put("waters", List.of(sea));
        var pool = List.of(sea, port);
        var pipeline = new GenerationPipeline();
        try (var runtime = pipeline.buildRuntime(model)) {
            var before = new GenerationRun(model, 1, null, pool, runtime, pipeline.materialize(runtime, pool));
            var applied = new ArrayList<GenerationRun>();
            var remap = new GenerationWorkflows(applied::add, () -> { })
                    .remap(model, before, GraphDiscoveryState.EMPTY);
            assertTrue(remap.pipeline().snapshot().stream().flatMap(phase -> phase.phase().details().stream())
                    .anyMatch("BodyOfWater.harbours ← Harbour.waters"::equals));
            var runner = new process.ProcessRunner(new work.QueryContext(), null,
                    process.ProcessInputHandler.unsupported());
            var outcome = runner.run(remap.process(), new work.CancellationToken());
            assertEquals(ProcessStatus.SUCCEEDED, outcome.status(), outcome.summary());
            try (var remapped = outcome.result().runtime()) {
                assertEquals("0 added, 0 removed, 1 updated (1 change).", outcome.summary());
                var result = remap.results(outcome);
                assertTrue(result.summary().contains("Accept applies the entire result"));
                assertTrue(result.summary().contains("Save domain"));
                assertEquals(List.of("Field changes", "All objects"),
                        result.tabs().stream().map(tab -> tab.title()).toList());
                var change = result.tabs().getFirst().cards().getFirst();
                assertEquals("Black Sea · harbours", change.view().getDisplayName());
                assertEquals("Empty", FieldSet.of(change.view()).read("Before"));
                assertEquals("Port of Varna", FieldSet.of(change.view()).read("After"));
                assertNull(change.decision().get());
                assertNull(sea.get("harbours"), "preview does not change the loaded card");
                assertTrue(applied.isEmpty());
                SwingUtilities.invokeAndWait(() -> {
                    var review = new PreparedProcessWorkflowAction<GenerationRun, GenerationRun>() {
                        @Override public String id() { return remap.id(); }
                        @Override public ProcessWorkflowPlan plan() { return remap.plan(); }
                        @Override public ProcessOutcome<GenerationRun> preparedOutcome() { return outcome; }
                        @Override public ProcessWorkflowResults<GenerationRun> results(ProcessOutcome<GenerationRun> value) {
                            return remap.results(value);
                        }
                        @Override public void apply(List<GenerationRun> decisions) { remap.apply(decisions); }
                    };
                    var tabs = new JTabbedPane();
                    SwingProcessWorkflow.embed(null, review, new SwingProcessWorkflow.Embedded(
                            new JPanel(new BorderLayout()), () -> true, () -> { }, () -> tabs, ignored -> { }));
                    assertEquals("Field changes (1)", tabs.getTitleAt(0));
                    assertEquals("All objects (2)", tabs.getTitleAt(1));
                });
                assertTrue(applied.isEmpty());
                remap.apply(List.of(result.resultDecision().get()));
                assertEquals(List.of(outcome.result()), applied);
            }
        }
    }

    @Test void enrichReviewShowsWhichInstancesAndValuesWouldChange() throws Exception {
        var model = model();
        var position = model.rootClass();
        position.addField("description", FieldType.TEXT, FieldCardinality.SINGLE);
        var previous = previous(model);
        previous.dynamicObjects().getFirst().put("description", "Before reading");
        var removed = new WikidataDynamicObject("Q2", "Removed");
        removed.type("Position");
        var before = new GenerationRun(model, 1, null, List.of(previous.dynamicObjects().getFirst(), removed),
                null, List.of(previous.instances().getFirst(), removed));
        var changed = new WikidataDynamicObject("Q1", "One");
        changed.type("Position");
        changed.put("description", "After reading");
        var added = new WikidataDynamicObject("Q3", "Added");
        added.type("Position");
        var after = new GenerationRun(model, 1, null, List.of(changed, added), null, List.of(changed, added));
        var action = new GenerationWorkflows(run -> { }, () -> { })
                .enrich(model, before, resultSave(model));

        var results = action.results(ProcessOutcome.succeeded(after, ""));

        assertTrue(results.summary().startsWith("1 added, 1 removed, 1 updated (1 change)."));
        assertEquals(List.of("Field changes", "Added instances", "Removed instances", "All objects"),
                results.tabs().stream().map(tab -> tab.title()).toList());
        var update = results.tabs().getFirst().cards().getFirst().view();
        assertDeclaresWhatItWrites(update);
        assertEquals("description", FieldSet.of(update).read("Field"));
        assertEquals("Before reading", FieldSet.of(update).read("Before"));
        assertEquals("After reading", FieldSet.of(update).read("After"));
        assertSame(added, results.tabs().get(1).cards().getFirst().view());
        assertSame(removed, results.tabs().get(2).cards().getFirst().view());
        assertSame(after, results.resultDecision().get());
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

    @Test void aResultSaveRequiresACompleteResultEvenWhenExecutionAllowsPartialResults() throws Exception {
        var projectModel = model();
        var action = new GenerationWorkflows(ignored -> { }, () -> { })
                .generateClass(projectModel, projectModel.rootClass(), 2, null, false, resultSave(projectModel));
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
            @Override public GenerationRun execute(work.QueryContext context) {
                assertEquals(snapshot, context.require(DomainStorage.class).snapshotFile(model.name()).toPath(),
                        "Class preview reads the project it will save");
                assertEquals(List.of("Q4"), context.require(domain.build.GenerationPipeline.SavedClassMembers.class)
                        .instances().stream().map(WikidataDynamicObject::getIdentifier).toList());
                return staged;
            }
            @Override public int rowCount(GenerationRun run) { return run.size(); }
        };
        var query = new GenerationWorkflows.ClassUpdateQuery(generation, model, "Position", null, false, resultSave(model));
        var otherStorage = DomainStorage.in(directory.resolve("other-projects").toFile());
        var result = query.execute(new work.QueryContext().with(DomainStorage.class, otherStorage));
        try {
            assertTrue(query.summary(result).startsWith("1 added, 1 removed, 1 updated"), () -> query.summary(result));
            assertArrayEquals(before, Files.readAllBytes(snapshot), "review leaves saved data alone");
            Files.writeString(snapshot, " ", java.nio.file.StandardOpenOption.APPEND);
            assertThrows(domain.persistence.ProjectSaveGuard.Conflict.class, () -> query.resultSave.write(result));
            Files.write(snapshot, before);
            assertEquals(3, query.resultSave.write(result).instancesWritten(), "retry uses the prepared result");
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

    @Test void acceptingReviewedIdentitiesAddsOnlySelectedCardsAndReopensTheirCitations() throws Exception {
        var model = model();
        model.getOrCreateClass("Office");
        var existing = previous(model).dynamicObjects().getFirst();
        var kept = new WikidataDynamicObject("Q4", "Existing office");
        kept.type("Office");
        var storage = DomainStorage.in(directory.toFile());
        var before = new ArrayList<>(List.of(existing, kept));
        domain.build.ProjectSave.plan(new domain.build.ProjectSave.Input(model,
                new domain.build.ProjectSave.Run(before, List.of(), null, model), null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name()).toPath();
        byte[] saved = Files.readAllBytes(snapshot);
        var added = new WikidataDynamicObject("Q2", "Reviewed position");
        added.type("Position");
        var unrelated = new WikidataDynamicObject("Q3", "Unselected position");
        unrelated.type("Position");
        String page = "https://museum.example/roster";
        String passage = "The members include the Reviewed position.";
        var document = new domain.datasource.evidence.SourceDocument("cited-web-record", "", "Museum roster",
                page, "", domain.datasource.evidence.ContentDigest.sha256(passage), "2026-12-28T00:00:00Z");
        var claim = new domain.datasource.evidence.ExtractedClaim(domain.datasource.EntityRef.wikidata("Q9"),
                "named member", "Reviewed position", null,
                List.of(new domain.datasource.evidence.EvidenceFragment(document, "", 0, passage.length(), passage, List.of())),
                "museum roster review", "1", "", 1.0, List.of());
        var admission = new domain.curation.ReviewedAdmission(null,
                new domain.membership.CorroboratedMembership.Identity(model.findClass("Position").declarationId(), "Q2"),
                new domain.curation.ValueSource("cited-web-record", page + "#:0", null, "Membership of The Circle",
                        null, page, List.of(claim)));
        var citation = admission.citation();
        var requested = Map.of("Q2", List.of(citation));
        var staged = new GenerationRun(model, 1, null, List.of(added, unrelated), null, List.of(added, unrelated));
        var generation = new work.Query<GenerationRun>() {
            @Override public String purpose() { return "Generate reviewed cards"; }
            @Override public String skeleton() { return "Use supplied identities"; }
            @Override public Map<String, String> parameters() { return Map.of(); }
            @Override public GenerationRun execute(work.QueryContext context) { return staged; }
            @Override public int rowCount(GenerationRun run) { return run.size(); }
        };
        var query = new GenerationWorkflows.ClassUpdateQuery(generation, model, "Position", null, true,
                resultSave(model), requested, List.of(admission));
        var result = query.execute(new work.QueryContext());
        try {
            assertTrue(query.summary(result).startsWith("1 added, 0 removed, 0 updated"), () -> query.summary(result));
            assertArrayEquals(saved, Files.readAllBytes(snapshot), "review leaves the snapshot alone");
            var curation = domain.curation.ManualCuration.forSnapshot(snapshot.toFile());
            assertTrue(curation.reviewedAdmissions().isEmpty(), "review saves no admission");
            assertTrue(query.resultSave.confirmation(model.name()).contains("Reviewed admissions: 1 -> "),
                    () -> query.resultSave.confirmation(model.name()));
            query.resultSave.write(result);
            assertEquals(List.of(admission.member()), curation.reviewedAdmissions().stream()
                    .map(domain.curation.ReviewedAdmission::member).toList(),
                    "Accept and save records the admission so every Build acquires the member");
            var reopened = domain.transform.app.DomainCatalog.openProject(
                    snapshot.toFile(), storage.modelFile(model.name()), storage);
            assertEquals(List.of("Q1", "Q2"), reopened.instancesOf("Position").stream()
                    .map(objectview.Viewable::getIdentifier).sorted().toList());
            assertEquals(List.of("Q4"), reopened.instancesOf("Office").stream()
                    .map(objectview.Viewable::getIdentifier).toList());
            var card = reopened.instancesOf("Position").stream().filter(value -> value.getIdentifier().equals("Q2"))
                    .findFirst().orElseThrow();
            var sources = (List<?>) FieldSet.of(card).read(domain.provenance.InstanceSources.FIELD);
            var museum = sources.stream().filter(source -> source instanceof domain.provenance.InstanceSources.Entry entry
                    && entry.provenance().equals("cited-web-record")).findFirst().orElseThrow();
            var sourceFields = FieldSet.of((objectview.Viewable) museum);
            assertEquals(citation.citedPassage(), sourceFields.read("citedPassage"));
            assertEquals(List.of(citation.url()), ((objectview.field.LinkedTextSequence)
                    sourceFields.read(sourceFields.displayField().name())).urls());
            assertTrue(model.rootClass().seedQids().isEmpty());
        } finally {
            GenerationRuns.handOver(result, null);
        }
    }

    @Test void aCurationWriteFailureKeepsTheSameReviewedResultRetryable() throws Exception {
        var model = model();
        var storage = DomainStorage.in(directory.toFile());
        var existing = previous(model).dynamicObjects().getFirst();
        domain.build.ProjectSave.plan(new domain.build.ProjectSave.Input(model,
                new domain.build.ProjectSave.Run(new ArrayList<>(List.of(existing)), List.of(), null, model),
                null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        var before = Files.readAllBytes(snapshot.toPath());
        var counts = storage.countsFile(model.name()).toPath();
        var beforeCounts = Files.readAllBytes(counts);
        var reviewed = new WikidataDynamicObject("Q2", "Reviewed position");
        reviewed.type("Position");
        var page = "https://museum.example/roster";
        var admission = new domain.curation.ReviewedAdmission(null,
                new domain.membership.CorroboratedMembership.Identity(model.rootClass().declarationId(), "Q2"),
                new domain.curation.ValueSource("cited-web-record", page + "#roster:0", null, page));
        var run = new GenerationRun(model, 1, null, List.of(existing, reviewed), null, List.of(existing, reviewed));
        var owner = resultSave(model);
        var prepared = new GenerationWorkflows.PreparedSave(model, owner, List.of(admission));
        prepared.prepare(run, GraphDiscoveryState.EMPTY);

        var curation = domain.curation.ManualCuration.forSnapshot(snapshot);
        var blocked = Files.createDirectory(curation.file().toPath());
        var blocker = Files.writeString(blocked.resolve("block-replace"), "Cannot replace a non-empty directory");
        assertThrows(java.io.IOException.class, () -> prepared.write(run));
        assertArrayEquals(before, Files.readAllBytes(snapshot.toPath()));
        assertArrayEquals(beforeCounts, Files.readAllBytes(counts));
        owner.guard().check();

        Files.delete(blocker);
        Files.delete(blocked);
        assertEquals(2, prepared.write(run).instancesWritten(), "retry does not need another acquisition");
        assertEquals(List.of("Q2"), curation.reviewedAdmissions().stream().map(value -> value.member().id()).toList());
        var reopened = domain.transform.app.DomainCatalog.openProject(
                snapshot, storage.modelFile(model.name()), storage);
        assertEquals(List.of("Q1", "Q2"), reopened.instancesOf("Position").stream()
                .map(objectview.Viewable::getIdentifier).sorted().toList());
    }

    private GenerationWorkflows.ResultSave resultSave(GeneratedProjectModel model) throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        return new GenerationWorkflows.ResultSave(domain.persistence.ProjectSaveGuard.capture(storage, model.name()),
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
