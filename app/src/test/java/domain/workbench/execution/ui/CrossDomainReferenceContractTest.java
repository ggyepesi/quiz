package domain.workbench.execution.ui;

import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.DomainModel;
import domain.build.DomainSave;
import domain.build.ProjectBuild;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.config.BuildOperation;
import domain.config.ClassSourceBindings;
import domain.config.ConfigurationReferenceInventory;
import domain.config.DomainReference;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.schema.FieldType;
import domain.provenance.CitedText;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.TemplateGroupSnapshot.InstanceRef;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import domain.workbench.unified.ui.UnifiedWorkbenchPanel;
import objectview.field.TypedMapEntries;
import objectview.Viewable;
import objectview.demo.MultiView;
import objectview.field.FieldPath;
import objectview.field.FieldProperties;
import objectview.field.FieldSet;
import objectview.render.Card;
import objectview.render.ReferenceRow;
import objectview.render.RenderContext;
import objectview.render.TextRow;
import objectview.viewconfig.ViewConfig;
import objectview.virtual.VirtualizedCardList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import quiz.web.ViewableHttpServer;
import quiz.web.ViewableJson;
import quiz.web.ViewableStore;
import quiz.web.sources.DomainModelSource;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.FakeWikidataApiClient;
import wikidata.api.WikidataApiClient;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;

import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Builds both reciprocal domains offline and follows the saved links from their actual cards. */
class CrossDomainReferenceContractTest {
    @TempDir Path root;

    @Test void savedCitizenshipsOpenCountryCardsAndKeepHistoricalNamesWithoutCards() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var existing = savedProjectStorage();
        for (String name : List.of("Person", "Painting")) {
            var file = storage.modelFile(name).toPath();
            Files.createDirectories(file.getParent());
            Files.copy(existing.modelFile(name).toPath(), file);
        }
        var modelStore = new GeneratedProjectModelStore();
        var countrySource = modelStore.load(existing.modelFile("Countries"));
        var countries = new GeneratedProjectModel();
        countries.name("Countries");
        countries.rootClass().className("Country");
        countries.rootClass().declarationId(countrySource.findClass("Country").declarationId());
        countries.rootClass().addField("isoCode", FieldType.STRING, FieldCardinality.SINGLE);
        modelStore.save(countries, storage.modelFile("Countries"));
        var italy = new WikidataDynamicObject("Q38", "Italy");
        italy.type("Country");
        italy.put("isoCode", "IT");
        var snapshots = new WikidataDynamicObjectJsonStore();
        snapshots.saveWithFieldGraph(List.of(italy), storage.snapshotFile("Countries"), countries);

        var paintingFile = storage.modelFile("Painting");
        var painting = modelStore.load(paintingFile);
        var declared = painting.findClass("Painter").effectiveFields(painting).stream()
                .filter(field -> field.name().equals("citizenship")).findFirst().orElseThrow();
        assertEquals("P27", declared.mapping().propertyPid());
        assertEquals("Countries:Country", declared.entityClassName());
        assertNull(declared.linkPopulationBound(), "A filter would discard citizenships without cards");
        var sculptor = new WikidataDynamicObject("Q1122412", "Giannino Castiglioni");
        sculptor.type("Painter");
        sculptor.put("citizenship", List.of(new WikidataDynamicObject("Q172579", "Kingdom of Italy"),
                new WikidataDynamicObject("Q38", "Italy")));
        var snapshot = storage.snapshotFile("Painting");
        snapshots.saveWithFieldGraph(List.of(sculptor), snapshot, painting);
        var domain = DomainCatalog.runBacked(storage).stream()
                .filter(entry -> entry.name().equals("Painting")).findFirst().orElseThrow().opener().open();
        var card = domain.instancesOf("Painter").getFirst();
        var citizenships = assertInstanceOf(List.class, FieldSet.of(card).read("citizenship"));
        assertEquals(2, citizenships.size());
        assertAddress(assertInstanceOf(Viewable.class, citizenships.getLast()), "Countries:Country", "Q38");
        assertWorkbenchClick(domain, card, "citizenship", "Countries", "Italy", "isoCode", "IT");
        assertWorkbenchMissing(domain, card, "citizenship", "Kingdom of Italy", true);

        var store = new ViewableStore();
        DomainModelSource.register(store, "Painting", domain);
        DomainModelSource.register(store, "Countries", DomainCatalog.open(
                storage.snapshotFile("Countries"), storage.modelFile("Countries"), storage));
        var server = new ViewableHttpServer(store);
        server.start(0);
        try (HttpClient http = HttpClient.newHttpClient()) {
            var person = response(http, server, "/api/viewable/Painting:Painter/Q1122412");
            var refs = cardField(person, "citizenship").path("refs");
            assertEquals("Kingdom of Italy", refs.get(0).path("name").asText());
            assertEquals("Q172579", refs.get(0).path("id").asText());
            var destination = follow(http, server, refs.get(1));
            assertEquals("Countries:Country", destination.path("type").asText());
            assertEquals("Q38", destination.path("id").asText());
        } finally {
            server.stop();
        }
    }

    @Test void theCountriesAndLanguagesModelsDeclareReciprocalSavedReferences() throws Exception {
        var storage = savedProjectStorage();
        var store = new GeneratedProjectModelStore();
        var countries = store.load(storage.modelFile("Countries"));
        var languages = store.load(storage.modelFile("Languages"));

        var countryClass = countries.findClass("Country");
        assertTrue(countryClass.fields().stream().noneMatch(field -> field.name().equals("officialLanguage")));
        var languagesField = countryClass.fields().stream()
                .filter(field -> field.name().equals("languages")).findFirst().orElseThrow();
        assertEquals("LanguageDetails", languagesField.entityClassName());
        assertEquals("Languages:Language", languagesField.mapKeyClassName());
        assertEquals(FieldCardinality.MAP, languagesField.cardinality());
        assertEquals(FieldProductionKind.STATEMENT_SUBJECT_MAP, languagesField.mapping().productionKind());
        var maps = domain.config.StatementMapFields.resolve(countries, countries.findClass("LanguageDetails"));
        assertTrue(maps.localObjectMap().isEmpty());
        assertEquals("Languages:Language", maps.subject().keyClassName());
        assertEquals(List.of("roles"), countries.findClass("LanguageDetails").fields().stream()
                .map(domain.config.GeneratedFieldModel::name).toList());
        assertTrue(countries.findClass(languagesField.mapKeyClassName()).isReferenced());
        assertNull(countries.findClass("Language"), "Countries no longer declares a second Language class");

        var country = languages.findClass("Language").fields().stream()
                .filter(field -> field.name().equals("languageOfCountries")).findFirst().orElseThrow();
        assertEquals("Countries:LanguageDetails", country.entityClassName());
        assertEquals("Countries:Country", country.mapKeyClassName());
        assertEquals(FieldCardinality.MAP, country.cardinality());
        assertEquals(FieldProductionKind.STATEMENT_OBJECT_MAP, country.mapping().productionKind());
        assertTrue(languages.findClass(country.entityClassName()).isReferenced());

        var status = countries.findClass("CurrencyDetails").fields().getFirst();
        assertEquals(FieldCardinality.COLLECTION, status.cardinality());
        assertEquals(FieldType.STRING, status.type());
        assertEquals("P5102", status.mapping().qualifierPid());
        assertTrue(status.mapping().qualifierItemLabel());
        var previousStatusModel = countries.copy();
        var previousStatus = previousStatusModel.findClass("CurrencyDetails").fields().getFirst();
        previousStatus.mapping().qualifierItemLabel(false);
        previousStatus.type(FieldType.ENTITY);
        previousStatus.unclassedEntity(true);
        assertEquals(DomainSave.signature(previousStatusModel), DomainSave.signature(countries),
                "The saved qualifier items can supply text without a new Build");

        for (var model : List.of(countries, languages)) {
            var use = model.groupedMapUses().getFirst();
            assertNotNull(use.input(model));
            assertTrue(ConfigurationReferenceInventory.of(model).referencesToField(use.input(model)).stream()
                    .anyMatch(reference -> reference.relation() == ConfigurationReferenceInventory.Relation.GROUPED_MAP_INPUT));
            var before = model.copy();
            before.groupedMapUses().forEach(before::removeGroupedMapUse);
            before.groupedMapTemplates().forEach(before::removeGroupedMapTemplate);
            String signature = DomainSave.signature(before);
            assertFalse(signature.isBlank());
            assertEquals(signature, DomainSave.signature(model), "Derived maps use the same saved Build data");
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "cross.domain.saved", matches = "true")
    void realSavedProjectsOpenJapanAndJapaneseInUnifiedWorkbench() throws Exception {
        var projects = DomainCatalog.runBacked(savedProjectStorage());
        var countries = projects.stream().filter(entry -> entry.name().equals("Countries"))
                .findFirst().orElseThrow().opener().open();
        var languages = projects.stream().filter(entry -> entry.name().equals("Languages"))
                .findFirst().orElseThrow().opener().open();
        var japan = countries.instancesOf("Country").stream()
                .filter(value -> value.getIdentifier().equals("Q17")).findFirst().orElseThrow();
        var japanese = languages.instancesOf("Language").stream()
                .filter(value -> value.getIdentifier().equals("Q5287")).findFirst().orElseThrow();

        assertAddress(relationship(japan, "languages", "Q5287").getKey(), "Languages:Language", "Q5287");
        var japaneseBacklinks = assertInstanceOf(Viewable.class, japanese.fields().read("languageOfCountries"));
        assertAddress(relationship(japaneseBacklinks, "countries", "Q17").getKey(), "Countries:Country", "Q17");
        assertWorkbenchClick(countries, japan, "languages." + TypedMapEntries.KEY, "Languages", "Japanese", "iso6391", List.of("ja"));
        assertWorkbenchClick(languages, japanese, "languageOfCountries.countries." + TypedMapEntries.KEY,
                "Countries", "Japan", "isoCode", "JP");
    }

    @Test void groupedCurrencyBacklinksUseTheSavedForwardMapInsteadOfAStaleReverse() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModelStore().load(savedProjectStorage().modelFile("Countries"));
        var france = new WikidataDynamicObject("Q142", "France");
        france.type("Country");
        var germany = new WikidataDynamicObject("Q183", "Germany");
        germany.type("Country");
        var euro = new WikidataDynamicObject("Q4916", "Euro");
        euro.type("Currency");
        var details = new WikidataDynamicObject("france-euro", "France uses the euro");
        details.type("CurrencyDetails");
        details.put("status", List.of("de jure"));
        france.put("currencies", Map.of(euro, details));
        euro.put("currencyOfCountries", Map.of(germany, details));
        var template = model.groupedMapTemplates().getFirst();
        var group = model.findGroupTemplate(template.groupTemplateId());
        var countryClass = model.findClass("Country").declarationId();
        var nodes = template.outputs().stream().flatMap(output -> output.groups().stream().map(id ->
                new TemplateGroupSnapshot.Node(id, null, null, output.field(),
                        output.field().equals("countries") ? List.of(
                                new InstanceRef(countryClass, "Q142"), new InstanceRef(countryClass, "Q183")) : List.of(),
                        List.of(), List.of(), List.of()))).toList();
        var groups = new TemplateGroupSnapshot(group.id(), group.name(), group.sourceClassId(), countryClass,
                "", group.membersField(), "", "", false, nodes);
        var save = new ProjectSave.Run(List.of(france, germany, euro, details), List.of(), null, model,
                DomainSave.signature(model), List.of(groups));
        ProjectSave.plan(new ProjectSave.Input(model, save, null, List.of()), storage).write();
        var file = storage.snapshotFile(model.name());
        byte[] before = Files.readAllBytes(file.toPath());
        var reopened = DomainCatalog.open(file, storage.modelFile(model.name()), storage);
        var currency = reopened.instancesOf("Currency").getFirst();
        var maps = assertInstanceOf(Viewable.class, currency.fields().read("currencyOfCountries"));
        var countries = assertInstanceOf(Map.class, maps.fields().read("countries"));
        assertEquals(1, countries.size());
        var entry = relationship(maps, "countries", "Q142");
        assertSame(relationship((Viewable) entry.getKey(), "currencies", "Q4916").getValue(), entry.getValue());
        assertEquals(List.of("de jure"), entry.getValue().get("status"));
        assertNull(currency.fields().read("countriesByPoliticalStatus"));
        assertArrayEquals(before, Files.readAllBytes(file.toPath()));
    }

    @Test
    @EnabledIfSystemProperty(named = "cross.domain.saved", matches = "true")
    void savedAfghanistanOpensThePamirGroupAndItsWakhiMemberOnTheWeb() throws Exception {
        var storage = savedProjectStorage();
        var countries = DomainCatalog.open(storage.snapshotFile("Countries"), storage.modelFile("Countries"), storage);
        var languages = DomainCatalog.open(storage.snapshotFile("Languages"), storage.modelFile("Languages"), storage);
        var store = new ViewableStore();
        DomainModelSource.register(store, "Countries", countries);
        DomainModelSource.register(store, "Languages", languages);
        var server = new ViewableHttpServer(store);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            var afghanistan = response(http, server, "/api/viewable/Countries:Country/Q889");
            var pamirLink = mapEntry(afghanistan, "languages", "Q1772864").path("key");
            assertEquals("Languages:Language", pamirLink.path("type").asText());
            var location = follow(http, server, pamirLink);
            assertEquals("Languages:Language", location.path("type").asText());

            var groups = response(http, server, "/api/groups?type=Languages%3ALanguage");
            var group = groups.findParents("fullName").stream()
                    .filter(node -> "Q1772864".equals(node.path("ref").path("id").asText()))
                    .findFirst().orElseThrow();
            assertEquals(group.path("fullName").asText(), location.path("group").asText());
            var members = response(http, server, "/api/viewables?type=Languages%3ALanguage&group="
                    + URLEncoder.encode(location.path("group").asText(), StandardCharsets.UTF_8));
            assertEquals(group.path("count").asInt(), members.size());
            var wakhi = members.findParents("id").stream()
                    .filter(node -> "Q34208".equals(node.path("id").asText()))
                    .findFirst().orElseThrow();
            assertEquals("Wakhi", follow(http, server, wakhi).path("name").asText());
        } finally {
            server.stop();
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "cross.domain.saved", matches = "true")
    void savedUsDollarAndEnglishOpenWithThreeTypedCountryMaps() throws Exception {
        var storage = savedProjectStorage();
        var countries = DomainCatalog.open(storage.snapshotFile("Countries"), storage.modelFile("Countries"), storage);
        var languages = DomainCatalog.open(storage.snapshotFile("Languages"), storage.modelFile("Languages"), storage);
        var dollar = countries.instancesOf("Currency").stream().filter(card -> card.getIdentifier().equals("Q4917"))
                .findFirst().orElseThrow();
        var english = languages.instancesOf("Language").stream().filter(card -> card.getIdentifier().equals("Q1860"))
                .findFirst().orElseThrow();
        var dollarMaps = assertGroupedMap(countries, dollar, "currencyOfCountries", "CurrencyDetails",
                countries.instancesOf("Country"), "currencies");
        var englishMaps = assertGroupedMap(languages, english, "languageOfCountries", "Countries:LanguageDetails",
                countries.instancesOf("Country"), "languages");

        var zimbabwe = relationship(dollarMaps, "countries", "Q954").getValue();
        assertEquals(List.of("de facto"), zimbabwe.get("status"));
        var zimbabweCard = countries.instancesOf("Country").stream().filter(card -> card.getIdentifier().equals("Q954"))
                .findFirst().orElseThrow();
        Map<?, ?> forward = assertInstanceOf(Map.class, zimbabweCard.fields().read("currencies"));
        assertEquals(Set.of("Q4917", "Q125352135", "Q181907"), forward.keySet().stream()
                .map(key -> assertInstanceOf(Viewable.class, key).getIdentifier()).collect(Collectors.toSet()));
        for (var entry : forward.entrySet()) {
            String key = assertInstanceOf(Viewable.class, entry.getKey()).getIdentifier();
            boolean gold = "Q125352135".equals(key);
            var details = assertInstanceOf(WikidataDynamicObject.class, entry.getValue());
            String label = gold ? "de jure" : "de facto";
            String item = gold ? "Q132555" : "Q712144";
            assertEquals(List.of(label), details.get("status"));
            var evidence = details.citedText("status").stream().filter(source -> label.equals(source.value()))
                    .map(CitedText::url).collect(Collectors.toSet());
            assertTrue(evidence.contains("https://www.wikidata.org/wiki/" + item), evidence::toString);
            assertTrue(evidence.contains("https://en.wikipedia.org/wiki/Special:PermanentLink/1391440342"),
                    evidence::toString);
            if ("Q4917".equals(key)) {
                assertSame(details, zimbabwe);
            }
        }
        assertTrue(!zimbabwe.populationSources().isEmpty() || !zimbabwe.wikidataStatementSources().isEmpty());
        var niue = relationship(englishMaps, "ambiguousStates", "Q34020").getValue();
        assertTrue(((List<?>) niue.get("roles")).containsAll(List.of("Official", "Spoken")));
        assertFalse(niue.wikidataStatementSources().isEmpty());

        var store = new ViewableStore();
        var domains = new LinkedHashMap<String, List<String>>();
        domains.put("Countries", DomainModelSource.register(store, "Countries", countries));
        domains.put("Languages", DomainModelSource.register(store, "Languages", languages));
        var server = new ViewableHttpServer(store).domains(domains);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            var usd = groupedMapCard(response(http, server, "/api/viewable/Countries:Currency/Q4917"), "currencyOfCountries");
            var eng = groupedMapCard(response(http, server, "/api/viewable/Languages:Language/Q1860"), "languageOfCountries");
            assertGroupedCount(usd, dollarMaps, "countries");
            assertGroupedCount(usd, dollarMaps, "territories");
            assertGroupedCount(eng, englishMaps, "countries");
            assertGroupedCount(eng, englishMaps, "territories");
            assertGroupedCount(eng, englishMaps, "ambiguousStates");
            var usdDetails = mapEntry(usd, "countries", "Q954").path("details");
            assertTrue(usdDetails.toString().contains("de facto"), usdDetails::toPrettyString);
            assertTrue(usdDetails.toString().contains("wikipedia.org"), usdDetails::toPrettyString);
            var niueEntry = mapEntry(eng, "ambiguousStates", "Q34020");
            assertTrue(niueEntry.path("details").toString().contains("Official"), niueEntry::toPrettyString);
            assertTrue(niueEntry.path("details").toString().contains("Spoken"), niueEntry::toPrettyString);
            assertEquals("Q34020", follow(http, server, niueEntry.path("key")).path("id").asText());
            for (var map : List.of(usd, eng)) {
                var puertoRico = mapEntry(map, "territories", "Q1183");
                assertEquals("Q1183", follow(http, server, puertoRico.path("key")).path("id").asText());
            }
        } finally {
            server.stop();
        }
    }

    private static Viewable assertGroupedMap(DomainModel domain, Viewable card, String grouping, String detailsType,
            List<? extends Viewable> countries, String forwardField) throws Exception {
        assertNull(card.fields().read("countriesByPoliticalStatus"));
        assertEquals(1, card.fields().fields().stream().filter(field -> grouping.equals(field.name())).count());
        assertEquals(grouping, domain.fieldSchema(card.typeName()).field(grouping).label());
        var maps = assertInstanceOf(Viewable.class, card.fields().read(grouping));
        var sources = countries.stream().collect(Collectors.toMap(Viewable::getIdentifier, country -> country));
        var linked = new java.util.HashSet<String>();
        for (String section : List.of("countries", "territories", "ambiguousStates")) {
            var field = domain.fieldSchema(maps.typeName()).field(section);
            assertEquals(section, field.label());
            assertEquals(detailsType, field.targetType());
            assertEquals(detailsType.startsWith("Countries:") ? "Countries:Country" : "Country", field.mapKeyType());
            var values = assertInstanceOf(Map.class, maps.fields().read(section));
            values.forEach((key, details) -> {
                String id = ((Viewable) key).getIdentifier();
                assertTrue(linked.add(id), "Each backlink belongs to one map");
                var country = sources.get(id);
                var original = relationship(country, forwardField, card.getIdentifier());
                var record = assertInstanceOf(WikidataDynamicObject.class, details);
                if (forwardField.equals("currencies")) {
                    assertSame(country, key);
                    assertSame(original.getValue(), record);
                } else {
                    assertAddress(assertInstanceOf(Viewable.class, key), "Countries:Country", id);
                    assertEquals(original.getValue().get("roles"), record.get("roles"));
                    assertEquals(original.getValue().wikidataStatementSources(), record.wikidataStatementSources());
                }
            });
        }
        var expected = countries.stream().filter(country -> containsLanguage(
                        assertMapOrEmpty(country.fields().read(forwardField)), card.getIdentifier()))
                .map(Viewable::getIdentifier).collect(Collectors.toSet());
        assertEquals(expected, linked, "The three maps cover every saved country relationship");
        assertNotNull(relationship(maps, "countries", "Q30"));
        assertNotNull(relationship(maps, "territories", "Q1183"));
        SwingUtilities.invokeAndWait(() -> {
            var context = new RenderContext(List.of(card));
            context.setSchemas(domain::fieldSchema);
            var rendered = new Card(card, null, context, false);
            for (String section : List.of("countries", "territories")) {
                var path = grouping + "." + section;
                if (rendered.expandCollectionsOnPath(FieldPath.parse(path))) rendered.refresh();
                String link = section.equals("countries") ? "United States" : "Puerto Rico";
                assertNotNull(find(rendered, ReferenceRow.class, path + "." + TypedMapEntries.KEY,
                        row -> row.matchesRenderedText(List.of(link), true)), link + " should remain clickable");
            }
        });
        return maps;
    }

    private static Map<?, ?> assertMapOrEmpty(Object value) {
        return value == null ? Map.of() : assertInstanceOf(Map.class, value);
    }

    private static JsonNode groupedMapCard(JsonNode card, String backlink) {
        for (var field : card.path("fields")) {
            assertNotEquals("countriesByPoliticalStatus", field.path("name").asText());
        }
        for (var field : card.path("fields")) {
            if (backlink.equals(field.path("name").asText())) {
                assertEquals(backlink, field.path("heading").asText(backlink));
                return field.path("nodes").path(0);
            }
        }
        throw new AssertionError(card.toPrettyString());
    }

    private static void assertGroupedCount(JsonNode card, Viewable grouped, String fieldName) {
        for (var field : card.path("fields")) {
            if (fieldName.equals(field.path("name").asText())) {
                assertEquals(fieldName, field.path("heading").asText(fieldName));
                assertEquals(((Map<?, ?>) grouped.fields().read(fieldName)).size(), field.path("size").asInt());
                return;
            }
        }
        throw new AssertionError(card.toPrettyString());
    }

    @Test
    @EnabledIfSystemProperty(named = "cross.domain.saved", matches = "true")
    void savedAlbaniaCapitalOpensTheTiranaSettlementCard() throws Exception {
        var storage = savedProjectStorage();
        var model = new GeneratedProjectModelStore().load(storage.modelFile("Countries"));
        var domain = DomainCatalog.runBacked(storage).stream()
                .filter(entry -> entry.name().equals("Countries")).findFirst().orElseThrow().opener().open();
        var albania = domain.instancesOf("Country").stream()
                .filter(value -> value.getIdentifier().equals("Q222")).findFirst().orElseThrow();
        var tirana = domain.instancesOf("Settlement").stream()
                .filter(value -> value.getIdentifier().equals("Q19689")).findFirst().orElseThrow();
        assertSame(tirana, relationship(albania, "capitals", "Q19689").getKey());
        assertSame(albania, relationship(tirana, "capitalOfCountries", "Q222").getKey());
        SwingUtilities.invokeAndWait(() -> {
            var viewer = new QueryObjectResultPanel();
            viewer.hiddenClassSections(Set.of("Settlement"));
            ProjectInstancesPresentation.showSaved(viewer, model, domain, List.of());
            any(viewer, MultiView.class).sectionsPerTab(1);
            assertFalse(viewer.displayedObjectsByType().containsKey("Settlement"));
            var context = viewer.activeRenderContext();
            assertTrue(context.focusTopLevel(albania));
            var card = findCard(viewer, albania);
            assertNotNull(card);
            var path = "capitals." + TypedMapEntries.KEY;
            if (card.expandCollectionsOnPath(FieldPath.parse(path))) card.refresh();
            click(find(card, ReferenceRow.class, path, row -> row.matchesRenderedText(List.of("Tirana"), true)));
            assertTrue(viewer.displayedObjectsByType().containsKey("Settlement"));
            var settlementCard = findCard(viewer, tirana);
            assertNotNull(settlementCard);
            var instanceTabs = find(viewer, JTabbedPane.class, "objectview.sections.tabs");
            assertNotNull(instanceTabs);
            assertTrue(SwingUtilities.isDescendingFrom(settlementCard, instanceTabs.getSelectedComponent()),
                    "Following Tirana selects the tab containing Settlement");
            assertFalse(SwingUtilities.isDescendingFrom(card, instanceTabs.getSelectedComponent()),
                    "The Albania card is on a different tab");
            assertTrue(context.back());
            assertTrue(SwingUtilities.isDescendingFrom(card, instanceTabs.getSelectedComponent()),
                    "Back selects the tab containing Albania");

            var settlements = (VirtualizedCardList) settlementCard.getParent();
            var floating = new JPanel();
            var placeholder = new JPanel();
            settlements.openCardWindow(tirana, settlementCard, "Tirana", (owner, content, title, returned) -> {
                floating.add(content);
                return new VirtualizedCardList.CardWindow(placeholder, returned);
            });
            try {
                var countryCard = findCard(viewer, albania);
                assertNotNull(countryCard);
                var border = settlementCard.getBorder();
                click(find(countryCard, ReferenceRow.class, path,
                        row -> row.matchesRenderedText(List.of("Tirana"), true)));
                assertNotSame(border, settlementCard.getBorder(), "Navigation should highlight the detached card");
                assertSame(floating, settlementCard.getParent());
                assertTrue(context.back());
            } finally {
                settlements.closeCardWindows();
            }
        });
    }

    private static Map.Entry<Viewable, WikidataDynamicObject> relationship(Viewable owner, String field,
                                                                         String identifier) {
        var entries = assertInstanceOf(Map.class, FieldSet.of(owner).read(field));
        return relationship(entries, field, identifier);
    }

    private static Map.Entry<Viewable, WikidataDynamicObject> relationship(Map<?, ?> entries, String field,
                                                                         String identifier) {
        for (var entry : entries.entrySet()) {
            if (entry.getKey() instanceof Viewable key && identifier.equals(key.getIdentifier())) {
                return Map.entry(key, assertInstanceOf(WikidataDynamicObject.class, entry.getValue()));
            }
        }
        throw new AssertionError(field + " is missing " + identifier);
    }

    @Test void countryLanguageRelationshipsKeepTheirRolesEvenWhenTheLanguageCardIsUnavailable() throws Exception {
        checkSavedLanguageRoles(false);
    }

    @Test void aConditionalOnlyLanguageWithNoMatchingRoleIsOmittedFromBothSavedDirections() throws Exception {
        checkSavedLanguageRoles(true);
    }

    private void checkSavedLanguageRoles(boolean conditionalOnly) throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var store = new GeneratedProjectModelStore();
        var shippedCountries = store.load(savedProjectStorage().modelFile("Countries"));
        var shippedLanguages = store.load(savedProjectStorage().modelFile("Languages"));
        var countries = project("Countries", "Country", "Q30", "officialLanguage", "Languages:Language", "P37", "P297");
        var languages = project("Languages", "Language", "Q1860", "countries", "Countries:Country", "P17", "P218");
        languages.rootClass().seedQids().clear();
        var knownLanguages = List.of("Q1860", "Q1321", "Q150");
        languages.rootClass().membership(domain.config.EntityBound.explicit(knownLanguages));
        countries.rootClass().fields().removeIf(field -> field.name().equals("officialLanguage"));
        shippedCountries.rootClass().fields().stream()
                .filter(field -> field.name().equals("languages"))
                .map(domain.config.GeneratedFieldModel::copy).forEach(countries.rootClass().fields()::add);
        var details = shippedCountries.findClass("LanguageDetails").copy();
        if (conditionalOnly) {
            var statementSource = details.statementSource();
            statementSource.propertyRoles().removeIf(role ->
                    role.propertyPid().equals(statementSource.propertyPid()) && role.condition() == null);
        }
        countries.addClass(details);
        languages.rootClass().fields().removeIf(field -> field.name().equals("countries"));
        DomainReference.resolve(countries, ignored -> languages);
        store.save(countries, storage.modelFile("Countries"));
        store.save(languages, storage.modelFile("Languages"));

        var api = new FakeWikidataApiClient()
                .entity("Q30", "United States", Map.of("P297", List.of("US")))
                .entity("Q1860", "English", Map.of("P218", List.of("en")))
                .entity("Q1321", "Spanish", Map.of("P218", List.of("es")))
                .entity("Q150", "French", Map.of("P218", List.of("fr")))
                .entity("Q13310", "Navajo")
                .statement("Q30", "P37", "Q30$official", "Q1860", Map.of("P518", List.of("Q770220")))
                .statement("Q30", "P37", "Q30$without-regional-role", "Q150", Map.of())
                .statement("Q30", "P2936", "Q30$spoken-en", "Q1860", Map.of())
                .statement("Q30", "P2936", "Q30$spoken-es", "Q1321", Map.of())
                .statement("Q30", "P2936", "Q30$spoken-navajo", "Q13310", Map.of());
        byte[] savedLanguages;
        try (var source = new wikidata.FakeWikidataSparqlClient() {
            @Override public List<WikidataBinding> query(String sparql) {
                assertFalse(sparql.contains(":P17"), "Languages may not query a competing country list");
                return (sparql.contains("wd:Q30") ? List.of("Q30") : knownLanguages).stream()
                        .map(id -> new WikidataBinding(Map.of("value", entityUri(id))))
                        .toList();
            }
        }) {
            var context = WikidataAccess.of(source, api).with(Datasource.DBPEDIA, source).bind();
            buildFixture(store, storage, context, "Languages");
            savedLanguages = Files.readAllBytes(storage.snapshotFile("Languages").toPath());
            shippedLanguages.rootClass().fields().stream().filter(field -> field.name().equals("languageOfCountries"))
                    .map(domain.config.GeneratedFieldModel::copy).forEach(languages.rootClass().fields()::add);
            DomainReference.resolve(languages, ignored -> countries);
            store.save(languages, storage.modelFile("Languages"));
            buildFixture(store, storage, context, "Countries");
        }
        assertArrayEquals(savedLanguages, Files.readAllBytes(storage.snapshotFile("Languages").toPath()));
        assertTrue(ProjectLoad.read(storage.snapshotFile("Languages")).objects().stream()
                .noneMatch(record -> record.get("languageOfCountries") != null), "only Countries saves the relationships");
        var savedCountry = ProjectLoad.read(storage.snapshotFile("Countries")).objects().stream()
                .filter(record -> record.qid().equals("Q30")).findFirst().orElseThrow();
        Map<?, ?> savedLanguageMap = assertInstanceOf(Map.class, savedCountry.get("languages"));
        var englishRoles = conditionalOnly ? Set.of("Spoken", "Regional language")
                : Set.of("Official", "Spoken", "Regional language");
        var savedEnglish = relationship(savedLanguageMap, "languages", "Q1860").getValue();
        assertEquals(englishRoles, Set.copyOf((List<?>) savedEnglish.get("roles")));
        if (conditionalOnly) {
            assertFalse(containsLanguage(savedLanguageMap, "Q150"));
            assertTrue(savedCountry.wikidataStatementSources().stream()
                    .anyMatch(statement -> "Q30$without-regional-role".equals(statement.statement())),
                    "the source claim remains evidence on the country");
        } else {
            assertEquals(List.of("Official"),
                    relationship(savedLanguageMap, "languages", "Q150").getValue().get("roles"));
        }
        var projects = DomainCatalog.runBacked(storage);
        var countriesView = projects.stream()
                .filter(entry -> entry.name().equals("Countries")).findFirst().orElseThrow().opener().open();
        var languagesView = projects.stream()
                .filter(entry -> entry.name().equals("Languages")).findFirst().orElseThrow().opener().open();
        var country = countriesView.instancesOf("Country").getFirst();
        var english = languagesView.instancesOf("Language").stream().filter(card -> card.getIdentifier().equals("Q1860"))
                .findFirst().orElseThrow();
        var spanish = languagesView.instancesOf("Language").stream().filter(card -> card.getIdentifier().equals("Q1321"))
                .findFirst().orElseThrow();
        var french = languagesView.instancesOf("Language").stream().filter(card -> card.getIdentifier().equals("Q150"))
                .findFirst().orElseThrow();
        Map<?, ?> countryLanguages = assertInstanceOf(Map.class, FieldSet.of(country).read("languages"));
        assertEquals(conditionalOnly ? 3 : 4, countryLanguages.size());
        if (conditionalOnly) {
            assertFalse(containsLanguage(countryLanguages, "Q150"));
            assertNull(FieldSet.of(french).read("languageOfCountries"));
        } else {
            assertEquals(List.of("Official"),
                    FieldSet.of(relationship(french, "languageOfCountries", "Q30").getValue()).read("roles"));
        }
        var navajo = relationship(country, "languages", "Q13310");
        assertEquals(List.of("Spoken"), FieldSet.of(navajo.getValue()).read("roles"));
        assertAddress(navajo.getKey(), "Languages:Language", "Q13310");
        assertEquals("Navajo", navajo.getKey().getDisplayName());
        assertTrue(countriesView.instancesOf("Languages:Language").isEmpty());
        assertTrue(countriesView.memberRoots().stream().noneMatch(Viewable::navigationOnly));
        assertEquals(Set.copyOf(knownLanguages), languagesView.instancesOf("Language").stream()
                .map(Viewable::getIdentifier).collect(java.util.stream.Collectors.toSet()));
        var englishFromCountry = relationship(country, "languages", "Q1860");
        var countryFromEnglish = relationship(english, "languageOfCountries", "Q30");
        assertNull(((WikidataDynamicObject) english).get("languageOfCountries"), "reverse links are read-only view data");
        assertEquals(englishFromCountry.getValue().getIdentifier(), countryFromEnglish.getValue().getIdentifier());
        var evidence = englishFromCountry.getValue().wikidataStatementSources();
        assertEquals(2, evidence.size());
        assertEquals(evidence, countryFromEnglish.getValue().wikidataStatementSources());
        assertEquals(englishRoles, Set.copyOf((List<?>) countryFromEnglish.getValue().get("roles")));
        assertEquals(englishRoles,
                Set.copyOf((List<?>) FieldSet.of(englishFromCountry.getValue()).read("roles")));
        assertEquals(englishRoles,
                Set.copyOf((List<?>) FieldSet.of(countryFromEnglish.getValue()).read("roles")));
        assertTrue(evidence.stream().anyMatch(statement -> "P37".equals(statement.property())
                && statement.qualifiers().getOrDefault("P518", List.of()).contains("Q770220")));
        assertEquals(List.of("Spoken"), FieldSet.of(relationship(spanish, "languageOfCountries", "Q30").getValue())
                .read("roles"));
        assertAddress(englishFromCountry.getKey(), "Languages:Language", "Q1860");
        assertAddress(countryFromEnglish.getKey(), "Countries:Country", "Q30");
        assertWorkbenchMissing(countriesView, country, "languages." + TypedMapEntries.KEY, "Navajo", true);
        assertWorkbenchClick(countriesView, country, "languages." + TypedMapEntries.KEY, "Languages", "English",
                shown -> assertEquals("Q1860", shown.getIdentifier()));
        assertWorkbenchClick(languagesView, english, "languageOfCountries." + TypedMapEntries.KEY, "Countries", "United States",
                shown -> assertEquals("Q30", shown.getIdentifier()));
        assertWebLanguageMaps(countriesView, languagesView, englishRoles);
    }

    private static boolean containsLanguage(Map<?, ?> relationships, String id) {
        return relationships.keySet().stream().anyMatch(key ->
                key instanceof Viewable language && id.equals(language.getIdentifier()));
    }

    private static void buildFixture(GeneratedProjectModelStore store, DomainStorage storage,
                                     QueryContext context, String name) throws Exception {
        var log = new ArrayList<String>();
        var report = ProjectBuild.run(store.load(storage.modelFile(name)), storage, context, log::add);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome(), () -> report + "\n" + String.join("\n", log));
        assertTrue(storage.snapshotFile(name).isFile());
    }

    private static DomainStorage savedProjectStorage() {
        return DomainStorage.in(Path.of("../data/wikidata").toFile());
    }

    @Test void linksSurviveIndependentBuildsAndOpenTheSavedCardInBothClients() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        buildProjects(storage);
        var projects = DomainCatalog.runBacked(storage);
        var countries = projects.stream().filter(entry -> entry.name().equals("Countries"))
                .findFirst().orElseThrow().opener().open();
        var languages = projects.stream().filter(entry -> entry.name().equals("Languages"))
                .findFirst().orElseThrow().opener().open();
        assertEquals(List.of("Country"), countries.memberRoots().stream().map(Viewable::typeName).toList());
        assertEquals(List.of("Language"), languages.memberRoots().stream().map(Viewable::typeName).toList());

        var country = countries.instancesOf("Country").getFirst();
        var language = languages.instancesOf("Language").getFirst();
        assertLink(country, "officialLanguage", "Languages:Language", "Q1860");
        assertLink(language, "countries", "Countries:Country", "Q30");

        Path languageSnapshot = storage.snapshotFile("Languages").toPath();
        Path backup = root.resolve("languages-before-restoring.json");
        Files.move(languageSnapshot, backup);
        try {
            assertWorkbenchMissing(countries, country, "officialLanguage", "English", false);
        } finally {
            Files.move(backup, languageSnapshot);
        }
        // Reopening the view follows the same stored relationship after the target returns.
        assertWorkbenchClick(countries, country, "officialLanguage", "Languages", "English", "isoCode", "en");
        assertWorkbenchClick(languages, language, "countries", "Countries", "United States", "isoCode", "US");
        assertWebLinks(countries, languages);
        assertQuizClick(countries, country, "officialLanguage", "Languages", "English", "isoCode", "en");
    }

    private static void buildProjects(DomainStorage storage) throws Exception {
        var store = new GeneratedProjectModelStore();
        var countries = project("Countries", "Country", "Q30", "officialLanguage", "Languages:Language", "P37", "P297");
        var languages = project("Languages", "Language", "Q1860", "countries", "Countries:Country", "P17", "P218");
        store.save(countries, storage.modelFile("Countries"));
        store.save(languages, storage.modelFile("Languages"));

        Map<String, String> labels = Map.of("Q30", "United States", "Q1860", "English");
        Map<String, Map<String, String>> facts = Map.of(
                "Q30", Map.of("P37", "Q1860", "P297", "US"),
                "Q1860", Map.of("P17", "Q30", "P218", "en"));
        List<String> queries = new ArrayList<>();
        class OfflineApi extends WikidataApiClient {
            OfflineApi() { super("cross-domain-test"); }

            @Override public WikidataApiClient newRunClient() { return new OfflineApi(); }

            @Override protected JsonNode getEntitiesBatch(List<String> qids, boolean withClaims) {
                var response = ViewableJson.mapper().createObjectNode();
                var entities = response.putObject("entities");
                for (String id : qids) {
                    var entity = entities.putObject(id).put("id", id);
                    entity.putObject("labels").putObject("en").put("value", labels.get(id));
                    entity.putObject("aliases").putArray("en");
                    if (!withClaims) continue;
                    var claims = entity.putObject("claims");
                    facts.getOrDefault(id, Map.of()).forEach((pid, value) -> {
                        var statement = claims.putArray(pid).addObject().put("rank", "normal");
                        var snak = statement.putObject("mainsnak").put("snaktype", "value");
                        var data = snak.putObject("datavalue");
                        if (labels.containsKey(value)) {
                            data.put("type", "wikibase-entityid").putObject("value").put("id", value);
                        } else {
                            data.put("type", "string").put("value", value);
                        }
                    });
                }
                return response;
            }
        }
        try (var source = new WikidataSparqlClient("cross-domain-test") {
            @Override public List<WikidataBinding> query(String sparql) {
                queries.add(sparql);
                String id = sparql.contains("wd:Q30") ? "Q30" : "Q1860";
                var row = new LinkedHashMap<String, String>();
                row.put("value", entityUri(id));
                row.put("valueLabel", labels.get(id));
                facts.get(id).forEach((pid, value) -> {
                    if (!sparql.contains(":" + pid)) return;
                    String field = pid.equals("P37") ? "officialLanguage"
                            : pid.equals("P17") ? "countries" : "isoCode";
                    row.put(field, labels.containsKey(value) ? entityUri(value) : value);
                    if (labels.containsKey(value)) row.put(field + "Label", labels.get(value));
                });
                return List.of(new WikidataBinding(row));
            }
        }) {
            for (var authored : List.of(countries, languages)) {
                queries.clear();
                var model = store.load(storage.modelFile(authored.name()));
                var result = ProjectBuild.run(model, storage, WikidataAccess.of(source, new OfflineApi()).with(Datasource.DBPEDIA, source).bind(), null);
                assertEquals(ProjectBuild.State.CURRENT, result.outcome(),
                        () -> result + "\n" + String.join("\n", queries));
                String otherProperty = authored == countries ? "P218" : "P297";
                assertTrue(queries.stream().noneMatch(sql -> sql.contains(":" + otherProperty)));
            }
        }
    }

    private static String entityUri(String qid) {
        return "http://www.wikidata.org/entity/" + qid;
    }

    private static GeneratedProjectModel project(String name, String type, String qid,
            String field, String target, String relation, String codeProperty) {
        var model = new GeneratedProjectModel();
        model.name(name);
        model.projectKind(GeneratedProjectModel.ProjectKind.DOMAIN);
        model.rootClass().className(type);
        model.rootClass().seedQids().add(qid);
        ClassSourceBindings.declareRequiredNameSources(model.rootClass());
        var link = model.rootClass().addField(field, FieldType.ENTITY, FieldCardinality.COLLECTION);
        link.entityClassName(target);
        link.mapping().propertyPid(relation);
        link.mapping().productionKind(FieldProductionKind.INLINE_VALUE);
        model.rootClass().addField("isoCode", FieldType.STRING, FieldCardinality.SINGLE)
                .mapping().propertyPid(codeProperty);
        model.buildOperations(List.of(
                new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        return model;
    }

    private static void assertLink(Viewable owner, String field, String qualifiedType, String qid) {
        var value = FieldSet.of(owner).read(field);
        assertNotNull(value, field);
        if (value instanceof List<?> values) {
            assertEquals(1, values.size());
            value = values.getFirst();
        }
        assertAddress((Viewable) value, qualifiedType, qid);
    }

    private static void assertAddress(Viewable link, String qualifiedType, String qid) {
        assertEquals(DomainReference.of(qualifiedType), DomainReference.targetOf(link));
        assertEquals(qid, link.getIdentifier());
        assertFalse(link.directClassNames().contains(qualifiedType));
        assertNull(FieldSet.of(link).read("isoCode"));
    }

    /** A missing target is rendered as its saved name on the first paint. */
    private static void assertWorkbenchMissing(DomainModel domain, Viewable owner,
            String field, String label, boolean targetDomainLoaded)
            throws Exception {
        var workbench = new AtomicReference<UnifiedWorkbenchPanel>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                workbench.set(new UnifiedWorkbenchPanel(domain));
                workbench.get().onInstancesShown(event -> { });
                find(workbench.get(), JButton.class, "load.instances.show").doClick();
            });
            awaitLoaded(workbench.get());
            SwingUtilities.invokeAndWait(() -> {
                var viewer = workbench.get().instancesView();
                var tabs = SwingUtilities.getAncestorOfClass(JTabbedPane.class, viewer);
                assertEquals(targetDomainLoaded, tabs != null);
                var card = new Card(owner, ViewConfig.allWithMinorFields(owner.getClass()),
                        viewer.activeRenderContext(), true);
                if (card.expandCollectionsOnPath(FieldPath.parse(field))) card.refresh();
                assertNull(find(card, ReferenceRow.class, field,
                        row -> row.matchesRenderedText(List.of(label), true)));
                var text = find(card, TextRow.class, field,
                        row -> row.matchesRenderedText(List.of(label + " (not available)"), true));
                assertNotNull(text, label + " should appear as unavailable");
                assertTrue(text.linkedUrls().isEmpty());
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> workbench.get().close());
        }
    }

    private static void click(ReferenceRow row) {
        assertNotNull(row, "The relation renders as a clickable card reference");
        row.setSize(row.getPreferredSize());
        var path = (FieldPath) row.getClientProperty(FieldProperties.FIELD_PATH_PROPERTY);
        // A map key's name navigates while the disclosure next to it opens details.
        var point = new Point(path != null && TypedMapEntries.KEY.equals(path.leaf())
                ? 20 : Math.max(1, row.getWidth() - 3), row.getHeight() / 2);
        row.beginSelection(point);
        row.endSelection(point);
    }

    /** The linked domain opens in its own tab; following the link selects it and focuses
     *  the target card, and Back returns to the tab the link was followed from. */
    private static void assertWorkbenchClick(DomainModel domain, Viewable owner, String relation,
            String targetDomain, String expectedName, String field, Object expectedValue) throws Exception {
        assertWorkbenchClick(domain, owner, relation, targetDomain, expectedName,
                shown -> assertEquals(expectedValue, FieldSet.of(shown).read(field)));
    }

    private static void assertWorkbenchClick(DomainModel domain, Viewable owner, String relation,
            String targetDomain, String expectedName, Consumer<Viewable> assertTarget) throws Exception {
        var workbench = new AtomicReference<UnifiedWorkbenchPanel>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                workbench.set(new UnifiedWorkbenchPanel(domain));
                workbench.get().onInstancesShown(event -> { });
                find(workbench.get(), JButton.class, "load.instances.show").doClick();
            });
            awaitLoaded(workbench.get());
            SwingUtilities.invokeAndWait(() -> {
                var viewer = workbench.get().instancesView();
                var tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, viewer);
                assertNotNull(tabs, () -> targetDomain + " should appear beside " + owner.typeName()
                        + ". " + status(top(viewer)));
                assertEquals(2, tabs.getTabCount());
                assertEquals(targetDomain, tabs.getTitleAt(1));
                assertTrue(viewer.activeRenderContext().focusTopLevel(owner), "the origin has an instance card");
                var card = findCard(viewer, owner);
                assertNotNull(card, owner::getDisplayName);
                if (card.expandCollectionsOnPath(FieldPath.parse(relation))) card.refresh();
                click(find(card, ReferenceRow.class, relation,
                        row -> row.matchesRenderedText(List.of(expectedName), true)));

                var target = (QueryObjectResultPanel) tabs.getSelectedComponent();
                assertEquals(targetDomain, tabs.getTitleAt(tabs.getSelectedIndex()));
                var shown = target.displayedObjectsByType().values().stream().flatMap(List::stream)
                        .filter(value -> value.getDisplayName().equals(expectedName)).findFirst().orElseThrow();
                assertFalse(shown.navigationOnly(), "the target opens as a saved card");
                assertTarget.accept(shown);
                assertTrue(target.activeRenderContext().back(), "Back has the link's origin");
                assertSame(viewer, tabs.getSelectedComponent());
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> workbench.get().close());
        }
    }

    /** A quiz has no domain tabs: its card's link opens one inspection window holding the
     *  same tabs, selects the target domain and focuses the card. The first click starts
     *  loading, so it is followed once loading finishes rather than dropped. */
    private static void assertQuizClick(DomainModel domain, Viewable owner, String relation,
            String targetDomain, String expectedName, String field, Object expectedValue) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
        var links = LinkedInstancesWindow.forDomain("Countries", domain);
        assertNotNull(links, "a domain with links to another domain gets a link handler");
        var factory = new quiz.ui.QuizCardFactory(List.of(owner));
        factory.setReferenceOpener(links);
        try {
            SwingUtilities.invokeAndWait(() -> {
                var card = factory.create(owner, ViewConfig.allWithMinorFields(owner.getClass()),
                        quiz.ui.QuizCardRole.PROMPT);
                click(find(card, ReferenceRow.class, relation));
                assertNotNull(links.window(), "the link opens the inspection window");
                assertTrue(links.window().isVisible());
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            var shown = new AtomicReference<Viewable>();
            while (System.nanoTime() < deadline && shown.get() == null) {
                SwingUtilities.invokeAndWait(() -> {
                    var tabs = any(links.window().getContentPane(), JTabbedPane.class);
                    if (tabs == null || !targetDomain.equals(tabs.getTitleAt(tabs.getSelectedIndex()))) return;
                    var target = (QueryObjectResultPanel) tabs.getSelectedComponent();
                    target.displayedObjectsByType().values().stream().flatMap(List::stream)
                            .filter(value -> value.getDisplayName().equals(expectedName))
                            .findFirst().ifPresent(shown::set);
                });
                if (shown.get() == null) Thread.sleep(50);
            }
            assertNotNull(shown.get(), "the click made while loading selects " + targetDomain);
            assertEquals(expectedValue, FieldSet.of(shown.get()).read(field));
        } finally {
            SwingUtilities.invokeAndWait(() -> { if (links.window() != null) links.window().dispose(); });
        }
    }

    private static Card findCard(Component root, Viewable owner) {
        if (root instanceof Card card && card.renderedInstance() == owner) return card;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                var found = findCard(child, owner);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** Linked domains load off the Swing thread; wait until the view's status has cleared. */
    private static void awaitLoaded(UnifiedWorkbenchPanel workbench) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            var loading = new java.util.concurrent.atomic.AtomicBoolean(true);
            SwingUtilities.invokeAndWait(() -> loading.set(
                    isLoading(top(workbench.instancesView()))));
            if (!loading.get()) return;
            Thread.sleep(50);
        }
        throw new AssertionError("The linked domains did not finish loading");
    }

    private static Component top(Component component) {
        while (component.getParent() != null) component = component.getParent();
        return component;
    }

    private static String status(Component root) {
        if (root instanceof javax.swing.JLabel label && "linked.domains.status".equals(label.getName())) {
            return label.getText();
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                String found = status(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean isLoading(Component root) {
        if (root instanceof javax.swing.JLabel label && "linked.domains.status".equals(label.getName())
                && label.getText() != null && label.getText().startsWith("Loading")) return true;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) if (isLoading(child)) return true;
        }
        return false;
    }

    private static <T extends Component> T any(Component root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                var value = any(child, type);
                if (value != null) return value;
            }
        }
        return null;
    }

    private static <T extends Component> T find(Component root, Class<T> type, String name) {
        return find(root, type, name, component -> true);
    }

    private static <T extends Component> T find(Component root, Class<T> type, String name,
                                                Predicate<T> matches) {
        if (type.isInstance(root) && (name.equals(root.getName())
                || root instanceof TextRow row && row.represents(FieldPath.parse(name)))
                && matches.test(type.cast(root))) {
            return type.cast(root);
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                var value = find(child, type, name, matches);
                if (value != null) return value;
            }
        }
        return null;
    }

    private static void assertWebLinks(DomainModel countries, DomainModel languages) throws Exception {
        ViewableStore store = new ViewableStore();
        var domains = new LinkedHashMap<String, List<String>>();
        domains.put("Countries", DomainModelSource.register(store, "Countries", countries));
        domains.put("Languages", DomainModelSource.register(store, "Languages", languages));
        var server = new ViewableHttpServer(store).domains(domains);
        server.start(0);
        try (HttpClient http = HttpClient.newHttpClient()) {
            JsonNode country = response(http, server, "/api/viewable/Countries:Country/Q30");
            var languageLink = cardRef(country, "officialLanguage");
            assertEquals("Languages:Language", languageLink.path("type").asText());
            assertEquals("Q1860", languageLink.path("id").asText());
            JsonNode language = follow(http, server, languageLink);
            assertTrue(language.toString().contains("\"en\""), language::toPrettyString);
            var countryLink = cardRef(language, "countries");
            assertEquals("Countries:Country", countryLink.path("type").asText());
            assertEquals("Q30", countryLink.path("id").asText());
            assertEquals(country, follow(http, server, countryLink));

            var fixture = ViewableJson.mapper().createObjectNode();
            fixture.set("domains", response(http, server, "/api/domains"));
            fixture.set("list", response(http, server, "/api/viewables?type=Countries%3ACountry"));
            fixture.putObject("details").setAll(Map.of("Countries:Country/Q30", country,
                    "Languages:Language/Q1860", language));
            Path browserFixture = Path.of("../web/tests/fixtures/cross-domain-contract.json");
            if (Boolean.getBoolean("cross.domain.fixture.write")) {
                Files.writeString(browserFixture, fixture.toPrettyString() + "\n");
            }
            assertEquals(ViewableJson.mapper().readTree(browserFixture.toFile()), fixture);
        } finally {
            server.stop();
        }
    }

    private static void assertWebLanguageMaps(DomainModel countries, DomainModel languages,
                                              Set<String> englishRoles) throws Exception {
        var store = new ViewableStore();
        var domains = new LinkedHashMap<String, List<String>>();
        domains.put("Countries", DomainModelSource.register(store, "Countries", countries));
        domains.put("Languages", DomainModelSource.register(store, "Languages", languages));
        var server = new ViewableHttpServer(store).domains(domains);
        server.start(0);
        try (HttpClient http = HttpClient.newHttpClient()) {
            var country = response(http, server, "/api/viewable/Countries:Country/Q30");
            var navajo = mapEntry(country, "languages", "Q13310");
            assertEquals("Navajo", navajo.path("key").path("name").asText());
            assertTrue(navajo.path("details").toString().contains("Spoken"), navajo::toPrettyString);
            var forward = mapEntry(country, "languages", "Q1860");
            var englishKey = forward.path("key");
            assertEquals("Languages:Language", englishKey.path("type").asText());
            var english = follow(http, server, englishKey);
            var reverse = mapEntry(english, "languageOfCountries", "Q30");
            for (var role : englishRoles) {
                assertTrue(forward.path("details").toString().contains(role), forward::toPrettyString);
                assertTrue(reverse.path("details").toString().contains(role), reverse::toPrettyString);
            }
            var countryKey = reverse.path("key");
            assertEquals("Countries:Country", countryKey.path("type").asText());
            assertEquals(country, follow(http, server, countryKey));
        } finally {
            server.stop();
        }
    }

    private static JsonNode mapEntry(JsonNode card, String fieldName, String key) {
        for (var field : card.path("fields")) {
            if (!fieldName.equals(field.path("name").asText())) continue;
            for (var entry : field.path("entries")) {
                if (key.equals(entry.path("key").path("id").asText())) return entry;
            }
        }
        throw new AssertionError(card.toPrettyString());
    }

    private static JsonNode cardRef(JsonNode card, String name) {
        return cardField(card, name).path("ref");
    }

    private static JsonNode cardField(JsonNode card, String name) {
        for (JsonNode field : card.path("fields")) {
            if (field.path("name").asText().equals(name)) return field;
        }
        throw new AssertionError(card.toPrettyString());
    }

    private static JsonNode follow(HttpClient client, ViewableHttpServer server, JsonNode link) throws Exception {
        return response(client, server, "/api/viewable/"
                + URLEncoder.encode(link.path("type").asText(), StandardCharsets.UTF_8)
                + "/" + link.path("id").asText());
    }

    private static JsonNode response(HttpClient client, ViewableHttpServer server, String path) throws Exception {
        URI uri = URI.create("http://127.0.0.1:" + server.port() + path);
        var reply = client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, reply.statusCode(), reply.body());
        return ViewableJson.mapper().readTree(reply.body());
    }
}
