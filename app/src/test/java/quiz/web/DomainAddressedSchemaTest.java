package quiz.web;

import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.build.DomainFinalization;
import domain.compile.ProjectModelCompiler;
import domain.compile.transform.OwnedComponents;
import domain.config.FieldCardinality;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import objectview.media.MediaValueData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quiz.web.sources.DomainModelSource;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A logical type name can be shared without sharing its schema, even for unserved nested types. */
class DomainAddressedSchemaTest {
    @TempDir Path dir;

    @Test void eachDomainsCharacterCardAndNestedFieldPickerUseOnlyItsOwnSchema() throws Exception {
        var store = new ViewableStore();
        register(store, "Greece", "epithet", "sacredAnimal");
        register(store, "Norse", "byname", "hall");
        var server = new ViewableHttpServer(store);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            assertField(get(http, server, "/api/viewable/Greece:Character/Q1").path("fields"), "epithet", "byname");
            assertField(get(http, server, "/api/viewable/Norse:Character/Q1").path("fields"), "byname", "epithet");
            assertField(get(http, server, "/api/fields?type=Greece:Character&path=detail"), "sacredAnimal", "hall");
            assertField(get(http, server, "/api/fields?type=Norse:Character&path=detail"), "hall", "sacredAnimal");
            assertField(get(http, server, "/api/viewable/Greece:Character/Q1").path("fields"), "epithet", "byname");
        } finally {
            server.stop();
        }
    }

    @Test void theBrowserAndSavedQuizLoadTheOutlineFromTheRequestedDomain() throws Exception {
        var storage = DomainStorage.in(dir.toFile());
        var store = new ViewableStore();
        registerOutline(store, "Countries", "#ff0000");
        registerOutline(store, "Other Countries", "#0000ff");
        var projects = Map.of("Countries", List.of("Country"), "Other Countries", List.of("Country"));
        var quizDirectory = storage.directory("Countries").toPath();
        Files.createDirectories(quizDirectory);
        Files.writeString(quizDirectory.resolve("quizzes.json"), """
                [{"name":"Outlines","className":"Country","mode":"ABCD","size":1,
                  "queryFields":["outline"],"answerFields":["@view:display"]}]
                """);

        var server = new ViewableHttpServer(store).savedQuizzes(storage, projects);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            var country = get(http, server, "/api/viewable/Countries:Country/Q1");
            var other = get(http, server, "/api/viewable/Other%20Countries:Country/Q1");
            var countryOutline = country.path("fields").get(0).path("url").asText();
            var otherOutline = other.path("fields").get(0).path("url").asText();
            assertImageColor(http, server, countryOutline, 0xffff0000);
            assertImageColor(http, server, otherOutline, 0xff0000ff);

            var cards = get(http, server, "/api/viewables?type=Countries:Country");
            assertEquals(countryOutline, cards.get(0).path("thumb").asText());
            var quiz = get(http, server, "/api/saved-quizzes/play?domain=Countries&name=Outlines");
            assertEquals(countryOutline, quiz.path("questions").get(0).path("prompts").get(0).path("url").asText());
        } finally {
            server.stop();
        }
    }

    private static void registerOutline(ViewableStore store, String domain, String color) {
        var country = instance("Q1", "Country in " + domain, "Country");
        var svg = """
                <svg xmlns="http://www.w3.org/2000/svg" width="8" height="8">
                  <rect width="8" height="8" fill="%s"/>
                </svg>
                """.formatted(color);
        country.put("outline", new MediaValueData("Outline", "data:image/svg+xml;base64,"
                + Base64.getEncoder().encodeToString(svg.getBytes(StandardCharsets.UTF_8)), true));
        store.register(new ViewableSource() {
            @Override public String type() { return "Country"; }
            @Override public List<WikidataDynamicObject> load() { return List.of(country); }
        }, domain);
    }

    private static void assertImageColor(HttpClient http, ViewableHttpServer server, String path, int color)
            throws Exception {
        var url = URI.create("http://127.0.0.1:" + server.port() + path);
        var image = http.send(HttpRequest.newBuilder(url).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, image.statusCode(), path);
        assertEquals(color, ImageIO.read(new ByteArrayInputStream(image.body())).getRGB(4, 4), path);
    }

    @Test void theSamePersonServesDiscoveriesOnlyWhereItsDomainExtendsPerson() throws Exception {
        var store = new ViewableStore();
        // Mammals extends the imported Person locally; the Periodic Table does not.
        registerDiscoveries(store, "Mammals", "Mammals", "Q140", "Lion", "MammalDiscoverer");
        registerDiscoveries(store, "Periodic Table", "Elements", "Q660", "Aluminium", "Person");

        var server = new ViewableHttpServer(store);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            assertDiscovery(get(http, server, "/api/viewable/Mammals:MammalDiscoverer/Q42"), "Lion");
            assertNoDiscoveries(get(http, server, "/api/viewable/Elements:Person/Q42"));
            assertDiscovery(get(http, server, "/api/viewable/Mammals:MammalDiscoverer/Q42"), "Lion");
        } finally {
            server.stop();
        }
    }

    private void registerDiscoveries(ViewableStore store, String project, String domain,
                                    String discoveredId, String discoveredName,
                                    String personClass) throws Exception {
        var repo = DomainStorage.in(new File("../data/wikidata"));
        var modelFile = repo.modelFile(project);
        var model = new GeneratedProjectModelStore().load(modelFile);
        var owner = instance(discoveredId, discoveredName, model.rootClass().className());
        var person = instance("Q42", "Shared person", personClass);
        var team = instance("Q50", "Non-person discoverer", "Discoverer");
        var pool = new ArrayList<>(List.of(owner, person, team));
        OwnedComponents.apply(model, pool, null, null).addTo(pool);
        var discovery = (WikidataDynamicObject) owner.get("discovery");
        discovery.put("discoverers", List.of(person, person, team));
        person.put("discoveries", List.of(instance("Q999", "A stale discovery", "Discovery")));

        DomainFinalization.apply(model, ProjectModelCompiler.compile(model), pool, null, null, null);
        assertSame(owner, discovery.get("owner"));
        assertEquals("Discoverer", team.typeName());
        assertNull(team.get("discoveries"));
        if (model.findClass(personClass).fields().stream()
                .anyMatch(field -> field.name().equals("discoveries"))) {
            // The inverse of the owned path returns the producing instance, deduplicated.
            assertEquals(List.of(owner), person.get("discoveries"));
        }

        var file = dir.resolve(domain + ".json").toFile();
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(person, owner), file, model, List.of());
        DomainModelSource.register(store, domain, DomainCatalog.open(file, modelFile, repo));
    }

    private static WikidataDynamicObject instance(String id, String label, String type) {
        var value = new WikidataDynamicObject(id, label);
        value.type(type);
        return value;
    }

    private static void assertNoDiscoveries(JsonNode card) {
        assertTrue(StreamSupport.stream(card.path("fields").spliterator(), false)
                .noneMatch(row -> "discoveries".equals(row.path("name").asText())), card::toPrettyString);
    }

    private static void assertDiscovery(JsonNode card, String label) {
        var field = StreamSupport.stream(card.path("fields").spliterator(), false)
                .filter(row -> "discoveries".equals(row.path("name").asText())).findFirst().orElseThrow();
        // The default view shows a singleton collection as its one value. A member that shows
        // nothing beyond its caption and has its own card is served as a link to that card.
        assertEquals("ref", field.path("kind").asText(), field::toPrettyString);
        assertEquals(label, field.path("ref").path("name").asText(), field::toPrettyString);
    }

    private void register(ViewableStore store, String domain, String own, String nested) throws Exception {
        var model = new GeneratedProjectModel();
        model.name(domain);
        var type = model.getOrCreateClass("Character");
        model.rootClass(type);
        type.addField(own, FieldType.TEXT, FieldCardinality.SINGLE);
        var detail = type.addField("detail", FieldType.ENTITY, FieldCardinality.SINGLE);
        detail.entityClassName("CharacterDetail");
        model.getOrCreateClass("CharacterDetail").addField(nested, FieldType.TEXT, FieldCardinality.SINGLE);
        var person = new WikidataDynamicObject("Q1", "Character in " + domain);
        person.type("Character");
        person.put(own, "A value for " + own);
        // No instance of CharacterDetail is present; it must come from the declared snapshot schema.
        var file = dir.resolve(domain + ".json").toFile();
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(person), file, model, List.of());
        DomainModelSource.register(store, domain, DomainCatalog.open(file, null, DomainStorage.in(dir.toFile())));
    }

    private static JsonNode get(HttpClient http, ViewableHttpServer server, String path) throws Exception {
        var url = URI.create("http://127.0.0.1:" + server.port() + path);
        var response = http.send(HttpRequest.newBuilder(url).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response::body);
        return ViewableJson.mapper().readTree(response.body());
    }

    private static void assertField(JsonNode fields, String present, String absent) {
        var names = StreamSupport.stream(fields.spliterator(), false)
                .map(field -> field.path("name").asText()).toList();
        assertTrue(names.contains(present), names::toString);
        assertFalse(names.contains(absent), names::toString);
    }
}
