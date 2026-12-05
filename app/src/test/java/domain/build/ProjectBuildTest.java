package domain.build;

import dataset.DomainStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import domain.build.GenerationStepOutputStore;
import domain.build.GraphDiscoveryResultStore;
import domain.build.GraphResults;
import domain.build.ProjectSave;
import domain.config.BuildOperation;
import domain.config.ClassKind;
import domain.config.EntityBound;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GraphClassSource;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse;
import domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.constraint.GraphRelationReaches;
import domain.curation.ManualCuration;
import domain.curation.ReviewedAdmission;
import domain.curation.ValueSource;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.Site;
import domain.compile.transform.SelfReferenceLedger;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.WikidataApiClient;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A saved build runs without a window, reusing what is current and saying why each step
 * runs (directive 23). These cases reach no network: every output a step would fetch is
 * either current, so it is reused, or the build stops before reaching it.
 */
class ProjectBuildTest {

    @TempDir Path root;

    /** Nothing saved: generation runs, and every later step runs because it does. */
    @Test void withNothingSavedEveryStepRunsAndSaysWhy() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = project();

        List<ProjectBuild.Step> plan = ProjectBuild.plan(model, storage);

        assertEquals(List.of(ProjectBuild.State.MISSING, ProjectBuild.State.STALE,
                        ProjectBuild.State.STALE, ProjectBuild.State.STALE),
                plan.stream().map(ProjectBuild.Step::state).toList());
        assertEquals("Run graph PositionGraph: STALE — because Generate project runs",
                plan.get(1).explain());
    }

    /** A saved snapshot and result made from the current model are reused; changing the
     *  model makes generation, and so everything after it, run. */
    @Test void currentOutputsAreReusedAndAModelChangeMakesThemStale() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = project();
        saveWithResult(model, storage, "Accepted", null);

        List<ProjectBuild.Step> current = ProjectBuild.plan(model, storage);
        assertEquals(List.of(ProjectBuild.State.CURRENT, ProjectBuild.State.CURRENT,
                        ProjectBuild.State.MISSING, ProjectBuild.State.STALE),
                current.stream().map(ProjectBuild.Step::state).toList(),
                "the saved result is current but was never applied");

        model.rootClass().generationDepth(model.rootClass().generationDepth() + 1);
        ProjectBuild.Step generate = ProjectBuild.plan(model, storage).getFirst();
        assertEquals(ProjectBuild.State.STALE, generate.state());
        assertEquals(List.of("the model changed since this step generated"),
                generate.because());
    }

    @Test void anUnavailableStartingTreeStopsBuildAndIsRetriedOnTheNextBuild() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        model.name("Trees");
        model.rootClass().className("Tree");
        model.addClass(new GeneratedClassModel("Taxon"));
        var graph = model.findClass("PositionGraph");
        graph.graphSource(new GraphClassSource(new GraphDiscoveryConfiguration.StartNode("Tree", NodeUse.INTERMEDIATE_ONLY),
                List.of(new GraphDiscoveryConfiguration.NextNode(new GraphRelation("wikidata", "P171"),
                        GraphTraversalDirection.OUTGOING, NodeUse.CLASS_POPULATION, "Taxon", null, List.of(),
                        PopulationOperation.ADD, true, "", "",
                        new GraphRelationReaches(new GraphRelation("wikidata", "P105"),
                                GraphTraversalDirection.OUTGOING, EntityRef.wikidata("Q37517"))))));
        var operations = model.buildOperations();
        model.buildOperations(List.of(operations.get(0), operations.get(1), operations.get(2),
                operations.get(0).repeat(), operations.getLast()));
        var tree = new WikidataDynamicObject("Q1", "Test tree");
        tree.type("Tree");
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(tree), List.of(), null, model.copy()), null, List.of()), storage).write();
        saveGenerateOutputs(model, storage, List.of(tree));
        var snapshot = storage.snapshotFile(model.name()).toPath();
        String lastComplete = Files.readString(snapshot);
        var graphFile = GraphDiscoveryResultStore.destination(storage, model.name(), graph.className()).toPath();
        var requests = new ArrayList<List<String>>();
        try (var sparql = new WikidataSparqlClient("test", 1)) {
            var api = new WikidataApiClient("test") {
                @Override public PartialStatements getStatementsByPropertyPartial(List<String> qids,
                        List<String> properties, BatchLog log, StatementBatchCommitter committer) {
                    assertEquals(List.of("P105"), properties);
                    requests.add(qids);
                    return new PartialStatements(Map.of(), 1, qids);
                }

                @Override public Map<String, ApiEntity> getEntities(List<String> qids,
                        List<String> properties, BatchLog log) {
                    return Map.of("Q1", new ApiEntity("Q1", "Test tree", Map.of()));
                }
            };
            for (int attempt = 0; attempt < 2; attempt++) {
                var report = ProjectBuild.run(model, storage, WikidataAccess.of(sparql, api).bind(), null);
                assertEquals(ProjectBuild.State.INCOMPLETE, report.outcome());
                assertEquals(ProjectBuild.Action.STOPPED, report.steps().get(1).action());
                assertTrue(report.steps().get(1).detail().contains("Test tree (Q1)"), report.toString());
                assertEquals(ProjectBuild.Action.NOT_REACHED, report.steps().getLast().action());
                assertFalse(Files.exists(graphFile));
                assertEquals(lastComplete, Files.readString(snapshot));
                assertEquals(ProjectBuild.State.MISSING, ProjectBuild.plan(model, storage).get(1).state());
            }
        }
        assertEquals(List.of(List.of("Q1"), List.of("Q1")), requests);
    }

    @Test void graphsWithoutAStopKeepTheirExistingCheckpointSignature() {
        var model = project();
        assertEquals("graph-v1:2f01c635fbd5bf1f62e7243367b955cd3990a97df63923cd7bdd3c48783928f3",
                GraphResults.configurationSignature(model, model.findClass("PositionGraph")));
    }

    @Test void aNewGenerateCheckpointMustBeSavedEvenWithTheSameConfiguration() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Offices");
        model.rootClass().className("Position");
        var generate = new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, "");
        model.buildOperations(List.of(generate, new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        saveGenerateOutputs(model, storage, List.of(position("Q1")));
        assertEquals(ProjectBuild.State.CURRENT,
                ProjectBuild.run(model, storage, new QueryContext(), null).outcome());

        // Generation completed again, but the process exited before saving or reporting.
        saveGenerateOutputs(model, storage, List.of(position("Q2")));
        var plan = ProjectBuild.plan(model, storage);
        assertEquals(List.of(ProjectBuild.State.CURRENT, ProjectBuild.State.STALE),
                plan.stream().map(ProjectBuild.Step::state).toList());
        assertTrue(plan.getLast().explain().contains("latest Generate result"));

        var retry = ProjectBuild.run(model, storage, new QueryContext(), null);
        assertEquals(List.of(ProjectBuild.Action.REUSED, ProjectBuild.Action.RAN),
                retry.steps().stream().map(ProjectBuild.Done::action).toList());
        var persisted = ProjectLoad.read(storage.snapshotFile(model.name())).memberRoots();
        assertEquals(List.of("Q2"), persisted.stream().map(WikidataDynamicObject::getIdentifier).toList());
        for (int i = 0; i < 2; i++) {
            var next = ProjectBuild.run(model, storage, new QueryContext(), null);
            assertEquals(List.of(ProjectBuild.Action.REUSED, ProjectBuild.Action.REUSED),
                    next.steps().stream().map(ProjectBuild.Done::action).toList());
        }
    }

    @Test void reviewedAdmissionsAreVisibleOnlyOnFinalGenerationAndInvalidateItsSavedOutput()
            throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        var first = new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, "");
        var last = first.repeat();
        model.buildOperations(List.of(first, last,
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var target = model.rootClass();
        var curation = ManualCuration.forSnapshot(storage.snapshotFile(model.name()));
        var admission = new ReviewedAdmission(new Site(new Identity(target.declarationId(), "Q1"), "members"),
                new Identity(target.declarationId(), "Q2"),
                new ValueSource("Wikidata", "Q1", "P527", "https://www.wikidata.org/wiki/Q1"));
        curation.saveReviewedAdmission(admission);
        curation.save(); // A normal curation save must not overwrite independently saved decisions.
        assertEquals(admission.site(), curation.reviewedAdmissions().getFirst().site());
        assertEquals(admission.member(), curation.reviewedAdmissions().getFirst().member());
        assertEquals(admission.source().recordUrl(), curation.reviewedAdmissions().getFirst().source().recordUrl());

        var clean = ProjectBuild.plan(model, storage);
        assertEquals(ProjectBuild.State.MISSING, clean.getFirst().state());
        assertTrue(clean.getFirst().reviewedAdmissions().isEmpty());
        var expected = Map.of(target.className(), List.of("Q2"));
        assertEquals(expected, clean.get(1).reviewedAdmissions());
        assertTrue(BuildSourcesTest.mappings(BuildSources.of(model, clean)).anyMatch(mapping ->
                mapping.buildPlacement().startsWith("2 · ") && mapping.reviewed() != null));

        for (var operation : List.of(first, last)) {
            GenerationStepOutputStore.of(storage, model.name(), operation.declarationId()).save(
                    model, List.of(), List.of(), SelfReferenceLedger.EMPTY,
                    domain.datasource.graph.GraphDiscoveryState.EMPTY, Map.of());
        }
        var stale = ProjectBuild.plan(model, storage);
        assertEquals(ProjectBuild.State.CURRENT, stale.getFirst().state(),
                "the first Generate must not acquire an identity being reviewed later");
        assertEquals(ProjectBuild.State.STALE, stale.get(1).state());
        assertTrue(stale.get(1).explain().contains("Reviewed admissions"));
        GenerationStepOutputStore.of(storage, model.name(), last.declarationId()).save(
                model, List.of(), List.of(), SelfReferenceLedger.EMPTY,
                domain.datasource.graph.GraphDiscoveryState.EMPTY, expected);
        var reused = ProjectBuild.plan(model, storage);
        assertEquals(ProjectBuild.State.CURRENT, reused.get(1).state());
        var curationInput = BuildSources.of(model, reused).stream()
                .filter(source -> source.name().equals(BuildSources.SAVED_CURATION)).findFirst().orElseThrow();
        var admissionContribution = curationInput.contributions().getFirst();
        assertEquals(BuildSources.Role.ADMISSION, admissionContribution.role());
        assertEquals(target.className(), admissionContribution.className());
        assertNull(curationInput.provider());
        var reusedInput = admissionContribution.mappings().getFirst();
        assertEquals(BuildSources.Use.REUSED, reusedInput.placements().getFirst().use());
        assertEquals("2 · Generate project (reused)", reusedInput.buildPlacement());

        curation.saveReviewedAdmission(new ReviewedAdmission(admission.site(),
                new Identity(target.declarationId(), "Q3"), admission.source()));
        assertEquals(ProjectBuild.State.STALE, ProjectBuild.plan(model, storage).get(1).state());
    }

    @Test void aCleanBuildAcquiresReviewedMembersThroughOrdinaryGeneration() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Reviewed deities");
        var deity = new GeneratedClassModel("Deity");
        model.rootClass(deity);
        deity.seedQids().add("Q1");
        var group = model.getOrCreateClass("Group");
        var generate = new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, "");
        model.buildOperations(List.of(generate, new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var curation = ManualCuration.forSnapshot(storage.snapshotFile(model.name()));
        curation.saveReviewedAdmission(new ReviewedAdmission(
                new Site(new Identity(group.declarationId(), "Q3"), "members"),
                new Identity(deity.declarationId(), "Q2"),
                new ValueSource("Wikidata", "Q3", "P527", "https://www.wikidata.org/wiki/Q3")));
        var requested = new java.util.LinkedHashSet<String>();
        try (var source = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String sparql) {
                for (String id : List.of("Q1", "Q2")) {
                    if (sparql.contains("wd:" + id)) {
                        requested.add(id);
                        return List.of(new WikidataBinding(Map.of(
                                "value", "http://www.wikidata.org/entity/" + id,
                                "valueLabel", "Source label of " + id)));
                    }
                }
                throw new AssertionError("Unexpected source request: " + sparql);
            }
        }) {
            assertFalse(storage.snapshotFile(model.name()).isFile());
            assertFalse(GenerationStepOutputStore.of(storage, model.name(), generate.declarationId())
                    .snapshotFile().isFile());
            var report = ProjectBuild.run(model, storage, WikidataAccess.of(source, null)
                    .with(Datasource.DBPEDIA, source).bind(), null);
            assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report.steps().toString());
        }
        assertEquals(java.util.Set.of("Q1", "Q2"), requested);
        var saved = ProjectLoad.project(model, storage, storage.snapshotFile(model.name()));
        assertEquals(List.of("Q1", "Q2"), saved.objects().stream()
                .filter(object -> object.directClassNames().contains("Deity"))
                .map(WikidataDynamicObject::qid).sorted().toList());
        assertEquals("Source label of Q2", saved.objects().stream()
                .filter(object -> "Q2".equals(object.qid())).findFirst().orElseThrow().getDisplayName(),
                "the saved record contains the acquired label, not a curation placeholder");
    }

    @Test void aReturnedQidInTheWrongClassIsNotAnAcquiredAdmission() {
        var candidate = new WikidataDynamicObject("Q2", "Candidate");
        candidate.type("Organisation");
        var reviewed = Map.of("Person", List.of("Q2"));
        assertEquals(List.of("Person Q2"), ProjectBuild.missingReviewedAdmissions(reviewed, List.of(candidate)));
        candidate.assignClass("Person");
        assertTrue(ProjectBuild.missingReviewedAdmissions(reviewed, List.of(candidate)).isEmpty());
    }

    @Test void aChangedGraphConfigurationMakesItsResultStale() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = project();
        saveWithResult(model, storage, "Accepted", null);

        GeneratedClassModel graph = model.findClass("PositionGraph");
        graph.graphSource(new GraphClassSource(graph.graphSource().startNode(),
                List.of(node("P279"))));

        ProjectBuild.Step run = ProjectBuild.plan(model, storage).get(1);
        assertEquals(ProjectBuild.State.STALE, run.state());
        assertEquals(List.of("the configuration of PositionGraph changed"), run.because());
    }

    /** An undecided Review entry stops the build at Apply; Save is not reached, so the last
     *  complete output stays as it was, and the manifest says what happened. */
    @Test void aBuildStopsAtAwaitingDecisionWithoutReplacingTheSavedOutput() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = project();
        saveWithResult(model, storage, "Review", GraphDiscoveryResultStore.AWAIT_DECISION);
        String before = Files.readString(storage.snapshotFile(model.name()).toPath());

        ProjectBuild.Report report = ProjectBuild.run(model, storage, new QueryContext(), null);

        assertEquals(ProjectBuild.State.AWAITING_DECISION, report.outcome());
        assertEquals(List.of(ProjectBuild.Action.REUSED, ProjectBuild.Action.REUSED,
                        ProjectBuild.Action.STOPPED, ProjectBuild.Action.NOT_REACHED),
                report.steps().stream().map(ProjectBuild.Done::action).toList());
        assertTrue(report.steps().get(2).detail().contains("Position Q2 (Q2)"));
        assertEquals(before, Files.readString(storage.snapshotFile(model.name()).toPath()));
        assertTrue(Files.readString(report.manifest().toPath()).contains("AWAITING_DECISION"));
    }

    /** Decided, the same build applies the result and saves, naming every file it wrote. */
    @Test void aDecidedResultIsAppliedAndSaved() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = project();
        saveWithResult(model, storage, "Accepted", null);

        ProjectBuild.Report report = ProjectBuild.run(model, storage, new QueryContext(), null);

        assertEquals(ProjectBuild.State.CURRENT, report.outcome());
        assertEquals(List.of(ProjectBuild.Action.REUSED, ProjectBuild.Action.REUSED,
                        ProjectBuild.Action.RAN, ProjectBuild.Action.RAN),
                report.steps().stream().map(ProjectBuild.Done::action).toList());
        assertTrue(report.files().stream().anyMatch(line ->
                line.contains(storage.snapshotFile(model.name()).getPath())));
        assertEquals(List.of(ProjectBuild.State.CURRENT, ProjectBuild.State.CURRENT,
                        ProjectBuild.State.CURRENT, ProjectBuild.State.CURRENT),
                ProjectBuild.plan(model, storage).stream().map(ProjectBuild.Step::state).toList(),
                "a second build has nothing to do");
    }

    @Test void theSavedReviewSupersedesOlderAppliedAnnotationsInTheInstancePool() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        var graph = model.findClass("PositionGraph");
        var old = GraphDiscoveryResultStore.applied(result(model, annotation("Q1", "Accepted", null)));
        var results = new GraphResults(model, storage);
        var reviewed = GraphDiscoveryResultStore.applied(result(model, annotation("Q1", "Accepted", null)));
        results.record(graph, reviewed);
        assertTrue(GraphDiscoveryResultStore.review(reviewed, reviewed.instances(), "Rejected"));
        assertFalse(reviewed.applied());
        GraphDiscoveryResultStore.save(reviewed, storage);

        var reloaded = new GraphResults(model, storage);
        reloaded.restore(old.instances(), ignored -> { });
        assertTrue(reloaded.of(graph).acceptedIdentities().isEmpty());
        assertFalse(reloaded.of(graph).applied());
        assertEquals("Rejected", reloaded.of(graph).instances().getFirst()
                .get(GraphDiscoveryResultStore.MANUAL_DECISION));
    }

    /**
     * #430: Historical Positions' final replacement apply said 63 accepted identities
     * were still ungenerated, then Publish and Save ran and the manifest said CURRENT.
     * A final additive apply is not a complete output until all of its accepted identities
     * are members; only a later Generate is allowed to defer that obligation.
     */
    @Test void aFinalAdditiveApplyWithMissingIdentitiesStopsBeforePublishOrSave()
            throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = additiveProject(false);
        GeneratedClassModel graph = model.findClass("PositionGraph");
        model.buildOperations(List.of(
                new BuildOperation(BuildOperation.Kind.APPLY_GRAPH_DECISIONS,
                        graph.declarationId()),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        saveAppliedAdditiveResult(model, storage);
        String before = Files.readString(storage.snapshotFile(model.name()).toPath());

        List<ProjectBuild.Step> plan = ProjectBuild.plan(model, storage);
        assertEquals(ProjectBuild.State.STALE, plan.getFirst().state());
        assertEquals(List.of("1 accepted PositionGraph identity is not a member of Position"),
                plan.getFirst().because());

        ProjectBuild.Report report = ProjectBuild.run(model, storage, new QueryContext(), null);

        assertEquals(ProjectBuild.State.INCOMPLETE, report.outcome());
        assertEquals(List.of(ProjectBuild.Action.STOPPED, ProjectBuild.Action.NOT_REACHED),
                report.steps().stream().map(ProjectBuild.Done::action).toList());
        assertTrue(report.steps().getFirst().detail().contains(
                "no later Generate project step will acquire the 1 missing accepted identity"),
                report.steps().getFirst().detail());
        assertEquals(before, Files.readString(storage.snapshotFile(model.name()).toPath()),
                "the last complete snapshot is not replaced");
        assertTrue(Files.readString(report.manifest().toPath()).contains("INCOMPLETE"));
    }

    /**
     * #423: a reused Generate hands on what IT produced. The project snapshot is what Save
     * project wrote after later steps reshaped that output: here it holds only Q1, while
     * the Generate step produced Q1, Q2 and Q3. Reading the snapshot is how Historical
     * Positions' replacement chain started from the previous build's expansion.
     */
    @Test void aReusedGenerateSuppliesItsOwnOutputNotTheReshapedSnapshot() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = project();
        saveWithResult(model, storage, "Accepted", null);
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(position("Q1")), List.of(), null, model.copy()),
                null, new GraphResults(model, storage).all()), storage).write();
        saveGenerateOutputs(model, storage,
                List.of(position("Q1"), position("Q2"), position("Q3")));

        ProjectBuild.Report report = ProjectBuild.run(model, storage, new QueryContext(), null);

        assertEquals(ProjectBuild.State.CURRENT, report.outcome());
        assertEquals(ProjectBuild.Action.REUSED, report.steps().getFirst().action());
        assertTrue(report.steps().get(2).detail().contains(
                        "kept 2 accepted Position instance(s) from 3 existing instance(s)"),
                report.steps().get(2).detail());
    }

    /**
     * The Historical Positions shape (#423, #424): an additive graph runs between two
     * Generates. Its saved result accepted Q3, which was never generated. The first
     * Generate must not acquire Q3: the graph runs again after it, and Q3 in its input
     * would keep the rerun from reaching it, so each build would depend on the last. The
     * Generate after the graph's apply is the one that owes Q3.
     */
    @Test void aGenerateBeforeAGraphRunLeavesThatGraphsSavedIdentitiesToTheGenerateAfterIt()
            throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = additiveProject(true);
        saveAppliedAdditiveResult(model, storage);

        List<ProjectBuild.Step> plan = ProjectBuild.plan(model, storage);

        assertEquals(List.of(ProjectBuild.State.CURRENT, ProjectBuild.State.CURRENT,
                        ProjectBuild.State.CURRENT, ProjectBuild.State.STALE,
                        ProjectBuild.State.STALE),
                plan.stream().map(ProjectBuild.Step::state).toList());
        assertEquals(List.of("the accepted population input changed: it now requests 2 supplemental identities, "
                        + "its output acquired 0"), plan.get(3).because());
        GraphResults saved = new GraphResults(model, storage);
        saved.restore(List.of(), ignored -> { });
        assertTrue(ProjectBuild.acquisitionsOf(model, saved,
                        model.buildOperations().getFirst()).isEmpty(),
                "the first Generate acquires nothing from a graph that runs after it");
        assertTrue(ProjectBuild.laterGenerateAcquires(model, saved,
                        model.buildOperations().get(2), model.findClass("PositionGraph")),
                "the applied result is explicitly owed by the later Generate");
    }

    /** The other side: a saved result the build does not run again is current, so its
     *  ungenerated identities are owed by the build's Generate. */
    @Test void aSavedResultTheBuildDoesNotRerunIsAcquiredByItsGenerate() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = additiveProject(false);
        saveAppliedAdditiveResult(model, storage);

        ProjectBuild.Step generate = ProjectBuild.plan(model, storage).getFirst();

        assertEquals(ProjectBuild.State.STALE, generate.state());
        assertEquals(List.of("the accepted population input changed: it now requests 2 supplemental identities, "
                        + "its output acquired 0"), generate.because());
    }

    @Test void aSavedGraphResultFromAnOlderConfigurationCannotSupplyInstances()
            throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = additiveProject(false);
        var graph = model.findClass("PositionGraph");
        saveAppliedAdditiveResult(model, storage);
        var current = new GraphResults(model, storage);
        current.restore(List.of(), ignored -> { });
        assertEquals(Map.of("Position", List.of("Q3")),
                current.pendingPopulationAcquisitions(List.of(position("Q1"))));

        var older = current.of(graph);
        older.instances().forEach(annotation -> annotation.put(
                GraphDiscoveryResultStore.CONFIGURATION_SIGNATURE, "graph-v1:previous-configuration"));
        GraphDiscoveryResultStore.save(older, storage);

        var reopened = new GraphResults(model, storage);
        reopened.restore(List.of(), ignored -> { });
        assertTrue(reopened.of(graph).applied(), "older annotations are still retained");
        assertTrue(reopened.pendingPopulationAcquisitions(List.of(position("Q1"))).isEmpty());
        assertTrue(ProjectBuild.acquisitionsOf(model, reopened,
                model.buildOperations().getFirst()).isEmpty());
    }

    @Test void anAdditiveGraphAcquiresMembersUsingTheOutputClassOwnSource()
            throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = additiveProject(false);
        GeneratedClassModel output = model.findClass("Position");
        output.baseClassName(model.getOrCreateClass("GroupMember").className());
        output.membership(EntityBound.relation("P31", List.of("Q4164871"), false));
        saveAppliedAdditiveResult(model, storage);

        GraphResults saved = new GraphResults(model, storage);
        saved.restore(List.of(), ignored -> { });
        assertEquals(java.util.Map.of("Position", List.of("Q1", "Q3")),
                ProjectBuild.acquisitionsOf(model, saved, model.buildOperations().getFirst()),
                "the accepted IDs must load the output subclass's fields, not the base's");
    }

    /** Offices whose PositionGraph ADDS to Position; with {@code graphInBuild} the build is
     *  Generate, Run graph, Apply, Generate, Save, otherwise Generate, Save. */
    private static GeneratedProjectModel additiveProject(boolean graphInBuild) {
        GeneratedProjectModel model = project();
        GeneratedClassModel graph = model.findClass("PositionGraph");
        graph.graphSource(new GraphClassSource(graph.graphSource().startNode(), List.of(
                new domain.datasource.graph.GraphDiscoveryConfiguration.NextNode(
                        new domain.datasource.graph.GraphRelation("wikidata", "P1366"),
                        domain.datasource.graph.GraphTraversalDirection.OUTGOING,
                        domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                        "Position", null, List.of(),
                        domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation.ADD,
                        false))));
        String graphId = graph.declarationId();
        model.buildOperations(graphInBuild
                ? List.of(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                        new BuildOperation(BuildOperation.Kind.RUN_GRAPH_CONSTRAINT, graphId),
                        new BuildOperation(BuildOperation.Kind.APPLY_GRAPH_DECISIONS, graphId),
                        new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                        new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, ""))
                : List.of(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                        new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        return model;
    }

    /** Saves generated Position Q1 and an applied, additive PositionGraph result that
     *  accepted Q1 and the never-generated Q3. */
    private static void saveAppliedAdditiveResult(GeneratedProjectModel model,
                                                  DomainStorage storage) throws Exception {
        GraphResults results = new GraphResults(model, storage);
        GeneratedClassModel graph = model.findClass("PositionGraph");
        GraphDiscoveryResultStore.Artifact plain = result(model,
                annotation("Q1", "Accepted", null), annotation("Q3", "Accepted", null));
        results.record(graph, GraphDiscoveryResultStore.applied(
                new GraphDiscoveryResultStore.Artifact(plain.projectName(), plain.type(),
                        plain.outputClass(),
                        domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation.ADD,
                        plain.instances(), plain.candidates(), plain.model())));
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(position("Q1")), List.of(), null, model.copy()),
                null, results.all()), storage).write();
        saveGenerateOutputs(model, storage, List.of(position("Q1")));
    }

    /** Records every Generate step of the build as having produced {@code objects} for the
     *  current model, acquiring nothing extra. */
    private static void saveGenerateOutputs(GeneratedProjectModel model, DomainStorage storage,
                                            List<WikidataDynamicObject> objects)
            throws Exception {
        for (BuildOperation operation : model.buildOperations()) {
            if (operation.kind() != BuildOperation.Kind.GENERATE_PROJECT) continue;
            GenerationStepOutputStore.of(storage, model.name(), operation.declarationId())
                    .save(model, objects, List.of(), SelfReferenceLedger.EMPTY,
                            domain.datasource.graph.GraphDiscoveryState.EMPTY, java.util.Map.of());
        }
    }

    /** Saves generated Positions Q1 and Q2 and a PositionGraph result in which Q1 is
     *  accepted and Q2 carries {@code decision}, recorded from the current configuration. */
    private static void saveWithResult(GeneratedProjectModel model, DomainStorage storage,
                                       String decision, String disposition) throws Exception {
        GraphResults results = new GraphResults(model, storage);
        GeneratedClassModel graph = model.findClass("PositionGraph");
        results.record(graph, result(model,
                annotation("Q1", "Accepted", null), annotation("Q2", decision, disposition)));
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(position("Q1"), position("Q2")), List.of(), null,
                        model.copy()), null, results.all()), storage).write();
        saveGenerateOutputs(model, storage, List.of(position("Q1"), position("Q2")));
    }

    private static GeneratedProjectModel project() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.name("Offices");
        model.rootClass().className("Position");
        GeneratedClassModel graph = model.getOrCreateClass("PositionGraph");
        graph.classKind(ClassKind.GRAPH);
        graph.graphSource(new GraphClassSource(
                new domain.datasource.graph.GraphDiscoveryConfiguration.StartNode("Position", "",
                        domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(node("P31"))));
        String graphId = graph.declarationId();
        model.buildOperations(List.of(
                new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.RUN_GRAPH_CONSTRAINT, graphId),
                new BuildOperation(BuildOperation.Kind.APPLY_GRAPH_DECISIONS, graphId),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        return model;
    }

    private static domain.datasource.graph.GraphDiscoveryConfiguration.NextNode node(String pid) {
        return new domain.datasource.graph.GraphDiscoveryConfiguration.NextNode(
                new domain.datasource.graph.GraphRelation("wikidata", pid),
                domain.datasource.graph.GraphTraversalDirection.OUTGOING,
                domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Position", null);
    }

    private static WikidataDynamicObject position(String qid) {
        WikidataDynamicObject value = new WikidataDynamicObject(qid, "Position " + qid);
        value.type("Position");
        return value;
    }

    private static WikidataDynamicObject annotation(String qid, String decision,
                                                    String disposition) {
        WikidataDynamicObject annotation = new WikidataDynamicObject(qid, "Position " + qid);
        annotation.type("PositionGraph");
        annotation.put(GraphDiscoveryResultStore.GRAPH_DECISION, decision);
        if (disposition != null) {
            annotation.put(GraphDiscoveryResultStore.REVIEW_DISPOSITION, disposition);
        }
        annotation.put(GraphDiscoveryResultStore.ANNOTATED_INSTANCE, position(qid));
        return annotation;
    }

    private static GraphDiscoveryResultStore.Artifact result(GeneratedProjectModel model,
                                                             WikidataDynamicObject... records) {
        List<WikidataDynamicObject> annotations = List.of(records);
        List<WikidataDynamicObject> candidates = new ArrayList<>();
        for (WikidataDynamicObject value : annotations) {
            candidates.add((WikidataDynamicObject)
                    value.get(GraphDiscoveryResultStore.ANNOTATED_INSTANCE));
        }
        return new GraphDiscoveryResultStore.Artifact(model.name(), "PositionGraph", "Position",
                annotations, candidates, new SnapshotDomain(annotations,
                        GraphDiscoveryResultStore.fieldGraph("PositionGraph", "Position",
                                annotations)));
    }
}
