package domain.build;

import dataset.DomainStorage;
import domain.config.BuildOperation;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.FieldSourceMapping;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.RelatedRankCriterion;
import domain.config.RuleDirection;
import domain.datasource.schema.FieldType;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.DomainCatalog;
import domain.workbench.unified.ui.UnifiedWorkbenchPanel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.FakeWikidataApiClient;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import process.ProcessRunner;
import process.ProcessStatus;
import work.CancellationToken;
import work.LogText;

import javax.swing.JButton;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import java.awt.Component;
import java.awt.Container;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reopening an incomplete Build must not repeat ranked lookups that already answered. */
class RetryRankedLookupsTest {
    @TempDir Path root;

    @Test void retryRestoresSuccessfulAndEmptyLookupsAndKeepsTheRankOrder() throws Exception {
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

            source.phase = Phase.RETRY;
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
            assertFalse(ProjectBuild.canRetryLookups(reopened, storage));
            assertFalse(storage.buildLookupRecoveryFile(reopened.name()).exists());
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
                var tree = components(panel).filter(JTree.class::isInstance).map(JTree.class::cast)
                        .filter(candidate -> buildNode(candidate) != null).findFirst().orElseThrow();
                tree.setSelectionPath(new TreePath(buildNode(tree).getPath()));
                var retry = components(panel).filter(JButton.class::isInstance).map(JButton.class::cast)
                        .filter(button -> button.getText().equals("Retry failed lookups")).findFirst().orElseThrow();
                assertTrue(retry.isEnabled());
                retry.doClick();
                assertTrue(components(panel).filter(JButton.class::isInstance).map(JButton.class::cast)
                        .anyMatch(button -> button.getText().equals("Execute")));
            }
        });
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

    private enum Phase { INITIAL, RETRY_UNAVAILABLE, RETRY, FRESH }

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
            if (phase == Phase.RETRY_UNAVAILABLE) {
                assertTrue(query.contains("?value wdt:P17 wd:Q2"), query);
                assertTrue(query.contains("ps:P31/wdt:P279*"), query);
                throw new HttpTimeoutException("The alternate query also timed out");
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
