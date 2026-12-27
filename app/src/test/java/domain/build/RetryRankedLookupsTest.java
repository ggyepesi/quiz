package domain.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.config.BuildOperation;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.FieldSourceMapping;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.PopulationSelection;
import domain.config.RelatedRankCriterion;
import domain.config.RuleDirection;
import domain.datasource.schema.FieldType;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.DomainCatalog;
import domain.workbench.execution.ui.BuildProjectWorkflow;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.unified.ui.UnifiedWorkbenchPanel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.FakeWikidataApiClient;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import process.ProcessOutcome;
import process.ProcessRunner;
import process.ProcessStatus;
import process.ProcessWorkflowPipeline;
import process.swing.SwingProcessRunner;
import process.swing.workflow.SwingProcessWorkflow;
import work.CancellationToken;
import work.LogText;
import work.QueryContext;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reopening an incomplete Build must not repeat ranked lookups that already answered. */
public class RetryRankedLookupsTest {
    @TempDir Path root;

    @Test void retryPlanShowsCompletedAndFailedCountsBeforeConfirmation() throws Exception {
        var plan = retryPlanPanel(root);
        assertRetryConfirmation(plan);
    }

    /** A saved checkpoint fixture used by the layout check. Opening the plan runs no process. */
    public static JPanel retryPlanPanel(Path directory) throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var model = project();
        var checkpoint = storage.buildLookupRecoveryFile(model.name()).toPath();
        Files.createDirectories(checkpoint.getParent());
        new ObjectMapper().writeValue(checkpoint.toFile(), Map.of(
                "version", 1, "runId", "fixture", "fingerprint", ProjectBuild.lookupFingerprint(model),
                "answers", Map.of(
                        "populated", Map.of("rows", List.of(Map.of("value", "http://www.wikidata.org/entity/Q11")), "failure", ""),
                        "empty", Map.of("rows", List.of(), "failure", ""),
                        "failed", Map.of("rows", List.of(), "failure", "request timed out"))));
        var canvas = new JPanel(new BorderLayout());
        SwingUtilities.invokeAndWait(() -> {
            var action = BuildProjectWorkflow.action(canvas, model, storage.modelFile(model.name()),
                    storage, null, "Reload", ignored -> new BuildProjectWorkflow.Loaded<>(null, ""),
                    ignored -> {}, "", "", ignored -> {}, () -> {}, null, false, true, null);
            var runner = new SwingProcessRunner(new QueryContext(), null, null);
            SwingProcessWorkflow.embed(runner, action, new SwingProcessWorkflow.Embedded(canvas,
                    () -> false, () -> {}, JTabbedPane::new, ignored -> {}));
        });
        return canvas;
    }

    @Test void incompleteBuildOffersRetryInTheSameWorkbench() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        var previous = new WikidataDynamicObject("Q1", "Previous area");
        previous.type("Area");
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(previous), List.of(), null, model.copy()), null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        String oldSnapshot = Files.readString(snapshot.toPath());
        var domain = DomainCatalog.open(snapshot, storage.modelFile(model.name()), storage);
        var api = new FakeWikidataApiClient();
        for (String id : List.of("Q1", "Q2", "Q3", "Q11", "Q12", "Q13", "Q14", "Q15")) {
            api.entity(id, "Label " + id);
        }

        try (var source = new RankedSource();
                var session = new SwingQuerySession(WikidataAccess.of(source, api)
                        .with(Datasource.DBPEDIA, source).bind())) {
            var openedPanel = new AtomicReference<UnifiedWorkbenchPanel>();
            try {
                SwingUtilities.invokeAndWait(() -> {
                    var panel = new UnifiedWorkbenchPanel(domain, session);
                    openedPanel.set(panel);
                    selectBuild(panel);
                    assertFalse(button(panel, "Retry failed lookups").orElseThrow().isEnabled());
                    button(panel, "Plan build").orElseThrow().doClick();
                    button(panel, "Execute").orElseThrow().doClick();
                });
                var panel = openedPanel.get();
                var resultsReady = new AtomicBoolean();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                while (!resultsReady.get() && System.nanoTime() < deadline) {
                    SwingUtilities.invokeAndWait(() -> resultsReady.set(button(panel, "Close").isPresent()));
                    if (!resultsReady.get()) Thread.sleep(25);
                }
                assertTrue(resultsReady.get(), "The incomplete Build result did not appear");
                closeIncompleteBuildDialog();
                assertEquals(oldSnapshot, Files.readString(snapshot.toPath()));
                int requests = source.queries.size();
                SwingUtilities.invokeAndWait(() -> {
                    var tree = buildTree(panel);
                    var result = tree.getSelectionPath();
                    assertTrue(button(panel, "Retry failed lookups").orElseThrow().isEnabled());
                    selectBuild(panel);
                    assertTrue(button(panel, "Plan build").orElseThrow().isEnabled());
                    assertTrue(button(panel, "Edit build steps").orElseThrow().isEnabled());
                    assertTrue(button(panel, "Retry failed lookups").orElseThrow().isEnabled());
                    assertTrue(button(panel, "Close").isEmpty());
                    tree.setSelectionPath(result);
                    assertTrue(button(panel, "Close").isPresent());
                    openAndCancelRetryPlan(panel);
                    assertTrue(button(panel, "Retry failed lookups").orElseThrow().isEnabled());
                    openAndCancelRetryPlan(panel);
                });
                assertEquals(requests, source.queries.size(), "Opening a retry plan must not execute it");
            } finally {
                if (openedPanel.get() != null) SwingUtilities.invokeAndWait(openedPanel.get()::close);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retryRestoresSuccessfulAndEmptyLookupsAndKeepsTheRankOrder(boolean alternateTimesOut) throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        var previous = new WikidataDynamicObject("Q1", "Previous area");
        previous.type("Area");
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(previous), List.of(), null, model.copy()), null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        String oldSnapshot = Files.readString(snapshot.toPath());
        var api = new FakeWikidataApiClient();
        for (String id : List.of("Q1", "Q2", "Q3", "Q11", "Q12", "Q13", "Q14", "Q15",
                "Q21", "Q22", "Q23", "Q24", "Q25")) api.entity(id, "Label " + id);

        try (var source = new RankedSource()) {
            var context = WikidataAccess.of(source, api).with(Datasource.DBPEDIA, source).bind();
            var incomplete = ProjectBuild.run(model, storage, context, null);
            assertEquals(ProjectBuild.State.INCOMPLETE, incomplete.outcome(), incomplete.toString());
            assertEquals(oldSnapshot, Files.readString(snapshot.toPath()));
            assertTrue(source.queries.stream().anyMatch(query -> query.contains("?value wdt:P17 wd:Q1")));
            assertTrue(source.queries.stream().anyMatch(query -> query.contains("?value wdt:P17 wd:Q3")));
            assertTrue(source.queries.stream().filter(query -> query.contains("?value wdt:P17"))
                    .allMatch(query -> query.contains("VALUES ?allowedType")));

            var reopened = new GeneratedProjectModelStore().load(storage.modelFile(model.name()));
            assertTrue(ProjectBuild.canRetryLookups(reopened, storage));
            verifyRetryPlanAfterOpening(storage, reopened);
            var retryPlanOpened = new AtomicBoolean();
            var workflow = BuildProjectWorkflow.action(null, reopened, storage.modelFile(reopened.name()),
                    storage, null, "Reload", ignored -> new BuildProjectWorkflow.Loaded<>(null, ""),
                    ignored -> {}, "", "", ignored -> {}, () -> {}, null,
                    false, false, () -> retryPlanOpened.set(true));
            var notice = workflow.completionError(ProcessOutcome.partial(incomplete, null, ""));
            assertEquals("Retry failed lookups", notice.action().label());
            assertTrue(notice.message().contains("will be reused and how many will be retried"));
            assertFalse(notice.message().contains("choose Execute"));
            assertFalse(retryPlanOpened.get());
            notice.action().open().run();
            assertTrue(retryPlanOpened.get());
            var changed = reopened.copy();
            changed.rootClass().fields().getFirst().mapping().limit(3);
            assertFalse(ProjectBuild.canRetryLookups(changed, storage));

            source.queries.clear();
            var freshWhilePending = ProjectBuild.run(reopened, storage, context, null);
            assertEquals(ProjectBuild.State.INCOMPLETE, freshWhilePending.outcome());
            assertTrue(source.queries.stream().anyMatch(query -> query.contains("?value wdt:P17 wd:Q1")));
            assertTrue(source.queries.stream().anyMatch(query -> query.contains("?value wdt:P17 wd:Q3")));
            assertEquals(oldSnapshot, Files.readString(snapshot.toPath()));

            source.phase = Phase.RETRY_UNAVAILABLE;
            source.queries.clear();
            var stillIncomplete = ProjectBuild.run(reopened, storage, context, null, null, null, true);
            assertEquals(ProjectBuild.State.INCOMPLETE, stillIncomplete.outcome(), stillIncomplete.toString());
            assertTrue(ProjectBuild.canRetryLookups(reopened, storage));
            assertEquals(oldSnapshot, Files.readString(snapshot.toPath()));
            assertEquals(List.of(true, false), source.queries.stream()
                    .filter(query -> query.contains("?value wdt:P17"))
                    .map(query -> query.contains("ps:P31/wdt:P279*")).toList());

            source.phase = alternateTimesOut ? Phase.RETRY_WITH_TIMEOUT : Phase.RETRY;
            source.queries.clear();
            var process = new BuildProcess(reopened, storage, null, null, null, null, null, true);
            var savedLog = new AtomicReference<String>();
            var complete = new ProcessRunner(context, (node, added, terminal) -> {
                if (node.status().isTerminal()) savedLog.set(LogText.toText(node));
            }, null).run(process, new CancellationToken());
            assertEquals(ProcessStatus.SUCCEEDED, complete.status(), complete.toString());
            assertEquals(ProjectBuild.State.CURRENT, complete.result().outcome());
            assertEquals(List.of("city known", "city unknown", "town known", "town unknown"),
                    source.retryStages);
            assertTrue(savedLog.get().contains("Build lookups: 2 reused · 1 retried"), savedLog.get());
            assertTrue(savedLog.get().contains(
                    "3 of 3 lookups finished · 10 links found · Build lookups: 2 reused · 1 retried"),
                    savedLog.get());
            var rankedQueries = source.queries.stream().filter(query -> query.contains("?value wdt:P17")).toList();
            assertTrue(rankedQueries.stream().allMatch(query -> query.contains("?value wdt:P17 wd:Q2")));
            assertEquals(alternateTimesOut ? List.of(true, true, true, false, true) : List.of(true, true, true, true),
                    rankedQueries.stream().map(query -> query.contains("ps:P31/wdt:P279*")).toList());
            assertEquals(alternateTimesOut, savedLog.get().contains("Type 2 · with a value · original query"));
            assertFalse(ProjectBuild.canRetryLookups(reopened, storage));
            assertFalse(storage.buildLookupRecoveryFile(reopened.name()).exists());
            assertNull(workflow.completionError(ProcessOutcome.partial(incomplete, null, "")).action());
            var saved = ProjectLoad.read(snapshot).memberRoots();
            assertEquals(List.of("Q11", "Q12", "Q13", "Q14", "Q15"), places(saved, "Q1"));
            assertEquals(List.of("Q21", "Q22", "Q24", "Q23", "Q25"), places(saved, "Q2"));
            assertEquals(List.of(), places(saved, "Q3"));

            source.phase = Phase.FRESH;
            source.queries.clear();
            var fresh = ProjectBuild.run(reopened, storage, context, null);
            assertEquals(ProjectBuild.State.CURRENT, fresh.outcome(), fresh.toString());
            for (String owner : List.of("Q1", "Q2", "Q3")) {
                assertTrue(source.queries.stream().anyMatch(q -> q.contains("?value wdt:P17 wd:" + owner)));
            }
            assertTrue(source.queries.stream().filter(q -> q.contains("?value wdt:P17"))
                    .allMatch(q -> q.contains("VALUES ?allowedType")));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rankingHasItsOwnTimedPhaseBeforePublication(boolean timesOut) throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        model.rootClass().addField("capital", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Place");
        model.rootClass().fields().getFirst().mapping().additionalRankedCandidates("capital");
        var all = new PopulationSelection("All areas");
        all.className("Area");
        all.publishInstances(true);
        model.addSelection(all);
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.PUBLISH_POPULATION, all.declarationId()),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));

        var area = new WikidataDynamicObject("Q1", "Area");
        area.type("Area");
        var place = new WikidataDynamicObject("Q11", "Place");
        place.type("Place");
        var capital = new WikidataDynamicObject("Q12", "Capital");
        capital.type("Place");
        area.put("largestPlaces", List.of(place));
        area.put("capital", capital);
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(area, place, capital), List.of(), null, model.copy()), null, List.of()),
                storage).write();

        var process = new BuildProcess(model, storage);
        var pipeline = process.pipeline();
        assertEquals(List.of("Rank linked candidates", "Publish population All areas", "Save project"),
                pipeline.snapshot().stream().map(phase -> phase.phase().title()).toList());
        var rankingAtPublication = new AtomicReference<ProcessWorkflowPipeline.PhaseState>();
        pipeline.addListener(() -> {
            var phases = pipeline.snapshot();
            if (phases.get(1).status() == ProcessWorkflowPipeline.Status.RUNNING) {
                rankingAtPublication.set(phases.getFirst());
            }
        });
        try (var source = new WikidataSparqlClient("rank-timing-test", 1) {
            @Override public List<WikidataBinding> query(String query) throws Exception {
                var phases = pipeline.snapshot();
                assertEquals(ProcessWorkflowPipeline.Status.RUNNING, phases.getFirst().status());
                assertEquals(ProcessWorkflowPipeline.Status.PENDING, phases.get(1).status());
                if (query.startsWith("SELECT DISTINCT ?t")) return List.of();
                assertTrue(query.contains("VALUES ?value { wd:Q11 wd:Q12 }"), query);
                if (timesOut) throw new HttpTimeoutException("Ranking timed out");
                return RankedSource.rows(true, "Q12", "Q11");
            }
        }) {
            var context = WikidataAccess.of(source, null).bind();
            var result = new ProcessRunner(context, null, null).run(process, new CancellationToken());
            var phases = pipeline.snapshot();
            var ranking = phases.getFirst();
            var publication = phases.get(1);
            if (timesOut) {
                assertEquals(ProcessStatus.PARTIAL, result.status());
                assertEquals(ProcessWorkflowPipeline.Status.PARTIAL, ranking.status());
                assertEquals(ProcessWorkflowPipeline.Status.CANCELLED, publication.status());
                assertEquals(0, publication.startedAtNanos());
                assertNull(rankingAtPublication.get());
            } else {
                assertEquals(ProcessStatus.SUCCEEDED, result.status());
                assertEquals(ProcessWorkflowPipeline.Status.COMPLETED, ranking.status());
                assertEquals(ProcessWorkflowPipeline.Status.COMPLETED, publication.status());
                assertEquals(ranking, rankingAtPublication.get(), "publication must not change the ranking timer");
                assertTrue(ranking.startedAtNanos() < publication.startedAtNanos());
                var saved = ProjectLoad.read(storage.publishedPopulationFile(model.name(), all.declarationId()));
                assertEquals(List.of("Q12", "Q11"), places(saved.memberRoots(), "Q1"));
            }
        }
    }

    @Test void rankingKnownCandidatesKeepsSettlementsWithoutAnEnglishOrMultilingualLabel() throws Exception {
        var model = project();
        model.rootClass().addField("capital", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Place");
        model.rootClass().fields().getFirst().mapping().additionalRankedCandidates("capital");
        var area = new WikidataDynamicObject("Q1", "Area");
        area.type("Area");
        var original = Stream.of("Q11", "Q12", "Q13", "Q14", "Q15")
                .map(id -> new WikidataDynamicObject(id, id)).toList();
        var capital = new WikidataDynamicObject("Q16", "Capital");
        area.put("largestPlaces", original);
        area.put("capital", capital);

        try (var source = new WikidataSparqlClient("rank-linked-test", 1) {
            @Override public List<WikidataBinding> query(String query) {
                if (query.startsWith("SELECT DISTINCT ?t")) return List.of();
                assertTrue(query.contains("VALUES ?value { wd:Q11 wd:Q12 wd:Q13 wd:Q14 wd:Q15 wd:Q16 }"), query);
                boolean city = query.contains("VALUES ?allowedType { wd:Q515 }");
                if (!city) return List.of();
                if (query.contains("MAX(?population_0_s)")) return RankedSource.rows(true, "Q16", "Q11");
                // Simulate the three candidates excluded by a required English/mul label.
                if (!query.contains("OPTIONAL { ?value rdfs:label")) return List.of();
                return Stream.of("Q12", "Q13", "Q14").map(id -> new WikidataBinding(
                        Map.of("value", "http://www.wikidata.org/entity/" + id))).toList();
            }
        }) {
            RankedRelatedFields.apply(model, List.of(area), WikidataAccess.of(source, null).bind(),
                    GenerationLog.NOOP);
        }

        assertEquals(List.of("Q16", "Q11", "Q12", "Q13", "Q14"), places(List.of(area), "Q1"));
    }

    @Test void aStartingInstanceWithoutTypesStillRanksAdditionalLinksByPopulation() throws Exception {
        var model = project();
        model.rootClass().addField("capital", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Place");
        var mapping = model.rootClass().fields().getFirst().mapping();
        mapping.allowedTypeQids().clear();
        mapping.startingSubjects(Map.of("Q1", new FieldSourceMapping.StartingSubject("Area", List.of()),
                "Q2", new FieldSourceMapping.StartingSubject("Another area", List.of("Q515"))));
        mapping.additionalRankedCandidates("capital");
        var area = new WikidataDynamicObject("Q1", "Area");
        area.type("Area");
        area.put("largestPlaces", List.of(new WikidataDynamicObject("Q11", "Original")));
        area.put("capital", new WikidataDynamicObject("Q12", "Capital"));
        assertTrue(domain.config.GeneratedProjectModelValidator.validate(model).valid());

        try (var source = new WikidataSparqlClient("rank-untyped-start-test", 1) {
            @Override public List<WikidataBinding> query(String query) {
                assertTrue(query.contains("VALUES ?value { wd:Q11 wd:Q12 }"), query);
                assertFalse(query.contains("?allowedType"), query);
                assertTrue(query.contains("DESC(?population_0)"), query);
                return RankedSource.rows(true, "Q12", "Q11");
            }
        }) {
            RankedRelatedFields.apply(model, List.of(area), WikidataAccess.of(source, null).bind(), GenerationLog.NOOP);
        }
        assertEquals(List.of("Q12", "Q11"), places(List.of(area), "Q1"));
    }

    private static void verifyRetryPlanAfterOpening(DomainStorage storage, GeneratedProjectModel model)
            throws Exception {
        var domain = DomainCatalog.open(storage.snapshotFile(model.name()), storage.modelFile(model.name()), storage);
        SwingUtilities.invokeAndWait(() -> {
            try (var panel = new UnifiedWorkbenchPanel(domain)) {
                selectBuild(panel);
                var retry = button(panel, "Retry failed lookups").orElseThrow();
                assertTrue(retry.isEnabled());
                retry.doClick();
                assertRetryConfirmation(panel);
            }
        });
    }

    private static void selectBuild(UnifiedWorkbenchPanel panel) {
        var tabs = components(panel).filter(JTabbedPane.class::isInstance).map(JTabbedPane.class::cast)
                .filter(candidate -> "unified.action-tabs".equals(candidate.getName())).findFirst().orElseThrow();
        tabs.setSelectedIndex(tabs.indexOfTab("Build"));
        var tree = buildTree(panel);
        tree.setSelectionPath(new TreePath(buildNode(tree).getPath()));
    }

    private static JTree buildTree(UnifiedWorkbenchPanel panel) {
        return components(panel).filter(JTree.class::isInstance).map(JTree.class::cast)
                .filter(candidate -> buildNode(candidate) != null).findFirst().orElseThrow();
    }

    private static void openAndCancelRetryPlan(UnifiedWorkbenchPanel panel) {
        button(panel, "Retry failed lookups").orElseThrow().doClick();
        assertRetryConfirmation(panel);
        assertTrue(button(panel, "Close").isEmpty());
        button(panel, "Cancel").orElseThrow().doClick();
    }

    private static void assertRetryConfirmation(Container panel) {
        var cancel = button(panel, "Cancel").orElseThrow();
        var confirmation = button(cancel.getParent(), BuildProjectWorkflow.RETRY_FAILED_LOOKUPS).orElseThrow();
        assertTrue(confirmation.isEnabled());
        assertTrue(button(panel, "Execute").isEmpty());
        assertTrue(components(panel).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                .anyMatch(label -> label.getText().contains("Reuse 2 completed ranked lookups and retry 1 failed ranked lookup.")));
    }

    /** An incomplete Build first offers the retry in a modal dialog, which keeps the workbench
     *  busy until it closes; choose Close to return to the workbench's own Retry action. */
    private static void closeIncompleteBuildDialog() throws Exception {
        if (java.awt.GraphicsEnvironment.isHeadless()) return;
        var closed = new AtomicBoolean();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!closed.get() && System.nanoTime() < deadline) {
            SwingUtilities.invokeAndWait(() -> {
                for (var window : java.awt.Window.getWindows()) {
                    if (!(window instanceof javax.swing.JDialog dialog) || !dialog.isShowing()) continue;
                    if (button(dialog, BuildProjectWorkflow.RETRY_FAILED_LOOKUPS).isEmpty()) continue;
                    button(dialog, "Close").orElseThrow().doClick();
                    closed.set(true);
                }
            });
            if (!closed.get()) Thread.sleep(25);
        }
        assertTrue(closed.get(), "The incomplete Build did not offer Retry failed lookups");
        SwingUtilities.invokeAndWait(() -> { });
    }

    private static Optional<JButton> button(Component parent, String caption) {
        return components(parent).filter(JButton.class::isInstance).map(JButton.class::cast)
                .filter(button -> button.getText().equals(caption))
                .filter(button -> {
                    for (Component component = button; component != parent; component = component.getParent()) {
                        if (!component.isVisible()) return false;
                    }
                    return true;
                }).findFirst();
    }

    private static DefaultMutableTreeNode buildNode(JTree tree) {
        if (!(tree.getModel().getRoot() instanceof DefaultMutableTreeNode root)) return null;
        return java.util.Collections.list(root.depthFirstEnumeration()).stream().map(DefaultMutableTreeNode.class::cast)
                .filter(node -> node.toString().equals("Build project")).findFirst().orElse(null);
    }

    private static Stream<Component> components(Component parent) {
        return parent instanceof Container container
                ? Stream.concat(Stream.of(parent), java.util.Arrays.stream(container.getComponents())
                        .flatMap(RetryRankedLookupsTest::components))
                : Stream.of(parent);
    }

    private static GeneratedProjectModel project() {
        var model = new GeneratedProjectModel();
        model.name("Places");
        var area = model.rootClass();
        area.className("Area");
        area.seedQids().addAll(List.of("Q1", "Q2", "Q3"));
        var place = model.getOrCreateClass("Place");
        place.addField("population", FieldType.NUMBER, FieldCardinality.SINGLE).mapping().propertyPid("P1082");
        var field = area.addField("largestPlaces", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName(place.className());
        var mapping = field.mapping();
        mapping.propertyPid("P17");
        mapping.direction(RuleDirection.ITEM_TO_ROOT);
        mapping.productionKind(FieldProductionKind.CHILD_OBJECTS);
        mapping.allowedTypeQids().addAll(List.of("Q515", "Q3957", "Q486972"));
        mapping.includeRelatedSubclasses(true);
        mapping.relatedRanking(List.of(RelatedRankCriterion.typeOrder(),
                RelatedRankCriterion.value("population", true)));
        mapping.excludedTypeQids().add("Q1907114");
        mapping.limit(5);
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        return model;
    }

    private static List<String> places(List<WikidataDynamicObject> saved, String owner) {
        var area = saved.stream().filter(value -> value.qid().equals(owner)).findFirst().orElseThrow();
        if (!(area.get("largestPlaces") instanceof List<?> values)) return List.of();
        return values.stream().map(WikidataDynamicObject.class::cast).map(WikidataDynamicObject::qid).toList();
    }

    private enum Phase { INITIAL, RETRY_UNAVAILABLE, RETRY, RETRY_WITH_TIMEOUT, FRESH }

    private static final class RankedSource extends WikidataSparqlClient {
        private final List<String> queries = new ArrayList<>();
        private final List<String> retryStages = new ArrayList<>();
        private Phase phase = Phase.INITIAL;

        RankedSource() { super("ranked-lookup-test", 1); }

        @Override public List<WikidataBinding> query(String query) throws Exception {
            queries.add(query);
            if (query.startsWith("SELECT DISTINCT ?t")) return List.of();
            if (!query.contains("?value wdt:P17")) return rows(true, "Q1", "Q2", "Q3");
            if (phase == Phase.RETRY) return retryRows(query);
            if (phase == Phase.RETRY_WITH_TIMEOUT) {
                if (!query.contains("VALUES ?allowedType")) return retryRows(query);
                assertTrue(query.contains("?value wdt:P17 wd:Q2"), query);
                assertTrue(query.contains("VALUES ?allowedType { wd:Q3957 }"), query);
                assertTrue(query.contains("MAX(?population_0_s)"), query);
                assertTrue(query.contains("ORDER BY DESC(?population_0) ASC(STR(?value))"), query);
                assertTrue(query.contains("LIMIT 2"), query);
                return rows(true, "Q23");
            }
            if (phase == Phase.RETRY_UNAVAILABLE) {
                assertTrue(query.contains("?value wdt:P17 wd:Q2"), query);
                throw new HttpTimeoutException("The query timed out");
            }
            if (query.contains("?value wdt:P17 wd:Q1")) return rows(true, "Q11", "Q12", "Q13", "Q14", "Q15");
            if (query.contains("?value wdt:P17 wd:Q3")) return List.of();
            if (phase == Phase.INITIAL) throw new HttpTimeoutException("The city lookup timed out");
            return rows(true, "Q21", "Q22", "Q23", "Q24", "Q25");
        }

        private List<WikidataBinding> retryRows(String query) {
            assertTrue(query.contains("?value wdt:P17 wd:Q2"), query);
            assertFalse(query.contains("VALUES ?allowedType"), query);
            assertFalse(query.contains("wdt:P576"), query);
            assertTrue(query.contains("wikibase:DeprecatedRank"), query);
            assertTrue(query.contains("pq:P582"), query);
            assertTrue(query.contains("wdt:P31 wd:Q1907114"), query);
            assertTrue(query.indexOf("LIMIT") < query.indexOf("SERVICE wikibase:label"), query);
            String tier = query.contains("ps:P31/wdt:P279* wd:Q515") ? "city"
                    : query.contains("ps:P31/wdt:P279* wd:Q3957") ? "town" : "settlement";
            boolean known = query.contains("MAX(?population_0_s)");
            retryStages.add(tier + (known ? " known" : " unknown"));
            if (known) {
                assertTrue(query.indexOf("?value wdt:P1082") < query.indexOf("ps:P31/wdt:P279*"), query);
                assertTrue(query.contains("ORDER BY DESC(?population_0) ASC(STR(?value))"), query);
            }
            if (phase == Phase.RETRY_WITH_TIMEOUT && retryStages.getLast().equals("town known")) {
                throw new CompletionException(new HttpTimeoutException("The alternate town query timed out"));
            }
            return switch (retryStages.getLast()) {
                case "city known" -> rows(true, "Q21", "Q22");
                case "town known" -> rows(true, "Q23");
                case "settlement known" -> List.of();
                case "city unknown" -> rows(false, "Q24");
                case "town unknown" -> rows(false, "Q25");
                default -> throw new AssertionError(query);
            };
        }

        private static List<WikidataBinding> rows(boolean known, String... ids) {
            return java.util.Arrays.stream(ids)
                    .map(id -> new WikidataBinding(known
                            ? Map.of("value", "http://www.wikidata.org/entity/" + id,
                                    "valueLabel", "Label " + id, "population_0", "120")
                            : Map.of("value", "http://www.wikidata.org/entity/" + id, "valueLabel", "Label " + id)))
                    .toList();
        }
    }
}
