package domain.build;

import dataset.DomainStorage;
import domain.config.DomainReference;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.curation.ManualCuration;
import domain.curation.ReviewedAdmission;
import domain.curation.ValueSource;
import domain.datasource.api.SourceExecutionPlan.Field;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaFragment;
import domain.datasource.graph.GraphDiscoveryState;
import domain.enrichment.WikimediaEntityLookup;
import domain.membership.CorroboratedMembership;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.FakeWikidataSparqlClient;
import wikidata.api.FakeWikidataApiClient;
import wikidata.api.WikidataApiClient.BatchLog;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class StatementMapRefreshTest {
    @TempDir File directory;

    @Test void selectedMapsReplaceOldValuesAndBothKindsOfBacklinksWithoutBuildingThePopulation() throws Exception {
        var storage = DomainStorage.in(directory);
        var source = DomainStorage.in(new File("../data/wikidata"));
        var store = new GeneratedProjectModelStore();
        var model = store.load(source.modelFile("Countries"));
        var languageModel = store.load(source.modelFile("Languages"));
        // This fixture checks the ungrouped inverse independently of political group membership.
        languageModel.groupedMapUses().forEach(languageModel::removeGroupedMapUse);
        var zimbabwe = entity("Q954", "Zimbabwe", "Country");
        var hungary = entity("Q28", "Hungary", "Country");
        var old = entity("Q182803", "Zimbabwean dollar", "Currency");
        var gold = entity("Q125352135", "Zimbabwe Gold", "Currency");
        var dollar = entity("Q4917", "United States dollar", "Currency");
        var rand = entity("Q181907", "South African rand", "Currency");
        var approved = entity("Q4916", "Euro", "Currency");
        var english = entity("Q1860", "English", "Language");
        var french = entity("Q150", "French", "Language");
        var record = entity("old-currency", "Old currency details", "CurrencyDetails");
        var oldUse = entity("old-language", "Old language details", "LanguageDetails");
        oldUse.put("roles", List.of("Official"));
        zimbabwe.put("currencies", Map.of(old, record));
        old.put("currencyOfCountries", Map.of(zimbabwe, record));
        zimbabwe.put("languages", Map.of(WikidataDynamicObject.domainReference(
                french.qid(), french.getDisplayName(), new DomainReference("Languages", "Language")), oldUse));
        hungary.put("description", "Keep this field");
        retainCurrencyRow(zimbabwe);
        var pool = List.of(zimbabwe, hungary, old, gold, dollar, rand, approved, record, oldUse);

        store.save(model, storage.modelFile("Countries"));
        save(languageModel, List.of(english, french), storage);
        byte[] languagesBefore = Files.readAllBytes(storage.snapshotFile("Languages").toPath());
        var curation = ManualCuration.forSnapshot(storage.snapshotFile("Countries"));
        curation.saveReviewedAdmission(new ReviewedAdmission(
                new CorroboratedMembership.Site(new CorroboratedMembership.Identity(
                        model.findClass("Country").declarationId(), zimbabwe.qid()), "currencies"),
                new CorroboratedMembership.Identity(model.findClass("Currency").declarationId(), approved.qid()),
                new ValueSource("Wikidata", zimbabwe.qid(), "P38", "https://www.wikidata.org/wiki/Q954")));

        save(model, pool, storage);
        var before = Files.readAllBytes(storage.snapshotFile("Countries").toPath());
        var previous = ProjectLoad.load(model, storage, storage.snapshotFile("Countries"), null).run();
        var compiled = CompiledPipelineRun.compile(PipelineRequest.enrich(model,
                previous.checkpoint(GraphDiscoveryState.EMPTY)));
        assertFalse(compiled.blocked(), compiled.explain());
        var fields = List.of(new Field("Country", "currencies"), new Field("Country", "languages"));
        var selectedSources = compiled.domainSources().fieldValues(fields);
        var queried = new ArrayList<String>();
        var fail = new AtomicBoolean();
        var api = new FakeWikidataApiClient() {
            @Override public Map<String, List<ApiStatement>> getStatements(List<String> owners, String property,
                    List<String> qualifiers, BatchLog log) {
                if (Set.of("P38", "P37", "P2936").contains(property)) {
                    queried.add(property);
                    assertEquals(Set.of("Q954", "Q28"), Set.copyOf(owners), "Refresh all loaded countries");
                }
                if (fail.get() && "P2936".equals(property)) throw new IllegalStateException("Source unavailable");
                return super.getStatements(owners, property, qualifiers, log);
            }
        };
        api.entity("Q132555", "de jure").entity("Q712144", "de facto")
                .entity("Q47190", "Hungarian forint").entity("Q9067", "Hungarian")
                .entity(english.qid(), english.getDisplayName())
                .statement("Q954", "P38", "Q954$ziG", gold.qid(), Map.of("P5102", List.of("Q132555")))
                .statement("Q954", "P38", "Q954$usd", dollar.qid(), Map.of())
                .statement("Q954", "P38", "Q954$rand", rand.qid(), Map.of())
                .statement("Q954", "P38", "Q954$obsolete", old.qid(), Map.of())
                .statement("Q28", "P38", "Q28$forint", "Q47190", Map.of())
                .statement("Q954", "P37", "Q954$english", english.qid(), Map.of())
                .statement("Q954", "P2936", "Q954$also-english", english.qid(), Map.of())
                .statement("Q28", "P37", "Q28$hungarian", "Q9067", Map.of());
        try (var sparql = new FakeWikidataSparqlClient() {
            @Override public List<wikidata.WikidataBinding> query(String query) {
                throw new AssertionError("This refresh does no population discovery: " + query);
            }
        }) {
            var context = WikidataAccess.of(sparql, api).bind().with(WikimediaEntityLookup.class,
                    new WikimediaEntityLookup(uri -> """
                            {"query":{"pages":[
                              {"title":"Zimbabwe Gold","pageprops":{"wikibase_item":"Q125352135"}},
                              {"title":"United States dollar","pageprops":{"wikibase_item":"Q4917"}},
                              {"title":"South African rand","pageprops":{"wikibase_item":"Q181907"}}
                            ]}}
                            """));
            var pipeline = new GenerationPipeline();
            fail.set(true);
            assertThrows(IllegalStateException.class, () -> pipeline.enrich(previous, compiled, api,
                    GenerationLog.NOOP, context.cancellation(), RunSteps.SILENT, selectedSources, null,
                    sparql, true, fields, storage, context));
            assertArrayEquals(before, Files.readAllBytes(storage.snapshotFile("Countries").toPath()));
            assertEquals(Set.of(old.qid()), map(previous.dynamicObjects(), zimbabwe.qid(), "currencies").keySet());
            fail.set(false);
            queried.clear();
            var refreshed = pipeline.enrich(previous, compiled, api, GenerationLog.NOOP, context.cancellation(),
                    RunSteps.SILENT, selectedSources, null, sparql, true, fields, storage, context);
            try {
                assertEquals(Set.of("P38", "P37", "P2936"), Set.copyOf(queried));
                assertArrayEquals(before, Files.readAllBytes(storage.snapshotFile("Countries").toPath()),
                        "Save is separate from preparing a refresh");
                assertTrue(refreshed.dynamicObjects().stream().noneMatch(value -> old.qid().equals(value.qid())));
                assertTrue(refreshed.dynamicObjects().stream().anyMatch(value -> approved.qid().equals(value.qid())));
                save(model, refreshed.dynamicObjects(), storage);
            } finally {
                refreshed.runtime().close();
                previous.runtime().close();
            }
        }
        assertArrayEquals(languagesBefore, Files.readAllBytes(storage.snapshotFile("Languages").toPath()));
        var reopened = ProjectLoad.load(model, storage, storage.snapshotFile("Countries"), null).run();
        try {
            var items = reopened.dynamicObjects();
            var zimbabweCurrencies = map(items, "Q954", "currencies");
            assertEquals(Set.of(gold.qid(), dollar.qid(), rand.qid()), zimbabweCurrencies.keySet());
            assertEquals(Set.of("Q47190"), map(items, "Q28", "currencies").keySet());
            assertSame(zimbabweCurrencies.get(gold.qid()), map(items, gold.qid(), "currencyOfCountries").get("Q954"));
            assertEquals(List.of("de jure"), zimbabweCurrencies.get(gold.qid()).get("status"));
            assertTrue(zimbabweCurrencies.get(gold.qid()).citedText("status").stream()
                    .anyMatch(citation -> citation.url().endsWith("/123")));
            assertEquals("Keep this field", byId(items, hungary.qid()).get("description"));
            assertEquals(Set.of(english.qid()), map(items, zimbabwe.qid(), "languages").keySet());
            assertEquals(Set.of("Q9067"), map(items, hungary.qid(), "languages").keySet());
        } finally {
            reopened.runtime().close();
        }
        var reopenedLanguages = DomainCatalog.open(storage.snapshotFile("Languages"),
                storage.modelFile("Languages"), storage);
        var cards = reopenedLanguages.instancesOf("Language");
        var englishCard = cards.stream().filter(card -> english.qid().equals(card.getIdentifier())).findFirst().orElseThrow();
        var frenchCard = cards.stream().filter(card -> french.qid().equals(card.getIdentifier())).findFirst().orElseThrow();
        Map<?, ?> backlinks = assertInstanceOf(Map.class, englishCard.fields().read("languageOfCountries"));
        var entry = backlinks.entrySet().iterator().next();
        assertEquals(zimbabwe.qid(), assertInstanceOf(Viewable.class, entry.getKey()).getIdentifier());
        assertEquals(Set.of("Official", "Spoken"), Set.copyOf((List<?>) assertInstanceOf(
                Viewable.class, entry.getValue()).fields().read("roles")));
        assertNull(frenchCard.fields().read("languageOfCountries"));
    }

    private static void retainCurrencyRow(WikidataDynamicObject owner) {
        String text = "De jure: Zimbabwe Gold. De facto: United States dollar, South African rand";
        var links = List.of("Zimbabwe Gold", "United States dollar", "South African rand").stream()
                .map(title -> new WikipediaArticle.ArticleLink(title, title, text.indexOf(title),
                        text.indexOf(title) + title.length())).toList();
        owner.infoboxEvidence(InfoboxParameters.fromEnglishWikipediaStructured("Infobox country",
                Map.of(), Map.of("Currency", new WikipediaFragment(text, links, List.of())),
                "Zimbabwe", "123"), true, true);
    }

    private static WikidataDynamicObject entity(String id, String label, String type) {
        var value = new WikidataDynamicObject(id, label);
        value.type(type);
        return value;
    }

    private static WikidataDynamicObject byId(List<WikidataDynamicObject> pool, String id) {
        return pool.stream().filter(value -> id.equals(value.qid())).findFirst().orElseThrow();
    }

    private static Map<String, WikidataDynamicObject> map(List<WikidataDynamicObject> pool, String id, String field) {
        Map<?, ?> raw = assertInstanceOf(Map.class, byId(pool, id).get(field));
        return raw.entrySet().stream().collect(Collectors.toMap(
                entry -> assertInstanceOf(Viewable.class, entry.getKey()).getIdentifier(),
                entry -> assertInstanceOf(WikidataDynamicObject.class, entry.getValue())));
    }

    private static void save(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            DomainStorage storage) throws Exception {
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model), null, List.of()), storage).write();
    }
}
