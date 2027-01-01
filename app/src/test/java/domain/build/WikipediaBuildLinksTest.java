package domain.build;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.compile.transform.StatementMapValues;
import domain.config.StatementMapFields;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import domain.config.BuildOperation;
import domain.config.ClassSourceBindings;
import domain.config.DomainReference;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.LinkPopulationBound;
import domain.config.OnDemandFields;
import domain.config.PopulationSelection;
import domain.config.Selection;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.ManualCuration;
import domain.curation.InfoboxLinkDecision;
import domain.curation.ReviewedAdmission;
import domain.curation.ValueSource;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaFragment;
import domain.datasource.schema.FieldType;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.enrichment.WikimediaEntityLookup;
import domain.membership.CorroboratedMembership;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.BuiltGroupMembership;
import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.field.FieldSet;
import objectview.render.Card;
import objectview.render.RenderContext;
import objectview.render.TextRow;
import objectview.plan.LiteralPaths;
import objectview.plan.TypeShape;
import objectview.search.SearchAndSort;
import objectview.table.ViewableColumnsView;
import objectview.viewconfig.ConfigFieldRowSource;
import objectview.viewconfig.FieldRowContext;
import objectview.viewconfig.ViewConfig;
import quiz.data.ViewableKeyExtractor;
import quiz.graph.ConnectionRule;
import quiz.graph.SixDegreesPaths;
import quiz.web.ViewableJson;
import quiz.web.ViewableHttpServer;
import quiz.web.ViewableStore;
import quiz.web.sources.DomainModelSource;

import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.WikidataBinding;
import wikidata.FakeWikidataSparqlClient;
import wikidata.api.FactDemand.EntityMetadata;
import wikidata.api.FakeWikidataApiClient;
import wikidata.api.WikidataApiClient.BatchLog;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import wikipedia.WikipediaHtmlFragmentParser;
import work.QueryContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Build uses the final typed pool and saves nothing on an unresolved source conflict. */
class WikipediaBuildLinksTest {
    @TempDir Path root;

    @Test void missingCapitalUsesTheInfoboxAndRanksTheSettlementAfterReopen() throws Exception {
        var shipped = new GeneratedProjectModelStore()
                .load(new java.io.File("../data/wikidata/countries/countries.model.json"));
        var model = countryModel(List.of("Q220982", "Q142", "Q697"));
        var country = model.rootClass();
        country.seedQids().addAll(List.of("Q220982", "Q142", "Q697"));
        ClassSourceBindings.declareRequiredNameSources(country);
        country.fields().add(shipped.findClass("Country").fields().stream()
                .filter(field -> field.name().equals("capitals")).findFirst().orElseThrow().copy());
        country.fields().add(shipped.findClass("Country").fields().stream()
                .filter(field -> field.name().equals("largestSettlements")).findFirst().orElseThrow().copy());
        var city = shipped.findClass("Settlement").copy();
        city.fields().removeIf(OnDemandFields::isOnDemand);
        model.addClass(city);
        model.addClass(shipped.findClass("CapitalDetails").copy());
        // The copied classes keep only fields whose target class this smaller model declares.
        for (var clazz : model.classes()) {
            clazz.fields().removeIf(field -> field.type() == FieldType.ENTITY
                    && !field.entityClassName().isBlank() && model.findClass(field.entityClassName()) == null);
        }
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var storage = DomainStorage.in(root.toFile());
        var api = new FakeWikidataApiClient() {
            @Override public Map<String, ApiEntity> getEntities(List<String> ids, List<String> claims,
                    Collection<EntityMetadata> metadata, BatchLog batch) {
                var entities = super.getEntities(ids, claims, batch);
                if (metadata.contains(EntityMetadata.SITELINKS)) {
                    if (ids.contains("Q220982")) entities.put("Q220982", new ApiEntity(
                            "Q220982", "Tristan da Cunha", Map.of(), false, Map.of(), List.of(),
                            false, Map.of(), "Tristan da Cunha", Map.of()));
                    if (ids.contains("Q142")) entities.put("Q142", new ApiEntity(
                            "Q142", "France", Map.of(), false, Map.of(), List.of(),
                            false, Map.of(), "France", Map.of()));
                    if (ids.contains("Q697")) entities.put("Q697", new ApiEntity(
                            "Q697", "Nauru", Map.of(), false, Map.of(), List.of(),
                            false, Map.of(), "Nauru", Map.of()));
                }
                return entities;
            }
        };
        api.entity("Q220982", "Tristan da Cunha").entity("Q142", "France").entity("Q90", "Paris")
                .entity("Q456", "Lyon").entity("Q12191", "Nantes")
                .entity("Q498153", "Edinburgh of the Seven Seas", Map.of("P31", List.of("Q486972")))
                .entity("Q486972", "human settlement")
                .entity("Q697", "Nauru").entity("Q31026", "Yaren District")
                .statement("Q142", "P36", "Q142$paris", "Q90", Map.of())
                .statement("Q697", "P36", "Q697$yaren", "Q31026", Map.of());
        var reads = new AtomicInteger();
        var ranks = new AtomicInteger();
        var fault = new java.util.concurrent.atomic.AtomicReference<>("");
        var log = new ArrayList<String>();
        try (var sparql = new FakeWikidataSparqlClient() {
            @Override public List<wikidata.WikidataBinding> query(String query) {
                if (query.contains("?t wdt:P279*")) return List.of();
                boolean unknown = query.contains("FILTER NOT EXISTS {\n    ?value wdt:P1082");
                boolean cityTier = query.contains("VALUES ?allowedType { wd:Q515 }");
                if (query.contains("?value wdt:P17 wd:")) {
                    return query.contains("?value wdt:P17 wd:Q142") && cityTier && !unknown
                            ? rankedCities(List.of("Q456", "Q12191")) : List.of();
                }
                if (query.contains("?relatedTypeStatement ps:P31")) {
                    assertTrue(query.contains("?relatedTypeStatement pq:P582"), query);
                    assertTrue(query.contains("?relatedTypeStatement wikibase:rank wikibase:DeprecatedRank"), query);
                    ranks.incrementAndGet();
                    var values = java.util.regex.Pattern.compile("VALUES \\?value \\{([^}]*)}").matcher(query);
                    assertTrue(values.find(), query);
                    var ids = List.of(values.group(1).strip().split(" +"));
                    if (ids.containsAll(List.of("wd:Q456", "wd:Q12191", "wd:Q90"))) {
                        if ("timeout".equals(fault.get())) {
                            throw new java.io.UncheckedIOException(new java.io.IOException("Wikidata timed out"));
                        }
                        if (cityTier && !unknown) return rankedCities("short".equals(fault.get())
                                ? List.of("Q90") : List.of("Q90", "Q456", "Q12191"));
                        return List.of();
                    }
                    if (query.contains("VALUES ?value { wd:Q498153 }") && query.contains("VALUES ?allowedType { wd:Q486972 }")
                            && unknown) {
                        return List.of(new wikidata.WikidataBinding(Map.of("value", "http://www.wikidata.org/entity/Q498153")));
                    }
                    return List.of();
                }
                var ids = query.contains("wd:Q498153") ? List.of("Q498153")
                        : query.contains("wd:Q220982") || query.contains("wd:Q142") || query.contains("wd:Q697")
                            ? List.of("Q220982", "Q142", "Q697") : List.<String>of();
                return ids.stream().map(id -> new wikidata.WikidataBinding(
                        Map.of("value", "http://www.wikidata.org/entity/" + id))).toList();
            }
        }) {
            var context = WikidataAccess.of(sparql, api).with(Datasource.DBPEDIA, sparql).bind()
                    .with(WikipediaInfoboxAcquisition.Fetcher.class, uri -> {
                        assertTrue(uri.getQuery().endsWith("page=Tristan da Cunha"), uri::toString);
                        reads.incrementAndGet();
                        String html = """
                                <table class="infobox"><tr><th class="infobox-label">Capital and largest settlement</th>
                                <td class="infobox-data"><a href="/wiki/Edinburgh_of_the_Seven_Seas">Edinburgh of the Seven Seas</a></td>
                                </tr></table>
                                """;
                        return new ObjectMapper().writeValueAsString(Map.of("parse", Map.of(
                                "title", "Tristan da Cunha", "revid", "123", "text", html)));
                    }).with(WikimediaEntityLookup.class, new WikimediaEntityLookup(uri -> {
                        assertTrue(uri.getQuery().contains("titles=Edinburgh of the Seven Seas"), uri::toString);
                        return """
                                {"query":{"pages":[
                                  {"title":"Edinburgh of the Seven Seas","pageprops":{"wikibase_item":"Q498153"}}
                                ]}}
                                """;
                    }));
            var report = ProjectBuild.run(model, storage, context, log::add);
            assertEquals(ProjectBuild.State.CURRENT, report.outcome(), () -> report + "\n" + String.join("\n", log));
            assertEquals(1, reads.get(), "Only the country with an empty Capitals field needs Wikipedia");
            assertEquals(13, ranks.get(), "Paris fills its first tier. Edinburgh is found after the known-population passes."
                    + " Yaren District is checked against every allowed type, with and without a population.");
            var snapshot = storage.snapshotFile(model.name()).toPath();
            byte[] previous = Files.readAllBytes(snapshot);
            for (String failure : List.of("timeout", "short")) {
                fault.set(failure);
                var incomplete = ProjectBuild.run(model, storage, context, log::add);
                assertEquals(ProjectBuild.State.INCOMPLETE, incomplete.outcome(), incomplete::toString);
                String detail = incomplete.steps().getLast().detail();
                assertTrue(detail.contains("Could not finish ranking linked candidates") && detail.contains("Q142"), detail);
                assertTrue(detail.contains(failure.equals("timeout") ? "Wikidata timed out" : "Wikidata returned 1"), detail);
                assertArrayEquals(previous, Files.readAllBytes(snapshot));
            }
        }
        var reopened = DomainCatalog.openProject(storage.snapshotFile("Countries"), storage.modelFile("Countries"), storage);
        var tristan = reopened.instancesOf("Country").stream()
                .filter(value -> value.getIdentifier().equals("Q220982")).findFirst().orElseThrow();
        var edinburgh = reopened.instancesOf("Settlement").stream()
                .filter(value -> value.getIdentifier().equals("Q498153")).findFirst().orElseThrow();
        var details = (Map<?, ?>) FieldSet.of(tristan).read("capitals");
        assertEquals(1, details.size());
        assertSame(edinburgh, details.keySet().iterator().next());
        var designation = (Viewable) details.get(edinburgh);
        assertEquals(List.of(edinburgh), FieldSet.of(tristan).read("largestSettlements"));
        assertNull(FieldSet.of(edinburgh).read("population"));
        var countries = (Map<?, ?>) FieldSet.of(edinburgh).read("capitalOfCountries");
        assertSame(tristan, countries.keySet().iterator().next());
        assertSame(designation, countries.get(tristan));
        var france = reopened.instancesOf("Country").stream()
                .filter(value -> value.getIdentifier().equals("Q142")).findFirst().orElseThrow();
        var franceCapitals = (Map<?, ?>) FieldSet.of(france).read("capitals");
        assertEquals(1, franceCapitals.size());
        assertEquals("Q90", ((Viewable) franceCapitals.keySet().iterator().next()).getIdentifier());
        var nauru = reopened.instancesOf("Country").stream()
                .filter(value -> value.getIdentifier().equals("Q697")).findFirst().orElseThrow();
        var nauruCapitals = (Map<?, ?>) FieldSet.of(nauru).read("capitals");
        assertEquals(1, nauruCapitals.size());
        assertEquals("Q31026", ((Viewable) nauruCapitals.keySet().iterator().next()).getIdentifier());
        var nauruSettlements = FieldSet.of(nauru).read("largestSettlements");
        assertTrue(nauruSettlements == null || ((List<?>) nauruSettlements).isEmpty(),
                "A capital with none of the allowed types is not added: " + nauruSettlements);
        var saved = ProjectLoad.read(storage.snapshotFile("Countries"));
        var relationship = saved.objects().stream().filter(value -> value.getIdentifier().equals(designation.getIdentifier()))
                .findFirst().orElseThrow();
        assertTrue(relationship.populationSources().stream()
                .anyMatch(source -> source.url().equals("https://en.wikipedia.org/wiki/Special:PermanentLink/123")));
    }

    private static List<wikidata.WikidataBinding> rankedCities(List<String> qids) {
        return qids.stream().map(qid -> new wikidata.WikidataBinding(Map.of(
                "value", "http://www.wikidata.org/entity/" + qid, "population_0", "100000"))).toList();
    }

    @Test void zimbabweUsesTheThreeCurrenciesNamedInItsInfoboxAndRefreshesInverseLinks() throws Exception {
        var shipped = new GeneratedProjectModelStore()
                .load(new java.io.File("../data/wikidata/countries/countries.model.json"));
        var source = shipped.findClass("Country").fields().stream()
                .filter(field -> field.name().equals("currencies")).findFirst().orElseThrow();
        var model = countryModel(List.of("Q954", "Q28"));
        var country = model.findClass("Country");
        country.seedQids().addAll(List.of("Q954", "Q28"));
        ClassSourceBindings.declareRequiredNameSources(country);
        country.fields().add(source.copy());
        assertEquals(1, WikipediaBuildLinks.configured(model).size(), source.sourceBindings()::toString);
        model.addClass(shipped.findClass("Currency").copy());
        model.addClass(shipped.findClass("CurrencyDetails").copy());
        var allCountries = model.findSelection("All countries");
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.PUBLISH_POPULATION, allCountries.declarationId()),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var storage = DomainStorage.in(root.toFile());
        assertFalse(storage.snapshotFile(model.name()).exists(), "Build starts without preloaded Currency cards");
        var curation = ManualCuration.forSnapshot(storage.snapshotFile(model.name()));
        curation.saveReviewedAdmission(new ReviewedAdmission(
                new CorroboratedMembership.Site(
                        new CorroboratedMembership.Identity(country.declarationId(), "Q954"), "currencies"),
                new CorroboratedMembership.Identity(model.findClass("Currency").declarationId(), "Q182803"),
                new ValueSource("Wikidata", "Q954", "P38", "https://www.wikidata.org/wiki/Q954")));
        var reads = new AtomicInteger();
        var log = new ArrayList<String>();
        String html = """
                <table class="infobox"><tr><th class="infobox-label">Currency</th>
                <td class="infobox-data">De jure:
                <ul><li><a href="/wiki/Zimbabwe_Gold">Zimbabwe Gold</a>
                (<a href="/wiki/ISO_4217">ZWG</a>)</li></ul>
                De facto: <ul><li><a href="/wiki/United_States_dollar">United States dollar</a>
                (<a href="/wiki/ISO_4217">USD</a>)</li>
                <li><a href="/wiki/South_African_rand">South African rand</a>
                (<a href="/wiki/ISO_4217">ZAR</a>);</li>
                <li>Other currencies<sup><a href="#cite_note-19">[note 1]</a></sup></li></ul>
                </td></tr></table>
                """;
        var api = new FakeWikidataApiClient() {
            @Override public Map<String, ApiEntity> getEntities(List<String> ids, List<String> claims,
                    Collection<EntityMetadata> metadata, BatchLog batch) {
                var entities = super.getEntities(ids, claims, batch);
                if (metadata.contains(EntityMetadata.SITELINKS) && ids.contains("Q954")) {
                    entities.put("Q954", new ApiEntity("Q954", "Zimbabwe", Map.of(), false,
                            Map.of(), List.of(), false, Map.of(), "Zimbabwe", Map.of()));
                }
                return entities;
            }
        };
        api.entity("Q182803", "Zimbabwean dollar");
        api.entity("Q954", "Zimbabwe").entity("Q28", "Hungary")
                .entity("Q132555", "de jure").entity("Q712144", "de facto")
                .entity("Q125352135", "Zimbabwe Gold").entity("Q4917", "United States dollar")
                .entity("Q181907", "South African rand").entity("Q39099", "renminbi")
                .entity("Q47190", "Hungarian forint")
                .statement("Q954", "P38", "Q954$zig", "Q125352135", Map.of("P5102", List.of("Q712144")))
                .statement("Q954", "P38", "Q954$usd", "Q4917", Map.of("P5102", List.of("Q712144")))
                .statement("Q954", "P38", "Q954$rand", "Q181907", Map.of())
                .statement("Q954", "P38", "Q954$renminbi", "Q39099", Map.of())
                .statement("Q28", "P38", "Q28$forint", "Q47190", Map.of());
        try (var sparql = new FakeWikidataSparqlClient() {
            @Override public List<WikidataBinding> query(String query) {
                if (query.contains("wd:Q182803")) {
                    return List.of(new WikidataBinding(Map.of("value", "http://www.wikidata.org/entity/Q182803",
                            "valueLabel", "Zimbabwean dollar")));
                }
                return super.query(query);
            }
        }.row(Map.of("value", "http://www.wikidata.org/entity/Q954", "valueLabel", "Zimbabwe"))
                .row(Map.of("value", "http://www.wikidata.org/entity/Q28", "valueLabel", "Hungary"))) {
            var context = WikidataAccess.of(sparql, api).with(Datasource.DBPEDIA, sparql).bind()
                    .with(WikipediaInfoboxAcquisition.Fetcher.class, uri -> {
                        reads.incrementAndGet();
                        assertTrue(uri.getQuery().endsWith("page=Zimbabwe"), uri::toString);
                        return new ObjectMapper().writeValueAsString(
                                Map.of("parse", Map.of("title", "Zimbabwe", "revid", "1391128959", "text", html)));
                    }).with(WikimediaEntityLookup.class, new WikimediaEntityLookup(uri -> {
                        assertTrue(uri.getQuery().contains("titles=Zimbabwe Gold|United States dollar|South African rand"), uri::toString);
                        return """
                                {"query":{"pages":[
                                  {"title":"Zimbabwe Gold","pageprops":{"wikibase_item":"Q125352135"}},
                                  {"title":"United States dollar","pageprops":{"wikibase_item":"Q4917"}},
                                  {"title":"South African rand","pageprops":{"wikibase_item":"Q181907"}}
                                ]}}
                                """;
                    }));
            var report = ProjectBuild.run(model, storage, context, log::add);
            assertEquals(ProjectBuild.State.CURRENT, report.outcome(), () -> report + "\n" + String.join("\n", log));
            assertTrue(report.steps().stream().anyMatch(step -> step.action() == ProjectBuild.Action.RAN
                    && step.planned().operation().kind() == BuildOperation.Kind.PUBLISH_POPULATION));
        }
        assertEquals(1, reads.get(), () -> String.join("\n", log));
        var published = ProjectLoad.read(storage.publishedPopulationFile(model.name(), allCountries.declarationId()));
        assertEquals(List.of("Q28", "Q954"), published.memberRoots().stream()
                .map(WikidataDynamicObject::qid).sorted().toList());
        var fixture = new Fixture(model, storage);
        var saved = savedOwner(fixture, "Q954");
        assertEquals("1391128959", saved.infoboxParameters().document().revision());
        var reopened = DomainCatalog.openProject(storage.snapshotFile(model.name()), storage.modelFile(model.name()), storage);
        var zimbabweCard = reopened.instancesOf("Country").stream().filter(card -> card.getIdentifier().equals("Q954"))
                .findFirst().orElseThrow();
        var currencies = assertInstanceOf(Map.class, FieldSet.of(zimbabweCard).read("currencies"));
        var byCurrency = new LinkedHashMap<String, WikidataDynamicObject>();
        currencies.forEach((key, details) -> byCurrency.put(
                assertInstanceOf(Viewable.class, key).getIdentifier(),
                assertInstanceOf(WikidataDynamicObject.class, details)));
        assertEquals(Set.of("Q125352135", "Q4917", "Q181907"), byCurrency.keySet());
        var goldDetails = byCurrency.get("Q125352135");
        assertEquals(Set.of("de jure", "de facto"), currencyStatuses(goldDetails));
        assertEquals(Set.of("de facto"), currencyStatuses(byCurrency.get("Q4917")));
        assertEquals(Set.of("de facto"), currencyStatuses(byCurrency.get("Q181907")));
        assertEquals(List.of("Q954$zig"), goldDetails.wikidataStatementSources().stream()
                .map(evidence -> evidence.statement()).toList());
        assertTrue(goldDetails.populationSources().stream().anyMatch(evidence ->
                "Wikipedia".equals(evidence.provenance()) && evidence.url().contains("1391128959")));
        String wikipedia = "https://en.wikipedia.org/wiki/Special:PermanentLink/1391128959";
        String wikidata = "https://www.wikidata.org/w/rest.php/wikibase/v1/statements/Q954%24";
        String deJureItem = "https://www.wikidata.org/wiki/Q132555";
        String deFactoItem = "https://www.wikidata.org/wiki/Q712144";
        var goldSources = Map.of("de jure", Set.of(wikipedia, deJureItem),
                "de facto", Set.of(wikidata + "zig", deFactoItem));
        var rawStatuses = assertInstanceOf(List.class, goldDetails.get("status"));
        assertSame(rawStatuses, FieldSet.of(goldDetails).read("status"),
                "With sources must expose exactly the stored qualifier values");
        assertEquals(Set.of("de jure", "de facto"), Set.copyOf(rawStatuses));
        var editorRows = ConfigFieldRowSource.INSTANCE.rows(new FieldRowContext(
                ViewConfig.leaf(), goldDetails, false, false, Set.of(), reopened.fieldTypes("CurrencyDetails")));
        var statusRow = editorRows.stream().filter(row -> row.path().equals(FieldPath.of("status")))
                .findFirst().orElseThrow();
        assertNull(statusRow.nested(), "A populated qualifier remains a single checkbox in the editor");

        var statusPath = FieldPath.of("currencies", "status");
        var selection = ViewConfig.leaf();
        var detailsSelection = ViewConfig.leaf();
        detailsSelection.addField("status", ViewConfig.leaf());
        selection.addField("currencies", detailsSelection);
        var searchPaths = LiteralPaths.selection(selection, TypeShape.of(reopened.fieldTypes("Country")), true);
        assertEquals(List.of(statusPath), searchPaths.stream().map(path -> path.path()).toList());
        var search = new SearchAndSort();
        search.setFieldSchemaResolver(value -> reopened.fieldSchema(value.typeName()));
        assertEquals(List.of(zimbabweCard), search.searchViewablesByPath(List.of(zimbabweCard),
                List.of("de jure"), searchPaths, true).get(searchPaths.getFirst()));
        assertTrue(search.searchViewablesByPath(List.of(zimbabweCard),
                List.of("wikidata"), searchPaths, false).isEmpty());

        var keys = new ViewableKeyExtractor();
        keys.setSchemas(value -> reopened.fieldSchema(value.typeName()), reopened::fieldSchema);
        assertEquals(List.of(statusPath), keys.paths(zimbabweCard, selection));
        assertEquals(Set.of("de jure", "de facto"), keys.combinations(zimbabweCard, selection)
                .stream().flatMap(List::stream).collect(java.util.stream.Collectors.toSet()));

        var otherDetails = byCurrency.get("Q4917");
        var graph = SixDegreesPaths.playGraph(List.of(goldDetails, otherDetails),
                List.of(new ConnectionRule(FieldPath.of("status"), ConnectionRule.Kind.SHARED_VALUE)),
                value -> reopened.fieldSchema(value.typeName()));
        var shared = graph.next(List.of(SixDegreesPaths.nodeKey(goldDetails)), SixDegreesPaths.nodeKey(otherDetails), null);
        assertEquals(List.of("Shared status (de facto)"),
                shared.reasons().stream().map(SixDegreesPaths.Reason::relationship).toList());

        var savedGold = reopened.instancesOf("Currency").stream()
                .filter(card -> card.getIdentifier().equals("Q125352135")).findFirst().orElseThrow();
        var reverse = assertInstanceOf(Map.class, FieldSet.of(savedGold).read("currencyOfCountries"));
        assertSame(goldDetails, reverse.get(zimbabweCard));
        var webStore = new ViewableStore();
        var domains = new LinkedHashMap<String, List<String>>();
        domains.put("Countries", DomainModelSource.register(webStore, "Countries", reopened));
        var server = new ViewableHttpServer(webStore).domains(domains);
        server.start(0);
        try (var client = HttpClient.newHttpClient()) {
            assertEquals(goldSources, webStatusSources(
                    client, server.port(), "Country/Q954", "currencies", "Q125352135"));
            assertEquals(goldSources, webStatusSources(
                    client, server.port(), "Currency/Q125352135", "currencyOfCountries", "Q954"));
            assertEquals(Map.of("de facto", Set.of(wikipedia, wikidata + "usd", deFactoItem)), webStatusSources(
                    client, server.port(), "Country/Q954", "currencies", "Q4917"));
            assertEquals(Map.of("de facto", Set.of(wikipedia, deFactoItem)), webStatusSources(
                    client, server.port(), "Country/Q954", "currencies", "Q181907"));
        } finally {
            server.stop();
        }
        SwingUtilities.invokeAndWait(() -> {
            var context = new RenderContext(List.of(zimbabweCard, savedGold));
            context.setSchemas(reopened::fieldSchema);
            assertDesktopStatusSources(zimbabweCard, "currencies", goldSources, context);
            assertDesktopStatusSources(savedGold, "currencyOfCountries", goldSources, context);
            context.setCollectionExpanded(FieldSet.of(zimbabweCard).read("currencies"), true);
            context.setCollectionExpanded(rawStatuses, true);
            var columns = new ViewableColumnsView(List.of(zimbabweCard), context, () -> searchPaths);
            columns.setViewConfigResolver(card -> selection);
            try {
                assertDesktopStatusRows(columns.row(zimbabweCard), statusPath, goldSources);
            } finally {
                columns.dispose();
            }
        });
        var currencyIds = reopened.instancesOf("Currency").stream().map(Viewable::getIdentifier).toList();
        assertFalse(currencyIds.contains("Q39099"), "The replaced, unreferenced renminbi is omitted");
        assertTrue(currencyIds.contains("Q182803"), "The independently reviewed admission survives save and reopen");
        var savedHungary = savedOwner(fixture, "Q28");
        var forint = assertInstanceOf(Viewable.class,
                assertInstanceOf(Map.class, savedHungary.get("currencies")).keySet().iterator().next());
        assertEquals("Q47190", forint.getIdentifier());
        assertTrue(log.stream().anyMatch(line -> line.contains("set aside renminbi")
                && line.contains("https://www.wikidata.org/wiki/Q954#P38")));
    }

    @Test void aPartlyResolvedInfoboxKeepsTheWholeWikidataMap() throws Exception {
        var fixture = new CurrencyRow("Q1030", "Namibia");
        var namibianDollar = fixture.currency("Q202462", "Namibian dollar");
        var rand = fixture.currency("Q181907", "South African rand");
        var details = fixture.wikidataLink(rand);
        fixture.wikidataLink(namibianDollar);

        var log = fixture.apply("<a title='Namibian dollar'>Namibian dollar</a><br>Rand[note 1]",
                Map.of("Namibian dollar", namibianDollar.qid()));
        assertEquals(Set.of(namibianDollar, rand), fixture.currencies().keySet());
        assertSame(details, fixture.currencies().get(rand));
        assertSame(details, assertInstanceOf(Map.class, rand.get("currencyOfCountries")).get(fixture.owner));
        assertTrue(log.stream().anyMatch(line -> line.contains("unresolved row text “Rand”")
                && line.contains("Kept Wikidata relationships")), log::toString);
    }

    @Test void aDictionaryLinkDoesNotBlockAResolvedInfobox() throws Exception {
        var fixture = new CurrencyRow("Q794", "Iran");
        var rial = fixture.currency("Q188608", "Iranian rial");
        var details = fixture.wikidataLink(rial);

        var log = fixture.apply("""
                <a title='Iranian rial'>Iranian rial</a>
                (<a title='wikt:ریال'>ریال</a>) (<a title='ISO 4217'>IRR</a>)
                """, Map.of("Iranian rial", rial.qid()));
        assertEquals(Set.of(rial), fixture.currencies().keySet());
        assertSame(details, fixture.currencies().get(rial));
        assertTrue(details.populationSources().stream().anyMatch(source -> source.url().endsWith("/123")));
        assertFalse(log.stream().anyMatch(line -> line.contains("needs review")), log::toString);
    }

    @Test void anInfoboxCannotRestoreAnExcludedCurrencyThatStillHasACard() throws Exception {
        var fixture = new CurrencyRow("Q954", "Zimbabwe");
        var dollar = fixture.currency("Q4917", "United States dollar");
        var old = fixture.currency("Q182803", "Zimbabwean dollar");
        var details = fixture.wikidataLink(dollar);
        fixture.api.statement(old.qid(), "P31", old.qid() + "$type", "Q28783456", Map.of());

        var log = fixture.apply("""
                <a title='United States dollar'>United States dollar</a>
                <br><a title='Zimbabwean dollar'>Zimbabwean dollar</a>
                """, Map.of("United States dollar", dollar.qid(), "Zimbabwean dollar", old.qid()));
        assertEquals(Set.of(dollar), fixture.currencies().keySet());
        assertSame(details, fixture.currencies().get(dollar));
        assertNull(old.get("currencyOfCountries"));
        assertTrue(log.stream().anyMatch(line -> line.contains("Q182803")
                && line.contains("Q28783456") && line.contains("https://www.wikidata.org/")), log::toString);
    }

    @Test void repeatedPlainTextNamesKeepTheirSeparateStatusesAndSources() throws Exception {
        var fixture = new CurrencyRow("Q954", "Zimbabwe");
        var gold = fixture.currency("Q125352135", "Zimbabwe Gold");
        var details = fixture.wikidataLink(gold);

        fixture.apply("De jure: Zimbabwe Gold<br>De facto: Zimbabwe Gold", Map.of());
        assertSame(details, fixture.currencies().get(gold));
        assertEquals(Set.of("de jure", "de facto"), currencyStatuses(details));
        for (String status : List.of("de jure", "de facto")) {
            assertTrue(details.citedText("status").stream().anyMatch(source -> source.value().equals(status)
                    && source.url().equals("https://en.wikipedia.org/wiki/Special:PermanentLink/123")),
                    () -> details.citedText("status").toString());
        }
    }

    private final class CurrencyRow {
        final FakeWikidataApiClient api = new FakeWikidataApiClient()
                .entity("Q132555", "de jure").entity("Q712144", "de facto");
        final GeneratedProjectModel model;
        final WikidataDynamicObject owner;
        final List<WikidataDynamicObject> pool = new ArrayList<>();
        final StatementMapFields maps;

        CurrencyRow(String qid, String name) throws Exception {
            model = new GeneratedProjectModelStore()
                    .load(new java.io.File("../data/wikidata/countries/countries.model.json"));
            maps = StatementMapFields.resolve(model, model.findClass("CurrencyDetails"));
            owner = entity(qid, name, "Country");
            pool.add(owner);
        }

        WikidataDynamicObject currency(String qid, String name) {
            var value = entity(qid, name, "Currency");
            pool.add(value);
            return value;
        }

        WikidataDynamicObject wikidataLink(WikidataDynamicObject currency) {
            var details = entity(owner.qid() + "$" + currency.qid(), currency.getDisplayName(), "CurrencyDetails");
            StatementMapValues.put(maps, owner, currency, details);
            pool.add(details);
            return details;
        }

        Map<?, ?> currencies() {
            return assertInstanceOf(Map.class, owner.get("currencies"));
        }

        List<String> apply(String html, Map<String, String> titles) throws Exception {
            var row = WikipediaHtmlFragmentParser.parse(html).value();
            owner.infoboxEvidence(InfoboxParameters.fromEnglishWikipediaStructured(
                    "Infobox country", Map.of(), Map.of("Currency", row), owner.getDisplayName(), "123"), true, true);
            var resolver = new WikimediaEntityLookup(uri -> {
                var query = uri.getQuery();
                String requested = query.substring(query.indexOf("&titles=") + "&titles=".length());
                assertEquals(titles.keySet(), Set.of(requested.split("\\|")), uri::toString);
                return new ObjectMapper().writeValueAsString(Map.of("query", Map.of("pages",
                        titles.entrySet().stream().map(entry -> Map.of("title", entry.getKey(),
                                "pageprops", Map.of("wikibase_item", entry.getValue()))).toList())));
            });
            var bindings = WikipediaBuildLinks.configured(model).stream()
                    .filter(binding -> WikipediaDatasourceProvider.prefersInfoboxStatementMap(binding)).toList();
            assertEquals(1, bindings.size());
            var log = new ArrayList<String>();
            try (var sparql = new FakeWikidataSparqlClient()) {
                var context = WikidataAccess.of(sparql, api).bind().with(WikimediaEntityLookup.class, resolver);
                var curation = new ManualCuration(root.resolve("preferred.curation.json").toFile());
                var result = WikipediaBuildLinks.apply(model, bindings, pool, curation,
                        context, log::add, ignored -> { }, new BuiltGroupMembership(model, log::add));
                assertEquals(ProjectBuild.State.CURRENT, result.state(), result::summary);
            }
            return log;
        }
    }

    private static Set<String> currencyStatuses(Viewable details) {
        var statuses = assertInstanceOf(List.class, FieldSet.of(details).read("status"));
        var names = new LinkedHashSet<String>();
        statuses.forEach(value -> names.add(assertInstanceOf(String.class, value)));
        return names;
    }

    private static Map<String, Set<String>> webStatusSources(HttpClient client, int port, String cardPath,
                                                            String field, String key) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(
                "http://localhost:" + port + "/api/viewable/Countries:" + cardPath)).GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response::body);
        var card = ViewableJson.mapper().readTree(response.body());
        var map = StreamSupport.stream(card.path("fields").spliterator(), false)
                .filter(row -> field.equals(row.path("name").asText())).findFirst().orElseThrow();
        var entry = StreamSupport.stream(map.path("entries").spliterator(), false)
                .filter(row -> key.equals(row.path("key").path("id").asText())).findFirst().orElseThrow();
        var status = StreamSupport.stream(entry.path("details").path("fields").spliterator(), false)
                .filter(row -> "status".equals(row.path("name").asText())).findFirst().orElseThrow();
        var sources = new LinkedHashMap<String, Set<String>>();
        var roles = status.path("refs");
        if (roles.isArray()) {
            for (var role : roles) {
                sources.put(role.path("name").asText(), linkUrls(role.path("links")));
            }
        } else {
            var links = status.path("links");
            sources.put(links.path(0).path("text").asText(), linkUrls(links));
        }
        return sources;
    }

    private static Set<String> linkUrls(JsonNode links) {
        return StreamSupport.stream(links.spliterator(), false).filter(link -> link.has("url"))
                .map(link -> link.path("url").asText()).collect(java.util.stream.Collectors.toSet());
    }

    private static void assertDesktopStatusSources(Viewable owner, String field,
                                                    Map<String, Set<String>> sources, RenderContext context) {
        var card = new Card(owner, null, context, false);
        if (card.expandCollectionsOnPath(FieldPath.of(field, "status"))) card.refresh();
        assertDesktopStatusRows(card, FieldPath.of(field, "status"), sources);
    }

    private static void assertDesktopStatusRows(Component view, FieldPath path, Map<String, Set<String>> sources) {
        for (var entry : sources.entrySet()) {
            assertTrue(components(view).filter(TextRow.class::isInstance).map(TextRow.class::cast)
                    .anyMatch(row -> row.represents(path)
                            && row.matchesRenderedText(List.of(entry.getKey()), false)
                            && Set.copyOf(row.linkedUrls()).equals(entry.getValue())), entry::toString);
        }
    }

    private static Stream<Component> components(Component component) {
        return component instanceof Container container
                ? Stream.concat(Stream.of(component), java.util.Arrays.stream(container.getComponents())
                        .flatMap(WikipediaBuildLinksTest::components))
                : Stream.of(component);
    }

    @Test void infoboxLinksUseThePublishedPopulationWithoutOpeningItsSnapshot() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var countries = countryModel(List.of("Q28", "Q212"));
        var store = new GeneratedProjectModelStore();
        store.save(countries, storage.modelFile(countries.name()));

        var bound = countries.findSelection("All countries");
        var rivers = countryLinksProject(bound);
        DomainReference.resolve(rivers, name -> countries);
        rivers.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var reference = new DomainReference("Countries", "Country");
        var danube = entity("Q1653", "Danube", "River");
        danube.put("countries", WikidataDynamicObject.domainReference("Q28", "Hungary", reference));
        retainCountriesRow(danube);
        var tysa = entity("Q131572", "Tisza", "River");
        tysa.put("countries", WikidataDynamicObject.domainReference("Q403", "Serbia", reference));
        retainCountriesRow(tysa);
        ProjectSave.plan(new ProjectSave.Input(rivers,
                new ProjectSave.Run(List.of(danube, tysa), List.of(), null, rivers), null, List.of()), storage).write();

        var titleRequests = new AtomicInteger();
        var context = noReview().with(WikimediaEntityLookup.class, new WikimediaEntityLookup(uri -> {
            titleRequests.incrementAndGet();
            assertTrue(uri.getQuery().contains("titles=Hungary|Ukraine|Serbia"), uri::toString);
            return """
                    {"query":{"pages":[
                        {"title":"Hungary","pageprops":{"wikibase_item":"Q28"}},
                        {"title":"Ukraine","pageprops":{"wikibase_item":"Q212"}},
                        {"title":"Serbia","pageprops":{"wikibase_item":"Q403"}}
                    ]}}
                    """;
        }));
        var savedModel = store.load(storage.modelFile(rivers.name()));
        var report = ProjectBuild.run(savedModel, storage, context, null);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report::toString);
        assertEquals(1, titleRequests.get(), "one title batch covers both river records");
        assertFalse(storage.snapshotFile(countries.name()).exists());
        var snapshot = storage.snapshotFile(rivers.name());
        var reopened = ProjectLoad.read(snapshot);
        assertEquals(List.of("Q1653", "Q131572"),
                reopened.memberRoots().stream().map(Viewable::getIdentifier).toList());
        for (var river : reopened.memberRoots()) {
            var links = ((List<?>) river.get("countries")).stream().map(Viewable.class::cast).toList();
            assertEquals(List.of("Q28", "Q212"), links.stream().map(Viewable::getIdentifier).toList());
            assertTrue(links.stream().allMatch(link -> DomainReference.targetOf(link).orElseThrow().equals(reference)));
        }
        assertFalse(ManualCuration.fileForSnapshot(snapshot).exists());
    }

    @Test void missingAndEmptyPublicationsStopBeforeAnyBuildStepStarts() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var store = new GeneratedProjectModelStore();
        var countries = countryModel(List.of());
        var selection = countries.findSelection("All countries");
        var rivers = countryLinksProject(selection);
        DomainReference.resolve(rivers, name -> countries);
        rivers.buildOperations(List.of(
                new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var danube = entity("Q1653", "Danube", "River");
        ProjectSave.plan(new ProjectSave.Input(rivers,
                new ProjectSave.Run(List.of(danube), List.of(), null, rivers), null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(rivers.name()).toPath();
        byte[] before = Files.readAllBytes(snapshot);
        for (boolean published : List.of(false, true)) {
            if (published) store.save(countries, storage.modelFile(countries.name()));
            var saved = store.load(storage.modelFile(rivers.name()));
            assertEquals(ProjectBuild.State.INCOMPLETE, ProjectBuild.plan(saved, storage).getFirst().state());

            var report = ProjectBuild.run(saved, storage, new QueryContext(), null, new ProjectBuild.Observer() {
                @Override public void started(String projectName, ProjectBuild.Step step, String progress) {
                    throw new AssertionError("A Build step started without the required population: " + progress);
                }
            });
            assertEquals(ProjectBuild.State.INCOMPLETE, report.outcome());
            assertEquals(List.of(ProjectBuild.Action.STOPPED, ProjectBuild.Action.NOT_REACHED),
                    report.steps().stream().map(ProjectBuild.Done::action).toList());
            String detail = report.steps().getFirst().detail();
            assertTrue(detail.contains("River.countries") && detail.contains("All countries")
                    && detail.contains("Countries") && detail.contains(published ? "empty" : "missing"), detail);
            assertArrayEquals(before, Files.readAllBytes(snapshot));
        }
    }

    private static GeneratedProjectModel countryModel(List<String> qids) {
        var countries = new GeneratedProjectModel();
        countries.name("Countries");
        countries.rootClass(countries.getOrCreateClass("Country"));
        var publication = new PopulationSelection("All countries");
        publication.className("Country");
        publication.publishInstances(true);
        publication.instanceQids(qids);
        countries.addSelection(publication);
        return countries;
    }

    private static GeneratedProjectModel countryLinksProject(Selection selection) {
        var rivers = new GeneratedProjectModel();
        rivers.name("Rivers");
        var river = rivers.getOrCreateClass("River");
        rivers.rootClass(river);
        var field = river.addField("countries", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName("Countries:Country");
        field.linkPopulationBound(new LinkPopulationBound(selection.declarationId(), selection.name()));
        FieldSourceBindings.put(field, new SourceBinding(SourceBindingTarget.fieldValue(
                river.className(), field.name(), SourceBindingSlot.CANDIDATE_EVIDENCE),
                new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaDatasourceProvider.INFOBOX_ROW_LINKS,
                        Map.of("property", "Rendered.Countries", "applyDuringBuild", "true"))));
        return rivers;
    }

    private static void retainCountriesRow(WikidataDynamicObject river) {
        var row = new WikipediaFragment("Hungary, Ukraine, Serbia", List.of(
                new WikipediaArticle.ArticleLink("Hungary", "Hungary", 0, 7),
                new WikipediaArticle.ArticleLink("Ukraine", "Ukraine", 9, 16),
                new WikipediaArticle.ArticleLink("Serbia", "Serbia", 18, 24)), List.of());
        river.infoboxEvidence(InfoboxParameters.fromEnglishWikipediaStructured(
                "Infobox river", Map.of(), Map.of("Countries", row), river.getDisplayName(), "123"), true, true);
    }

    @Test void buildAddsOnlyLoadedCompatibleNewMembersAndKeepsExistingValues() throws Exception {
        var fixture = fixture(false);
        var logs = new ArrayList<String>();
        var context = new QueryContext().with(WikipediaBuildLinks.Review.class, conflict -> {
            throw new AssertionError("No review is needed: " + conflict);
        });
        var report = ProjectBuild.run(fixture.model(), fixture.storage(), context, logs::add);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome());
        assertEquals(List.of("Q169040", "Q29409", "Q170569"), savedMembers(fixture));
        assertTrue(logs.stream().anyMatch(line -> line.contains("added 1")
                && line.contains("1 links with no eligible target")), logs.toString());
        assertEquals(ProjectBuild.Action.RAN,
                ProjectBuild.run(fixture.model(), fixture.storage(), context, null)
                        .steps().getLast().action(), "the save step runs on every build");
    }

    @Test void buildConflictStopsWithoutChangingSnapshotAndAnExplicitChoiceResumesTheBuild()
            throws Exception {
        var fixture = fixture(true);
        var snapshot = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        var before = Files.readString(snapshot);
        var stopped = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, stopped.outcome());
        assertTrue(stopped.steps().getLast().detail().contains("Q170569"));
        assertEquals(before, Files.readString(snapshot));
        var asked = new AtomicInteger();
        var context = new QueryContext().with(WikipediaBuildLinks.Review.class, conflict -> {
            asked.incrementAndGet();
            assertEquals("Atum", conflict.link());
            assertEquals(2, conflict.choices().size());
            return conflict.choices().getFirst().typeName().equals("DeityRole") ? 0 : 1;
        });
        var completed = ProjectBuild.run(fixture.model(), fixture.storage(), context, null);
        assertEquals(ProjectBuild.State.CURRENT, completed.outcome());
        assertEquals(1, asked.get());
        assertEquals(List.of("Q169040", "Q29409", "Q170569"), savedMembers(fixture));
        assertEquals("DeityRole", members(fixture).getLast().typeName());
        var decisions = curation(fixture).infoboxLinkDecisions();
        assertEquals(1, decisions.size());
        var decision = decisions.getFirst();
        assertEquals(InfoboxLinkDecision.Action.USE_TARGET, decision.action());
        assertEquals(new InfoboxLinkDecision.Instance(
                fixture.model().findClass("DeityRole").declarationId(), "Q170569"), decision.target());
        assertTrue(completed.files().contains(curation(fixture).file().getPath()));
        assertTrue(curation(fixture).corrections().isEmpty(), "a choice is not a field correction");
        assertEquals(ProjectBuild.Action.RAN,
                ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null)
                        .steps().getLast().action());
        assertEquals(List.of("DeityRole:Q170569", "EgyptianDeity:Q169040", "EgyptianDeity:Q29409"),
                members(fixture).stream().map(member -> member.typeName() + ":" + member.getIdentifier())
                        .sorted().toList());

        // Start again from the original members to prove Build applies the saved decision.
        Files.writeString(snapshot, before);
        changeUnrelatedCuration(fixture);
        var replay = ProjectBuild.run(fixture.model(), fixture.storage(), noReview(), null);
        assertEquals(ProjectBuild.State.CURRENT, replay.outcome(), replay::toString);
        assertEquals(ProjectBuild.Action.RAN, replay.steps().getFirst().action());
        assertEquals(ProjectBuild.Action.RAN, replay.steps().getLast().action());
        assertEquals("DeityRole", members(fixture).getLast().typeName(),
                "the saved choice keeps the selected representation");
        assertEquals(decisions, curation(fixture).infoboxLinkDecisions());
    }

    @Test void skippingAnAmbiguousInfoboxLinkIsRememberedAndNotAFieldEdit() throws Exception {
        var fixture = fixture(true);
        // Open a curation editor before Build; its later unrelated save must keep Build's choice.
        var alreadyOpen = curation(fixture);
        var reviewed = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(WikipediaBuildLinks.Review.class, conflict -> WikipediaBuildLinks.Review.SKIP), null);
        assertEquals(ProjectBuild.State.CURRENT, reviewed.outcome(), reviewed::toString);
        assertEquals(List.of("Q169040", "Q29409"), savedMembers(fixture));
        var decision = curation(fixture).infoboxLinkDecisions().getFirst();
        assertEquals(InfoboxLinkDecision.Action.SKIP_LINK, decision.action());
        assertFalse(curation(fixture).corrections().stream().anyMatch(c -> c.field().equals("members")));

        alreadyOpen.put("Q111", "comment", "unrelated correction");
        alreadyOpen.save();
        var replay = ProjectBuild.run(fixture.model(), fixture.storage(), noReview(), null);
        assertEquals(ProjectBuild.State.CURRENT, replay.outcome(), replay::toString);
        assertEquals(ProjectBuild.Action.RAN, replay.steps().getLast().action());
        assertEquals(List.of("Q169040", "Q29409"), savedMembers(fixture));
        assertEquals(List.of(decision), curation(fixture).infoboxLinkDecisions());
    }

    @Test void changingTheRetainedRowStopsAnUnattendedBuildWithoutReplacingTheLastGoodSnapshot()
            throws Exception {
        var fixture = fixture(true);
        var reviewed = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(WikipediaBuildLinks.Review.class, conflict -> WikipediaBuildLinks.Review.SKIP), null);
        assertEquals(ProjectBuild.State.CURRENT, reviewed.outcome());
        var path = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        var pool = new domain.runtime.WikidataDynamicObjectJsonStore().loadAll(path.toFile());
        var owner = pool.stream().filter(value -> value.qid().equals("Q233458")).findFirst().orElseThrow();
        var row = owner.infoboxParameters().renderedFragment(InfoboxParameters.Key.parse("Rendered.Members"));
        // Same owner, row key, link target, set of choices and revision; it is the changed
        // retained row that must invalidate the decision.
        retainRow(owner, new WikipediaFragment(row.text() + " (revised)", row.links(), row.media()));
        saveInput(fixture, pool);
        var before = Files.readAllBytes(path);
        var decisions = curation(fixture).infoboxLinkDecisions();

        var stopped = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, stopped.outcome(), stopped::toString);
        assertEquals(ProjectBuild.Action.STOPPED, stopped.steps().getLast().action());
        assertTrue(stopped.steps().getLast().detail().contains("Atum"));
        assertArrayEquals(before, Files.readAllBytes(path));
        assertEquals(decisions, curation(fixture).infoboxLinkDecisions());
        assertFalse(stopped.files().contains(curation(fixture).file().getPath()));

        var renewed = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(WikipediaBuildLinks.Review.class, conflict -> 0), null);
        assertEquals(ProjectBuild.State.CURRENT, renewed.outcome(), renewed::toString);
        var replacement = curation(fixture).infoboxLinkDecisions().getFirst();
        assertEquals(1, curation(fixture).infoboxLinkDecisions().size());
        assertEquals(InfoboxLinkDecision.Action.USE_TARGET, replacement.action());
        assertFalse(decisions.getFirst().evidence().equals(replacement.evidence()));
    }

    @Test void stoppingAtTheNextConflictKeepsTheEarlierExplicitSkip() throws Exception {
        var fixture = fixture(true);
        var pool = new ArrayList<>(new domain.runtime.WikidataDynamicObjectJsonStore().loadAll(
                fixture.storage().snapshotFile(fixture.model().name())));
        var ogdoad = entity("Q265177", "Ogdoad", "DeityGroup");
        retainRow(ogdoad, new WikipediaFragment("Atum",
                List.of(new WikipediaArticle.ArticleLink("Atum", "Atum", 0, 4)), List.of()));
        pool.add(ogdoad);
        saveInput(fixture, pool);
        var snapshot = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        var before = Files.readAllBytes(snapshot);

        var first = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(WikipediaBuildLinks.Review.class, conflict -> conflict.owner().startsWith("Ennead")
                        ? WikipediaBuildLinks.Review.SKIP : WikipediaBuildLinks.Review.STOP), null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, first.outcome(), first::toString);
        assertArrayEquals(before, Files.readAllBytes(snapshot));
        var decisions = curation(fixture).infoboxLinkDecisions();
        assertEquals(1, decisions.size());
        assertEquals("Q233458", decisions.getFirst().site().owner().id());
        assertTrue(first.files().contains(curation(fixture).file().getPath()));

        var next = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, next.outcome(), next::toString);
        assertTrue(next.steps().getLast().detail().contains("Ogdoad"),
                "the unattended build must get past the already reviewed Ennead link");
        assertEquals(decisions, curation(fixture).infoboxLinkDecisions());
        assertArrayEquals(before, Files.readAllBytes(snapshot));
    }

    @Test void aReviewDoesNotOverwriteCurationSavedWhileTheQuestionWasOpen() throws Exception {
        var fixture = fixture(true);
        var path = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        var before = Files.readAllBytes(path);
        var context = new QueryContext().with(WikipediaBuildLinks.Review.class, conflict -> {
            changeUnrelatedCuration(fixture);
            return WikipediaBuildLinks.Review.SKIP;
        });
        assertThrows(domain.persistence.ProjectSaveGuard.Conflict.class,
                () -> ProjectBuild.run(fixture.model(), fixture.storage(), context, null));
        assertArrayEquals(before, Files.readAllBytes(path));
        assertTrue(curation(fixture).infoboxLinkDecisions().isEmpty());
        assertEquals("unrelated correction", curation(fixture).corrections().getFirst().value());
    }

    private static QueryContext noReview() {
        return new QueryContext().with(WikipediaBuildLinks.Review.class, conflict -> {
            throw new AssertionError("The saved choice should be reused: " + conflict);
        });
    }

    private static ManualCuration curation(Fixture fixture) {
        return ManualCuration.forSnapshot(fixture.storage().snapshotFile(fixture.model().name()));
    }

    private static void changeUnrelatedCuration(Fixture fixture) throws Exception {
        var curation = curation(fixture);
        curation.put("Q111", "comment", "unrelated correction");
        curation.save();
    }

    private static void saveInput(Fixture fixture, List<WikidataDynamicObject> pool) throws Exception {
        var model = fixture.model();
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model.copy()), null, List.of()),
                fixture.storage()).write();
    }

    @Test void aSavedReplacementThatExcludesTheLinkRequiresReviewRatherThanReplacingMembers()
            throws Exception {
        var fixture = fixture(false);
        var snapshot = fixture.storage().snapshotFile(fixture.model().name());
        var curation = ManualCuration.forSnapshot(snapshot);
        curation.put("DeityGroup", "Q233458", "members", List.of(
                        Map.of("type", "EgyptianDeity", "id", "Q169040")),
                Correction.MANUAL, Correction.REFERENCE_COLLECTION, CorrectionPolicy.REPLACE, null);
        curation.save();
        var report = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, report.outcome());
        assertTrue(report.steps().getLast().detail().contains("saved replacement"));
        assertEquals(List.of("Q169040", "Q29409"), savedMembers(fixture));
    }

    @Test void onlyTheNamedOwnersListIsReplacedFromTheCurrentRow() throws Exception {
        var fixture = fixture(false, true, false);
        var report = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome());
        assertEquals(List.of("Q170569", "Q169040"), savedMembers(fixture));
        assertEquals(List.of("Q29409", "Q170569", "Q169040"),
                members(fixture, "Q265177").stream().map(Viewable::getIdentifier).toList(),
                "the other owner still keeps its existing links and adds from the row");
    }

    @Test void anIncompleteAuthoritativeRowDoesNotReplaceTheSavedSnapshot() throws Exception {
        var fixture = fixture(false, true, true);
        var path = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        String before = Files.readString(path);
        var report = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.INCOMPLETE, report.outcome());
        String detail = report.steps().getLast().detail();
        assertTrue(detail.contains("Ennead") && detail.contains("Mars"), detail);
        assertEquals(before, Files.readString(path));
    }

    @Test void buildUsesOnlyTheConfiguredSentencesLinksAndRetainsTheArticle() throws Exception {
        var fixture = sentenceFixture(false);
        var reads = new AtomicInteger();
        var context = articleContext(reads, TRIAD_HTML).with(WikipediaBuildLinks.Review.class,
                conflict -> { throw new AssertionError("No review is needed: " + conflict); });
        var report = ProjectBuild.run(fixture.model(), fixture.storage(), context, null);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report::toString);
        assertEquals(List.of("Q58373", "Q29409", "Q190521"),
                members(fixture, "Q2984900").stream().map(Viewable::getIdentifier).toList());
        assertNull(savedOwner(fixture, "Q2984900").get("members"), "Build leaves the class field alone");
        assertEquals("1353673520", savedOwner(fixture, "Q2984900").wikipediaArticle().document().revision());
        assertTrue(members(fixture, "Q1518117").isEmpty(), "keep an untargeted group with no members");
        assertEquals(1, reads.get());
        assertEquals(ProjectBuild.Action.RAN,
                ProjectBuild.run(fixture.model(), fixture.storage(), context, null)
                        .steps().getLast().action());
        assertEquals(1, reads.get(), "the recipe reads the retained article on the next build");
    }

    @Test void aBuildOnSavedInstancesUsesTheirRetainedArticle() throws Exception {
        var fixture = sentenceFixture(false);
        var pool = new domain.runtime.WikidataDynamicObjectJsonStore().loadAll(
                fixture.storage().snapshotFile(fixture.model().name()));
        var thebanTriad = pool.stream().filter(value -> value.qid().equals("Q2984900"))
                .findFirst().orElseThrow();
        WikipediaArticleAcquisition.retain(List.of(thebanTriad), articleContext(new AtomicInteger(), TRIAD_HTML));
        ProjectSave.plan(new ProjectSave.Input(fixture.model(),
                new ProjectSave.Run(pool, List.of(), null, fixture.model().copy()),
                null, List.of()), fixture.storage()).write();

        var report = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(wikipedia.WikipediaArticleClient.Fetcher.class, uri -> {
                    throw new AssertionError("Use the saved revision, not a new parse: " + uri);
                }), null);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report::toString);
        assertEquals(ProjectBuild.Action.RAN, report.steps().getFirst().action());
        assertEquals(List.of("Q58373", "Q29409", "Q190521"),
                members(fixture, "Q2984900").stream().map(Viewable::getIdentifier).toList());
    }

    @Test void aMissingSentenceKeepsTheEmptyGroupAndAReadFailureIsNotAnEmptyAnswer() throws Exception {
        var fixture = sentenceFixture(false);
        var snapshot = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        String before = Files.readString(snapshot);
        var failed = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(wikipedia.WikipediaArticleClient.Fetcher.class, uri -> {
                    throw new java.io.IOException("provider failed");
                }), null);
        assertEquals(ProjectBuild.State.INCOMPLETE, failed.outcome());
        assertEquals(before, Files.readString(snapshot));

        List<String> log = new ArrayList<>();
        var empty = ProjectBuild.run(fixture.model(), fixture.storage(),
                articleContext(new AtomicInteger(), "<h2>The triad</h2><p>No explicit list here.</p>"), log::add);
        assertEquals(ProjectBuild.State.CURRENT, empty.outcome());
        assertTrue(members(fixture, "Q2984900").isEmpty());
        assertTrue(log.stream().anyMatch(line -> line.contains("kept the existing group and members")));
        assertTrue(savedOwner(fixture, "Q2984900").wikipediaArticleAnswered());
    }

    @Test void ambiguousSentenceMembersStopBeforeSavingUntilAnExplicitDecision() throws Exception {
        var fixture = sentenceFixture(true);
        var snapshot = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        String before = Files.readString(snapshot);
        var context = articleContext(new AtomicInteger(), TRIAD_HTML);
        var stopped = ProjectBuild.run(fixture.model(), fixture.storage(), context, null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, stopped.outcome());
        assertEquals(before, Files.readString(snapshot));
        assertTrue(stopped.steps().getLast().detail().contains("Amun"));
        var reviewed = ProjectBuild.run(fixture.model(), fixture.storage(),
                context.with(WikipediaBuildLinks.Review.class, conflict -> {
                    assertEquals(2, conflict.choices().size());
                    assertTrue(conflict.article().endsWith("/1353673520"), conflict.article());
                    return WikipediaBuildLinks.Review.SKIP;
                }), null);
        assertEquals(ProjectBuild.State.CURRENT, reviewed.outcome());
        assertEquals(List.of("Q29409", "Q190521"),
                members(fixture, "Q2984900").stream().map(Viewable::getIdentifier).toList());
    }

    // A second sentence in the same paragraph and another section can link to other loaded records.
    private static final String TRIAD_HTML = """
            <h2>Unrelated</h2><p>The group consisted of <a href="/wiki/Atum">Atum</a>.</p>
            <h2>The triad</h2><p>The group consisted of <a href="/wiki/Amun">Amun</a>,
            his consort <a href="/wiki/Mut">Mut</a> and their son <a href="/wiki/Khonsu">Khonsu</a>.
            They also appear next to <a href="/wiki/Atum">Atum</a>.</p>
            """;

    private static QueryContext articleContext(AtomicInteger reads, String html) {
        return new QueryContext().with(wikipedia.WikipediaArticleClient.Fetcher.class, uri -> {
            assertTrue(uri.toString().contains("Theban"), "only the configured owner is fetched: " + uri);
            reads.incrementAndGet();
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                    "parse", Map.of("title", "Theban Triad", "revid", 1353673520, "text", html)));
        });
    }

    private Fixture sentenceFixture(boolean ambiguous) throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Theban Triad test");
        var group = model.getOrCreateClass("DeityGroup");
        group.seedQids().addAll(List.of("Q2984900", "Q1518117"));
        model.rootClass(group);
        var member = model.getOrCreateClass("DeityGroupMember");
        for (String type : List.of("EgyptianDeity", "DeityRole")) {
            model.getOrCreateClass(type).baseClassName(member.className());
        }
        var field = group.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName(member.className());
        model.putGroupTemplate(new domain.config.GroupTemplate(group.className() + " groups", group, "", field.name(), ""));
        FieldSourceBindings.put(field, new SourceBinding(SourceBindingTarget.fieldValue(
                group.className(), field.name(), SourceBindingSlot.CANDIDATE_EVIDENCE),
                new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaDatasourceProvider.ARTICLE_SENTENCE_LINKS,
                        Map.of(WikipediaDatasourceProvider.SENTENCE_OWNER_QID, "Q2984900",
                                WikipediaDatasourceProvider.TABLE_SECTION, "The triad",
                                WikipediaDatasourceProvider.SENTENCE_PREFIX, "The group consisted of"))));
        var pool = new ArrayList<>(List.of(entity("Q2984900", "Theban Triad", "DeityGroup"),
                entity("Q1518117", "Hemsut", "DeityGroup"), entity("Q58373", "Amun", "EgyptianDeity"),
                entity("Q29409", "Mut", "EgyptianDeity"), entity("Q190521", "Khonsu", "EgyptianDeity"),
                entity("Q170569", "Atum", "EgyptianDeity")));
        if (ambiguous) pool.add(entity("Q58373", "Amun", "DeityRole"));
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model.copy()), null, List.of()), storage).write();
        return new Fixture(model, storage);
    }

    private record Fixture(GeneratedProjectModel model, DomainStorage storage) { }

    private Fixture fixture(boolean ambiguous) throws Exception {
        return fixture(ambiguous, false, true);
    }

    private Fixture fixture(boolean ambiguous, boolean authoritative, boolean unresolved)
            throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Egyptian Gods test");
        var group = model.getOrCreateClass("DeityGroup");
        group.seedQids().add("Q233458");
        model.rootClass(group);
        var member = model.getOrCreateClass("DeityGroupMember");
        var deity = model.getOrCreateClass("EgyptianDeity");
        deity.baseClassName(member.className());
        model.getOrCreateClass("DeityRole").baseClassName(member.className());
        model.getOrCreateClass("Planet");
        var field = group.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName(member.className());
        var parameters = new java.util.LinkedHashMap<String, String>();
        parameters.put("property", "Rendered.Members");
        parameters.put(WikipediaDatasourceProvider.APPLY_INFOBOX_LINKS_DURING_BUILD, "true");
        if (authoritative) {
            parameters.put(WikipediaDatasourceProvider.AUTHORITATIVE_INFOBOX_OWNER_QID, "Q233458");
        }
        FieldSourceBindings.put(field, new SourceBinding(SourceBindingTarget.fieldValue(
                group.className(), field.name(), SourceBindingSlot.CANDIDATE_EVIDENCE),
                new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaDatasourceProvider.INFOBOX_ROW_LINKS,
                        parameters)));
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var ennead = entity("Q233458", "Ennead", "DeityGroup");
        var nephthys = entity("Q169040", "Nephthys", "EgyptianDeity");
        var mut = entity("Q29409", "Mut", "EgyptianDeity");
        var atum = entity("Q170569", "Atum", "EgyptianDeity");
        var mars = entity("Q111", "Mars", "Planet");
        ennead.put("members", List.of(nephthys, mut));
        var links = new ArrayList<>(List.of(
                new WikipediaArticle.ArticleLink("Atum", "Atum", 0, 4),
                new WikipediaArticle.ArticleLink("Nephthys", "Nephthys", 6, 14)));
        if (unresolved) links.add(new WikipediaArticle.ArticleLink("Mars", "Mars", 16, 20));
        var row = new WikipediaFragment(unresolved ? "Atum, Nephthys, Mars" : "Atum, Nephthys",
                links, List.of());
        retainRow(ennead, row);
        var pool = new ArrayList<>(List.of(ennead, nephthys, mut, atum, mars));
        if (authoritative) {
            var other = entity("Q265177", "Ogdoad", "DeityGroup");
            other.put("members", List.of(mut));
            retainRow(other, row);
            pool.add(other);
        }
        if (ambiguous) pool.add(entity("Q170569", "Atum", "DeityRole"));
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model.copy()), null, List.of()), storage).write();
        return new Fixture(model, storage);
    }

    private static void retainRow(WikidataDynamicObject owner, WikipediaFragment row) {
        owner.infoboxEvidence(InfoboxParameters.fromEnglishWikipediaStructured("", Map.of(),
                Map.of("Members", row), owner.getDisplayName(), "42"), true, true);
    }

    private static List<String> savedMembers(Fixture fixture) throws Exception {
        return members(fixture).stream().map(Viewable::getIdentifier).toList();
    }

    private static List<Viewable> members(Fixture fixture) throws Exception {
        return members(fixture, "Q233458");
    }

    private static List<Viewable> members(Fixture fixture, String qid) throws Exception {
        if (!fixture.model().groupTemplates().isEmpty()) {
            var storage = fixture.storage();
            String project = fixture.model().name();
            var domain = DomainCatalog.openProject(storage.snapshotFile(project), storage.modelFile(project), storage);
            return ConfiguredGroups.membershipTarget(domain, "DeityGroup", qid, "members").directMembers();
        }
        var value = savedOwner(fixture, qid).get("members");
        return value == null ? List.of()
                : ((Collection<?>) value).stream().map(Viewable.class::cast).toList();
    }

    private static WikidataDynamicObject savedOwner(Fixture fixture, String qid) throws Exception {
        var saved = ProjectLoad.read(fixture.storage().snapshotFile(fixture.model().name()));
        return saved.memberRoots().stream().filter(v -> v.qid().equals(qid)).findFirst().orElseThrow();
    }

    private static WikidataDynamicObject entity(String qid, String name, String type) {
        var value = new WikidataDynamicObject(qid, name);
        value.type(type);
        value.enwikiTitle(name);
        return value;
    }
}
