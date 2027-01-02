package domain.config;

import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.DomainModel;
import domain.build.CompiledPipelineRun;
import domain.build.DomainSave;
import domain.build.PipelineRequest;
import domain.build.PopulationSourceExecution;
import domain.build.ProjectBuild;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.compile.transform.Canonicalization;
import domain.compile.transform.ModelInverts;
import domain.compile.transform.ProductCompiler;
import domain.compile.transform.EntityFieldTypeConstraints;
import domain.compile.transform.FieldValueRestrictions;
import domain.compile.transform.ModelStatementReifications;
import domain.compile.transform.ReferencedClassMembers;
import domain.compile.transform.ReferentFieldLoad;
import domain.compile.transform.StatementTransforms;
import domain.compile.transform.StatementMapValues;
import domain.compile.ProjectModelCompiler;
import domain.compile.rule.RuleTreeCompiler;
import domain.config.FieldSourceMapping.StartingSubject;
import domain.curation.CorrectionPolicy;
import domain.curation.CuratedInstance;
import domain.curation.ManualCuration;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.Datasources;
import domain.datasource.SourceRef;
import domain.datasource.naturalearth.NaturalEarthDatasourceProvider;
import domain.datasource.wikipedia.WikipediaTablePopulationOperation;
import domain.datasource.schema.FieldType;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.runtime.RuleTreeExtractor;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.TemplateGroupSnapshot.InstanceRef;
import domain.provenance.CitedText;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.runtime.WikidataObjectRegistry;
import domain.transform.app.DomainCatalog;
import domain.transform.app.ConfiguredGroups;
import domain.transform.GroupSource;
import objectview.field.TypedMapEntries;
import objectview.Viewable;
import objectview.field.FieldAccess;
import objectview.field.FieldPath;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import objectview.group.ViewableGroup;
import objectview.media.MediaValue;
import objectview.media.MediaValueData;
import objectview.plan.TypeShape;
import objectview.render.Card;
import objectview.render.ReferenceRow;
import objectview.render.RenderContext;
import objectview.render.TextRow;
import objectview.view.SearchableView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quiz.QuizInputs;
import quiz.web.ViewableJson;
import quiz.web.ViewableHttpServer;
import quiz.web.ViewableStore;
import quiz.web.sources.DomainModelSource;
import wikidata.FakeWikidataSparqlClient;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.FakeWikidataApiClient;
import wikidata.explore.query.logical.StepGenerationLog;
import work.LogKind;
import work.LogNode;
import work.QueryContext;
import work.WorkflowRecorder;

import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The configured Countries project replaces the hand-built States domain and its bundled
 * flags and shapes (#605). The Country population comes from Wikipedia's ISO tables
 * and selected entries in its continent tables.
 */
class CountriesModelTest {
    private static final File MODEL = new File("../data/wikidata/countries/countries.model.json");

    @Test void highestPeakUsesWikidataAndLinksToTheGeographyClass() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var country = model.findClass("Country");
        var highest = country.fields().stream().filter(field -> field.name().equals("highestPeak"))
                .findFirst().orElseThrow();
        assertEquals("Geography:Peak", highest.entityClassName());
        assertTrue(model.findClass(highest.entityClassName()).isReferenced());
        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(model, domain.datasource.Datasources.standard());
        var recipe = plan.fieldValues("Country", "highestPeak").steps().getFirst().recipe();
        assertEquals("P610", recipe.parameter("property"));
    }

    @Test void theShippedModelGeneratesInstancesAndBuildsFlagColorGroupsBeforeSaving(@TempDir File directory) throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var validation = GeneratedProjectModelValidator.validate(model);
        assertTrue(validation.valid(), validation.format());
        assertFalse(CompiledPipelineRun.compile(PipelineRequest.generateDomain(model)).blocked());
        assertEquals(List.of("Generate project", "Publish population All countries",
                        "Publish population All settlements",
                        "Fill generated groups — Wikipedia flag color evidence from Wikipedia", "Save project"),
                ProjectBuild.plan(model, DomainStorage.in(directory))
                .stream().map(ProjectBuild.Step::description).toList());
        var flags = model.groupTemplates().stream().filter(template -> template.name().equals("Wikipedia flag color evidence"))
                .findFirst().orElseThrow();
        assertEquals(domain.datasource.wikipedia.WikipediaSectionImageGroupOperation.ID, flags.groupSource().operationId());
        assertTrue(flags.problems(model).isEmpty(), flags.problems(model).toString());
        assertEquals(Set.of("Country", "USState", "Settlement", "Currency", "Continent", "Region", "BorderCrossing"),
                model.classes().stream().filter(clazz -> !clazz.isReferenced() && !clazz.groupMembersOnly()
                                && !clazz.classKind().identityFromOwner())
                        .map(GeneratedClassModel::className).collect(Collectors.toSet()));
        var settlements = (PopulationSelection) model.findSelection("All settlements");
        assertEquals("Settlement", settlements.className());
        assertTrue(settlements.publishesInstances(model));
        assertEquals(Set.of("Languages:Language", "Languages:LanguageFamily", "Languages:SpeakerCount",
                        "Geography:River", "Geography:BodyOfWater", "Geography:RiverBankLengths",
                        "Geography:Harbour", "Geography:Peak", "Geography:MountainRange", "Geography:Desert"),
                Set.copyOf(model.classes().stream().filter(GeneratedClassModel::isReferenced)
                        .map(GeneratedClassModel::className).toList()),
                "Languages and Geography own their cards; Countries links to them");
    }

    @Test void countriesModelDeclaresNoDateFieldsOrDateIdentityKeys() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        // Imported classes keep the fields their own model chose (Languages dates its speaker counts).
        for (var type : model.declaredClasses().stream().filter(type -> !type.isReferenced()).toList()) {
            assertTrue(type.fields().stream().noneMatch(field -> field.type() == FieldType.DATE),
                    type::className);
            assertTrue(type.canonical().keyFields().stream()
                    .noneMatch(Set.of("startDate", "endDate", "admitted")::contains), type::className);
        }
    }

    @Test void countryCapitalsKeepTheirSettlementLinksAndStatementQualifiersAfterReopen(@TempDir File directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var compiled = ProjectModelCompiler.compile(model);
        var southAfrica = entity("Q258", "South Africa", "Country");
        var bolivia = entity("Q750", "Bolivia", "Country");
        bolivia.type("Region"); // Retain Country membership under another primary class.
        var pretoria = entity("Q3926", "Pretoria", "Settlement");
        var capeTown = entity("Q5465", "Cape Town", "Settlement");
        var sucre = entity("Q2907", "Sucre", "Settlement");
        var laPaz = entity("Q1491", "La Paz", "Settlement");
        var pool = new ArrayList<>(List.of(southAfrica, bolivia, pretoria, capeTown, sucre, laPaz));
        var api = new FakeWikidataApiClient()
                .entity("Q37701", "Bloemfontein")
                .entity("Q35798", "executive branch").entity("Q11204", "legislature").entity("Q105985", "judiciary")
                .entity("Q132555", "de jure").entity("Q712144", "de facto")
                .statement("Q258", "P36", "Q258$pretoria", "Q3926", Map.of("P518", List.of("Q35798")))
                .statement("Q258", "P36", "Q258$cape-town", "Q5465", Map.of("P518", List.of("Q11204")))
                .statement("Q258", "P36", "Q258$bloemfontein", "Q37701", Map.of("P518", List.of("Q105985")))
                .statement("Q750", "P36", "Q750$sucre", "Q2907", Map.of("P5102", List.of("Q132555")))
                .statement("Q750", "P36", "Q750$la-paz", "Q1491", Map.of("P5102", List.of("Q712144"),
                        "P580", List.of("+1899-00-00T00:00:00Z")));
        try (var sparql = new FakeWikidataSparqlClient()) {
            var report = ModelStatementReifications.enrichWithReport(compiled, pool, sparql, null, api, false);
            assertEquals(5, report.statements());
        }
        StatementTransforms.apply(model, compiled, pool, null, null);
        ReferencedClassMembers.include(model, pool);
        Canonicalization.apply(compiled, pool, null);

        var reopened = saveAndReopenCountries(directory, model, pool);
        var countries = reopened.instancesOf("Country").stream().collect(Collectors.toMap(Viewable::getIdentifier, v -> v));
        var cities = reopened.instancesOf("Settlement").stream().collect(Collectors.toMap(Viewable::getIdentifier, v -> v));
        var countrySchema = reopened.fieldSchema("Country");
        var southAfricaCard = countries.get("Q258");
        var details = capitalDetails(southAfricaCard, countrySchema);
        assertEquals(Set.of("Q3926", "Q5465", "Q37701"), details.keySet());
        var capitalMap = assertInstanceOf(Map.class, FieldSet.of(southAfricaCard, countrySchema).read("capitals"));
        assertTrue(capitalMap.keySet().stream().anyMatch(key -> key == cities.get("Q37701")));
        assertEquals(Map.of("Q3926", "executive branch", "Q5465", "legislature", "Q37701", "judiciary"),
                details.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, entry ->
                        qualifierNames(entry.getValue(), "appliesToPart").getFirst())));
        var capeTownRoles = assertInstanceOf(Map.class, FieldSet.of(cities.get("Q5465")).read("capitalOfCountries"));
        assertSame(southAfricaCard, capeTownRoles.keySet().iterator().next());
        assertSame(details.get("Q5465"), capeTownRoles.get(southAfricaCard));
        assertNull(FieldSet.of(details.get("Q5465")).read("status"));

        var boliviaDetails = capitalDetails(countries.get("Q750"), countrySchema);
        assertEquals(List.of("de jure"), qualifierNames(boliviaDetails.get("Q2907"), "status"));
        assertEquals(List.of("de facto"), qualifierNames(boliviaDetails.get("Q1491"), "status"));
        assertNull(FieldSet.of(boliviaDetails.get("Q1491")).read("startDate"));
        assertNull(FieldSet.of(boliviaDetails.get("Q2907")).read("startDate"));

        var quizFields = QuizInputs.fieldChoices(TypeShape.of(southAfricaCard, countrySchema, reopened::fieldSchema));
        var capital = quizFields.fields().stream().filter(field -> field.name().equals("capitals"))
                .findFirst().orElseThrow();
        assertTrue(capital.collection());
        assertTrue(quizFields.nested(capital).fields().stream()
                .anyMatch(field -> field.name().equals("appliesToPart") && QuizInputs.offersField(field)));
        var branches = assertInstanceOf(List.class, FieldAccess.getPathValues(southAfricaCard,
                FieldPath.parse("capitals.appliesToPart"), value -> reopened.fieldSchema(value.typeName())));
        assertEquals(3, branches.size());
        assertFalse(reopened.quizInputTypes().contains("CapitalDetails"));

    }

    @Test void capitalDetailsKeepDeclaredFieldNamesAndShowTheOppositeLinkOnEachCard(@TempDir File directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var compiled = ProjectModelCompiler.compile(model);
        assertEquals(Set.of("status", "appliesToPart", "objectOfStatementHasRole"),
                model.findClass("CapitalDetails").fields().stream().map(GeneratedFieldModel::name)
                        .collect(Collectors.toSet()));
        assertEquals(1, ModelStatementReifications.derive(compiled).stream()
                .filter(plan -> plan.reify().targetType().equals("CapitalDetails")).count());
        var germany = entity("Q183", "Germany", "Country");
        var berlin = entity("Q64", "Berlin", "Settlement");
        var benin = entity("Q962", "Benin", "Country");
        var cotonou = entity("Q43595", "Cotonou", "Settlement");
        var pool = new ArrayList<>(List.of(germany, berlin, benin, cotonou));
        var capitalReads = new java.util.concurrent.atomic.AtomicInteger();
        var api = new FakeWikidataApiClient() {
            @Override
            public Map<String, List<ApiStatement>> getStatements(List<String> entityQids, String pid,
                    List<String> qualifierPids, BatchLog batchLog) {
                if (pid.equals("P36")) {
                    capitalReads.incrementAndGet();
                    assertEquals(Set.of("Q183", "Q962"), Set.copyOf(entityQids));
                    assertTrue(qualifierPids.containsAll(List.of("P5102", "P518", "P3831")));
                }
                return super.getStatements(entityQids, pid, qualifierPids, batchLog);
            }
        }.entity("Q129319315", "de jure national capital")
                .entity("Q1901835", "seat of government")
                .statement("Q183", "P36", "Q183$capital", "Q64", Map.of("P518", List.of("Q129319315")))
                .statement("Q183", "P36", "Q183$seat", "Q64", Map.of("P518", List.of("Q1901835")))
                .statement("Q962", "P36", "Q962$seat", "Q43595", Map.of("P3831", List.of("Q1901835")));
        try (var sparql = new FakeWikidataSparqlClient()) {
            assertEquals(3, ModelStatementReifications.enrichWithReport(compiled, pool, sparql, null, api, false)
                    .statements());
        }
        assertEquals(1, capitalReads.get(), "Both maps use the same acquisition");
        StatementTransforms.apply(model, compiled, pool, null, null);
        ReferencedClassMembers.include(model, pool);
        Canonicalization.apply(compiled, pool, null);
        var reopened = saveAndReopenCountries(directory, model, pool);
        var countryCards = reopened.instancesOf("Country").stream()
                .collect(Collectors.toMap(Viewable::getIdentifier, v -> v));
        var settlementCards = reopened.instancesOf("Settlement").stream()
                .collect(Collectors.toMap(Viewable::getIdentifier, v -> v));
        var germanyCard = countryCards.get("Q183");
        var berlinCard = settlementCards.get("Q64");
        var capital = capitalDetails(germanyCard, reopened.fieldSchema("Country"));
        assertEquals(Set.of("Q64"), capital.keySet());
        var record = assertInstanceOf(WikidataDynamicObject.class, capital.get("Q64"));
        var reverse = assertInstanceOf(Map.class, FieldSet.of(berlinCard).read("capitalOfCountries"));
        assertSame(germanyCard, reverse.keySet().iterator().next());
        assertSame(record, reverse.get(germanyCard));
        var forward = assertInstanceOf(Map.class, FieldSet.of(germanyCard).read("capitals"));
        assertSame(berlinCard, forward.keySet().iterator().next());
        assertNull(FieldSet.of(record).read("country"));
        assertNull(FieldSet.of(record).read("settlement"));
        assertEquals(Set.of("de jure national capital", "seat of government"),
                Set.copyOf(qualifierNames(record, "appliesToPart")));
        assertNull(FieldSet.of(record).read("status"));
        assertEquals(2, record.wikidataStatementSources().size());

        SwingUtilities.invokeAndWait(() -> {
            var focused = new java.util.concurrent.atomic.AtomicReference<Object>();
            var context = new RenderContext(List.of(germanyCard, berlinCard)) {
                @Override public boolean focusTopLevel(Object target, Component source) {
                    focused.set(target);
                    return true;
                }
            };
            context.setSchemas(reopened::fieldSchema);
            clickMapKey(new Card(germanyCard, null, context, false), "capitals", "Berlin");
            assertSame(berlinCard, focused.get());
            clickMapKey(new Card(berlinCard, null, context, false), "capitalOfCountries", "Germany");
            assertSame(germanyCard, focused.get());

            assertCapitalQualifierShown(reopened, countryCards.get("Q962"), "Country", "capitals");
            assertCapitalQualifierShown(reopened, settlementCards.get("Q43595"),
                    "Settlement", "capitalOfCountries");
        });

        var store = new ViewableStore();
        var domains = new LinkedHashMap<String, List<String>>();
        domains.put("Countries", DomainModelSource.register(store, "Countries", reopened));
        var server = new ViewableHttpServer(store).domains(domains);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            var countryDetails = servedMapDetails(http, server.port(), "Country/Q183", "capitals", "Settlement", "Q64");
            assertFalse(countryDetails.containsKey("country"));
            assertFalse(countryDetails.containsKey("settlement"));
            assertEquals("appliesToPart", countryDetails.get("appliesToPart").path("heading").asText("appliesToPart"));

            var settlementDetails = servedMapDetails(http, server.port(), "Settlement/Q64", "capitalOfCountries",
                    "Country", "Q183");
            assertFalse(settlementDetails.containsKey("settlement"));
            assertFalse(settlementDetails.containsKey("country"));
            var beninDetails = servedMapDetails(http, server.port(), "Country/Q962", "capitals", "Settlement", "Q43595");
            var role = beninDetails.get("objectOfStatementHasRole");
            assertEquals("objectOfStatementHasRole", role.path("heading").asText("objectOfStatementHasRole"));
            assertEquals(List.of("seat of government"), qualifierNames(
                    capitalDetails(countryCards.get("Q962"), reopened.fieldSchema("Country")).get("Q43595"),
                    "objectOfStatementHasRole"));
        } finally {
            server.stop();
        }
    }

    private static void assertCapitalQualifierShown(DomainModel domain, Viewable owner,
                                                    String ownerType, String field) {
        var view = SearchableView.builder(List.of(owner))
                .sample(domain.configSample(ownerType))
                .fieldTypes(domain.fieldTypes(ownerType))
                .typeSchemas(domain::fieldSchema)
                .fieldSchemas(value -> domain.fieldSchema(value.typeName()))
                .build();
        var card = new Card(owner, view.search().viewEditor().getConfig(), view.renderContext(), false);
        var qualifierPath = FieldPath.parse(field + ".objectOfStatementHasRole");
        assertFalse(hasCapitalQualifier(card, qualifierPath));
        assertTrue(card.expandCollectionsOnPath(FieldPath.of(field, TypedMapEntries.KEY)));
        card.refresh();
        assertFalse(hasCapitalQualifier(card, qualifierPath), "Opening the map should show its keys only");
        assertTrue(card.expandCollectionsOnPath(qualifierPath));
        card.refresh();
        assertTrue(hasCapitalQualifier(card, qualifierPath),
                "Opening the entry should show its configured qualifier");
    }

    private static boolean hasCapitalQualifier(Card card, FieldPath path) {
        return components(card).filter(TextRow.class::isInstance).map(TextRow.class::cast)
                .anyMatch(row -> row.represents(path)
                        && row.matchesRenderedText(List.of("seat of government"), true));
    }

    private static void clickMapKey(Card card, String field, String text) {
        if (card.expandCollectionsOnPath(FieldPath.of(field, TypedMapEntries.KEY))) {
            card.refresh();
        }
        var row = components(card).filter(ReferenceRow.class::isInstance).map(ReferenceRow.class::cast)
                .filter(link -> link.represents(FieldPath.of(field, TypedMapEntries.KEY))
                        && link.matchesRenderedText(List.of(text), true)).findFirst().orElseThrow();
        row.setSize(400, 40);
        var click = new java.awt.Point(20, 12);
        row.beginSelection(click);
        row.endSelection(click);
    }

    private static Map<String, JsonNode> servedMapDetails(HttpClient http, int port,
            String cardPath, String fieldName, String keyType, String keyId) throws Exception {
        JsonNode card = servedCard(http, port, "Countries:" + cardPath);
        JsonNode field = StreamSupport.stream(card.path("fields").spliterator(), false)
                .filter(row -> row.path("name").asText().equals(fieldName)).findFirst().orElseThrow();
        assertEquals("map", field.path("kind").asText());
        assertFalse(field.path("open").asBoolean(true));
        var entry = StreamSupport.stream(field.path("entries").spliterator(), false)
                .filter(row -> keyId.equals(row.path("key").path("id").asText())).findFirst().orElseThrow();
        assertFalse(entry.path("detailsOpen").asBoolean(true));
        var key = entry.path("key");
        assertEquals("Countries:" + keyType, key.path("type").asText());
        assertEquals(keyId, key.path("id").asText());
        assertEquals(keyId, servedCard(http, port, key.path("type").asText() + "/" + key.path("id").asText())
                .path("id").asText());
        return StreamSupport.stream(entry.path("details").path("fields").spliterator(), false)
                .collect(Collectors.toMap(row -> row.path("name").asText(), row -> row));
    }

    private static JsonNode servedCard(HttpClient http, int port, String address) throws Exception {
        var response = http.send(HttpRequest.newBuilder(URI.create(
                        "http://localhost:" + port + "/api/viewable/" + address)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return ViewableJson.mapper().readTree(response.body());
    }

    private static List<String> qualifierNames(Viewable record, String field) {
        return assertInstanceOf(List.class, FieldSet.of(record).read(field)).stream()
                .map(value -> assertInstanceOf(Viewable.class, value).getDisplayName()).toList();
    }

    @Test void franceAndParisKeepTheirReciprocalCapitalLinksWithoutHistoricalDesignations(@TempDir File directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var compiled = ProjectModelCompiler.compile(model);
        var france = entity("Q142", "France", "Country");
        var paris = entity("Q90", "Paris", "Settlement");
        var vichy = entity("Q93351", "Vichy", "Settlement");
        var bordeaux = entity("Q1479", "Bordeaux", "Settlement");
        var pool = new ArrayList<>(List.of(france, paris, vichy, bordeaux));
        var api = new FakeWikidataApiClient()
                .statement("Q142", "P36", "Q142$paris", "Q90",
                        Map.of("P580", List.of("+1789-10-05T00:00:00Z")))
                .statement("Q142", "P36", "Q142$vichy", "Q93351",
                        Map.of("P582", List.of("+1944-08-20T00:00:00Z")))
                .statement("Q142", "P36", "Q142$bordeaux", "Q1479",
                        Map.of("P582", List.of("+1940-06-28T00:00:00Z")));
        try (var sparql = new FakeWikidataSparqlClient()) {
            var report = ModelStatementReifications.enrichWithReport(compiled, pool, sparql, null, api, false);
            assertEquals(1, report.statements());
        }
        StatementTransforms.apply(model, compiled, pool, null, null);
        ReferencedClassMembers.include(model, pool);
        Canonicalization.apply(compiled, pool, null);
        var designation = pool.stream().filter(value -> value.directClassNames().contains("CapitalDetails"))
                .findFirst().orElseThrow();
        assertTrue(designation.wikidataStatementSources().getFirst().qualifiers().isEmpty());

        var reopened = saveAndReopenCountries(directory, model, pool);
        var franceCard = reopened.instancesOf("Country").getFirst();
        var cities = reopened.instancesOf("Settlement").stream().collect(Collectors.toMap(Viewable::getIdentifier, v -> v));
        var capitals = capitalDetails(franceCard, reopened.fieldSchema("Country"));
        assertEquals(Set.of("Q90"), capitals.keySet());
        var parisDesignation = capitals.get("Q90");
        var franceMap = assertInstanceOf(Map.class, FieldSet.of(franceCard).read("capitals"));
        assertSame(cities.get("Q90"), franceMap.keySet().iterator().next());
        var parisMap = assertInstanceOf(Map.class, FieldSet.of(cities.get("Q90")).read("capitalOfCountries"));
        assertSame(franceCard, parisMap.keySet().iterator().next());
        assertSame(parisDesignation, parisMap.get(franceCard));
        for (String id : List.of("Q93351", "Q1479")) {
            assertNull(FieldSet.of(cities.get(id)).read("capitalOfCountries"));
        }
    }

    private static DomainModel saveAndReopenCountries(
            File directory, GeneratedProjectModel model, List<WikidataDynamicObject> pool) throws Exception {
        var storage = DomainStorage.in(directory);
        DatasourceModelFixture.copyTo(storage);
        var languagesModel = storage.modelFile("Languages").toPath();
        Files.createDirectories(languagesModel.getParent());
        Files.copy(MODEL.toPath().getParent().resolveSibling("languages").resolve("languages.model.json"), languagesModel);
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model), null, List.of()), storage).write();
        return DomainCatalog.openProject(storage.snapshotFile(model.name()), storage.modelFile(model.name()), storage);
    }

    private static Map<String, Viewable> capitalDetails(Viewable country, FieldSchema schema) {
        Map<?, ?> details = assertInstanceOf(Map.class, FieldSet.of(country, schema).read("capitals"));
        return details.entrySet().stream().collect(Collectors.toMap(
                entry -> assertInstanceOf(Viewable.class, entry.getKey()).getIdentifier(),
                entry -> assertInstanceOf(Viewable.class, entry.getValue())));
    }

    @Test void citiesCanHaveSeveralRolesAlongsideCurrencyLinksAndContinentGroups(@TempDir File directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        assertEquals("P30", plan.step(SourceBindingTarget.fieldValue("Country", "continents",
                SourceBindingSlot.PRIMARY_FIELD_VALUE)).recipe().parameter("property"));

        var france = entity("Q142", "France", "Country");
        var germany = entity("Q183", "Germany", "Country");
        var turkey = entity("Q43", "Turkey", "Country");
        var paris = entity("Q90", "Paris", "Settlement");
        var ileDeFrance = entity("Q13917", "Île-de-France", "Region");
        var albany = entity("Q24861", "Albany", "Settlement");
        var newYork = entity("Q1384", "New York", "USState");
        var europe = entity("Q46", "Europe", "Continent");
        var asia = entity("Q48", "Asia", "Continent");
        var frenchCapital = capitalDetail(model, france, paris);
        ileDeFrance.put("capital", paris);
        newYork.put("capital", albany);
        france.put("continents", List.of(europe));
        germany.put("continents", List.of(europe));
        turkey.put("continents", List.of(europe, asia));
        var pool = List.of(france, germany, turkey, paris, ileDeFrance, albany, newYork, europe, asia,
                frenchCapital);

        ModelInverts.apply(model, pool, null);
        assertEquals(Map.of(france, frenchCapital), paris.get("capitalOfCountries"));
        assertEquals(Map.of(paris, frenchCapital), france.get("capitals"));
        assertSame(ileDeFrance, paris.get("capitalOfRegions"));
        assertSame(newYork, albany.get("capitalOfStates"));
        var api = new FakeWikidataApiClient()
                .entity("Q90", "Paris", Map.of("P31", List.of("Q5119", "Q200250")))
                .entity("Q5119", "capital city")
                .entity("Q200250", "metropolis");
        ReferentFieldLoad.apply(model, List.of(paris), api, null);
        var types = assertInstanceOf(List.class, paris.get("type"));
        assertEquals(Set.of("Q5119", "Q200250"),
                types.stream().map(value -> assertInstanceOf(Viewable.class, value).getIdentifier())
                        .collect(Collectors.toSet()));

        var snapshot = DomainStorage.in(directory).snapshotFile(model.name());
        var groups = DomainCatalog.captureBuiltGroups(model, pool, snapshot,
                ManualCuration.forSnapshot(snapshot), null).stream()
                .filter(group -> group.name().equals("Countries by continent")).findFirst().orElseThrow();
        assertEquals(Map.of("Europe", Set.of("Q142", "Q183", "Q43"), "Asia", Set.of("Q43")),
                groups.nodes().stream().collect(Collectors.toMap(TemplateGroupSnapshot.Node::label,
                        node -> node.members().stream().map(InstanceRef::id).collect(Collectors.toSet()))));
    }

    @Test void austriaKeepsOnlyTheEuroInBothCurrencyMapsAfterReopen(@TempDir File directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        model.groupedMapUses().forEach(model::removeGroupedMapUse);
        var compiled = ProjectModelCompiler.compile(model);
        var austria = entity("Q40", "Austria", "Country");
        var euro = entity("Q4916", "euro", "Currency");
        var schilling = entity("Q208730", "Austrian schilling", "Currency");
        var reichsmark = entity("Q155009", "Reichsmark", "Currency");
        var pool = new ArrayList<>(List.of(austria, euro, schilling, reichsmark));
        var api = new FakeWikidataApiClient()
                .statement("Q40", "P38", "Q40$euro", "Q4916",
                        Map.of("P580", List.of("+1999-01-01T00:00:00Z")))
                .statement("Q40", "P38", "Q40$schilling-first", "Q208730",
                        Map.of("P582", List.of("+1938-03-17T00:00:00Z")))
                .statement("Q40", "P38", "Q40$reichsmark", "Q155009",
                        Map.of("P582", List.of("+1945-11-30T00:00:00Z")))
                .statement("Q40", "P38", "Q40$schilling-second", "Q208730",
                        Map.of("P582", List.of("+2002-01-01T00:00:00Z")));
        try (var sparql = new FakeWikidataSparqlClient()) {
            assertEquals(1, ModelStatementReifications.enrichWithReport(compiled, pool, sparql, null, api, false)
                    .statements());
        }
        StatementTransforms.apply(model, compiled, pool, null, null);
        ReferencedClassMembers.include(model, pool);
        Canonicalization.apply(compiled, pool, null);

        var reopened = saveAndReopenCountries(directory, model, pool);
        var austriaCard = reopened.instancesOf("Country").getFirst();
        var currencies = reopened.instancesOf("Currency").stream()
                .collect(Collectors.toMap(Viewable::getIdentifier, v -> v));
        var euroCard = currencies.get("Q4916");
        var forward = assertInstanceOf(Map.class, FieldSet.of(austriaCard).read("currencies"));
        var reverse = assertInstanceOf(Map.class, FieldSet.of(euroCard).read("currencyOfCountries"));
        assertEquals(Set.of(euroCard), forward.keySet());
        assertEquals(Set.of(austriaCard), reverse.keySet());
        var details = assertInstanceOf(WikidataDynamicObject.class, forward.get(euroCard));
        assertSame(details, reverse.get(austriaCard));
        assertEquals(List.of("Q40$euro"), details.wikidataStatementSources().stream()
                .map(source -> source.statement()).toList());
        for (String id : List.of("Q208730", "Q155009")) {
            assertNull(FieldSet.of(currencies.get(id)).read("currencyOfCountries"));
        }
    }

    @Test void currencyMapsShareAllStatusesAndEvidenceAfterReopen(@TempDir File directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        model.groupedMapUses().forEach(model::removeGroupedMapUse);
        var france = entity("Q142", "France", "Country");
        var germany = entity("Q183", "Germany", "Country");
        var euro = entity("Q4916", "Euro", "Currency");
        var pool = new ArrayList<>(List.of(france, germany, euro));
        var api = new FakeWikidataApiClient()
                .entity("Q132555", "de jure").entity("Q712144", "de facto")
                .statement("Q142", "P38", "Q142$euro-jure", "Q4916", Map.of("P5102", List.of("Q132555")))
                .statement("Q142", "P38", "Q142$euro-facto", "Q4916", Map.of("P5102", List.of("Q712144")))
                .statement("Q183", "P38", "Q183$euro", "Q4916", Map.of());
        var compiled = ProjectModelCompiler.compile(model);
        try (var sparql = new FakeWikidataSparqlClient()) {
            assertEquals(3, ModelStatementReifications.enrichWithReport(compiled, pool, sparql, null, api, false)
                    .statements());
        }
        StatementTransforms.apply(model, compiled, pool, null, null);
        ReferencedClassMembers.include(model, pool);
        Canonicalization.apply(compiled, pool, null);

        var reopened = saveAndReopenCountries(directory, model, pool);
        var countries = reopened.instancesOf("Country").stream()
                .collect(Collectors.toMap(Viewable::getIdentifier, v -> v));
        var franceCard = countries.get("Q142");
        var germanyCard = countries.get("Q183");
        var euroCard = reopened.instancesOf("Currency").stream().filter(v -> "Q4916".equals(v.getIdentifier()))
                .findFirst().orElseThrow();
        var forward = assertInstanceOf(Map.class, FieldSet.of(franceCard).read("currencies"));
        var reverse = assertInstanceOf(Map.class, FieldSet.of(euroCard).read("currencyOfCountries"));
        assertEquals(Set.of(euroCard), forward.keySet());
        assertEquals(Set.of(franceCard, germanyCard), reverse.keySet());
        var details = assertInstanceOf(WikidataDynamicObject.class, forward.get(euroCard));
        assertSame(details, reverse.get(franceCard));
        assertEquals(Set.of("de jure", "de facto"),
                Set.copyOf(assertInstanceOf(List.class, FieldSet.of(details).read("status"))));
        assertEquals(Set.of("https://www.wikidata.org/wiki/Q132555", "https://www.wikidata.org/wiki/Q712144"),
                details.citedText("status").stream().map(CitedText::url)
                        .filter(url -> url.startsWith("https://www.wikidata.org/wiki/")).collect(Collectors.toSet()));
        assertEquals(Set.of("Q142$euro-jure", "Q142$euro-facto"), details.wikidataStatementSources().stream()
                .map(source -> source.statement()).collect(Collectors.toSet()));
        assertNull(FieldSet.of(details).read("country"));
        assertNull(FieldSet.of(details).read("currency"));

        SwingUtilities.invokeAndWait(() -> {
            var focused = new java.util.concurrent.atomic.AtomicReference<Object>();
            var context = new RenderContext(List.of(euroCard, franceCard, germanyCard)) {
                @Override public boolean focusTopLevel(Object target, Component source) {
                    focused.set(target);
                    return true;
                }
            };
            context.setSchemas(reopened::fieldSchema);
            clickMapKey(new Card(franceCard, null, context, false), "currencies", euroCard.getDisplayName());
            assertSame(euroCard, focused.get());
            clickMapKey(new Card(euroCard, null, context, false), "currencyOfCountries", "France");
            assertSame(franceCard, focused.get());
            clickMapKey(new Card(euroCard, null, context, false), "currencyOfCountries", "Germany");
            assertSame(germanyCard, focused.get());
        });

        var store = new ViewableStore();
        var domains = new LinkedHashMap<String, List<String>>();
        domains.put("Countries", DomainModelSource.register(store, "Countries", reopened));
        var server = new ViewableHttpServer(store).domains(domains);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            var onCountry = servedMapDetails(http, server.port(), "Country/Q142", "currencies", "Currency", "Q4916");
            var onCurrency = servedMapDetails(http, server.port(), "Currency/Q4916", "currencyOfCountries",
                    "Country", "Q142");
            assertTrue(onCountry.containsKey("status"));
            assertEquals(onCountry.get("status"), onCurrency.get("status"));
            assertFalse(onCurrency.containsKey("country"));
            var noStatus = servedMapDetails(http, server.port(), "Currency/Q4916", "currencyOfCountries",
                    "Country", "Q183");
            assertFalse(noStatus.containsKey("status"));
        } finally {
            server.stop();
        }
    }

    private static Stream<Component> components(Component component) {
        return component instanceof Container container
                ? Stream.concat(Stream.of(component), Arrays.stream(container.getComponents())
                        .flatMap(CountriesModelTest::components))
                : Stream.of(component);
    }

    @Test void regionTerritorialStatusKeepsOnlyTheSourcedDisputedTerritoryClassification() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var field = model.findClass("Region").fields().stream()
                .filter(candidate -> candidate.name().equals("territorialStatus")).findFirst().orElseThrow();
        assertTrue(field.definition().isUnclassedEntityList());
        assertEquals("P31", field.mapping().propertyPid());
        assertEquals(Set.of("Q15239622"), field.mapping().allowedQids());
        var source = ModelSourceExecutionPlan.compileStored(model, Datasources.standard()).step(
                SourceBindingTarget.fieldValue("Region", "territorialStatus", SourceBindingSlot.PRIMARY_FIELD_VALUE));
        assertEquals("P31", source.recipe().parameter(FieldSourceBindings.PROPERTY));

        var disputed = entity("Q15239622", "disputed territory", "");
        var republic = entity("Q41162", "republic of Russia", "");
        var oblast = entity("Q835714", "oblast of Russia", "");
        var crimea = entity("Q15966495", "Republic of Crimea", "Region");
        var zaporozhye = entity("Q114333615", "Zaporozhye Oblast", "Region");
        var tatarstan = entity("Q5481", "Tatarstan", "Region");
        crimea.put(field.name(), List.of(republic, disputed));
        zaporozhye.put(field.name(), List.of(disputed, oblast));
        tatarstan.put(field.name(), List.of(republic));

        FieldValueRestrictions.apply(ProjectModelCompiler.compile(model), List.of(crimea, zaporozhye, tatarstan));

        assertSame(disputed, crimea.get(field.name()));
        assertSame(disputed, zaporozhye.get(field.name()));
        assertNull(tatarstan.get(field.name()));
    }

    @Test void bothRegionRelationshipsKeepCountryTypeFiltersAndLinksAfterReopen(@TempDir File directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var region = model.findClass("Region");
        assertFalse(region.membership().bounded());
        region.fields().stream().filter(field -> field.name().equals("flag")).findFirst().orElseThrow()
                .cardinality(FieldCardinality.COLLECTION);
        var regionsField = model.rootClass().fields().stream()
                .filter(field -> field.name().equals("regions")).findFirst().orElseThrow();
        var startingSubjects = regionsField.mapping().startingSubjects();
        assertEquals(new StartingSubject("Germany", List.of("Q1221156")), startingSubjects.get("Q183"));
        assertEquals(new StartingSubject("France", List.of("Q36784")), startingSubjects.get("Q142"));
        assertEquals(new StartingSubject("Japan", List.of("Q50337")), startingSubjects.get("Q17"));
        assertEquals(new StartingSubject("Canada", List.of("Q11828004", "Q9357527")), startingSubjects.get("Q16"));
        assertEquals(new StartingSubject("India", List.of("Q12443800", "Q467745")), startingSubjects.get("Q668"));
        assertEquals(new StartingSubject("Mexico", List.of("Q15149663", "Q20528428")), startingSubjects.get("Q96"));
        assertEquals(new StartingSubject("Russia", List.of("Q41162", "Q835714", "Q831740", "Q309166",
                "Q184122", "Q183342")), startingSubjects.get("Q159"));
        assertEquals(new StartingSubject("Hungary", List.of("Q188604", "Q108178728")), startingSubjects.get("Q28"));
        assertFalse(startingSubjects.containsKey("Q31"));
        assertFalse(startingSubjects.containsKey("Q17012"));
        assertTrue(regionsField.mapping().allowedTypeQids().isEmpty());
        assertTrue(regionsField.mapping().propertyPid().isEmpty());
        assertNull(regionsField.mapping().additionalRelation());
        var source = plan.step(SourceBindingTarget.fieldValue("Country", "regions",
                SourceBindingSlot.PRIMARY_FIELD_VALUE));
        var lookup = assertInstanceOf(RelatedObjectLookup.class, source.operation());
        assertEquals("P150", lookup.property());
        assertEquals(new AdditionalRelation("P131", RuleDirection.ITEM_TO_ROOT, "P576"), lookup.additionalRelation());
        assertTrue(source.recipe().parameters().isEmpty());
        var statePopulation = plan.step(SourceBindingTarget.classPopulation("USState")).recipe();
        assertEquals("P31", statePopulation.parameter("property"));
        assertEquals("Q35657", statePopulation.parameter("values"));

        var compiled = ProjectModelCompiler.compile(model);
        var countryRule = RuleTreeCompiler.compileClass(compiled.findClass("Country").orElseThrow(), compiled);
        assertTrue(countryRule.includedFields().stream().anyMatch(field ->
                field.fieldName().equals("locatorMap") && field.propertyPid().equals("P242")));
        countryRule.includedFields().clear();
        countryRule.edges().removeIf(edge -> !edge.fieldName().equals("regions"));
        var startingIds = List.of("Q183", "Q142", "Q668", "Q28", "Q31", "Q17012");
        PopulationSourceExecution.applyExact(countryRule, startingIds);
        var previews = new RuleTreeExtractor(null).previewQueries(countryRule, 1);
        assertTrue(previews.stream().anyMatch(query -> query.contains("wd:Q183 p:P150")
                && query.contains("VALUES ?allowedType { wd:Q1221156 }")));
        assertTrue(previews.stream().anyMatch(query -> query.contains("wd:Q142 p:P150")
                && query.contains("VALUES ?allowedType { wd:Q36784 }")));
        assertTrue(previews.stream().anyMatch(query -> query.contains("wd:Q668 p:P150")
                && query.contains("?value_qs ps:P131 wd:Q668")));
        var registry = new WikidataObjectRegistry();
        var api = new FakeWikidataApiClient()
                .entity("Q980", "Bavaria", Map.of("P36", List.of("Q1726"), "P300", List.of("DE-BY"),
                        "P41", List.of("Flag of Bavaria (striped).svg", "Flag of Bavaria (lozengy).svg"),
                        "P242", List.of("Locator map Bavaria in Germany.svg"),
                        "P37", List.of("Q279350"), "P2936", List.of("Q188")))
                .entity("Q64", "Berlin")
                .entity("Q17012", "Guadeloupe")
                .entity("Q1726", "Munich")
                .entity("Q279350", "Standard German")
                .entity("Q188", "German")
                .entity("Q183", "Germany")
                .entity("Q142", "France")
                .entity("Q668", "India")
                .entity("Q28", "Hungary")
                .entity("Q1781", "Budapest")
                .entity("Q188612", "Pest County")
                .entity("Q1171", "Goa")
                .entity("Q9357528", "National Capital Territory of Delhi");
        var regionIds = Map.of("Q183", List.of("Q980", "Q64"), "Q142", List.of("Q17012"),
                "Q668", List.of("Q1171", "Q9357528", "Q1171"), "Q28", List.of("Q188612", "Q1781"));
        var ownersRead = new java.util.concurrent.ConcurrentSkipListSet<String>();
        try (var sparql = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) {
                if (!query.contains("p:P150")) {
                    return startingIds.stream()
                            .map(qid -> new WikidataBinding(Map.of("value", "http://www.wikidata.org/entity/" + qid)))
                            .toList();
                }
                var country = regionIds.keySet().stream().filter(qid -> query.contains("wd:" + qid + " p:P150"))
                        .findFirst().orElseThrow(() -> new AssertionError(query));
                var allowed = startingSubjects.get(country).allowedTypeQids().stream()
                        .map(qid -> "wd:" + qid).collect(Collectors.joining(" "));
                assertTrue(query.contains("VALUES ?allowedType { " + allowed + " }"), query);
                assertTrue(query.contains("?value wdt:P31 ?allowedType"), query);
                var branches = query.split("} UNION \\{", 2);
                assertEquals(2, branches.length, query);
                assertTrue(branches[0].contains("?value_qs ps:P150 ?value"), query);
                assertTrue(branches[1].contains("?value p:P131 ?value_qs"), query);
                assertTrue(branches[1].contains("?value_qs ps:P131 wd:" + country), query);
                assertFalse(branches[0].contains("wdt:P576"), query);
                assertTrue(branches[1].contains("?value wdt:P576 ?excludedCandidateValue"), query);
                for (String branch : branches) {
                    assertTrue(branch.contains("FILTER NOT EXISTS { ?value_qs pq:P582"), query);
                    assertTrue(branch.contains("MINUS { ?value_qs_qo pq:P582"), query);
                }
                assertTrue(query.contains("GROUP BY ?value"), query);
                ownersRead.add(country);
                return regionIds.get(country).stream()
                        .map(qid -> new WikidataBinding(Map.of("value", "http://www.wikidata.org/entity/" + qid)))
                        .toList();
            }
        }) {
            new RuleTreeExtractor(sparql, registry).api(api).load(countryRule, 1);
            assertEquals(regionIds.keySet(), ownersRead);
        }
        registry.get("Q1726").type("Settlement");
        registry.get("Q64").assignClass("Settlement");
        registry.get("Q1781").assignClass("Settlement");

        var pool = new ArrayList<>(List.of("Q183", "Q142", "Q668", "Q28", "Q31", "Q980", "Q64", "Q1726", "Q17012",
                "Q1171", "Q9357528", "Q1781", "Q188612").stream().map(registry::get).toList());
        pool.add(capitalDetail(model, registry.get("Q183"), registry.get("Q64")));
        pool.add(capitalDetail(model, registry.get("Q28"), registry.get("Q1781")));
        ModelInverts.apply(model, pool, null);
        EntityFieldTypeConstraints.apply(model, pool, null);

        var storage = DomainStorage.in(directory);
        DatasourceModelFixture.copyTo(storage);
        var languagesModel = storage.modelFile("Languages").toPath();
        Files.createDirectories(languagesModel.getParent());
        Files.copy(MODEL.toPath().getParent().resolveSibling("languages").resolve("languages.model.json"), languagesModel);
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model), null, List.of()), storage).write();
        var reopened = DomainCatalog.openProject(storage.snapshotFile(model.name()),
                storage.modelFile(model.name()), storage);
        var regions = reopened.instancesOf("Region").stream()
                .collect(Collectors.toMap(Viewable::getIdentifier, value -> value));
        assertEquals(Set.of("Q980", "Q64", "Q17012", "Q1171", "Q9357528", "Q1781", "Q188612"), regions.keySet());
        var countries = reopened.instancesOf("Country").stream()
                .collect(Collectors.toMap(Viewable::getIdentifier, value -> value));
        var germanyFields = FieldSet.of(countries.get("Q183"), reopened.fieldSchema("Country"));
        assertNotNull(reopened.fieldSchema("Country").field("locatorMap"));
        var links = assertInstanceOf(List.class, germanyFields.read("regions"));
        assertEquals(2, links.size());
        assertTrue(links.stream().anyMatch(link -> link == regions.get("Q980")));
        assertTrue(links.stream().anyMatch(link -> link == regions.get("Q64")));
        var cities = reopened.instancesOf("Settlement").stream()
                .collect(Collectors.toMap(Viewable::getIdentifier, value -> value));
        var berlinDesignation = capitalDetails(countries.get("Q183"), reopened.fieldSchema("Country")).get("Q64");
        assertEquals(Map.of(countries.get("Q183"), berlinDesignation),
                FieldSet.of(cities.get("Q64"), reopened.fieldSchema("Settlement"))
                .read("capitalOfCountries"));
        var bavariaFields = FieldSet.of(regions.get("Q980"), reopened.fieldSchema("Region"));
        var bavariaMap = assertInstanceOf(MediaValue.class, bavariaFields.read("locatorMap"));
        assertEquals("https://commons.wikimedia.org/wiki/Special:FilePath/Locator%20map%20Bavaria%20in%20Germany.svg",
                bavariaMap.mediaUrl());
        assertTrue(bavariaMap.mediaSvg());
        assertSame(countries.get("Q183"), bavariaFields.read("country"));
        assertSame(cities.get("Q1726"), bavariaFields.read("capital"));
        assertEquals(List.of(regions.get("Q980")), FieldSet.of(cities.get("Q1726"), reopened.fieldSchema("Settlement"))
                .read("capitalOfRegions"));
        assertEquals("DE-BY", bavariaFields.read("subdivisionCode"));
        assertEquals(2, assertInstanceOf(List.class, bavariaFields.read("flag")).size());
        assertLanguageLink(bavariaFields, "officialLanguage", "Q279350");
        assertLanguageLink(bavariaFields, "languageUsed", "Q188");
        var belgiumRegions = FieldSet.of(countries.get("Q31"), reopened.fieldSchema("Country")).read("regions");
        assertTrue(belgiumRegions == null || List.of().equals(belgiumRegions));
        var franceRegions = FieldSet.of(countries.get("Q142"), reopened.fieldSchema("Country")).read("regions");
        assertEquals(List.of(regions.get("Q17012")), franceRegions);
        assertSame(countries.get("Q142"), FieldSet.of(regions.get("Q17012"), reopened.fieldSchema("Region"))
                .read("country"));
        var india = countries.get("Q668");
        var indiaRegions = assertInstanceOf(List.class, FieldSet.of(india, reopened.fieldSchema("Country"))
                .read("regions"));
        assertEquals(2, indiaRegions.size());
        assertTrue(indiaRegions.containsAll(List.of(regions.get("Q1171"), regions.get("Q9357528"))));
        assertSame(india, FieldSet.of(regions.get("Q9357528"), reopened.fieldSchema("Region")).read("country"));
        var hungary = countries.get("Q28");
        var hungaryFields = FieldSet.of(hungary, reopened.fieldSchema("Country"));
        assertEquals(List.of(regions.get("Q188612"), regions.get("Q1781")), hungaryFields.read("regions"));
        assertSame(hungary, FieldSet.of(regions.get("Q1781"), reopened.fieldSchema("Region")).read("country"));
        var budapestDesignation = capitalDetails(hungary, reopened.fieldSchema("Country")).get("Q1781");
        assertEquals(Map.of(cities.get("Q1781"), budapestDesignation), hungaryFields.read("capitals"));
    }

    private static void assertLanguageLink(FieldSet fields, String field, String qid) {
        var values = assertInstanceOf(List.class, fields.read(field));
        assertEquals(1, values.size());
        var language = assertInstanceOf(WikidataDynamicObject.class, values.getFirst());
        assertEquals(qid, language.getIdentifier());
        assertEquals(DomainReference.of("Languages:Language"), DomainReference.targetOf(language));
        assertTrue(language.navigationOnly());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void settlementDiscoveryReadsOnlyTheNeededTiersAndRanksUnknownsLastWithinTheirType(boolean includeHungary) throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var compiled = ProjectModelCompiler.compile(model);
        var rule = RuleTreeCompiler.compileClass(compiled.findClass("Country").orElseThrow(), compiled);
        var savedRule = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(new File(MODEL.getParentFile(), "countries.ruletree.json"));
        var savedRanking = savedRule.findValue("relatedRanking");
        assertEquals("TYPE", savedRanking.at("/1/0/kind").asText());
        assertEquals("population", savedRanking.at("/1/1/field").asText());
        assertTrue(savedRanking.at("/1/1/descending").asBoolean());
        rule.includedFields().clear();
        rule.edges().removeIf(edge -> !edge.fieldName().equals("largestSettlements"));
        var countries = includeHungary ? List.of("Q142", "Q28") : List.of("Q142");
        PopulationSourceExecution.applyExact(rule, countries);
        var registry = new WikidataObjectRegistry();
        var subclassLookups = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var stages = new java.util.concurrent.ConcurrentHashMap<String, List<String>>();
        var recorder = new WorkflowRecorder(new LogNode(LogKind.WORKFLOW, "Generate Countries"));
        var context = new QueryContext().withRecorder(recorder);
        try (var sparql = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) {
                if (query.contains("wdt:P279*")) {
                    var root = List.of("Q515", "Q3957", "Q486972").stream()
                            .filter(type -> query.contains("wd:" + type + " ")).findFirst().orElseThrow();
                    subclassLookups.add(root);
                    return root.equals("Q515") ? settlementRows(List.of("Q200250"), "t", false) : List.of();
                }
                for (String country : countries) {
                    if (!query.contains("?value wdt:P17 wd:" + country)) continue;
                    assertTrue(query.contains("?relatedTypeStatement ps:P31 ?allowedType"), query);
                    assertTrue(query.contains("?relatedTypeStatement wikibase:rank wikibase:DeprecatedRank"), query);
                    assertTrue(query.contains("?relatedTypeStatement pq:P582"), query);
                    assertTrue(query.contains("wdt:P31 wd:Q1907114"), query);
                    assertTrue(query.contains("?value wdt:P1082 ?population_0_s"), query);
                    boolean known = !query.contains("FILTER NOT EXISTS {\n    ?value wdt:P1082");
                    String type = query.contains("VALUES ?allowedType { wd:Q515 wd:Q200250 }") ? "city"
                            : query.contains("VALUES ?allowedType { wd:Q3957 }") ? "town" : "settlement";
                    int parentPattern = query.indexOf("?value wdt:P17 wd:" + country);
                    int typePattern = query.indexOf("VALUES ?allowedType");
                    assertEquals(!type.equals("city") || !known, parentPattern < typePattern, query);
                    stages.computeIfAbsent(country, ignored -> new ArrayList<>()).add(type + (known ? " known" : " unknown"));
                    if (known) {
                        assertTrue(query.contains("MAX(?population_0_s)"), query);
                        assertTrue(query.contains("ORDER BY DESC(?population_0) ASC(STR(?value))"), query);
                    } else {
                        assertFalse(query.contains("MAX(?population_0_s)"), query);
                        assertTrue(query.contains("ORDER BY ASC(STR(?value))"), query);
                    }
                    if (country.equals("Q142")) {
                        assertEquals("city", type);
                        assertTrue(known);
                        return settlementRows(List.of("Q90", "Q104", "Q105", "Q106", "Q107"), "value", true);
                    }
                    if (!type.equals("city") || !known) assertTrue(query.contains("wd:Q1781"), query);
                    if (type.equals("city")) {
                        return settlementRows(List.of(known ? "Q1781" : "Q102"), "value", known);
                    }
                    return type.equals("town") && known ? settlementRows(List.of("Q101"), "value", true) : List.of();
                }
                return countries.stream().map(id -> new WikidataBinding(
                        Map.of("value", "http://www.wikidata.org/entity/" + id,
                                "valueLabel", id.equals("Q28") ? "Hungary" : "France"))).toList();
            }
        }) {
            var api = new FakeWikidataApiClient()
                    .entity("Q1781", "Budapest", Map.of("P31", List.of("Q515", "Q200250")))
                    .entity("Q90", "Paris", Map.of("P31", List.of("Q515", "Q200250")))
                    .entity("Q515", "city").entity("Q200250", "metropolis");
            context.step("Read countries", "Wikidata", "", Map.of(), step -> {
                new RuleTreeExtractor(sparql, registry).api(api).load(rule, 1, StepGenerationLog.of(context, step));
                return null;
            });
        }
        assertEquals(List.of("city known"), stages.get("Q142"));
        assertEquals(includeHungary ? List.of("Q515", "Q3957", "Q486972") : List.of("Q515"), subclassLookups);
        if (includeHungary) {
            assertEquals(List.of("city known", "city unknown", "town known",
                    "town unknown", "settlement known", "settlement unknown"), stages.get("Q28"));
            assertEquals(List.of(registry.get("Q1781"), registry.get("Q102"), registry.get("Q101")),
                    registry.get("Q28").get("largestSettlements"));
        }
        assertSame(registry.get("Q90"), assertInstanceOf(List.class, registry.get("Q142").get("largestSettlements")).getFirst());
        assertEquals(2, assertInstanceOf(List.class, registry.get("Q90").get("type")).size());
        var group = recorder.root().steps().iterator().next().steps().stream()
                .filter(step -> step.title().startsWith("largestSettlements for")).findFirst().orElseThrow();
        assertTrue(group.summary().contains(includeHungary ? "2 of 2 lookups finished · 8 links found"
                : "1 of 1 lookups finished · 5 links found"), group.summary());
    }

    private static List<WikidataBinding> settlementRows(List<String> qids, String variable, boolean withPopulation) {
        return qids.stream().map(qid -> new WikidataBinding(withPopulation
                ? Map.of(variable, "http://www.wikidata.org/entity/" + qid, "population_0", "100000")
                : Map.of(variable, "http://www.wikidata.org/entity/" + qid))).toList();
    }

    private static WikidataDynamicObject entity(String id, String label, String type) {
        var entity = new WikidataDynamicObject(id, label);
        entity.type(type);
        return entity;
    }

    private static WikidataDynamicObject capitalDetail(
            GeneratedProjectModel model, WikidataDynamicObject country, WikidataDynamicObject settlement) {
        var details = entity(country.qid() + "$" + settlement.qid(), settlement.getDisplayName(), "CapitalDetails");
        StatementMapValues.put(StatementMapFields.resolve(model, model.findClass("CapitalDetails")),
                country, settlement, details);
        return details;
    }

    @Test void flagSharingUsesTheSavedCountryLinkAndPreservesDirectMatches(@TempDir File directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var template = model.groupTemplates().stream()
                .filter(group -> group.name().equals("Wikipedia flag color evidence")).findFirst().orElseThrow();
        assertEquals("usesTheFlagOf", template.inheritMembershipFrom());
        var field = model.rootClass().fields().stream().filter(value -> value.name().equals("usesTheFlagOf"))
                .findFirst().orElseThrow();
        assertEquals("Country", field.entityClassName());
        assertEquals(FieldCardinality.SINGLE, field.cardinality());
        assertEquals(FieldRenderMode.REFERENCE, field.renderMode());
        assertTrue(ConfigurationReferenceInventory.of(model).referencesToField(field).stream()
                .anyMatch(reference -> reference.relation()
                        == ConfigurationReferenceInventory.Relation.GROUP_MEMBERSHIP_INHERITANCE_FIELD));

        var france = entity("Q142", "France", "Country");
        var saintMartin = entity("Q126125", "Saint-Martin", "Country");
        var frenchGuiana = entity("Q3769", "French Guiana", "Country");
        var guadeloupe = entity("Q17012", "Guadeloupe", "Country");
        var australia = entity("Q408", "Australia", "Country");
        var ashmore = entity("Q133888", "Ashmore and Cartier Islands", "Country");
        var antarctica = entity("Q51", "Antarctica", "Country");
        var local = new MediaValueData("Guadeloupe flag", "https://example.test/guadeloupe.svg", true);
        guadeloupe.put("currentFlag", List.of(local));
        var cards = List.of(france, saintMartin, frenchGuiana, guadeloupe, australia, ashmore, antarctica);
        String type = model.rootClass().declarationId();
        var groups = new TemplateGroupSnapshot(template.id(), template.name(), "", type, "", "members", "", "",
                false, List.of(
                        new TemplateGroupSnapshot.Node("tricolor", null, null, "White, red, blue",
                                List.of(new InstanceRef(type, "Q142"), new InstanceRef(type, "Q408")),
                                List.of(), List.of(), List.of(), null, Map.of("colors", List.of("white", "red", "blue"))),
                        new TemplateGroupSnapshot.Node("local", null, null, "Gold, green",
                                List.of(new InstanceRef(type, "Q3769"), new InstanceRef(type, "Q17012")),
                                List.of(), List.of(), List.of(), null, Map.of("colors", List.of("gold", "green")))));
        var storage = DomainStorage.in(directory);
        DatasourceModelFixture.copyTo(storage);
        var snapshot = storage.snapshotFile(model.name());
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(cards, List.of(), null, model, DomainSave.signature(model), List.of(groups)),
                null, List.of()), storage).write();
        Files.copy(new File(MODEL.getParentFile(), "countries.curation.json").toPath(),
                ManualCuration.fileForSnapshot(snapshot).toPath());

        var reopened = DomainCatalog.open(snapshot, storage.modelFile(model.name()), storage);
        var loaded = reopened.instances().stream().filter(card -> card.typeName().equals("Country"))
                .collect(Collectors.toMap(Viewable::getIdentifier, card -> card));
        var schema = reopened.fieldSchema("Country");
        var saintMartinFields = FieldSet.of(loaded.get("Q126125"), schema);
        var ashmoreFields = FieldSet.of(loaded.get("Q133888"), schema);
        var guianaFields = FieldSet.of(loaded.get("Q3769"), schema);
        var guadeloupeFields = FieldSet.of(loaded.get("Q17012"), schema);
        assertSame(loaded.get("Q142"), saintMartinFields.read("usesTheFlagOf"));
        assertSame(loaded.get("Q408"), ashmoreFields.read("usesTheFlagOf"));
        assertEquals(List.of("white", "red", "blue"), saintMartinFields.read("flagColors"));
        assertEquals(List.of("white", "red", "blue"), ashmoreFields.read("flagColors"));
        assertEquals(List.of("gold", "green"), guianaFields.read("flagColors"));
        assertEquals(List.of("gold", "green"), guadeloupeFields.read("flagColors"));
        assertEquals(local.mediaUrl(), ((MediaValue) ((List<?>) guadeloupeFields.read("currentFlag")).getFirst()).mediaUrl());
        var outline = ConfiguredGroups.bindingForGroupClass(reopened.groupRootBindings(), template.name());
        assertEquals(Map.of("White, red, blue", Set.of("Q142", "Q126125", "Q408", "Q133888"),
                        "Gold, green", Set.of("Q3769", "Q17012")),
                outline.root().getChildren().stream().collect(Collectors.toMap(Viewable::getDisplayName, group ->
                        group.getMembers().stream().map(Viewable::getIdentifier).collect(Collectors.toSet()))));
    }

    @Test void exactFlagColorSetsReopenAsGroupsWithWikipediaEvidence(@TempDir File directory) throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var evidence = model.groupTemplates().stream().filter(template -> template.name().equals("Wikipedia flag color evidence"))
                .findFirst().orElseThrow();
        var ireland = entity("Q27", "Ireland", "Country");
        ireland.put("flagColors", List.of("green", "white", "orange"));
        var niger = entity("Q1032", "Niger", "Country");
        niger.put("flagColors", List.of("orange", "white", "Green", "white"));
        var other = entity("Q30", "Other flag", "Country");
        other.put("flagColors", List.of("orange", "white"));
        var unknown = entity("Q17012", "Unverified flag", "Country");
        String type = model.rootClass().declarationId();
        var source = new SourceRef("Wikipedia", "Flag colour list",
                "https://example.test/flag-colours#group", "");
        var savedEvidence = new TemplateGroupSnapshot(evidence.id(), evidence.name(), "", type, "", "members", "", "",
                false, List.of(new TemplateGroupSnapshot.Node("source-colors", null, null, "White, gold, green",
                        List.of(new InstanceRef(type, "Q27"), new InstanceRef(type, "Q1032"), new InstanceRef(type, "Q17012")),
                        List.of(), List.of(), List.of(), source, Map.of("colors", List.of("white", "gold", "green")))));
        var storage = DomainStorage.in(directory);
        DatasourceModelFixture.copyTo(storage);
        var snapshot = storage.snapshotFile(model.name());
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(ireland, niger, other, unknown), List.of(), null, model,
                        DomainSave.signature(model), List.of(savedEvidence)), null, List.of()), storage).write();
        var loaded = DomainCatalog.open(snapshot, storage.modelFile(model.name()), storage);
        var outline = ConfiguredGroups.bindingForGroupClass(loaded.groupRootBindings(), "Flag color combinations");
        assertEquals(Map.of("Green, orange, white", Set.of("Q27", "Q1032"),
                        "Orange, white", Set.of("Q30"), "Colours to verify", Set.of("Q17012")),
                outline.root().getChildren().stream().collect(Collectors.toMap(Viewable::getDisplayName,
                        group -> group.getMembers().stream().map(Viewable::getIdentifier).collect(Collectors.toSet()))));
        var exactGroup = outline.root().getChildren().stream()
                .filter(group -> group.getDisplayName().equals("Green, orange, white")).findFirst().orElseThrow();
        for (String id : List.of("Q27", "Q1032")) {
            var country = loaded.instancesOf("Country").stream().filter(value -> value.getIdentifier().equals(id))
                    .findFirst().orElseThrow();
            var fields = FieldSet.of(country, loaded.fieldSchema("Country"));
            assertNull(fields.field("wikipediaFlagColorCombination"));
            assertEquals(List.of(exactGroup), fields.read("flagColorCombination"));
        }
        var evidenceOutline = ConfiguredGroups.bindingForGroupClass(loaded.groupRootBindings(), evidence.name());
        var evidenceGroup = evidenceOutline.root().getChildren().stream()
                .filter(group -> group.getDisplayName().equals("White, gold, green")).findFirst().orElseThrow();
        assertEquals(Set.of("Q27", "Q1032", "Q17012"), evidenceGroup.getMembers().stream()
                .map(Viewable::getIdentifier).collect(Collectors.toSet()));
        assertEquals(List.of(source.recordUrl()), ((LinkedTextSequence) FieldSet.of(evidenceGroup)
                .read(GroupSource.FIELD.name())).urls());
        assertEquals(List.of(evidence.id()), ProjectLoad.read(snapshot).templateGroups().stream()
                .map(TemplateGroupSnapshot::templateId).toList());
    }

    @Test void thePopulationPlanCompilesAllFourTableSources() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        assertTrue(model.rootClass().seedQids().isEmpty());
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var baseline = plan.step(SourceBindingTarget.classPopulation("Country"));
        var additional = plan.steps(SourceBindingTarget.additionalClassPopulation("Country"));
        assertEquals(WikipediaTablePopulationOperation.ID, baseline.recipe().operationId());
        assertEquals("ISO 3166-1", baseline.recipe().parameter("article"));
        assertEquals("Exclude cell text", baseline.recipe().parameter("filterComparison"));
        assertEquals("TW", baseline.recipe().parameter("filterValues"));
        assertEquals(List.of("List of sovereign states and dependent territories by continent",
                "ISO 3166-2:BQ", "ISO 3166-2:SH", "List of states with limited recognition"), additional.stream()
                .map(step -> step.recipe().parameter("article")).toList());
        assertEquals("Linked article title", additional.getFirst().recipe().parameter("filterComparison"));
        assertEquals(List.of("Taiwan", "Kosovo", "Akrotiri and Dhekelia", "Ashmore and Cartier Islands",
                "Coral Sea Islands", "Clipperton Island"),
                List.of(additional.getFirst().recipe().parameter("filterValues").split(" \\| ")));
        assertEquals(List.of("BQ-BO | BQ-SA | BQ-SE", "SH-AC | SH-HL | SH-TA"),
                additional.subList(1, 3).stream().map(step -> step.recipe().parameter("filterValues")).toList());
        var recognition = additional.getLast().recipe();
        assertEquals("Name", recognition.parameter("column"));
        assertEquals("Name", recognition.parameter("filterColumn"));
        assertEquals("Linked article title", recognition.parameter("filterComparison"));
        assertEquals("Abkhazia | Northern Cyprus | Somaliland | South Ossetia | Transnistria",
                recognition.parameter("filterValues"));
        assertTrue(additional.stream().allMatch(step ->
                step.recipe().operationId().equals(WikipediaTablePopulationOperation.ID)));
    }

    @Test void configuredGroupRecordsAndTerritoryLinksResolveToTheSavedCountryCards(@TempDir File directory)
            throws Exception {
        var store = new GeneratedProjectModelStore();
        var model = store.load(MODEL);
        var groupClass = model.findClass("CountryGroup");
        var template = model.groupTemplates().stream()
                .filter(value -> value.source(model) == groupClass).findFirst().orElseThrow();
        assertEquals("members", template.membersField());
        var memberField = groupClass.fields().stream().filter(field -> "members".equals(field.name()))
                .findFirst().orElseThrow();
        assertEquals("Country", memberField.entityClassName());
        assertEquals(FieldCardinality.COLLECTION, memberField.cardinality());

        var curationFile = new File(MODEL.getParentFile(), "countries.curation.json");
        var curation = new ManualCuration(curationFile).load();
        var roster = curation.instances().stream()
                .flatMap(group -> group.fields().stream())
                .flatMap(field -> field.references().stream()).map(CuratedInstance.Reference::id).toList();
        assertEquals(265, roster.size());
        assertEquals(265, Set.copyOf(roster).size(), "groups partition the roster");
        var pool = roster.stream().map(id -> {
            var country = new WikidataDynamicObject(id, id);
            country.type("Country");
            return country;
        }).toList();

        var field = model.rootClass().fields().stream().filter(value -> "territories".equals(value.name()))
                .findFirst().orElseThrow();
        assertEquals("Country", field.entityClassName());
        assertEquals(FieldRenderMode.REFERENCE, field.renderMode());

        var storage = DomainStorage.in(directory);
        DatasourceModelFixture.copyTo(storage);
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        store.save(model, modelFile);
        Files.copy(curationFile.toPath(), ManualCuration.fileForSnapshot(snapshot).toPath());
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model), null, List.of()), storage).write();
        var reopened = DomainCatalog.openProject(snapshot, modelFile, storage);
        assertEquals(265, reopened.instancesOf("Country").size());
        assertTrue(reopened.instancesOf("Country").stream().allMatch(card ->
                card.directClassNames().equals(Set.of("Country"))));
        assertEquals(4, reopened.instancesOf("CountryGroup").size());
        assertTrue(reopened.servedTypes().contains("Country"));
        assertFalse(reopened.servedTypes().contains("CountryGroup"));
        assertFalse(reopened.quizInputTypes().contains("CountryGroup"));
        var outline = reopened.groupRoot("Country").getChildren().iterator().next();
        assertEquals(Map.of("UN members", 193, "Other countries", 3, "Territories and special areas", 61,
                        "Non-UN states with limited recognition", 8),
                outline.getChildren().stream().collect(Collectors.toMap(ViewableGroup::getDisplayName,
                        group -> group.getMembers().size())));
        var limitedRecognition = outline.getChildren().stream()
                .filter(group -> group.getDisplayName().equals("Non-UN states with limited recognition"))
                .findFirst().orElseThrow();
        assertEquals(Set.of("Q31354462", "Q1246", "Q23681", "Q219060", "Q34754", "Q23427", "Q865", "Q907112"),
                limitedRecognition.getMembers().stream().map(Viewable::getIdentifier).collect(Collectors.toSet()));
        var territories = outline.getChildren().stream()
                .filter(group -> group.getDisplayName().equals("Territories and special areas"))
                .findFirst().orElseThrow();
        assertTrue(territories.getMembers().stream().anyMatch(card -> card.getIdentifier().equals("Q6250")));
        for (var group : outline.getChildren()) {
            assertTrue(reopened.instancesOf("CountryGroup").contains(group.description()));
            assertNotSame(group.description(), group.groupCardTarget());
        }

        var byId = reopened.instancesOf("Country").stream().collect(Collectors.toMap(Viewable::getIdentifier,
                value -> value));
        var allTerritories = reopened.instancesOf("Country").stream()
                .flatMap(country -> {
                    var value = FieldSet.of(country, reopened.fieldSchema("Country")).read("territories");
                    return value instanceof List<?> values ? values.stream() : Stream.empty();
                })
                .map(Viewable.class::cast).map(Viewable::getIdentifier).toList();
        assertEquals(59, allTerritories.size());
        assertEquals(59, Set.copyOf(allTerritories).size());
        for (var pair : Map.of("Q408", Set.of("Q133888", "Q31063", "Q36004", "Q172216", "Q131198", "Q31057"),
                "Q27561", Set.of("Q25396", "Q25528", "Q26180"),
                "Q192184", Set.of("Q34497", "Q46197", "Q220982"),
                "Q35", Set.of("Q223", "Q4628")).entrySet()) {
            var fields = FieldSet.of(byId.get(pair.getKey()), reopened.fieldSchema("Country"));
            List<?> links = assertInstanceOf(List.class, fields.read("territories"));
            assertEquals(pair.getValue(), Set.copyOf(links.stream().map(Viewable.class::cast)
                    .map(Viewable::getIdentifier).toList()));
            for (Object link : links) {
                var member = assertInstanceOf(Viewable.class, link);
                assertSame(byId.get(member.getIdentifier()), member);
            }
        }
    }

    @Test void theOutlineIsReadFromNaturalEarthByTheIsoCodeField() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var outline = model.rootClass().fields().stream().filter(field -> "outline".equals(field.name()))
                .findFirst().orElseThrow();
        var recipe = outline.sourceBindings().getFirst().recipe();
        assertEquals(NaturalEarthDatasourceProvider.ID, recipe.providerId());
        assertEquals("isoCode", recipe.parameter(NaturalEarthDatasourceProvider.CODE_FIELD));
        assertEquals("P297", model.rootClass().fields().stream().filter(field -> "isoCode".equals(field.name()))
                .findFirst().orElseThrow().mapping().propertyPid());
        assertEquals(EntityBound.instancesOf("Q35657"), model.findClass("USState").membership());
    }

    /** Saved legacy figures are curation that fills an empty value; the field itself reads
     *  Wikidata, so nothing in the model is a hand-entered source. */
    @Test void populationReadsWikidataAndTheSavedFiguresOnlyFillGaps() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        for (String className : List.of("Country", "USState")) {
            var population = model.findClass(className).fields().stream()
                    .filter(field -> "population".equals(field.name())).findFirst().orElseThrow();
            var recipe = population.sourceBindings().getFirst().recipe();
            assertEquals(WikidataDatasourceProvider.LATEST_DATED_QUANTITY, recipe.operationId(), className);
            assertEquals("P1082", recipe.parameter("property"), className);
            assertEquals("P585", recipe.parameter(WikidataDatasourceProvider.DATE_QUALIFIER), className);
            assertEquals(FieldSourceType.DATASOURCE, population.mapping().sourceType(), className);
        }
        String curation = java.nio.file.Files.readString(
                new File("../data/wikidata/countries/countries.curation.json").toPath());
        assertFalse(curation.contains("\"OVERRIDE\""), "saved figures never replace a Wikidata value");
        assertTrue(curation.contains("\"FILL_IF_EMPTY\""));
    }

    @Test void currentFlagsUseTheDirectWikidataImageField() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        for (String type : List.of("Country", "USState")) {
            var flag = model.findClass(type).fields().stream()
                    .filter(field -> "currentFlag".equals(field.name())).findFirst().orElseThrow();
            assertEquals(FieldType.IMAGE, flag.type());
            assertEquals("P41", flag.mapping().propertyPid());
            assertFalse(model.findClass(type).fields().stream().anyMatch(field -> "flag".equals(field.name())));
        }
    }

    @Test void sharedFlagsAreKeptAsSourceData() {
        var curation = ManualCuration.forSnapshot(new File(MODEL.getParentFile(), "countries.snapshot.json"));
        var territories = Set.of("Q37362", "Q133888", "Q172216", "Q161258");
        assertFalse(curation.corrections().stream().anyMatch(correction ->
                "currentFlag".equals(correction.field()) && territories.contains(correction.qid())
                        && correction.authoritative()
                        && (correction.value() == null || List.of().equals(correction.value()))));
    }

    @Test void handPickedFlagSelectionsAndPopulationCorrectionsWorkOnAReopenedSnapshot(
            @TempDir File directory) throws Exception {
        var store = new GeneratedProjectModelStore();
        var model = store.load(MODEL);
        var sources = ManualCuration.forSnapshot(new File(MODEL.getParentFile(), "countries.snapshot.json"));
        var corrections = sources.corrections().stream()
                .filter(correction -> correction.field().equals("population")).toList();
        assertEquals(233, corrections.stream().filter(correction -> "Country".equals(correction.type())).count());
        assertEquals(50, corrections.stream().filter(correction -> "USState".equals(correction.type())).count());
        assertTrue(corrections.stream().allMatch(correction -> correction.policy() == CorrectionPolicy.FILL_IF_EMPTY
                && correction.qid().equals(correction.source().entityId())
                && "P1082".equals(correction.source().propertyId())));
        String birds = "Flag objects / Birds";
        String crescents = "Flag objects / Crescents";
        String stateDesign = "Flag objects / Design (US states)";
        assertEquals(304, model.selections().stream().filter(s -> s.name().startsWith("Flag objects / ")).count());
        assertTrue(model.selections().stream().allMatch(PopulationSelection.class::isInstance));
        assertTrue(((PopulationSelection) model.findSelection(birds)).instanceQids().contains("Q79"));
        assertTrue(((PopulationSelection) model.findSelection(crescents)).instanceQids().contains("Q43"));
        assertTrue(((PopulationSelection) model.findSelection(stateDesign)).instanceQids().contains("Q173"));

        var storage = DomainStorage.in(directory);
        DatasourceModelFixture.copyTo(storage);
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        Files.createDirectories(modelFile.toPath().getParent());
        Files.copy(ManualCuration.fileForSnapshot(new File(MODEL.getParentFile(), snapshot.getName())).toPath(),
                ManualCuration.fileForSnapshot(snapshot).toPath());
        var afghanistan = new WikidataDynamicObject("Q889", "Afghanistan");
        afghanistan.type("Country");
        var egypt = new WikidataDynamicObject("Q79", "Egypt");
        egypt.type("Country");
        var alabama = new WikidataDynamicObject("Q173", "Alabama");
        alabama.type("USState");
        alabama.put("population", 10L);
        store.save(model, modelFile);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(afghanistan, egypt, alabama), snapshot, model);

        var reopened = DomainCatalog.openProject(snapshot, modelFile, storage);
        var country = reopened.instances().stream().filter(view -> "Q889".equals(view.getIdentifier()))
                .findFirst().orElseThrow();
        var state = reopened.instances().stream().filter(view -> "Q173".equals(view.getIdentifier()))
                .findFirst().orElseThrow();
        assertEquals(41_454_761L, ((Number) FieldSet.of(country, reopened.fieldSchema("Country"))
                .read("population")).longValue());
        assertEquals(10L, ((Number) FieldSet.of(state, reopened.fieldSchema("USState"))
                .read("population")).longValue());
        assertEquals(List.of("Q79"), reopened.selectionMembers(birds).stream().map(Viewable::getIdentifier).toList());
        assertEquals(List.of("Q173"), reopened.selectionMembers(stateDesign).stream().map(Viewable::getIdentifier).toList());
    }
}
