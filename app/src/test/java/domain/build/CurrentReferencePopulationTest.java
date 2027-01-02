package domain.build;

import dataset.DomainStorage;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.FieldSourceMapping.StartingSubject;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.config.RuleDirection;
import domain.compile.rule.RuleEdge;
import domain.compile.rule.RuleNode;
import domain.curation.ManualCuration;
import domain.curation.ReviewedAdmission;
import domain.curation.ValueSource;
import domain.datasource.Datasources;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.schema.FieldType;
import domain.membership.CorroboratedMembership.Identity;
import domain.runtime.GenerationLog;
import domain.runtime.RuleTreeExtractor;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.FakeWikidataApiClient;
import wikidata.api.WikidataApiClient.ApiStatement;
import wikidata.explore.query.logical.GenerateDomainQuery;
import wikidata.query.core.WikidataAccess;
import work.CancellationToken;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CurrentReferencePopulationTest {
    @Test void tiedHighestPointsStayEmptyWithTheirClaimsAfterReopening(@TempDir File directory) throws Exception {
        var root = new RuleNode("MountainRange", "value");
        List.of("Q101", "Q102", "Q103").forEach(root::addIncludedQid);
        var target = new RuleNode("Peak", "value");
        target.direction(RuleDirection.ROOT_TO_ITEM);
        target.propertyPid("P610");
        root.edges().add(new RuleEdge("highestPeak", target, false));
        var api = new FakeWikidataApiClient()
                .statement("Q101", "P610", new ApiStatement("Q101$a", "Q201", Map.of(), "preferred", List.of()))
                .statement("Q101", "P610", new ApiStatement("Q101$b", "Q202", Map.of(), "preferred", List.of()))
                .statement("Q101", "P610", "Q101$normal", "Q203", Map.of())
                .statement("Q102", "P610", "Q102$a", "Q204", Map.of())
                .statement("Q102", "P610", "Q102$duplicate", "Q204", Map.of())
                .statement("Q103", "P610", new ApiStatement("Q103$preferred", "Q204", Map.of(), "preferred", List.of()))
                .statement("Q103", "P610", "Q103$normal", "Q203", Map.of());
        var log = new StringBuffer();
        var summitQueries = new AtomicInteger();
        try (var sparql = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) {
                assertFalse(query.contains("wdt:P610"), query);
                if (query.contains("wd:Q204")) summitQueries.incrementAndGet();
                return List.of("Q101", "Q102", "Q103", "Q204").stream()
                        .filter(qid -> query.contains("wd:" + qid)).map(qid -> row(qid, qid)).toList();
            }
        }) {
            var extractor = new RuleTreeExtractor(sparql).api(api);
            var oldRange = new WikidataDynamicObject("Q101", "Range with a previous summit");
            oldRange.type("MountainRange");
            oldRange.put("highestPeak", new WikidataDynamicObject("Q203", "Previous summit"));
            extractor.registry().adoptIfAbsent(oldRange);
            extractor.load(root, 1, GenerationLog.of(log::append));
            assertEquals(0, extractor.childQueryFailures());
            assertEquals(1, summitQueries.get(), "Two ranges with the same summit share one lookup (#197)");
            assertFalse(extractor.registry().qids().contains("Q201"));
            assertFalse(extractor.registry().qids().contains("Q202"));
            var snapshot = new File(directory, "summits.snapshot.json");
            var store = new WikidataDynamicObjectJsonStore();
            store.save(List.copyOf(extractor.registry().values()), snapshot);
            var cards = store.load(snapshot).stream().collect(Collectors.toMap(WikidataDynamicObject::qid, card -> card));
            var tied = cards.get("Q101");
            assertNull(tied.get("highestPeak"));
            assertEquals(domain.runtime.FieldStatus.ASSERTED_SEVERAL, tied.fieldStatus("highestPeak"),
                    "the saved snapshot says the source named several summits (#198)");
            assertNull(cards.get("Q102").fieldStatus("highestPeak"));
            assertEquals(List.of("Q101$a", "Q101$b"), tied.wikidataStatementSources().stream()
                    .map(source -> source.statement()).toList());
            assertTrue(tied.wikidataStatementSources().stream()
                    .allMatch(source -> source.subject().equals("Q101") && source.property().equals("P610")));
            assertEquals(cards.get("Q204"), cards.get("Q102").get("highestPeak"));
            assertEquals(cards.get("Q204"), cards.get("Q103").get("highestPeak"));
            assertTrue(log.toString().contains("Needs review · MountainRange.highestPeak"));
        }
    }

    @Test void generationUsesTheCurrentSummitWithoutAProjectSnapshot(@TempDir File directory) throws Exception {
        var storage = DomainStorage.in(directory);
        var model = new GeneratedProjectModel();
        model.name("Current summit fixture");
        new GeneratedProjectModelStore().addSystemDatasourceClasses(model, storage);
        var peak = new GeneratedClassModel("Peak");
        peak.seedQids().add("Q104");
        model.rootClass(peak);
        var range = new GeneratedClassModel("MountainRange");
        range.seedQids().add("Q101");
        range.generationDepth(1);
        model.addClass(range);
        var highest = range.addField("highestPeak", FieldType.ENTITY, FieldCardinality.SINGLE);
        highest.entityClassName("Peak");
        highest.mapping().productionKind(FieldProductionKind.CHILD_OBJECTS);
        highest.mapping().propertyPid("P610");
        highest.mapping().direction(RuleDirection.ROOT_TO_ITEM);
        highest.mapping().startingSubjects(Map.of("Q101", new StartingSubject("Range", List.of())));
        peak.sourceBindings().add(new SourceBinding(SourceBindingTarget.additionalClassPopulation("Peak"),
                new SourceRecipe("wikidata", "current-reference-members",
                        Map.of("ownerClass", "MountainRange", "field", "highestPeak"))));
        var snapshot = storage.snapshotFile(model.name());
        String reviewedUrl = "https://www.wikidata.org/wiki/Q106#P610";
        ManualCuration.forSnapshot(snapshot).saveReviewedAdmission(new ReviewedAdmission(null,
                new Identity(peak.declarationId(), "Q105"), new ValueSource("wikidata", "Q106", "P610", reviewedUrl)));
        assertFalse(snapshot.exists());

        for (String summit : List.of("Q102", "Q103")) {
            byte[] previous = snapshot.isFile() ? Files.readAllBytes(snapshot.toPath()) : null;
            var summitReads = new AtomicInteger();
            var api = new FakeWikidataApiClient() {
                @Override public PartialStatements getStatementsByPropertyPartial(List<String> qids,
                        List<String> properties, BatchLog log, StatementBatchCommitter committer,
                        StatementDetail detail) throws Exception {
                    if (properties.contains("P610")) summitReads.incrementAndGet();
                    return super.getStatementsByPropertyPartial(qids, properties, log, committer, detail);
                }
            }.entity("Q101", "Range").entity(summit, "Summit")
                    .entity("Q104", "Primary peak").entity("Q105", "Reviewed peak")
                    .statement("Q101", "P610", "Q101$summit", summit, Map.of());
            try (var sparql = new WikidataSparqlClient("test") {
                @Override public List<WikidataBinding> query(String query) {
                    assertFalse(query.contains("wdt:P610"), query);
                    return Map.of("Q101", "Range", "Q104", "Primary peak", "Q105", "Reviewed peak", summit, "Summit")
                            .entrySet().stream().filter(entry -> query.contains("wd:" + entry.getKey()))
                            .map(entry -> row(entry.getKey(), entry.getValue())).toList();
                }
            }) {
                var context = WikidataAccess.of(sparql, api).with(wikidata.query.core.Datasource.DBPEDIA, sparql)
                        .bind().with(DomainStorage.class, storage);
                var run = new GenerateDomainQuery(model).execute(context);
                try (var runtime = run.runtime()) {
                    assertPeaks(run, summit, reviewedUrl);
                    var owner = run.dynamicObjects().stream().filter(member -> member.qid().equals("Q101"))
                            .findFirst().orElseThrow();
                    assertEquals(summit, ((WikidataDynamicObject) owner.get("highestPeak")).qid());
                    assertEquals(1, summitReads.get());
                }

                var sourcePlan = ModelSourceExecutionPlan.synchronizeAndCompile(model, Datasources.standard());
                var request = CompiledPipelineRun.compile(PipelineRequest.generateClassPreview(model, "Peak", 1));
                var preview = new GenerationPipeline().fullRun(request, 1, sparql, GenerationLog.NOOP,
                        api, new CancellationToken(), sourcePlan, null, storage, context);
                try (var runtime = preview.runtime()) {
                    assertPeaks(preview, summit, reviewedUrl);
                    assertEquals(2, summitReads.get(), "the class preview reads the relation once too");
                }
            }
            if (previous == null) {
                assertFalse(snapshot.exists());
                var previousSummit = new WikidataDynamicObject(summit, "Previous summit");
                previousSummit.type("Peak");
                var previousRange = new WikidataDynamicObject("Q101", "Range");
                previousRange.type("MountainRange");
                previousRange.put("highestPeak", previousSummit);
                new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(previousRange, previousSummit), snapshot, model);
            } else {
                org.junit.jupiter.api.Assertions.assertArrayEquals(previous, Files.readAllBytes(snapshot.toPath()));
            }
        }
    }

    private static WikidataBinding row(String id, String label) {
        return new WikidataBinding(Map.of("value", id, "valueLabel", label));
    }

    private static void assertPeaks(GenerationRun run, String summit, String reviewedUrl) {
        assertTrue(run.quality().complete(), run.quality()::toString);
        var peaks = run.dynamicObjects().stream().filter(card -> card.directClassNames().contains("Peak"))
                .collect(Collectors.toMap(WikidataDynamicObject::qid, card -> card));
        assertEquals(Set.of("Q104", "Q105", summit), peaks.keySet());
        assertTrue(peaks.get(summit).populationSources().stream()
                .anyMatch(source -> source.url().equals("https://www.wikidata.org/wiki/Q101#P610")));
        assertTrue(peaks.get("Q105").populationSources().stream().anyMatch(source -> source.url().equals(reviewedUrl)));
    }
}
