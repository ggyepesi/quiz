package domain.build;

import dataset.DomainStorage;
import domain.config.DomainReference;
import domain.config.DatasourceModelFixture;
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

        DatasourceModelFixture.copyTo(storage);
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
            var context = WikidataAccess.of(sparql, api).bind()
                    .with(WikimediaEntityLookup.class, currencyTitles());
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

    @Test void refreshDropsTheThreeSavedObsoleteCurrencyPairsAndTheirBacklinks() throws Exception {
        var storage = DomainStorage.in(directory);
        var source = DomainStorage.in(new File("../data/wikidata"));
        var store = new GeneratedProjectModelStore();
        var model = store.load(source.modelFile("Countries"));
        assertEquals(List.of("Q28783456"), model.findClass("CurrencyDetails")
                .statementSource().excludedTypeQids());
        store.save(store.load(source.modelFile("Languages")), storage.modelFile("Languages"));
        DatasourceModelFixture.copyTo(storage);
        store.save(model, storage.modelFile("Countries"));
        model = store.load(storage.modelFile("Countries"));

        var newZealandDollar = entity("Q1472704", "New Zealand dollar", "Currency");
        var cookIslandsDollar = entity("Q507737", "Cook Islands dollar", "Currency");
        var euro = entity("Q4916", "Euro", "Currency");
        record CurrencyPairs(WikidataDynamicObject owner, WikidataDynamicObject obsolete,
                List<WikidataDynamicObject> current) { }
        var countries = List.of(
                new CurrencyPairs(entity("Q26988", "Cook Islands", "Country"),
                        entity("Q1887019", "New Zealand pound", "Currency"),
                        List.of(newZealandDollar, cookIslandsDollar)),
                new CurrencyPairs(entity("Q37", "Lithuania", "Country"),
                        entity("Q1130620", "Lithuanian talonas", "Currency"), List.of(euro)),
                new CurrencyPairs(entity("Q17070", "Réunion", "Country"),
                        entity("Q184172", "French franc", "Currency"), List.of(euro)));
        var zimbabwe = entity("Q954", "Zimbabwe", "Country");
        retainCurrencyRow(zimbabwe);
        var pool = new ArrayList<>(List.of(newZealandDollar, cookIslandsDollar, euro, zimbabwe,
                entity("Q125352135", "Zimbabwe Gold", "Currency"),
                entity("Q4917", "United States dollar", "Currency"),
                entity("Q181907", "South African rand", "Currency")));
        var failTypes = new AtomicBoolean(true);
        var api = new FakeWikidataApiClient() {
            @Override public Map<String, List<ApiStatement>> getStatements(List<String> owners, String property,
                    List<String> qualifiers, BatchLog log) {
                assertTrue(Set.of("P38", "P31").contains(property), "Unexpected property " + property);
                assertFalse(qualifiers.contains("P17"));
                if ("P31".equals(property) && failTypes.get()) {
                    throw new IllegalStateException("Value types unavailable");
                }
                return super.getStatements(owners, property, qualifiers, log);
            }
        };
        for (var pair : countries) {
            var country = pair.owner();
            var old = pair.obsolete();
            pool.add(country);
            pool.add(old);
            var details = entity(country.qid() + "$old", old.getDisplayName(), "CurrencyDetails");
            country.put("currencies", Map.of(old, details));
            old.put("currencyOfCountries", Map.of(country, details));
            api.statement(country.qid(), "P38", details.qid(), old.qid(), Map.of())
                    .statement(old.qid(), "P31", old.qid() + "$type", "Q28783456", Map.of());
            for (var current : pair.current()) {
                api.statement(country.qid(), "P38", country.qid() + "$" + current.qid(), current.qid(), Map.of());
            }
        }
        api.statement(euro.qid(), "P31", new wikidata.api.WikidataApiClient.ApiStatement(
                        euro.qid() + "$deprecated", "Q28783456", Map.of(), "deprecated", List.of()))
                .statement(euro.qid(), "P17", euro.qid() + "$ended", "Q37", Map.of("P582", List.of("2015")));

        save(model, pool, storage);
        var before = Files.readAllBytes(storage.snapshotFile("Countries").toPath());
        var previous = ProjectLoad.load(model, storage, storage.snapshotFile("Countries"), null).run();
        try (var sparql = new FakeWikidataSparqlClient() {
            @Override public List<wikidata.WikidataBinding> query(String query) {
                throw new AssertionError("This refresh does no population discovery: " + query);
            }
        }) {
            var compiled = CompiledPipelineRun.compile(PipelineRequest.enrich(model,
                    previous.checkpoint(GraphDiscoveryState.EMPTY)));
            assertFalse(compiled.blocked(), compiled.explain());
            var fields = List.of(new Field("Country", "currencies"));
            var selectedSources = compiled.domainSources().fieldValues(fields);
            var context = WikidataAccess.of(sparql, api).bind()
                    .with(WikimediaEntityLookup.class, currencyTitles());
            var pipeline = new GenerationPipeline();
            assertThrows(IllegalStateException.class, () -> pipeline.enrich(previous, compiled, api,
                    GenerationLog.NOOP, context.cancellation(), RunSteps.SILENT, selectedSources, null,
                    sparql, true, fields, storage, context));
            assertArrayEquals(before, Files.readAllBytes(storage.snapshotFile("Countries").toPath()));
            for (var pair : countries) {
                assertEquals(Set.of(pair.obsolete().qid()), map(previous.dynamicObjects(),
                        pair.owner().qid(), "currencies").keySet());
            }
            failTypes.set(false);
            var refreshed = pipeline.enrich(previous, compiled, api, GenerationLog.NOOP, context.cancellation(),
                    RunSteps.SILENT, selectedSources, null, sparql, true, fields, storage, context);
            try {
                save(model, refreshed.dynamicObjects(), storage);
            } finally {
                refreshed.runtime().close();
            }
        } finally {
            previous.runtime().close();
        }
        var reopened = ProjectLoad.load(model, storage, storage.snapshotFile("Countries"), null).run();
        try {
            var items = reopened.dynamicObjects();
            for (var pair : countries) {
                var forward = map(items, pair.owner().qid(), "currencies");
                assertEquals(pair.current().stream().map(WikidataDynamicObject::qid).collect(Collectors.toSet()),
                        forward.keySet());
                assertTrue(items.stream().noneMatch(value -> pair.obsolete().qid().equals(value.qid())));
                for (var current : pair.current()) {
                    assertSame(forward.get(current.qid()),
                            map(items, current.qid(), "currencyOfCountries").get(pair.owner().qid()));
                }
            }
        } finally {
            reopened.runtime().close();
        }
    }

    private static WikimediaEntityLookup currencyTitles() {
        return new WikimediaEntityLookup(uri -> """
                {"query":{"pages":[
                  {"title":"Zimbabwe Gold","pageprops":{"wikibase_item":"Q125352135"}},
                  {"title":"United States dollar","pageprops":{"wikibase_item":"Q4917"}},
                  {"title":"South African rand","pageprops":{"wikibase_item":"Q181907"}}
                ]}}
                """);
    }

    @Test void currencyRefreshPrefersResolvedRowsKeepsEvidenceAndLeavesTheReviewedOwnerAlone() throws Exception {
        var storage = DomainStorage.in(directory);
        var source = DomainStorage.in(new File("../data/wikidata"));
        var store = new GeneratedProjectModelStore();
        var model = store.load(source.modelFile("Countries"));
        DatasourceModelFixture.copyTo(storage);
        store.save(store.load(source.modelFile("Languages")), storage.modelFile("Languages"));
        var cyprus = entity("Q229", "Cyprus", "Country");
        var cambodia = entity("Q424", "Cambodia", "Country");
        var cookIslands = entity("Q26988", "Cook Islands", "Country");
        var hungary = entity("Q28", "Hungary", "Country");
        var elSalvador = entity("Q792", "El Salvador", "Country");
        var euro = entity("Q4916", "Euro", "Currency");
        var dollar = entity("Q4917", "United States dollar", "Currency");
        var classifier = entity("Q6442872", "All-Russian Classifier of Currencies", "Currency");
        var riel = entity("Q204737", "Riel", "Currency");
        var bitcoin = entity("Q131723", "Bitcoin", "Currency");
        var newZealandDollar = entity("Q1472704", "New Zealand dollar", "Currency");
        var cookIslandsDollar = entity("Q507737", "Cook Islands dollar", "Currency");
        retainCurrencyRow(cyprus, "Euro (€) (EUR)", "Euro", "EUR=ISO 4217");
        retainCurrencyRow(cambodia, "Riel, United States dollar", "Riel=Cambodian riel", "United States dollar");
        retainCurrencyRow(cookIslands, "New Zealand dollar (NZD), Cook Islands dollar", "NZD=ISO 4217", "Cook Islands dollar");
        retainCurrencyRow(hungary, "Unresolved currency", "Unresolved currency");
        retainCurrencyRow(elSalvador, "United States dollar, Salvadoran colón", "United States dollar", "Salvadoran colón");
        var savedEuro = entity("Q229$saved", "Saved euro details", "CurrencyDetails");
        savedEuro.put("status", List.of("de jure"));
        savedEuro.citedText("status", List.of(new domain.provenance.CitedText("de jure", "Saved source",
                "https://www.wikidata.org/wiki/Q229#P38", "")));
        cyprus.put("currencies", Map.of(euro, savedEuro));
        euro.put("currencyOfCountries", Map.of(cyprus, savedEuro));
        var savedBitcoin = entity("Q792$bitcoin", "Saved bitcoin details", "CurrencyDetails");
        elSalvador.put("currencies", Map.of(bitcoin, savedBitcoin));
        bitcoin.put("currencyOfCountries", Map.of(elSalvador, savedBitcoin));
        save(model, List.of(cyprus, cambodia, cookIslands, hungary, elSalvador, euro, dollar,
                classifier, riel, bitcoin, newZealandDollar, cookIslandsDollar, savedEuro, savedBitcoin), storage);
        var previous = ProjectLoad.load(model, storage, storage.snapshotFile("Countries"), null).run();
        var api = new FakeWikidataApiClient().entity("Q47190", "forint")
                .statement("Q229", "P38", "Q229$euro", euro.qid(), Map.of())
                .statement("Q229", "P38", "Q229$classifier", classifier.qid(), Map.of())
                .statement("Q424", "P38", "Q424$riel", riel.qid(), Map.of())
                .statement("Q26988", "P38", "Q26988$nzd", newZealandDollar.qid(), Map.of())
                .statement("Q26988", "P38", "Q26988$ckd", cookIslandsDollar.qid(), Map.of())
                .statement("Q28", "P38", "Q28$forint", "Q47190", Map.of())
                .statement("Q792", "P38", "Q792$dollar", dollar.qid(), Map.of());
        var titles = new WikimediaEntityLookup(uri -> {
            assertFalse(uri.getQuery().contains("colón"), uri::toString);
            return """
                    {"query":{"pages":[
                      {"title":"Euro","pageprops":{"wikibase_item":"Q4916"}},
                      {"title":"Cambodian riel","pageprops":{"wikibase_item":"Q204737"}},
                      {"title":"Cook Islands dollar","pageprops":{"wikibase_item":"Q507737"}},
                      {"title":"United States dollar","pageprops":{"wikibase_item":"Q4917"}}
                    ]}}
                    """;
        });
        try (var sparql = new FakeWikidataSparqlClient() {
            @Override public List<wikidata.WikidataBinding> query(String query) {
                throw new AssertionError("Currency refresh does no population discovery: " + query);
            }
        }) {
            var compiled = CompiledPipelineRun.compile(PipelineRequest.enrich(model,
                    previous.checkpoint(GraphDiscoveryState.EMPTY)));
            assertFalse(compiled.blocked(), compiled.explain());
            var fields = List.of(new Field("Country", "currencies"));
            var context = WikidataAccess.of(sparql, api).bind().with(WikimediaEntityLookup.class, titles);
            var log = new ArrayList<String>();
            var refreshed = new GenerationPipeline().enrich(previous, compiled, api, GenerationLog.of(log::add),
                    context.cancellation(), RunSteps.SILENT, compiled.domainSources().fieldValues(fields), null,
                    sparql, true, fields, storage, context);
            try {
                assertTrue(log.stream().anyMatch(line -> line.contains("Kept saved relationships for El Salvador")));
                assertTrue(log.stream().anyMatch(line -> line.contains("Hungary.currencies needs review")
                        && line.contains("Kept Wikidata relationships")));
                save(model, refreshed.dynamicObjects(), storage);
            } finally {
                refreshed.runtime().close();
            }
        } finally {
            previous.runtime().close();
        }
        var reopened = ProjectLoad.load(model, storage, storage.snapshotFile("Countries"), null).run();
        try {
            var items = reopened.dynamicObjects();
            var cyprusLinks = map(items, cyprus.qid(), "currencies");
            assertEquals(Set.of(euro.qid()), cyprusLinks.keySet());
            var details = cyprusLinks.get(euro.qid());
            assertEquals(savedEuro.getIdentifier(), details.getIdentifier());
            assertEquals(List.of("de jure"), details.get("status"));
            assertEquals("Saved source", details.citedText("status").getFirst().source());
            assertTrue(details.populationSources().stream().anyMatch(value -> value.url().endsWith("/123")));
            assertTrue(details.wikidataStatementSources().stream().anyMatch(value -> value.statement().equals("Q229$euro")));
            assertSame(details, map(items, euro.qid(), "currencyOfCountries").get(cyprus.qid()));
            assertEquals(Set.of(dollar.qid(), riel.qid()), map(items, cambodia.qid(), "currencies").keySet());
            assertSame(map(items, cambodia.qid(), "currencies").get(dollar.qid()),
                    map(items, dollar.qid(), "currencyOfCountries").get(cambodia.qid()));
            assertEquals(Set.of(newZealandDollar.qid(), cookIslandsDollar.qid()), map(items, cookIslands.qid(), "currencies").keySet());
            assertEquals(Set.of("Q47190"), map(items, hungary.qid(), "currencies").keySet());
            assertEquals(Set.of(bitcoin.qid()), map(items, elSalvador.qid(), "currencies").keySet());
            assertSame(map(items, elSalvador.qid(), "currencies").get(bitcoin.qid()),
                    map(items, bitcoin.qid(), "currencyOfCountries").get(elSalvador.qid()));
        } finally {
            reopened.runtime().close();
        }
    }

    private static void retainCurrencyRow(WikidataDynamicObject owner) {
        String text = "De jure: Zimbabwe Gold. De facto: United States dollar, South African rand";
        retainCurrencyRow(owner, text, "Zimbabwe Gold", "United States dollar", "South African rand");
    }

    private static void retainCurrencyRow(WikidataDynamicObject owner, String text, String... articleLinks) {
        var links = java.util.Arrays.stream(articleLinks).map(title -> {
            var names = title.split("=", 2);
            String caption = names[0];
            return new WikipediaArticle.ArticleLink(caption, names[names.length - 1], text.indexOf(caption),
                    text.indexOf(caption) + caption.length());
        }).toList();
        owner.infoboxEvidence(InfoboxParameters.fromEnglishWikipediaStructured("Infobox country",
                Map.of(), Map.of("Currency", new WikipediaFragment(text, links, List.of())),
                owner.getDisplayName(), "123"), true, true);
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
