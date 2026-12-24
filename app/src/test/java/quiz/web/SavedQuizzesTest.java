package quiz.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.BasicAuthenticator;
import dataset.DomainStorage;
import domain.compile.transform.ProductCompiler;
import domain.config.DatasourceModelFixture;
import domain.config.FieldCardinality;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.OpenMapBinding;
import domain.datasource.api.SourceRecipe;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthDatasourceProvider;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import domain.runtime.WikidataDynamicObject;
import domain.transform.EditableGroup;
import domain.transform.FacetGroup;
import domain.workbench.modelbuilder.web.ModelBuilderAuth;
import objectview.field.TypedMapEntries;
import objectview.ViewableAdapter;
import objectview.annotations.Reference;
import objectview.field.LinkedTextSequence;
import objectview.media.MediaValueData;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SavedQuizzesTest {
    private static final String TITLE = "Names & places + people";
    private static final String PLAY = "/api/saved-quizzes/play";
    private static final String SAVE = "/api/quiz-setup/save";
    private static final String LIST = "/api/saved-quizzes";
    private static final String DELETE = "/api/saved-quizzes/delete";

    @TempDir Path directory;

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

    @Test void aBlindMapQuizSavesTheExtentAndServesAnonymousGeometryOnDemand() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        DatasourceModelFixture.copyTo(storage);
        var project = new GeneratedProjectModel();
        project.name("Map fixture");
        var type = project.getOrCreateClass("Country");
        project.rootClass(type);
        type.addField("savedCode", FieldType.STRING, FieldCardinality.SINGLE);
        OpenMapBinding.replace(type, OpenMapBinding.bind(type, "openMap", new SourceRecipe(
                NaturalEarthDatasourceProvider.ID, NaturalEarthDatasourceProvider.COUNTRY,
                Map.of(NaturalEarthDatasourceProvider.CODE_FIELD, "savedCode"))));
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
        var offer = (QuizMapClue.Offer) saved.mapSetup(new ViewableStore.Address(project.name(), "Country")).get("mapClue");
        assertEquals("openMap", offer.field());
        assertEquals(List.of("country", "continent", "world"),
                offer.extents().stream().map(extent -> extent.id()).limit(3).toList());
        var mapper = ViewableJson.mapper();
        var request = mapper.readValue("""
                {"domain":"Map fixture","quiz":{"name":"Country in context","className":"Country",
                "mode":"ABCD","group":"","queryFields":[],"answerFields":["@view:display"],"size":3,
                "mapClue":{"field":"openMap","extent":"world"}}}
                """, SavedQuizzes.SaveRequest.class);
        assertEquals(2, saved.save(request).count());

        var definition = new SavedQuizzes(storage, instances, classes).find(project.name(), "Country in context");
        assertEquals("world", definition.mapClue().extent());
        var localRequest = mapper.readValue(mapper.writeValueAsString(request).replace("\"world\"", "\"country\"")
                .replace("\"ABCD\"", "\"LIST\"").replace("Country in context", "Country close-up"),
                SavedQuizzes.SaveRequest.class);
        assertEquals(2, saved.save(localRequest).count());

        var server = new ViewableHttpServer(instances, storage).savedQuizzes(storage, classes);
        server.start(0);
        try (var client = HttpClient.newHttpClient()) {
            var world = get(client, server, PLAY + "?domain=Map+fixture&name=Country+in+context");
            var local = get(client, server, PLAY + "?domain=Map+fixture&name=Country+close-up");
            assertEquals(200, world.statusCode());
            assertEquals(200, local.statusCode());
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
            var localURL = mapper.readTree(local.body()).path("questions").get(0)
                    .path("prompts").get(0).path("url").asText();
            var worldGeometry = get(client, server, worldURL);
            var localGeometry = get(client, server, localURL);
            assertEquals(200, worldGeometry.statusCode());
            assertEquals(200, localGeometry.statusCode());
            var drawing = mapper.readTree(worldGeometry.body());
            assertEquals(3, drawing.size());
            var landURL = drawing.path("land").asText();
            var secondWorld = mapper.readTree(get(client, server, worldQuestions.get(1).path("prompts").get(0)
                    .path("url").asText()).body());
            assertEquals(landURL, secondWorld.path("land").asText(),
                    "world questions share one background, which the browser fetches once");
            var nextURL = worldQuestions.get(1).path("prompts").get(0).path("url").asText();
            var nextGeometry = get(client, server, nextURL);
            assertEquals(200, nextGeometry.statusCode());
            var nextDrawing = mapper.readTree(nextGeometry.body());
            assertEquals(landURL, nextDrawing.path("land").asText());
            assertFalse(drawing.path("feature").equals(nextDrawing.path("feature")));
            var land = mapper.readTree(get(client, server, landURL).body());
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
            assertFalse(drawing.path("viewBox").equals(mapper.readTree(localGeometry.body()).path("viewBox")));
            assertEquals(404, get(client, server, worldURL.replace("question=0", "question=50")).statusCode());
            assertEquals(404, get(client, server, landURL.replace("layer=0", "layer=9")).statusCode());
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
            assertEquals(List.of("ABCD", "LIST", "PAIRS", "CATEGORIZE", "SIX_DEGREES", "CONNECTIVITY"),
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
        var store = new ViewableStore();
        register(store, "Greece", withGreekGroup);
        register(store, "Norse", false);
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

    private static void register(ViewableStore store, String domain, boolean withGroup) {
        var members = List.of(new Character(domain, 1), new Character(domain, 2),
                new Character(domain, 3), new Character(domain, 4));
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
        var request = request(server, SAVE, authorized).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> delete(HttpClient client, ViewableHttpServer server, String path,
            boolean authorized) throws Exception {
        return client.send(request(server, path, authorized).DELETE().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> nextNode(HttpClient client, ViewableHttpServer server, List<String> path,
            String end, String guess) throws Exception {
        var action = new SavedQuizzes.NodeRequest("Greece", TITLE, path, end, guess);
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
