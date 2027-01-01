package quiz.web;

import aux.FlexibleDate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.BasicAuthenticator;
import dataset.DomainStorage;
import domain.build.GenerationPipeline;
import domain.compile.transform.PoolCopy;
import domain.compile.transform.ProductCompiler;
import domain.compile.transform.ModelInverts;
import domain.config.DatasourceModelFixture;
import domain.config.FieldCardinality;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.FieldProductionKind;
import domain.config.OnDemandFields;
import domain.datasource.Datasources;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthMapFixture;
import domain.datasource.naturalearth.NaturalEarthDatasourceProvider;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import domain.runtime.WikidataDynamicObject;
import domain.transform.EditableGroup;
import domain.transform.FacetGroup;
import domain.workbench.modelbuilder.web.ModelBuilderAuth;
import objectview.field.TypedMapEntries;
import objectview.group.ViewableGroup;
import objectview.ViewableAdapter;
import objectview.annotations.Reference;
import objectview.field.LinkedTextSequence;
import objectview.field.FieldSet;
import objectview.media.MediaValueData;
import objectview.plan.ScalarText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quiz.web.sources.DomainModelSource;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SavedQuizzesTest {
    private static final String TITLE = "Names & places + people";
    private static final String PLAY = "/api/saved-quizzes/play";
    private static final String SAVE = "/api/quiz-setup/save";
    private static final String TRY = "/api/quiz-setup/try";
    private static final String LIST = "/api/saved-quizzes";
    private static final String DELETE = "/api/saved-quizzes/delete";

    @TempDir Path directory;

    @Test void sixPaintersCanBeOrderedByBirthDateInEitherOrderWithinATie() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var model = new GeneratedProjectModelStore()
                .load(Path.of("../data/wikidata/painting/painting.model.json").toFile());
        var cards = new ArrayList<WikidataDynamicObject>();
        var dates = List.of("", "1452-04-15", "1564-01-02", "1564-01-02", "1571-09-29", "1593-07-08",
                "1606-07-15", "1712-02-13");
        for (int i = 0; i < dates.size(); i++) {
            var card = painterWithWorks("Q" + (i + 1), "Painter " + (i + 1));
            card.put("sitelinkCount", 100 - i);
            if (!dates.get(i).isEmpty()) card.put("dateOfBirth", FlexibleDate.parse(dates.get(i)));
            cards.add(card);
        }
        var domain = ProductCompiler.compile(model, cards);
        var desktop = SavedQuizzes.forDomain(storage, "Painting", domain);
        var settings = (ObjectNode) ViewableJson.mapper().readTree("""
                {"name":"Birth dates","className":"Painter","mode":"ORDERING",
                 "queryFields":["@view:display"],"size":2,
                 "ordering":{"sort":[{"field":"dateOfBirth","direction":"ASCENDING"}],"cardsPerRound":6},
                 "topN":{"field":"sitelinkCount","limit":7}}
                """);
        var draft = ViewableJson.mapper().treeToValue(settings, SavedQuizzes.Definition.class);
        desktop.save(new SavedQuizzes.SaveRequest("Painting", draft, null));
        assertEquals(draft, desktop.find("Painting", "Birth dates"));

        var store = new ViewableStore();
        DomainModelSource.register(store, "Painting", domain);
        var web = new SavedQuizzes(storage, store, Map.of("Painting", List.of("Painter")));
        var reopened = web.find("Painting", "Birth dates");
        assertEquals(draft.ordering(), reopened.ordering());
        assertEquals(draft.topN(), reopened.topN());
        var game = assertInstanceOf(OrderingGame.class, web.play("Painting", reopened));
        assertEquals(1, game.itemCount(), "Only complete rounds are playable");
        var byId = game.rounds().getFirst().stream()
                .collect(Collectors.toMap(OrderingGame.Item::id, item -> item));
        assertEquals(Set.of("Q2", "Q3", "Q4", "Q5", "Q6", "Q7"), byId.keySet());
        var ordered = new ArrayList<>(List.of("Q2", "Q3", "Q4", "Q5", "Q6", "Q7").stream().map(byId::get).toList());
        assertTrue(OrderingGame.inOrder(ordered));
        assertEquals(byId.get("Q3").rank(), byId.get("Q4").rank());
        java.util.Collections.swap(ordered, 1, 2);
        assertTrue(OrderingGame.inOrder(ordered), "The two painters born on the same day can be swapped");
        java.util.Collections.swap(ordered, 0, 1);
        assertFalse(OrderingGame.inOrder(ordered));
        var payload = ViewableJson.mapper().valueToTree(game).path("rounds").get(0);
        assertEquals(6, payload.size());
        assertFalse(payload.get(0).has("viewable"));
        assertEquals("@view:display", payload.get(0).path("prompts").get(0).path("name").asText());
        assertEquals(1, payload.get(0).path("sortValues").size());

        settings.remove("topN");
        var all = ViewableJson.mapper().treeToValue(settings, SavedQuizzes.Definition.class);
        assertEquals(1, desktop.playOrdering("Painting", all).itemCount());
    }

    @Test void paintingQuizRequiresTheWorkClueAndPersistsItsDisplayLimit() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var model = new GeneratedProjectModelStore()
                .load(Path.of("../data/wikidata/painting/painting.model.json").toFile());
        var painter = painterWithWorks("Q1", "Painter with images");
        var empty = painterWithWorks("Q2", "Painter without works");
        var unillustrated = painterWithWorks("Q3", "Painter without an illustrated work");
        var ermine = new WikidataDynamicObject("Q474338", "Lady with an Ermine");
        var other = new WikidataDynamicObject("Q4", "Other work");
        var noImage = new WikidataDynamicObject("Q5", "Work without an image");
        List.of(ermine, other, noImage).forEach(work -> work.type("Painting"));
        String original = "https://commons.wikimedia.org/wiki/Special:FilePath/"
                + "Lady%20with%20an%20Ermine%20-%20Leonardo%20da%20Vinci%20-%20Google%20Art%20Project.jpg";
        String second = "https://example.test/other.jpg";
        ermine.put("image", new MediaValueData("Lady with an Ermine", original, false));
        other.put("image", new MediaValueData("Other work", second, false));
        painter.put("works", List.of(ermine, other));
        unillustrated.put("works", List.of(noImage));
        var domain = ProductCompiler.compile(model, List.of(painter, empty, unillustrated, ermine, other, noImage));
        var store = new ViewableStore();
        DomainModelSource.register(store, "Painting", domain);
        var classes = Map.of("Painting", List.of("Painter"));
        var quizzes = new SavedQuizzes(storage, store, classes);
        var definition = (ObjectNode) ViewableJson.mapper().readTree("""
                {"name":"Identify the painter","className":"Painter","mode":"LIST",
                 "queryFields":["works.image","nativeName"],"answerFields":["@view:display"],"size":10}
                """);
        var all = ViewableJson.mapper().treeToValue(definition, SavedQuizzes.Definition.class);
        var defaultGame = assertInstanceOf(Quiz.class, quizzes.generate("Painting", all));
        assertEquals(1, defaultGame.itemCount());
        assertEquals("Painter", defaultGame.ask());
        assertTrue(defaultGame.classAnswer());
        assertEquals("Painter with images", defaultGame.questions().getFirst().answer());
        assertEquals(List.of(original + "?width=500", second),
                defaultGame.questions().getFirst().prompts().getFirst().values());

        quizzes.save(new SavedQuizzes.SaveRequest("Painting", all, null));
        var desktop = SavedQuizzes.forDomain(storage, "Painting", domain);
        var originalDraft = desktop.definitions("Painting").getFirst();
        assertEquals(all, originalDraft);
        definition.putObject("promptLimits").put("works.image", 1);
        var one = ViewableJson.mapper().treeToValue(definition, SavedQuizzes.Definition.class);
        assertEquals(1, desktop.save(new SavedQuizzes.SaveRequest("Painting", one, originalDraft)).count());
        var reopened = new SavedQuizzes(storage, store, classes);
        var saved = reopened.find("Painting", "Identify the painter");
        assertEquals(Map.of("works.image", 1), saved.promptLimits());
        var limitedGame = assertInstanceOf(Quiz.class, reopened.play("Painting", saved));
        assertEquals(1, limitedGame.itemCount());
        assertEquals(List.of(original + "?width=500"), limitedGame.questions().getFirst().prompts().getFirst().values());
        assertEquals(2, ((List<?>) painter.get("works")).size());
    }

    private static WikidataDynamicObject painterWithWorks(String qid, String label) {
        var painter = new WikidataDynamicObject(qid, label);
        painter.type("Painter");
        painter.put("nativeName", label);
        painter.put("works", List.of());
        return painter;
    }

    @Test void topNShortlistsWithinTheGroupBeforeCheckingCluesAndLimitsQuestionsSeparately() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var modelFile = Path.of("../data/wikidata/painting/painting.model.json").toFile();
        var model = new GeneratedProjectModelStore().load(modelFile);
        var cubism = new WikidataDynamicObject("Q42934", "Cubism");
        cubism.type("Movement");
        var missing = painterWithWorks("Q1", "Highest, no work image");
        var first = painterWithWorks("Q2", "First tied painter");
        var second = painterWithWorks("Q3", "Second tied painter");
        var below = painterWithWorks("Q4", "Below cutoff");
        var outside = painterWithWorks("Q5", "Outside the group");
        var unranked = painterWithWorks("Q6", "No rank");
        var scores = Map.of(missing, 500, first, 300, second, 300, below, 100, outside, 900);
        scores.forEach((card, value) -> card.put("sitelinkCount", value));
        scores.keySet().forEach(card -> card.put("dateOfBirth", new FlexibleDate(card == second ? 1564 : 1600)));
        cubism.put("painters", List.of(missing, first, second, below, unranked));
        var pool = new ArrayList<>(List.of(cubism, missing, first, second, below, outside, unranked));
        for (var painter : List.of(first, second, below, outside, unranked)) {
            var work = new WikidataDynamicObject(painter.qid() + "0", "Painting by " + painter.getDisplayName());
            work.type("Painting");
            work.put("image", new MediaValueData(work.getDisplayName(), "https://example.test/" + work.qid() + ".jpg", false));
            painter.put("works", List.of(work));
            pool.add(work);
        }
        ModelInverts.apply(model, pool, null);
        var pipeline = new GenerationPipeline();
        var previewRanks = new LinkedHashMap<String, String>();
        try (var runtime = pipeline.buildRuntime(model)) {
            pipeline.materialize(runtime, PoolCopy.deepCopy(pool)).stream()
                    .filter(card -> card.typeName().equals("Painter"))
                    .forEach(card -> previewRanks.put(card.getIdentifier(),
                            ScalarText.of(FieldSet.of(card).read("sitelinkRank"))));
        }
        var snapshot = storage.snapshotFile("Painting");
        Files.createDirectories(snapshot.toPath().getParent());
        var groups = ConfiguredGroups.snapshotTemplates(model, ProductCompiler.compile(model, pool));
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(pool, snapshot, model,
                List.of(), null, null, List.of(), groups);
        assertTrue(values(ViewableJson.mapper().readTree(snapshot).path("entities").get(1))
                        .noneMatch(card -> card.path("fields").has("sitelinkRank")),
                "The numeric ranks must be projected from saved counts");
        var reopened = DomainCatalog.open(snapshot, modelFile, storage);
        var rankField = reopened.fieldSchema("Painter");
        var ranks = new LinkedHashMap<String, Object>();
        reopened.instancesOf("Painter").forEach(card ->
                ranks.put(card.getIdentifier(), FieldSet.of(card, rankField).read("sitelinkRank")));
        assertEquals(ranks.keySet(), previewRanks.keySet());
        ranks.forEach((qid, rank) -> assertEquals(ScalarText.of(rank), previewRanks.get(qid), qid));
        assertEquals(1, ranks.get("Q5"), "a painter outside Cubism is still part of the class ranking");
        assertEquals(2, ranks.get("Q1"), "a painter without a clue is still ranked");
        assertEquals(3, ranks.get("Q2"), "equal counts sort by card identity");
        assertEquals(4, ranks.get("Q3"));
        assertEquals(5, ranks.get("Q4"));
        assertNull(ranks.get("Q6"));
        var store = new ViewableStore();
        DomainModelSource.register(store, "Painting", reopened);
        var group = store.rootGroup(new ViewableStore.Address("Painting", "Painter")).getChildren().stream()
                .flatMap(branch -> branch.getChildren().stream()).filter(node -> "Cubism".equals(node.getName()))
                .findFirst().orElseThrow().getFullName();
        var server = new ViewableHttpServer(store, storage).savedQuizzes(storage, Map.of("Painting", List.of("Painter")),
                new BasicAuthenticator("quiz test") {
                    @Override public boolean checkCredentials(String user, String password) {
                        return user.equals("test") && password.equals("editor");
                    }
                });
        var request = (ObjectNode) ViewableJson.mapper().readTree("""
                {"domain":"Painting","quiz":{"name":"Top Cubist painters","className":"Painter","mode":"LIST",
                 "queryFields":["works.image"],"answerFields":["@view:display"],"size":1,
                 "topN":{"field":"sitelinkCount","limit":3}}}
                """);
        var quiz = (ObjectNode) request.get("quiz");
        quiz.put("group", group);
        var topN = (ObjectNode) quiz.get("topN");
        var quizFile = storage.directory("Painting").toPath().resolve("quizzes.json");
        Files.writeString(quizFile, "[" + quiz + "]");
        server.start(0);
        try (var client = HttpClient.newHttpClient()) {
            var fields = json(get(client, server, "/api/fields?type=Painting%3APainter"));
            assertTrue(values(fields).flatMap(field -> values(field.path("sortFields")))
                    .map(field -> field.path("field").asText()).collect(Collectors.toSet())
                    .containsAll(Set.of("sitelinkCount", "sitelinkRank", "dateOfBirth")));
            var play = PLAY + "?domain=Painting&name=Top%20Cubist%20painters";
            var before = json(get(client, server, play));
            assertEquals(Set.of("First tied painter", "Second tied painter"),
                    values(before.path("choices")).map(choice -> choice.path("label").asText()).collect(Collectors.toSet()));
            request.set("original", quiz.deepCopy());
            var saved = post(client, server, request.toString(), true);
            assertEquals(200, saved.statusCode(), saved.body());
            var canonical = json(saved).path("quiz").path("topN");
            assertEquals(ViewableJson.mapper().readTree("""
                    {"limit":3,"sort":[{"field":"sitelinkCount","direction":"DESCENDING"}]}
                    """), canonical);
            assertEquals(canonical, ViewableJson.mapper().readTree(quizFile.toFile()).get(0).path("topN"));
            var game = json(get(client, server, play));
            assertEquals(1, game.path("questions").size());
            assertEquals("Painter", game.path("ask").asText());
            assertTrue(game.path("classAnswer").asBoolean());
            assertEquals(Set.of("First tied painter", "Second tied painter"),
                    values(game.path("choices")).map(choice -> choice.path("label").asText()).collect(Collectors.toSet()));

            topN.put("limit", 2);
            quiz.put("size", 10);
            var trial = json(post(client, server, TRY, request.toString(), false)).path("game");
            assertEquals(1, trial.path("questions").size());
            assertEquals("First tied painter", trial.path("questions").get(0).path("answer").asText());

            topN.remove("field");
            var sort = topN.putArray("sort");
            sort.addObject().put("field", "sitelinkCount").put("direction", "DESCENDING");
            sort.addObject().put("field", "dateOfBirth").put("direction", "ASCENDING");
            var byDate = json(post(client, server, TRY, request.toString(), false)).path("game");
            assertEquals("Second tied painter", byDate.path("questions").get(0).path("answer").asText());

            quiz.put("mode", "PAIRS");
            topN.put("limit", 10);
            trial = json(post(client, server, TRY, request.toString(), false)).path("game");
            assertEquals(Set.of("First tied painter", "Second tied painter", "Below cutoff"),
                    values(trial.path("pairs")).map(pair -> pair.path("answer").asText()).collect(Collectors.toSet()));
            ((ObjectNode) sort.get(0)).put("field", "works.image");
            assertEquals(400, post(client, server, TRY, request.toString(), false).statusCode());
        } finally {
            server.stop();
        }
    }

    @Test void savedCountriesQuizzesUseCurrencyMapKeys() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var countriesFiles = Path.of("../data/wikidata/countries");
        var model = new GeneratedProjectModelStore().load(countriesFiles.resolve("countries.model.json").toFile());
        var detailKey = new domain.config.GeneratedFieldModel();
        detailKey.name("key");
        detailKey.type(domain.datasource.schema.FieldType.STRING);
        model.findClass("CurrencyDetails").fields().add(detailKey);
        var euro = new WikidataDynamicObject("Q4916", "Euro");
        euro.type("Currency");
        var rand = new WikidataDynamicObject("Q181907", "Rand");
        rand.type("Currency");
        var first = new WikidataDynamicObject("euro-details", "Euro details");
        first.type("CurrencyDetails");
        var second = new WikidataDynamicObject("rand-details", "Rand details");
        second.type("CurrencyDetails");
        first.put("key", "France detail");
        second.put("key", "South Africa detail");
        first.put("status", List.of(new WikidataDynamicObject("Q132555", "de jure")));
        second.put("status", List.of(new WikidataDynamicObject("Q712144", "de facto")));
        var pool = new ArrayList<>(List.of(euro, rand, first, second));
        for (int i = 0; i < 5; i++) {
            var country = new WikidataDynamicObject("Q" + (100 + i), "Fixture " + i);
            country.type("Country");
            country.put("currentFlag", new MediaValueData("Flag " + i, "https://example.test/flag" + i + ".svg", true));
            country.put("currencies", switch (i) {
                case 0 -> Map.of(euro, first);
                case 1 -> Map.of(euro, first, rand, second);
                default -> Map.of(rand, second);
            });
            pool.add(country);
        }
        var store = new ViewableStore();
        var domains = new LinkedHashMap<String, List<String>>();
        var domain = ProductCompiler.compile(model, pool);
        domains.put("Countries", DomainModelSource.register(store, "Countries", domain));
        var country = domain.instancesOf("Country").stream()
                .filter(card -> "Q100".equals(card.getIdentifier())).findFirst().orElseThrow();

        var detailOnly = objectview.viewconfig.ViewConfig.leaf();
        var details = objectview.viewconfig.ViewConfig.leaf();
        details.addField("status", objectview.viewconfig.ViewConfig.leaf());
        detailOnly.addField("currencies", details);
        var map = new ViewableJson(domain::fieldSchema).servedMember(country, country, detailOnly, "").fields().stream()
                .filter(field -> "currencies".equals(field.name())).findFirst().orElseThrow();
        org.junit.jupiter.api.Assertions.assertNull(map.entries().getFirst().key());
        assertEquals(List.of("de jure"), first.get("status"));
        var shownStatus = map.entries().getFirst().details().fields().getFirst();
        assertEquals("de jure", shownStatus.links().getFirst().text());
        assertTrue(shownStatus.links().stream()
                .anyMatch(link -> "https://www.wikidata.org/wiki/Q132555".equals(link.url())));
        var folder = Files.createDirectories(storage.directory("Countries").toPath());
        Files.writeString(folder.resolve("quizzes.json"), """
                [
                  {"name":"Currency choices","className":"Country","mode":"ABCD","group":"",
                   "queryFields":["currentFlag"],"answerFields":["@view:display","currencies.@view:map-key"],"size":10},
                  {"name":"Shared currency","className":"Country","mode":"SIX_DEGREES","group":"",
                   "queryFields":["@view:display"],"answerFields":[],"size":10,
                   "sharedValueFields":["currencies.@view:map-key"]}
                ]
                """);
        var saved = new SavedQuizzes(storage, store, Map.of("Countries", List.of("Country")));
        var abcd = assertInstanceOf(Quiz.class, saved.generate("Countries", saved.find("Countries", "Currency choices")));
        assertTrue(abcd.itemCount() > 0);
        assertTrue(abcd.ask().contains("Currency"));
        assertFalse(abcd.ask().contains("currencies." + TypedMapEntries.KEY));
        assertTrue(abcd.questions().stream().allMatch(q -> q.answer().contains("Euro") || q.answer().contains("Rand")));
        assertTrue(abcd.questions().stream().noneMatch(q -> q.answer().contains("de jure") || q.answer().contains("de facto")));
        var game = assertInstanceOf(ConnectionGame.class,
                saved.generate("Countries", saved.find("Countries", "Shared currency")));
        assertTrue(game.itemCount() > 0);
        assertTrue(game.rounds().stream().flatMap(round -> round.steps().stream())
                .allMatch(step -> List.of("Shared Currency (Euro)", "Shared Currency (Rand)")
                        .contains(step.relationship())));

        var server = new ViewableHttpServer(store).domains(domains);
        server.start(0);
        try (var client = HttpClient.newHttpClient()) {
            var fields = json(get(client, server, "/api/fields?type=Countries:Country&path=currencies"));
            var status = values(fields).filter(field -> "status".equals(field.path("name").asText()))
                    .findFirst().orElseThrow();
            assertFalse(status.path("expandable").asBoolean());
            assertTrue(status.path("sharedValueConnection").asBoolean());
            var key = values(fields).filter(field -> TypedMapEntries.KEY.equals(field.path("name").asText()))
                    .findFirst().orElseThrow();
            assertEquals("Currency", key.path("label").asText());
            assertTrue(key.path("sharedValueConnection").asBoolean());
            assertFalse(key.path("expandable").asBoolean());
        } finally {
            server.stop();
        }
    }

    @Test void blindMapLayersShareEqualTerrainAndReopenTheDatasourceWhenRequested() throws IOException {
        var calls = new ArrayList<MapViewOperation.Appearance>();
        var shared = new MapViewOperation.Background("data:image/png;base64,AA==", 768, 384, true);
        var different = new MapViewOperation.Background("data:image/png;base64,AQ==", 768, 384, true);
        var method = new MapViewOperation() {
            @Override public String id() { return "fixture"; }
            @Override public String displayName() { return "Fixture map"; }
            @Override public Result open(String argument, SourceRuntimeServices services) {
                throw new AssertionError("The blind map must use the configured background");
            }
            @Override public Result openBlindMap(String argument, String extent, Appearance appearance,
                    SourceRuntimeServices services) {
                calls.add(appearance);
                var background = argument.equals("different") ? different : shared;
                return new Result("0 0 768 384", background, List.of("M0 0Z"),
                        null, List.of(1.0, 2.0), null, List.of(), null, null);
            }
        };
        var selection = new QuizMapClue.Selection("openMap", "world", "shaded-relief", true);
        var prepared = new QuizMapClue.Prepared(null, null, selection, method, null);
        var run = new QuizMapClue.Run();
        for (String argument : List.of("first", "second", "different")) prepared.clue(run, argument);

        assertTrue(calls.isEmpty());
        var firstLayer = run.drawing(0).layer();
        assertEquals(firstLayer, run.drawing(1).layer());
        assertNotEquals(firstLayer, run.drawing(2).layer());
        assertEquals(3, calls.size());

        assertEquals(new QuizMapClue.Layer(List.of("M0 0Z"), shared), run.layer(0));
        assertEquals(4, calls.size());
        assertEquals(new MapViewOperation.Appearance("shaded-relief", false), calls.getLast());
    }

    @Test void aBlindMapQuizSavesTheExtentAndServesAnonymousGeometryOnDemand() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        DatasourceModelFixture.copyTo(storage);
        var project = new GeneratedProjectModel();
        project.name("Map fixture");
        new GeneratedProjectModelStore().addSystemDatasourceClasses(project, storage);
        var type = project.getOrCreateClass("Country");
        project.rootClass(type);
        type.addField("savedCode", FieldType.STRING, FieldCardinality.SINGLE);
        var mapField = type.addField("openMap", FieldType.MAP_VIEW, FieldCardinality.SINGLE);
        mapField.mapping().productionKind(FieldProductionKind.ON_DEMAND);
        var recipe = new SourceRecipe(NaturalEarthDatasourceProvider.ID, NaturalEarthDatasourceProvider.COUNTRY,
                Map.of(NaturalEarthDatasourceProvider.CODE_FIELD, "savedCode"));
        mapField.sourceBindings().add(OnDemandFields.bind(project, type, mapField, recipe, Datasources.standard()));
        var hungary = new WikidataDynamicObject("Q28", "Hungary");
        hungary.type("Country");
        hungary.put("savedCode", "HU");
        var slovakia = new WikidataDynamicObject("Q214", "Slovakia");
        slovakia.type("Country");
        slovakia.put("savedCode", "SK");
        var missing = new WikidataDynamicObject("Q9999", "Missing code");
        missing.type("Country");

        var cache = NaturalEarthData.in(storage).cacheFile();
        Files.createDirectories(cache.getParent());
        Files.writeString(cache, """
                {"type":"FeatureCollection","features":[
                  {"type":"Feature","properties":{"ISO_A2":"HU","SUBUNIT":"Hungary","CONTINENT":"Europe"},
                   "geometry":{"type":"Polygon","coordinates":[[[16,45],[22,45],[22,48],[16,48],[16,45]]]}},
                  {"type":"Feature","properties":{"ISO_A2":"SK","SUBUNIT":"Slovakia","CONTINENT":"Europe"},
                   "geometry":{"type":"Polygon","coordinates":[[[16,48],[22,48],[22,50],[16,50],[16,48]]]}}]}
                """);
        NaturalEarthMapFixture.writeRelief(cache.getParent().getParent());
        var model = storage.modelFile(project.name());
        var snapshot = storage.snapshotFile(project.name());
        Files.createDirectories(model.toPath().getParent());
        new GeneratedProjectModelStore().save(project, model);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(
                List.of(hungary, slovakia, missing), snapshot, project, List.of());
        var instances = new ViewableStore();
        DomainModelSource.register(instances, project.name(), DomainCatalog.open(snapshot, model, storage));

        var classes = Map.of(project.name(), List.of("Country"));
        var saved = new SavedQuizzes(storage, instances, classes);
        var mapper = ViewableJson.mapper();
        var request = mapper.readValue("""
                {"domain":"Map fixture","quiz":{"name":"Country in context","className":"Country",
                "mode":"ABCD","group":"","queryFields":["openMap"],"answerFields":["@view:display"],"size":3,
                "mapClue":{"field":"openMap","extent":"world","background":"shaded-relief"}}}
                """, SavedQuizzes.SaveRequest.class);
        assertEquals(2, saved.save(request).count());

        var definition = new SavedQuizzes(storage, instances, classes).find(project.name(), "Country in context");
        assertEquals(List.of("openMap"), definition.queryFields());
        assertEquals("world", definition.mapClue().extent());
        for (String mode : List.of("LIST", "ABCD")) {
            var relief = mapper.readValue("""
                    {"domain":"Map fixture","quiz":{"name":"Relief %s","className":"Country",
                     "mode":"%s","group":"","queryFields":["openMap"],"answerFields":["@view:display"],"size":3,
                     "mapClue":{"field":"openMap","extent":"country","background":"shaded-relief","placeNames":true}}}
                    """.formatted(mode, mode), SavedQuizzes.SaveRequest.class);
            assertEquals(2, saved.save(relief).count());
            var reopened = new SavedQuizzes(storage, instances, classes).find(project.name(), "Relief " + mode);
            assertEquals("country", reopened.mapClue().extent());
            assertEquals("shaded-relief", reopened.mapClue().background());
            assertTrue(reopened.mapClue().placeNames());
        }

        var server = new ViewableHttpServer(instances, storage).savedQuizzes(storage, classes);
        server.start(0);
        try (var client = HttpClient.newHttpClient()) {
            var offered = json(get(client, server, "/api/fields?type=Map+fixture%3ACountry"));
            var mapChoice = values(offered).filter(field -> "openMap".equals(field.path("name").asText()))
                    .findFirst().orElseThrow();
            assertEquals("on-demand", mapChoice.path("kind").asText());
            assertEquals(List.of("country", "continent", "world"), values(mapChoice.at("/mapOptions/extents"))
                    .map(extent -> extent.path("id").asText()).limit(3).toList());
            assertEquals("country", mapChoice.at("/mapOptions/defaultExtent").asText());
            assertTrue(mapChoice.at("/mapOptions/appearanceOptions/placeNames").asBoolean());
            var card = json(get(client, server, "/api/viewable/Map+fixture%3ACountry/Q28"));
            assertTrue(values(card.path("fields")).anyMatch(field -> "openMap".equals(field.path("name").asText())
                    && "map-action".equals(field.path("kind").asText())));
            var world = get(client, server, PLAY + "?domain=Map+fixture&name=Country+in+context");
            assertEquals(200, world.statusCode());
            String mapPath = "/api/map/Q28?type=Map+fixture%3ACountry&field=openMap";
            var ordinary = json(get(client, server, mapPath));
            var continent = json(get(client, server, mapPath + "&extent=continent"));
            var wholeWorld = json(get(client, server, mapPath + "&extent=world"));
            assertEquals(List.of("Country", "Continent", "World"), values(ordinary.path("extents"))
                    .map(extent -> extent.path("label").asText()).toList());
            assertNotEquals(ordinary.path("viewBox"), continent.path("viewBox"));
            assertNotEquals(continent.path("viewBox"), wholeWorld.path("viewBox"));
            assertFalse(ordinary.has("background"));
            assertTrue(ordinary.path("placeLabels").isEmpty());
            var styled = json(get(client, server, mapPath + "&extent=country&background=shaded-relief&placeNames=true"));
            assertEquals(ordinary.path("area"), styled.path("area"));
            assertTrue(styled.at("/background/url").asText().startsWith("data:image/png;base64,"));
            assertTrue(values(styled.path("placeLabels")).anyMatch(place -> "Budapest".equals(place.path("text").asText())));
            assertEquals(400, get(client, server, mapPath + "&background=unknown").statusCode());
            for (String mode : List.of("LIST", "ABCD")) {
                var local = get(client, server, PLAY + "?domain=Map+fixture&name=Relief+" + mode);
                assertEquals(200, local.statusCode());
                assertFalse(local.body().contains("data:image"));
                var localQuestions = json(local).path("questions");
                var hungaryQuestion = values(localQuestions)
                        .filter(question -> "Hungary".equals(question.path("answer").asText()))
                        .findFirst().orElseThrow();
                var clue = json(get(client, server, hungaryQuestion.at("/prompts/0/url").asText()));
                assertEquals(styled.path("viewBox"), clue.path("viewBox"));
                assertFalse(clue.toString().contains("data:image"));
                var names = values(clue.path("placeLabels")).map(place -> place.path("text").asText()).toList();
                assertFalse(names.contains("Budapest"), "The label inside Hungary must stay hidden in the clue");
                assertTrue(names.contains("Bratislava"), "Labels outside Hungary still render: " + names);
                var layer = json(get(client, server, clue.path("layer").asText()));
                assertEquals(styled.path("background"), layer.path("background"));
            }
            var worldQuestions = mapper.readTree(world.body()).path("questions");
            assertEquals(2, worldQuestions.size());
            var worldQuestion = worldQuestions.get(0);
            var prompt = worldQuestion.path("prompts").get(0);
            assertEquals("Blind map", prompt.path("name").asText());
            assertEquals("blind-map", prompt.path("kind").asText());
            assertFalse(world.body().contains("data:image"));
            assertFalse(prompt.toString().contains("viewBox"));
            assertFalse(prompt.toString().contains("Hungary"));

            var worldURL = prompt.path("url").asText();
            var worldGeometry = get(client, server, worldURL);
            assertEquals(200, worldGeometry.statusCode());
            var drawing = mapper.readTree(worldGeometry.body());
            assertEquals(3, drawing.size());
            var layerURL = drawing.path("layer").asText();
            var secondWorld = mapper.readTree(get(client, server, worldQuestions.get(1).path("prompts").get(0)
                    .path("url").asText()).body());
            assertEquals(layerURL, secondWorld.path("layer").asText(),
                    "world questions share one background, which the browser fetches once");
            var nextURL = worldQuestions.get(1).path("prompts").get(0).path("url").asText();
            var nextGeometry = get(client, server, nextURL);
            assertEquals(200, nextGeometry.statusCode());
            var nextDrawing = mapper.readTree(nextGeometry.body());
            assertEquals(layerURL, nextDrawing.path("layer").asText());
            assertFalse(drawing.path("feature").equals(nextDrawing.path("feature")));
            assertFalse(worldGeometry.body().contains("data:image"));
            assertFalse(nextGeometry.body().contains("data:image"));
            var layer = json(get(client, server, layerURL));
            assertTrue(layer.at("/background/url").asText().startsWith("data:image/png;base64,"));
            var land = layer.path("land");
            assertTrue(land.isArray() && !land.isEmpty());
            var outlines = new java.util.ArrayList<String>();
            land.forEach(outline -> outlines.add(outline.asText()));
            assertEquals(outlines.stream().sorted().toList(), outlines,
                    "background shapes are ordered by outline, so a position never names a country code");
            assertEquals("boundary", drawing.path("feature").path("kind").asText());
            assertFalse(drawing.path("feature").path("path").asText().isBlank());
            for (String secret : List.of("Hungary", "Slovakia", "Q28", "Q214", "HU", "SK",
                    "source", "labels", "context", "card", "https")) {
                assertFalse(worldGeometry.body().contains(secret), secret);
            }
            assertEquals(wholeWorld.path("viewBox"), drawing.path("viewBox"));
            assertEquals(404, get(client, server, worldURL.replace("question=0", "question=50")).statusCode());
            assertEquals(404, get(client, server, layerURL.replace("layer=0", "layer=9")).statusCode());
        } finally {
            server.stop();
        }
    }

    @Test void quizEditingWithNoServerPasswordExplainsHowToEnableIt() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var server = new ViewableHttpServer(new ViewableStore()).savedQuizzes(storage, Map.of(),
                new ModelBuilderAuth(true) {
                    @Override public boolean hasPassword() {
                        return false;
                    }
                });
        server.start(0);
        try (var client = HttpClient.newHttpClient()) {
            assertEquals(200, get(client, server, LIST).statusCode());
            for (var response : List.of(post(client, server, "{}", true),
                    delete(client, server, DELETE + "?domain=Greece&name=Example", true))) {
                assertEquals(503, response.statusCode());
                assertTrue(response.headers().firstValue("WWW-Authenticate").isEmpty());
                assertTrue(json(response).path("error").asText().contains(ModelBuilderAuth.PASSWORD_FILE));
            }
        } finally {
            server.stop();
        }
    }

    @Test void onlyAuthorizedNonemptyQuizzesAreSavedAndBothTypesPlayAfterServerRestart() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var server = start(storage, true);
        var client = HttpClient.newHttpClient();
        String greece = quiz("Greece", "ABCD", "question", "answer", "All Character/Greece & neighbours");
        String norse = quiz("Norse", "PAIRS", "question", "answer", "");
        try {
            var setup = json(get(client, server, "/api/quiz-setup"));
            assertEquals(List.of("ABCD", "LIST", "ORDERING", "PAIRS", "CATEGORIZE", "SIX_DEGREES", "CONNECTIVITY"),
                    values(setup.path("formats")).map(format -> format.path("mode").asText()).toList());
            assertEquals("ABCD", setup.path("formats").get(0).path("label").asText());
            assertEquals(2, setup.path("domains").size());
            assertEquals(401, post(client, server, greece, false).statusCode());
            assertEquals(405, get(client, server, SAVE, true).statusCode());

            var noValues = post(client, server, quiz("Greece", "ABCD", "question", "unused", ""), true);
            assertEquals(400, noValues.statusCode(), noValues.body());
            assertTrue(json(noValues).path("error").asText().contains("no playable items"));
            assertEquals(0, json(get(client, server, LIST)).size());
            assertFalse(Files.exists(storage.directory("Greece").toPath().resolve("quizzes.json")));

            var overlap = post(client, server, quiz("Greece", "ABCD", "question", "question", ""), true);
            assertEquals(400, overlap.statusCode());
            assertTrue(json(overlap).path("error").asText().contains("disjoint"));
            assertEquals(400, post(client, server, quiz("Elsewhere", "ABCD", "question", "answer", ""), true).statusCode());

            var saved = post(client, server, greece, true);
            assertEquals(201, saved.statusCode(), saved.body());
            assertEquals(4, json(saved).path("count").asInt());
            assertEquals(201, post(client, server, norse, true).statusCode());
            assertEquals(400, post(client, server, greece, true).statusCode());
        } finally {
            server.stop();
        }

        server = start(storage, true);
        try {
            var catalogue = json(get(client, server, LIST));
            assertEquals(2, catalogue.size());
            var greekQuiz = json(get(client, server, play("Greece"))).path("questions");
            var norseQuiz = json(get(client, server, play("Norse"))).path("pairs");
            assertEquals(4, greekQuiz.size());
            assertEquals(4, norseQuiz.size());
            greekQuiz.forEach(question -> {
                assertTrue(question.path("answer").asText().startsWith("Greece"));
                assertEquals(4, question.path("options").size());
            });
            norseQuiz.forEach(pair -> assertTrue(pair.path("answer").asText().startsWith("Norse")));
            assertEquals(404, get(client, server, play("Elsewhere")).statusCode());
        } finally {
            server.stop();
        }

        server = start(storage, false);
        try {
            var missingGroup = get(client, server, play("Greece"));
            assertEquals(400, missingGroup.statusCode());
            assertTrue(json(missingGroup).path("error").asText().contains("group is no longer available"));
        } finally {
            server.stop();
        }
    }

    @Test void aLongAbcdQuizUsesTheRequestedCountUpToTheNumberOfPlayableQuestions() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var server = start(storage, false, 56);
        try (var client = HttpClient.newHttpClient()) {
            var formats = json(get(client, server, "/api/quiz-setup")).path("formats");
            var abcd = values(formats).filter(format -> "ABCD".equals(format.path("mode").asText()))
                    .findFirst().orElseThrow();
            assertFalse(abcd.hasNonNull("max"));

            var request = (ObjectNode) ViewableJson.mapper().readTree(quiz("Greece", "ABCD", "sharedPrompt", "answer", ""));
            var definition = (ObjectNode) request.get("quiz");
            definition.put("size", 54);
            var trial = post(client, server, TRY, request.toString(), false);
            assertEquals(200, trial.statusCode(), trial.body());
            assertEquals(54, json(trial).path("game").path("questions").size());

            definition.put("size", 80);
            var saved = post(client, server, request.toString(), true);
            assertEquals(201, saved.statusCode(), saved.body());
            assertEquals(80, json(saved).path("quiz").path("size").asInt());
            assertEquals(55, json(saved).path("count").asInt(), "Two cards share one prompt");
            assertEquals(55, json(get(client, server, play("Greece"))).path("questions").size());

            definition.put("mode", "LIST");
            assertEquals(400, post(client, server, TRY, request.toString(), false).statusCode());
            definition.put("mode", "ABCD");
            definition.put("size", 0);
            assertEquals(400, post(client, server, TRY, request.toString(), false).statusCode());
        } finally {
            server.stop();
        }
    }

    @Test void anUnsavedTrialUsesTheDraftAndAnEditReplacesOnlyTheOriginalQuiz() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var server = start(storage, true);
        String first = quiz("Greece", "ABCD", "question", "answer", "");
        String sibling = first.replace(TITLE, "Other quiz");
        try (var client = HttpClient.newHttpClient()) {
            var created = post(client, server, first, true);
            assertEquals(201, created.statusCode(), created.body());
            assertEquals(201, post(client, server, sibling, true).statusCode());

            var mapper = ViewableJson.mapper();
            var edit = mapper.readValue(first, ObjectNode.class);
            var original = json(created).path("quiz");
            edit.set("original", original);
            var editedQuiz = (ObjectNode) edit.path("quiz");
            editedQuiz.put("name", "Greek characters");
            editedQuiz.put("description", "Identify characters shown in the question.");
            editedQuiz.put("size", 1);

            var trial = post(client, server, TRY, edit.toString(), false);
            assertEquals(200, trial.statusCode(), trial.body());
            assertEquals(1, json(trial).path("game").path("questions").size());
            assertEquals(404, get(client, server, PLAY + "?domain=Greece&name=Greek%20characters").statusCode());
            assertEquals(4, json(get(client, server, play("Greece"))).path("questions").size());

            editedQuiz.put("name", "OTHER QUIZ");
            assertEquals(400, post(client, server, edit.toString(), true).statusCode());
            editedQuiz.put("name", "Greek characters");
            var updated = post(client, server, edit.toString(), true);
            assertEquals(200, updated.statusCode(), updated.body());
            assertEquals(1, json(updated).path("count").asInt());
            var stale = post(client, server, edit.toString(), true);
            assertEquals(400, stale.statusCode(), stale.body());
            assertTrue(json(stale).path("error").asText().contains("changed after you opened it"));
        } finally {
            server.stop();
        }

        server = start(storage, true);
        try (var client = HttpClient.newHttpClient()) {
            var quizzes = json(get(client, server, LIST)).get(0).path("quizzes");
            assertEquals(List.of("Greek characters", "Other quiz"),
                    values(quizzes).map(quiz -> quiz.path("name").asText()).toList());
            assertEquals("Identify characters shown in the question.", quizzes.get(0).path("description").asText());
            assertEquals(404, get(client, server, play("Greece")).statusCode());
            assertEquals(1, json(get(client, server, PLAY + "?domain=Greece&name=Greek%20characters"))
                    .path("questions").size());
        } finally {
            server.stop();
        }
    }

    @Test void aSixDegreesListTrialOffersOnlyNeighboursAndCanRevealTheNextMoveBeforeSaving() throws Exception {
        var server = start(DomainStorage.in(directory.toFile()), true);
        try (var client = HttpClient.newHttpClient()) {
            var definition = ViewableJson.mapper().writeValueAsString(Map.of("domain", "Greece", "quiz", Map.of(
                    "className", "Character", "mode", "SIX_DEGREES", "size", 4, "moveMode", "LIST",
                    "group", "All Character/Selected endpoints",
                    "queryFields", List.of("@view:display"), "connectionFields", List.of("father", "mother"))));
            var response = post(client, server, TRY, definition, false);
            assertEquals(200, response.statusCode(), response.body());
            var trial = json(response);
            var round = trial.path("game").path("rounds").get(0);
            assertTrue(trial.path("game").path("nodeChoices").isMissingNode());
            assertEquals(2, round.path("position").path("stepsRemaining").asInt());
            assertEquals(List.of("Greece question 2"), values(round.path("position").path("choices"))
                    .map(choice -> choice.path("label").asText()).toList());
            String trialId = trial.path("connectionRun").asText();
            assertFalse(trialId.isBlank());
            var guess = new SavedQuizzes.NodeRequest(null, null,
                    List.of(round.path("startNode").asText()), round.path("endNode").asText(), null, trialId);
            var hint = post(client, server, "/api/saved-quizzes/next-node",
                    ViewableJson.mapper().writeValueAsString(guess), false);
            assertEquals(200, hint.statusCode(), hint.body());
            assertEquals("Greece question 2", json(hint).path("step").path("to").asText());
            assertEquals("PLAYING", json(hint).path("position").path("status").asText());
            assertEquals(1, json(hint).path("position").path("stepsRemaining").asInt());
            assertEquals(round.path("endNode").asText(),
                    json(hint).path("position").path("choices").get(0).path("key").asText());
            assertEquals(0, json(get(client, server, LIST)).size());
        } finally {
            server.stop();
        }
    }

    @Test void anAuthorizedDeleteRemovesOnlyTheNamedQuizAndSurvivesReopen() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var server = start(storage, true);
        String encodedTitle = URLEncoder.encode(TITLE, StandardCharsets.UTF_8);
        String path = DELETE + "?domain=Greece&name=" + encodedTitle;
        try (var client = HttpClient.newHttpClient()) {
            try {
                String greek = quiz("Greece", "ABCD", "question", "answer", "");
                assertEquals(201, post(client, server, greek, true).statusCode());
                assertEquals(201, post(client, server, greek.replace(TITLE, "Another quiz"), true).statusCode());
                assertEquals(201, post(client, server, quiz("Norse", "ABCD", "question", "answer", ""), true).statusCode());

                assertEquals(401, delete(client, server, path, false).statusCode());
                assertEquals(405, get(client, server, path, true).statusCode());
                assertEquals(200, get(client, server, play("Greece")).statusCode());
                assertEquals(200, delete(client, server, path, true).statusCode());
                assertEquals(404, delete(client, server, path, true).statusCode());
            } finally {
                server.stop();
            }

            server = start(storage, true);
            try {
                assertEquals(404, get(client, server, play("Greece")).statusCode());
                assertEquals(200, get(client, server, PLAY + "?domain=Greece&name=Another+quiz").statusCode());
                assertEquals(200, get(client, server, play("Norse")).statusCode());
            } finally {
                server.stop();
            }
        }
    }

    @Test void listOffersAllAnswersAndCategorizeUsesTheSelectedFacetsChildrenAfterReopen() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var server = start(storage, true);
        try (var client = HttpClient.newHttpClient()) {
            try {
                var list = post(client, server, quiz("Greece", "LIST", "sharedPrompt", "answer", ""), true);
                assertEquals(201, list.statusCode(), list.body());
                assertEquals(3, json(list).path("count").asInt());
                String facet = "All Character/Greece & neighbours/Character kind";
                var groups = json(get(client, server, "/api/groups?type=Greece%3ACharacter"));
                var group = groups.path("children").get(0).path("children").get(0);
                assertEquals(facet, group.path("fullName").asText());
                assertTrue(group.path("canCategorize").asBoolean());
                assertEquals("kind", group.path("categoryField").asText());
                String categorize = ViewableJson.mapper().writeValueAsString(Map.of("domain", "Greece", "quiz", Map.of(
                        "name", "Character categories", "className", "Character", "mode", "CATEGORIZE", "size", 4,
                        "group", facet, "queryFields", List.of("question", "kind"))));
                var saved = post(client, server, categorize, true);
                assertEquals(201, saved.statusCode(), saved.body());
                var ranked = (ObjectNode) ViewableJson.mapper().readTree(categorize);
                ((ObjectNode) ranked.path("quiz")).putObject("topN").put("field", "index").put("limit", 3);
                var trial = post(client, server, TRY, ranked.toString(), false);
                assertEquals(200, trial.statusCode(), trial.body());
                var rankedQuestions = json(trial).path("game").path("questions");
                assertEquals(Set.of("Greece question 2", "Greece question 3", "Greece question 4"),
                        values(rankedQuestions).map(question -> question.path("prompts").get(0).path("value").asText())
                                .collect(Collectors.toSet()));
                var invalid = post(client, server, categorize.replace(facet, "All Character/Selected endpoints"), true);
                assertEquals(400, invalid.statusCode(), invalid.body());
                assertTrue(json(invalid).path("error").asText().contains("at least two"));
            } finally {
                server.stop();
            }

            server = start(storage, true);
            try {
                var list = json(get(client, server, play("Greece")));
                assertEquals(4, list.path("choices").size());
                var shared = values(list.path("questions"))
                        .filter(q -> "shared".equals(q.path("prompts").get(0).path("value").asText()))
                        .findFirst().orElseThrow();
                assertEquals(java.util.Set.of("Greece answer 1", "Greece answer 2"),
                        values(shared.path("correctAnswers")).map(JsonNode::asText).collect(java.util.stream.Collectors.toSet()));
                var game = json(get(client, server, PLAY + "?domain=Greece&name=Character%20categories"));
                assertEquals(4, game.path("questions").size());
                assertEquals(List.of("Mortal", "Deity"),
                        values(game.path("choices")).map(choice -> choice.path("label").asText()).toList());
                game.path("questions").forEach(question -> {
                    assertEquals(1, question.path("prompts").size());
                    assertEquals("question", question.path("prompts").get(0).path("name").asText());
                });
            } finally {
                server.stop();
            }
        }
    }

    @Test void linkVisibilityIsSavedPerSideAndKeepsExternalLinks() throws Exception {
        var server = start(DomainStorage.in(directory.toFile()), true);
        try (var client = HttpClient.newHttpClient()) {
            String linked = quiz("Greece", "LIST", "linkedStory", "answer", "");
            var visible = post(client, server, linked, true);
            assertEquals(201, visible.statusCode(), visible.body());
            var prompt = json(get(client, server, play("Greece"))).path("questions").get(0).path("prompts").get(0);
            assertEquals("Greece:Character", prompt.path("links").get(1).path("reference").path("type").asText());
            String masked = quiz("Greece", "LIST", "question", "linkedStory", "").replace(TITLE, "Masked");
            masked = masked.replace("\"mode\"", "\"hideAnswerLinks\":true,\"mode\"");
            var saved = post(client, server, masked, true);
            assertEquals(201, saved.statusCode(), saved.body());
            assertTrue(json(saved).path("quiz").path("hideAnswerLinks").asBoolean());
            var answer = json(get(client, server, PLAY + "?domain=Greece&name=Masked"))
                    .path("choices").get(0).path("fields").get(0);
            assertEquals("companion", answer.path("links").get(1).path("text").asText());
            assertFalse(answer.path("links").get(1).has("reference"));
            assertEquals("https://example.org/source", answer.path("links").get(2).path("url").asText());
        } finally {
            server.stop();
        }
    }

    @Test void pairingRendersAnImageSelectedAsTheAnswer() throws Exception {
        var server = start(DomainStorage.in(directory.toFile()), true);
        try (var client = HttpClient.newHttpClient()) {
            var saved = post(client, server, quiz("Greece", "PAIRS", "question", "emblem", ""), true);
            assertEquals(201, saved.statusCode(), saved.body());
            var pairs = json(get(client, server, play("Greece"))).path("pairs");
            assertEquals(4, pairs.size());
            pairs.forEach(pair -> {
                var answer = pair.path("answerFields").get(0);
                assertEquals("image", answer.path("kind").asText());
                assertTrue(answer.path("url").asText().startsWith("https://example.org/"));
            });
        } finally {
            server.stop();
        }
    }

    @Test void sixDegreesSavesAndPlaysAPathThroughACardOutsideTheEndpointGroup() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var server = start(storage, true);
        try (var client = HttpClient.newHttpClient()) {
            String definition = ViewableJson.mapper().writeValueAsString(Map.of("domain", "Greece", "quiz", Map.of(
                    "name", TITLE, "className", "Character", "mode", "SIX_DEGREES", "size", 4,
                    "group", "All Character/Selected endpoints",
                    "queryFields", List.of("@view:display"), "connectionFields", List.of("father", "mother"))));
            var saved = post(client, server, definition, true);
            assertEquals(201, saved.statusCode(), saved.body());
            assertEquals(1, json(saved).path("count").asInt());
            var invalid = post(client, server, definition.replace("father", "question"), true);
            assertEquals(400, invalid.statusCode());
            assertTrue(json(invalid).path("error").asText().contains("reference fields"));
            var blankEndpoint = post(client, server, definition.replace("@view:display", "clue"), true);
            assertEquals(400, blankEndpoint.statusCode());
            assertTrue(json(blankEndpoint).path("error").asText().contains("No pairs"));

            var game = json(get(client, server, play("Greece")));
            var round = game.path("rounds").get(0);
            assertEquals(2, round.path("steps").size());
            assertEquals("Greece question 2", round.path("steps").get(0).path("to").asText());
            assertEquals("Greece question 2", round.path("steps").get(1).path("from").asText());
            assertEquals(round.path("steps").get(0).path("from").asText(),
                    round.path("start").get(0).path("value").asText());
            assertEquals("Display label", round.path("start").get(0).path("heading").asText());
            assertFalse(game.has("playGraph"), "Only the server needs the graph");
            assertEquals(4, game.path("nodeChoices").size());
            String start = round.path("startNode").asText();
            String end = round.path("endNode").asText();
            var wrong = nextNode(client, server, List.of(start), end, end);
            assertEquals(400, wrong.statusCode(), wrong.body());
            assertTrue(json(wrong).path("error").asText().contains("not connected"));
            var hint = nextNode(client, server, List.of(start), end, null);
            assertEquals(200, hint.statusCode(), hint.body());
            var first = json(hint).path("step");
            assertEquals("Greece question 2", first.path("to").asText());
            var accepted = nextNode(client, server, List.of(start, first.path("toNode").asText()), end, end);
            assertEquals(200, accepted.statusCode(), accepted.body());
            assertEquals(end, json(accepted).path("step").path("toNode").asText());

            var nested = post(client, server, definition.replace(TITLE, "Nested card fields")
                    .replace("@view:display", "related.clue"), true);
            assertEquals(201, nested.statusCode(), nested.body());
            var nestedRound = json(get(client, server, PLAY + "?domain=Greece&name=Nested%20card%20fields"))
                    .path("rounds").get(0);
            assertEquals("First clue", nestedRound.path("start").get(0).path("values").get(0).asText());
            assertEquals("First clue", nestedRound.path("end").get(0).path("values").get(0).asText());
        } finally {
            server.stop();
        }
    }

    @Test void connectivitySavesConnectionFieldsAndPlaysYesAndNoAfterReopen() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        try (var client = HttpClient.newHttpClient()) {
            var server = start(storage, true);
            try {
                String definition = ViewableJson.mapper().writeValueAsString(Map.of("domain", "Greece", "quiz", Map.of(
                        "name", TITLE, "className", "Character", "mode", "CONNECTIVITY", "size", 6,
                        "group", "All Character/Greece & neighbours",
                        "queryFields", List.of("@view:display"), "connectionFields", List.of("father", "mother"))));
                var saved = post(client, server, definition, true);
                assertEquals(201, saved.statusCode(), saved.body());
                assertEquals(6, json(saved).path("count").asInt());
            } finally {
                server.stop();
            }

            server = start(storage, true);
            try {
                var game = json(get(client, server, play("Greece")));
                assertEquals(6, game.path("rounds").size());
                var pathSizes = new java.util.ArrayList<Integer>();
                for (var round : game.path("rounds")) {
                    assertFalse(round.path("start").isEmpty());
                    assertFalse(round.path("end").isEmpty());
                    pathSizes.add(round.path("steps").size());
                }
                assertEquals(List.of(0, 0, 0, 1, 1, 2), pathSizes.stream().sorted().toList());
            } finally {
                server.stop();
            }
        }
    }

    @Test void mixedConnectionRulesSurviveSaveAndReopenAndExplainOneEdge() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        try (var client = HttpClient.newHttpClient()) {
            var server = start(storage, true);
            try {
                var fields = json(get(client, server, "/api/fields?type=Greece%3ACharacter"));
                var codes = values(fields).filter(field -> field.path("name").asText().equals("codes"))
                        .findFirst().orElseThrow();
                assertTrue(codes.path("sharedValueConnection").asBoolean());
                assertFalse(codes.path("connection").asBoolean());
                String definition = ViewableJson.mapper().writeValueAsString(Map.of("domain", "Greece", "quiz", Map.of(
                        "name", TITLE, "className", "Character", "mode", "SIX_DEGREES", "size", 4,
                        "group", "All Character/Selected endpoints", "queryFields", List.of("@view:display"),
                        "connectionFields", List.of("father"), "sharedValueFields", List.of("codes"))));
                var saved = post(client, server, definition, true);
                assertEquals(201, saved.statusCode(), saved.body());
                assertEquals(1, json(saved).path("count").asInt());
                assertEquals("codes", json(saved).path("quiz").path("sharedValueFields").get(0).asText());
            } finally {
                server.stop();
            }

            server = start(storage, true);
            try {
                var game = json(get(client, server, play("Greece")));
                var steps = game.path("rounds").get(0).path("steps");
                assertEquals(2, steps.size());
                var direct = values(steps).filter(step -> step.path("relationship").asText().equals("father"))
                        .findFirst().orElseThrow();
                assertEquals("Shared codes (X)", direct.path("additionalReasons").get(0).path("relationship").asText());
                assertTrue(direct.path("additionalReasons").get(0).path("undirected").asBoolean());
                assertTrue(values(steps).anyMatch(step -> step.path("undirected").asBoolean()
                        && step.path("relationship").asText().equals("Shared codes (Y)")));
            } finally {
                server.stop();
            }
        }
    }

    private static String quiz(String domain, String mode, String query, String answer, String group) throws Exception {
        return ViewableJson.mapper().writeValueAsString(Map.of("domain", domain, "quiz", Map.of(
                "name", TITLE, "className", "Character", "mode", mode, "group", group,
                "queryFields", List.of(query), "answerFields", List.of(answer), "size", 4)));
    }

    @Test void savedHintUsesAnAvailableExampleForAQuestionWithSeveralAnswers() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var server = start(storage, true);
        try (var client = HttpClient.newHttpClient()) {
            String definition = ViewableJson.mapper().writeValueAsString(Map.of("domain", "Greece", "quiz", Map.of(
                    "name", TITLE, "className", "Character", "mode", "ABCD", "size", 4,
                    "queryFields", List.of("sharedPrompt"), "answerFields", List.of("answer"), "hintField", "clue")));
            var invalid = post(client, server, definition.replace("\"clue\"", "\"answer\""), true);
            assertEquals(400, invalid.statusCode());
            assertTrue(json(invalid).path("error").asText().contains("separate"));
            var saved = post(client, server, definition, true);
            assertEquals(201, saved.statusCode(), saved.body());
            assertEquals("clue", json(saved).path("quiz").path("hintField").asText());

            // Each play reshuffles, so repeat to cover both orders of the two shared-prompt entries.
            for (int attempt = 0; attempt < 20; attempt++) {
                var game = json(get(client, server, play("Greece")));
                int ambiguous = 0;
                for (var question : game.path("questions")) {
                    if (!"shared".equals(question.path("prompts").get(0).path("value").asText())) continue;
                    ambiguous++;
                    assertEquals("Greece answer 1", question.path("answer").asText());
                    var hint = question.path("hint");
                    assertTrue(hint.path("example").asBoolean());
                    assertEquals("First clue", hint.path("field").path("value").asText());
                }
                // Entries sharing a prompt are one question; both once became the same question.
                assertEquals(1, ambiguous);
                assertEquals(3, game.path("questions").size());
            }
        } finally {
            server.stop();
        }
    }

    private static String play(String domain) {
        return PLAY + "?domain=" + domain + "&name=" + URLEncoder.encode(TITLE, StandardCharsets.UTF_8);
    }

    private static ViewableHttpServer start(DomainStorage storage, boolean withGreekGroup) throws Exception {
        return start(storage, withGreekGroup, 4);
    }

    private static ViewableHttpServer start(DomainStorage storage, boolean withGreekGroup, int greekCards)
            throws IOException {
        var store = new ViewableStore();
        register(store, "Greece", withGreekGroup, greekCards);
        register(store, "Norse", false, 4);
        var server = new ViewableHttpServer(store).savedQuizzes(storage,
                Map.of("Greece", List.of("Character"), "Norse", List.of("Character")),
                new BasicAuthenticator("quiz test") {
                    @Override public boolean checkCredentials(String user, String password) {
                        return user.equals("test") && password.equals("editor");
                    }
                });
        server.start(0);
        return server;
    }

    private static void register(ViewableStore store, String domain, boolean withGroup, int count) {
        var members = java.util.stream.IntStream.rangeClosed(1, count).mapToObj(index -> new Character(domain, index))
                .toList();
        members.get(0).father = members.get(1);
        members.get(2).mother = members.get(1);
        members.get(0).related = List.of(members.get(1), members.get(0));
        members.get(2).related = List.of(members.get(1), members.get(0));
        members.forEach(member -> member.linkedStory = LinkedTextSequence.of(
                LinkedTextSequence.text(member.question + " meets "),
                LinkedTextSequence.reference("companion", members.get(1)),
                LinkedTextSequence.link(" in the source", "https://example.org/source")));
        store.register(new ViewableSource() {
            @Override public String type() { return "Character"; }
            @Override public List<Character> load() { return members; }
            @Override public objectview.group.ViewableGroup<?> rootGroup() {
                if (!withGroup) return null;
                var root = new EditableGroup("All Character");
                root.replaceMembers(members);
                var group = new EditableGroup("Greece & neighbours");
                group.replaceMembers(members);
                var kind = new FacetGroup("Character kind", "Character", "kind");
                kind.reproduce(members);
                group.addGroup(kind);
                root.addGroup(group);
                var endpoints = new EditableGroup("Selected endpoints");
                endpoints.replaceMembers(List.of(members.get(0), members.get(2)));
                root.addGroup(endpoints);
                return root;
            }
        }, domain);
    }

    private static HttpRequest.Builder request(ViewableHttpServer server, String path, boolean authorization) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path));
        if (authorization) request.header("Authorization", "Basic "
                + Base64.getEncoder().encodeToString("test:editor".getBytes(StandardCharsets.UTF_8)));
        return request;
    }

    private static HttpResponse<String> get(HttpClient client, ViewableHttpServer server, String path) throws Exception {
        return get(client, server, path, false);
    }

    private static HttpResponse<String> get(HttpClient client, ViewableHttpServer server, String path,
            boolean authorized) throws Exception {
        return client.send(request(server, path, authorized).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient client, ViewableHttpServer server, String json,
            boolean authorized) throws Exception {
        return post(client, server, SAVE, json, authorized);
    }

    private static HttpResponse<String> post(HttpClient client, ViewableHttpServer server, String path,
            String json, boolean authorized) throws Exception {
        var request = request(server, path, authorized).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> delete(HttpClient client, ViewableHttpServer server, String path,
            boolean authorized) throws Exception {
        return client.send(request(server, path, authorized).DELETE().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> nextNode(HttpClient client, ViewableHttpServer server, List<String> path,
            String end, String guess) throws Exception {
        var action = new SavedQuizzes.NodeRequest("Greece", TITLE, path, end, guess, null);
        var request = request(server, "/api/saved-quizzes/next-node", false)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(ViewableJson.mapper().writeValueAsString(action))).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode json(HttpResponse<String> response) throws IOException {
        return ViewableJson.mapper().readTree(response.body());
    }

    private static java.util.stream.Stream<JsonNode> values(JsonNode array) {
        return java.util.stream.StreamSupport.stream(array.spliterator(), false);
    }

    static final class Character extends ViewableAdapter {
        private final String question;
        private final String answer;
        private final String unused = "";
        private final int index;
        private final String clue;
        private final String sharedPrompt;
        private final String kind;
        private final List<String> codes;
        private final objectview.media.MediaValue emblem;
        private LinkedTextSequence linkedStory;
        @Reference private Character father;
        @Reference private Character mother;
        @Reference private List<Character> related = List.of();

        Character(String domain, int index) {
            this.index = index;
            question = domain + " question " + index;
            answer = domain + " answer " + index;
            clue = index == 1 ? "First clue" : " ";
            sharedPrompt = index < 3 ? "shared" : question;
            kind = index < 3 ? "Mortal" : "Deity";
            codes = switch (index) {
                case 1 -> List.of("X");
                case 2 -> List.of("X", "Y");
                case 3 -> List.of("Y");
                default -> List.of(" ");
            };
            emblem = new objectview.media.MediaValueData("Emblem " + index, "https://example.org/" + index + ".png", false);
        }

        @Override public String getIdentifier() { return "Q" + index; }
        @Override public String getDisplayName() { return question; }
        @Override public String typeName() { return "Character"; }
    }
}
