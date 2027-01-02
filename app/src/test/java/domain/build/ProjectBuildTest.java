package domain.build;

import dataset.DomainStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import domain.build.GraphDiscoveryResultStore;
import domain.build.GraphResults;
import domain.build.ProjectSave;
import domain.config.BuildOperation;
import domain.config.ClassKind;
import domain.config.EntityBound;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GraphClassSource;
import domain.config.VocabularySelection;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphDiscoveryConfiguration.LevelCutoff;
import domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse;
import domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation;
import domain.datasource.graph.GraphDiscoveryState;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.constraint.GraphRelationReaches;
import domain.curation.ManualCuration;
import domain.curation.ReviewedAdmission;
import domain.curation.ValueSource;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.Site;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.FakeWikidataApiClient;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A build runs its configured steps without a window. Acquisition cases use a fake source.
 */
class ProjectBuildTest {

    @TempDir Path root;

    @Test void allConfiguredStepsAreReadyOnEveryPlan() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        assertTrue(ProjectBuild.plan(model, storage).stream().allMatch(ProjectBuild.Step::runs));

        saveWithResult(model, storage, "Accepted", null);
        assertTrue(ProjectBuild.plan(model, storage).stream().allMatch(ProjectBuild.Step::runs),
                "saved outputs do not skip any configured step");
    }

    @Test void loadsOnlyMissingGraphInstancesAndKeepsThePreviousSnapshotIfTheyAreUnavailable()
            throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        model.rootClass().className("Tree");
        model.rootClass().seedQids().add("Q1");
        model.addClass(new GeneratedClassModel("Taxon"));
        var graph = model.findClass("PositionGraph");
        graph.graphSource(new GraphClassSource(new GraphDiscoveryConfiguration.StartNode("Tree",
                NodeUse.INTERMEDIATE_ONLY),
                List.of(new GraphDiscoveryConfiguration.NextNode(new GraphRelation("wikidata", "P171"),
                        GraphTraversalDirection.OUTGOING, NodeUse.CLASS_POPULATION, "Taxon", null,
                        List.of(), PopulationOperation.ADD, false))));
        var steps = model.buildOperations();
        var load = new BuildOperation(BuildOperation.Kind.LOAD_GRAPH_ADDITIONS, graph.declarationId());
        model.buildOperations(List.of(steps.getFirst(), steps.get(1), steps.get(2), load, steps.getLast()));
        assertTrue(ProjectBuild.plan(model, storage).stream().allMatch(ProjectBuild.Step::runs));

        var reads = new ArrayList<String>();
        var unavailable = new java.util.concurrent.atomic.AtomicBoolean();
        var api = new FakeWikidataApiClient() {
            @Override public PartialStatements getStatementsByPropertyPartial(List<String> qids,
                    List<String> properties, BatchLog log, StatementBatchCommitter committer) throws Exception {
                assertEquals(List.of("P171"), properties);
                assertEquals(List.of("Q1"), qids);
                var statements = Map.of("P171", Map.of("Q1", List.of(new ApiStatement("", "Q3", Map.of()))));
                committer.commit(qids, statements);
                return new PartialStatements(statements, 0, List.of());
            }
        }.entity("Q1", "Source label of Q1").entity("Q3", "Source label of Q3");
        try (var source = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String sparql) {
                assertFalse(sparql.contains("wd:Q1") && sparql.contains("wd:Q3"), sparql);
                String id = sparql.contains("wd:Q1") ? "Q1" : "Q3";
                assertTrue(sparql.contains("wd:" + id), sparql);
                reads.add(id);
                if (id.equals("Q3") && unavailable.get()) return List.of();
                return List.of(new WikidataBinding(Map.of("value", "http://www.wikidata.org/entity/" + id,
                        "valueLabel", "Source label of " + id)));
            }
        }) {
            var context = WikidataAccess.of(source, api).with(Datasource.DBPEDIA, source).bind();
            var built = ProjectBuild.run(model, storage, context, null);
            assertEquals(ProjectBuild.State.CURRENT, built.outcome(), built.toString());
            assertEquals(List.of("Q1", "Q3"), reads);
            var snapshot = storage.snapshotFile(model.name());
            var saved = ProjectLoad.read(snapshot).memberRoots();
            assertTrue(saved.stream().anyMatch(value -> "Q1".equals(value.qid())
                    && value.directClassNames().contains("Tree") && value.getDisplayName().equals("Source label of Q1")));
            assertTrue(saved.stream().anyMatch(value -> "Q3".equals(value.qid())
                    && value.directClassNames().contains("Taxon")));

            var previous = Files.readString(snapshot.toPath());
            unavailable.set(true);
            reads.clear();
            var incomplete = ProjectBuild.run(model, storage, context, null);
            assertEquals(ProjectBuild.State.INCOMPLETE, incomplete.outcome(), incomplete.toString());
            assertEquals(ProjectBuild.Action.STOPPED, incomplete.steps().get(3).action());
            assertEquals(ProjectBuild.Action.NOT_REACHED, incomplete.steps().getLast().action());
            assertEquals(List.of("Q1", "Q3"), reads);
            assertEquals(previous, Files.readString(snapshot.toPath()));
        }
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
        model.buildOperations(List.of(operations.get(1), operations.get(2), operations.get(0), operations.getLast()));
        var tree = new WikidataDynamicObject("Q1", "Test tree");
        tree.type("Tree");
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(tree), List.of(), null, model.copy()), null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name()).toPath();
        String lastComplete = Files.readString(snapshot);
        var graphFile = GraphDiscoveryResultStore.destination(storage, model.name(), graph.className()).toPath();
        var requests = new ArrayList<List<String>>();
        try (var sparql = new WikidataSparqlClient("test", 1)) {
            var api = new FakeWikidataApiClient() {
                @Override public PartialStatements getStatementsByPropertyPartial(List<String> qids,
                        List<String> properties, BatchLog log, StatementBatchCommitter committer) {
                    assertEquals(List.of("P105"), properties);
                    requests.add(qids);
                    return new PartialStatements(Map.of(), 1, qids);
                }
            }.entity("Q1", "Test tree");
            for (int attempt = 0; attempt < 2; attempt++) {
                var report = ProjectBuild.run(model, storage, WikidataAccess.of(sparql, api).bind(), null);
                assertEquals(ProjectBuild.State.INCOMPLETE, report.outcome());
                assertEquals(ProjectBuild.Action.STOPPED, report.steps().getFirst().action());
                assertTrue(report.steps().getFirst().detail().contains("Test tree (Q1)"), report.toString());
                assertEquals(ProjectBuild.Action.NOT_REACHED, report.steps().getLast().action());
                assertFalse(Files.exists(graphFile));
                assertEquals(lastComplete, Files.readString(snapshot));
            }
        }
        assertEquals(List.of(List.of("Q1"), List.of("Q1")), requests);
    }

    @Test void graphsWithoutAStopKeepTheirExistingCheckpointSignature() {
        var model = project();
        assertEquals("graph-v1:2f01c635fbd5bf1f62e7243367b955cd3990a97df63923cd7bdd3c48783928f3",
                GraphResults.configurationSignature(model, model.findClass("PositionGraph")));
    }

    @Test void movingAnOrderedCutoffToAnotherNodeInvalidatesTheSavedResult() {
        var model = project();
        var graph = model.findClass("PositionGraph");
        var levels = new VocabularySelection("Position levels");
        levels.valueQids(List.of("Q1", "Q2"));
        model.addSelection(levels);
        var cutoff = new LevelCutoff(levels.declarationId(), false, false, false, "");
        graph.graphSource().nextNodes(List.of(repeatingNode("P31", NodeUse.INTERMEDIATE_ONLY, cutoff),
                repeatingNode("P279", NodeUse.CLASS_POPULATION, null)));
        var results = new GraphResults(model, DomainStorage.in(root.toFile()));
        results.record(graph, result(model, annotation("Q1", "Accepted", null)));
        assertEquals(1, results.current().size());

        graph.graphSource().nextNodes(List.of(repeatingNode("P31", NodeUse.INTERMEDIATE_ONLY, null),
                repeatingNode("P279", NodeUse.CLASS_POPULATION, cutoff)));

        assertTrue(results.current().isEmpty());
        assertEquals(1, results.all().size(), "keep the annotation for review during the next run");
    }

    private static GraphDiscoveryConfiguration.NextNode repeatingNode(String pid, NodeUse use, LevelCutoff cutoff) {
        return new GraphDiscoveryConfiguration.NextNode(new GraphRelation("wikidata", pid),
                GraphTraversalDirection.OUTGOING, use, use == NodeUse.CLASS_POPULATION ? "Position" : "",
                null, List.of(), PopulationOperation.ADD, true, "", "",
                new GraphRelationReaches(new GraphRelation("wikidata", "P105"),
                        GraphTraversalDirection.OUTGOING, EntityRef.wikidata("Q2")), List.of(), cutoff);
    }

    @Test void unchangedBuildsAcquireFreshValuesAndSaveThem() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var upstream = new GeneratedProjectModel();
        upstream.name("Taxonomy source");
        upstream.rootClass().className("Taxon");
        upstream.rootClass().seedQids().add("Q2");
        upstream.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var upstreamFile = storage.modelFile(upstream.name());
        Files.createDirectories(upstreamFile.getParentFile().toPath());
        new GeneratedProjectModelStore().save(upstream, upstreamFile);

        var model = new GeneratedProjectModel();
        model.name("Offices");
        model.rootClass().className("Position");
        model.rootClass().seedQids().add("Q1");
        model.buildOperations(List.of(BuildOperation.dependency(upstream.name()),
                new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));

        var version = new java.util.concurrent.atomic.AtomicInteger();
        try (var source = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String sparql) {
                assertTrue(sparql.contains("wd:Q1") || sparql.contains("wd:Q2"), sparql);
                String qid = sparql.contains("wd:Q2") ? "Q2" : "Q1";
                return List.of(new WikidataBinding(Map.of(
                        "value", "http://www.wikidata.org/entity/" + qid,
                        "valueLabel", qid + " version " + version.get())));
            }
        }) {
            for (int attempt = 1; attempt <= 2; attempt++) {
                version.set(attempt);
                var api = new FakeWikidataApiClient()
                        .entity("Q1", "Q1 version " + attempt).entity("Q2", "Q2 version " + attempt);
                var context = WikidataAccess.of(source, api).with(Datasource.DBPEDIA, source).bind();
                var result = ProjectBuild.run(model, storage, context, null);
                assertEquals(ProjectBuild.State.CURRENT, result.outcome(), result.toString());
                assertEquals(List.of(ProjectBuild.Action.RAN, ProjectBuild.Action.RAN, ProjectBuild.Action.RAN),
                        result.steps().stream().map(ProjectBuild.Done::action).toList());
                var member = ProjectLoad.read(storage.snapshotFile(model.name())).memberRoots().getFirst();
                assertEquals("Q1 version " + attempt, member.getDisplayName());
                var taxon = ProjectLoad.read(storage.snapshotFile(upstream.name())).memberRoots().getFirst();
                assertEquals("Q2 version " + attempt, taxon.getDisplayName());
            }
        }
    }

    @Test void reviewedAdmissionsAreVisibleOnlyOnFinalGeneration()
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
        assertEquals(ProjectBuild.State.READY, clean.getFirst().state());
        assertTrue(clean.getFirst().reviewedAdmissions().isEmpty());
        var expected = Map.of(target.className(), List.of("Q2"));
        assertEquals(expected, clean.get(1).reviewedAdmissions());
        assertTrue(BuildSourcesTest.mappings(BuildSources.of(model, clean)).anyMatch(mapping ->
                mapping.buildPlacement().startsWith("2 · ") && mapping.reviewed() != null));

        var curationInput = BuildSources.of(model, clean).stream()
                .filter(source -> source.name().equals(BuildSources.SAVED_CURATION)).findFirst().orElseThrow();
        var contribution = curationInput.contributions().getFirst();
        assertEquals(BuildSources.Role.ADMISSION, contribution.role());
        assertEquals(target.className(), contribution.className());
        assertNull(curationInput.provider());
        assertEquals("2 · Generate project", contribution.mappings().getFirst().buildPlacement());

        curation.saveReviewedAdmission(new ReviewedAdmission(admission.site(),
                new Identity(target.declarationId(), "Q3"), admission.source()));
        assertEquals(Map.of(target.className(), List.of("Q2", "Q3")),
                ProjectBuild.plan(model, storage).get(1).reviewedAdmissions());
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
            var api = new FakeWikidataApiClient()
                    .entity("Q1", "Source label of Q1").entity("Q2", "Source label of Q2");
            var report = ProjectBuild.run(model, storage, WikidataAccess.of(source, api)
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

    /**
     * A museum roster names a painter outside the model: no group card carries that
     * evidence. Accepting the painter used to add the card to the snapshot only, so the
     * next Build dropped it. A reviewed admission from the cited page is acquired by every
     * Build and its card keeps the cited passage.
     */
    @Test void theReviewedPainterUsesOneRankedPlaceAndKeepsBothPassagesFromTheSamePage() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Reviewed painters");
        var painter = new GeneratedClassModel("Painter");
        model.rootClass(painter);
        painter.populationSource(new domain.datasource.api.SourceRecipe("wikidata",
                "collection-works-and-sitelinks", Map.of(
                        "collectionSource", "Rank collections by work count", "maximumCollections", "1",
                        "memberProperty", "P106", "memberValues", "Q1028181", "limit", "2")));
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        String page = "https://museum.example/the-eight";
        String passage = "The Eight (Róbert Berény, Béla Czóbel and others) exhibited together.";
        String secondPassage = "The members of The Eight (Róbert Berény and colleagues) held a third exhibition.";
        var document = new domain.datasource.evidence.SourceDocument("cited-web-record", "", "The Eight · Museum",
                page, "", domain.datasource.evidence.ContentDigest.sha256(passage + secondPassage), "2026-12-28T00:00:00Z");
        var fragment = domain.datasource.evidence.EvidenceFragment.positioned(document, "Text block 1", 0, passage);
        var secondFragment = domain.datasource.evidence.EvidenceFragment.positioned(
                document, "Text block 2", 0, secondPassage);
        var claim = new domain.datasource.evidence.ExtractedClaim(domain.datasource.EntityRef.wikidata("Q9"),
                "named member", "Róbert Berény", null, List.of(fragment), "museum roster review", "1", "", 1.0, List.of());
        var secondClaim = new domain.datasource.evidence.ExtractedClaim(domain.datasource.EntityRef.wikidata("Q9"),
                "named member", "Róbert Berény", null, List.of(secondFragment), "museum roster review", "1", "", 1.0, List.of());
        var member = new Identity(painter.declarationId(), "Q2");
        var admission = new ReviewedAdmission(null, member,
                new ValueSource("cited-web-record", page + "#Text block 1:0", null, "Membership of The Eight", null, page,
                        List.of(claim)));
        var secondAdmission = new ReviewedAdmission(null, member,
                new ValueSource("cited-web-record", page + "#Text block 2:0", null, "Membership of The Eight", null, page,
                        List.of(secondClaim)));
        var curation = ManualCuration.forSnapshot(storage.snapshotFile(model.name()));
        curation.saveReviewedAdmissionsWithinLimit(painter.declarationId(), 1, List.of(admission, secondAdmission));
        curation.saveReviewedAdmissionsWithinLimit(painter.declarationId(), 1, List.of(admission, secondAdmission));
        var tooMany = new ReviewedAdmission(null, new Identity(painter.declarationId(), "Q3"), admission.source());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
                curation.saveReviewedAdmissionsWithinLimit(painter.declarationId(), 1, List.of(tooMany)));
        assertEquals(List.of(admission.citation(), secondAdmission.citation()), curation.reviewedAdmissions().stream()
                .map(ReviewedAdmission::citation).toList(), "repeat acceptance keeps each distinct passage once");

        var plan = ProjectBuild.plan(model, storage);
        assertEquals(Map.of("Painter", List.of("Q2")), plan.getFirst().reviewedAdmissions());
        assertTrue(BuildSourcesTest.mappings(BuildSources.of(model, plan)).anyMatch(mapping -> mapping.reviewed() != null
                && mapping.settings().stream().anyMatch(setting -> setting.caption().equals("Cited by: The Eight · Museum"))));

        assertTrue(BuildSources.of(model, plan).stream().flatMap(source -> source.contributions().stream())
                .anyMatch(contribution -> contribution.how().contains("2-member population limit")));

        try (var source = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String sparql) {
                if (sparql.contains("COUNT(DISTINCT ?work)")) {
                    assertTrue(sparql.contains("?work wdt:P195 ?collection") && sparql.contains("LIMIT 1"), sparql);
                    return List.of(new WikidataBinding(Map.of("collection", "Q819", "works", "50")));
                }
                if (sparql.contains("wikibase:sitelinks")) {
                    return List.of(new WikidataBinding(Map.of("creator", "Q1", "sitelinks", "80")),
                            new WikidataBinding(Map.of("creator", "Q4", "sitelinks", "40")));
                }
                if (sparql.contains("VALUES ?collection")) {
                    assertTrue(sparql.contains("VALUES ?collection { wd:Q819 }"), sparql);
                    return List.of();
                }
                assertTrue(sparql.contains("wd:Q1") && sparql.contains("wd:Q2") && !sparql.contains("wd:Q4"), sparql);
                return List.of("Q2", "Q1").stream().map(id -> new WikidataBinding(Map.of(
                        "value", "http://www.wikidata.org/entity/" + id, "valueLabel", "Painter " + id))).toList();
            }
        }) {
            var api = new FakeWikidataApiClient().entity("Q1", "Painter Q1").entity("Q2", "Painter Q2");
            var context = WikidataAccess.of(source, api).with(Datasource.DBPEDIA, source).bind();
            var previewPlan = domain.config.ModelSourceExecutionPlan.synchronizeAndCompile(
                    model, domain.datasource.Datasources.standard());
            var preview = PopulationSourceExecution.resolve(model, painter, previewPlan)
                    .acquire(context, null, model, painter, storage);
            assertEquals(List.of("Q1", "Q2"), preview.qids());
            assertEquals(List.of(admission.citation(), secondAdmission.citation()),
                    preview.sources().get(EntityRef.wikidata("Q2")));
            assertEquals(List.of("Q1"), preview.sampled(1).qids());
            var report = ProjectBuild.run(model, storage, context, null);
            assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report.steps().toString());
        }
        var saved = ProjectLoad.project(model, storage, storage.snapshotFile(model.name()));
        assertEquals(List.of("Q1", "Q2"), saved.objects().stream()
                .filter(object -> object.directClassNames().contains("Painter"))
                .map(WikidataDynamicObject::qid).sorted().toList());
        var berény = saved.objects().stream().filter(object -> "Q2".equals(object.qid())
                && object.directClassNames().contains("Painter")).findFirst().orElseThrow();
        var citations = berény.populationSources().stream().filter(value -> page.equals(value.url())).toList();
        assertEquals(List.of(admission.citation(), secondAdmission.citation()), citations);
        var unrelated = saved.objects().stream().filter(object -> "Q1".equals(object.qid())).findFirst().orElseThrow();
        assertTrue(unrelated.populationSources().isEmpty(), "only the cited member keeps the citation");

        var snapshot = storage.snapshotFile(model.name()).toPath();
        byte[] before = Files.readAllBytes(snapshot);
        try (var source = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String sparql) throws Exception {
                assertTrue(sparql.contains("COUNT(DISTINCT ?work)"), sparql);
                throw new java.net.http.HttpTimeoutException("Collection ranking timed out");
            }
        }) {
            var context = WikidataAccess.of(source, new FakeWikidataApiClient())
                    .with(Datasource.DBPEDIA, source).bind();
            var report = ProjectBuild.run(model, storage, context, null);
            assertEquals(ProjectBuild.State.INCOMPLETE, report.outcome(), report.steps().toString());
            assertTrue(report.steps().toString().contains("Could not rank collections by work count"));
        }
        org.junit.jupiter.api.Assertions.assertArrayEquals(before, Files.readAllBytes(snapshot));
    }

    @Test void additiveGraphResultsDoNotTakeRankedPlacesReservedForReviewedAdmissions() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = additiveProject(false);
        var position = model.findClass("Position");
        position.populationSource(new domain.datasource.api.SourceRecipe("wikidata",
                "collection-works-and-sitelinks", Map.of(
                        "collectionSource", "Use selected collections", "collections", "Q819",
                        "memberProperty", "P31", "memberValues", "Q4164871", "limit", "2")));
        saveAppliedAdditiveResult(model, storage);
        var sourceCitation = new ValueSource("cited-web-record", "reviewed-list", null, "Named position",
                null, "https://example.org/positions", List.of());
        ManualCuration.forSnapshot(storage.snapshotFile(model.name())).saveReviewedAdmission(
                new ReviewedAdmission(null, new Identity(position.declarationId(), "Q2"), sourceCitation));

        var loadedBatches = new java.util.concurrent.CopyOnWriteArrayList<Set<String>>();
        try (var source = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String sparql) {
                if (sparql.contains("wikibase:sitelinks")) {
                    return List.of(new WikidataBinding(Map.of("creator", "Q4", "sitelinks", "80")),
                            new WikidataBinding(Map.of("creator", "Q5", "sitelinks", "40")));
                }
                if (sparql.contains("VALUES ?collection")) return List.of();
                assertTrue(sparql.contains("VALUES ?value"), sparql);
                var ids = List.of("Q1", "Q2", "Q3", "Q4", "Q5").stream()
                        .filter(id -> sparql.contains("wd:" + id)).toList();
                loadedBatches.add(Set.copyOf(ids));
                return ids.stream().map(id -> new WikidataBinding(Map.of(
                        "value", "http://www.wikidata.org/entity/" + id, "valueLabel", "Position " + id))).toList();
            }
        }) {
            var api = new FakeWikidataApiClient()
                    .entity("Q1", "Position Q1").entity("Q2", "Position Q2")
                    .entity("Q3", "Position Q3").entity("Q4", "Position Q4");
            var context = WikidataAccess.of(source, api).with(Datasource.DBPEDIA, source).bind();
            var report = ProjectBuild.run(model, storage, context, null);
            assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report.steps().toString());
        }
        assertEquals(List.of(Set.of("Q2", "Q4"), Set.of("Q1", "Q3")), loadedBatches);
        var saved = ProjectLoad.project(model, storage, storage.snapshotFile(model.name()));
        assertEquals(List.of("Q1", "Q2", "Q3", "Q4"), saved.objects().stream()
                .filter(object -> object.directClassNames().contains("Position"))
                .map(WikidataDynamicObject::qid).sorted().toList());
    }

    @Test void aReturnedQidInTheWrongClassIsNotAnAcquiredAdmission() {
        var candidate = new WikidataDynamicObject("Q2", "Candidate");
        candidate.type("Organisation");
        var reviewed = Map.of("Person", List.of("Q2"));
        assertEquals(List.of("Person Q2"), ProjectBuild.missingReviewedAdmissions(reviewed, List.of(candidate)));
        candidate.assignClass("Person");
        assertTrue(ProjectBuild.missingReviewedAdmissions(reviewed, List.of(candidate)).isEmpty());
    }

    @Test void aChangedGraphConfigurationRequiresARerunBeforeApplying() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = project();
        saveWithResult(model, storage, "Accepted", null);

        GeneratedClassModel graph = model.findClass("PositionGraph");
        graph.graphSource(new GraphClassSource(graph.graphSource().startNode(),
                List.of(node("P279"))));

        useSavedGraphInput(model);
        ProjectBuild.Step apply = ProjectBuild.plan(model, storage).getFirst();
        assertEquals(ProjectBuild.State.FAILED, apply.state());
        assertTrue(apply.explain().contains("no matching saved result of PositionGraph"));
    }

    /** An undecided Review entry stops the build at Apply; Save is not reached, so the last
     *  complete output stays as it was, and the manifest says what happened. */
    @Test void aBuildStopsAtAwaitingDecisionWithoutReplacingTheSavedOutput() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = project();
        saveWithResult(model, storage, "Review", GraphDiscoveryResultStore.AWAIT_DECISION);
        useSavedGraphInput(model);
        String before = Files.readString(storage.snapshotFile(model.name()).toPath());

        ProjectBuild.Report report = ProjectBuild.run(model, storage, new QueryContext(), null);

        assertEquals(ProjectBuild.State.AWAITING_DECISION, report.outcome());
        assertEquals(List.of(ProjectBuild.Action.STOPPED, ProjectBuild.Action.NOT_REACHED),
                report.steps().stream().map(ProjectBuild.Done::action).toList());
        assertTrue(report.steps().getFirst().detail().contains("Position Q2 (Q2)"));
        assertEquals(before, Files.readString(storage.snapshotFile(model.name()).toPath()));
        assertTrue(Files.readString(report.manifest().toPath()).contains("AWAITING_DECISION"));
    }

    /** Decided, the same build applies the result and saves, naming every file it wrote. */
    @Test void aDecidedResultIsAppliedAndSaved() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = project();
        saveWithResult(model, storage, "Accepted", null);
        useSavedGraphInput(model);

        ProjectBuild.Report report = ProjectBuild.run(model, storage, new QueryContext(), null);

        assertEquals(ProjectBuild.State.CURRENT, report.outcome());
        assertEquals(List.of(ProjectBuild.Action.RAN, ProjectBuild.Action.RAN),
                report.steps().stream().map(ProjectBuild.Done::action).toList());
        assertTrue(report.files().stream().anyMatch(line ->
                line.contains(storage.snapshotFile(model.name()).getPath())));
        assertTrue(ProjectBuild.plan(model, storage).stream().allMatch(ProjectBuild.Step::runs));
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
        assertTrue(plan.getFirst().runs());

        ProjectBuild.Report report = ProjectBuild.run(model, storage, new QueryContext(), null);

        assertEquals(ProjectBuild.State.INCOMPLETE, report.outcome());
        assertEquals(List.of(ProjectBuild.Action.STOPPED, ProjectBuild.Action.NOT_REACHED),
                report.steps().stream().map(ProjectBuild.Done::action).toList());
        assertTrue(report.steps().getFirst().detail().contains(
                "will acquire the 1 missing accepted identity"),
                report.steps().getFirst().detail());
        assertEquals(before, Files.readString(storage.snapshotFile(model.name()).toPath()),
                "the last complete snapshot is not replaced");
        assertTrue(Files.readString(report.manifest().toPath()).contains("INCOMPLETE"));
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

        assertTrue(plan.stream().allMatch(ProjectBuild.Step::runs));
        GraphResults saved = new GraphResults(model, storage);
        saved.restore(List.of(), ignored -> { });
        assertTrue(ProjectBuild.acquisitionsOf(model, saved,
                        model.buildOperations().getFirst()).isEmpty(),
                "the first Generate acquires nothing from a graph that runs after it");
        assertTrue(ProjectBuild.laterStepAcquires(model, saved,
                        model.buildOperations().get(2), model.findClass("PositionGraph")),
                "the applied result is explicitly owed by the later Generate");
    }

    /** The other side: a saved result the build does not run again is current, so its
     *  ungenerated identities are owed by the build's Generate. */
    @Test void aSavedResultTheBuildDoesNotRerunIsAcquiredByItsGenerate() throws Exception {
        DomainStorage storage = DomainStorage.in(root.toFile());
        GeneratedProjectModel model = additiveProject(false);
        saveAppliedAdditiveResult(model, storage);

        var results = new GraphResults(model, storage);
        results.restore(List.of(), ignored -> { });
        var generate = model.buildOperations().getFirst();
        assertEquals(Map.of("Position", List.of("Q1", "Q3")), ProjectBuild.acquisitionsOf(model, results, generate));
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
    }

    private static void useSavedGraphInput(GeneratedProjectModel model) {
        model.buildOperations(model.buildOperations().stream()
                .filter(operation -> operation.kind() == BuildOperation.Kind.APPLY_GRAPH_DECISIONS
                        || operation.kind() == BuildOperation.Kind.SAVE_PROJECT_RESULT)
                .toList());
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
