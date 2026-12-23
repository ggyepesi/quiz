package quiz.web;

import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.build.DomainFinalization;
import domain.compile.ProjectModelCompiler;
import domain.compile.transform.OwnedComponents;
import domain.config.FieldCardinality;
import domain.config.OpenMapBinding;
import domain.config.DatasourceClass;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.schema.FieldType;
import domain.datasource.api.SourceRecipe;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthDatasourceProvider;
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

    @Test void aSavedInstanceWithTwoClassesOpensWithTheAddressedClassSchema() throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Places");
        var place = model.getOrCreateClass("Place");
        model.rootClass(place);
        place.addField("settlementNote", FieldType.TEXT, FieldCardinality.SINGLE);
        var division = model.getOrCreateClass("Division");
        division.addField("divisionNote", FieldType.TEXT, FieldCardinality.SINGLE);
        var town = model.getOrCreateClass("Town");
        town.baseClassName("Place");
        town.addField("townNote", FieldType.TEXT, FieldCardinality.SINGLE);

        var shared = instance("Q1", "Shared place", "Division");
        shared.assignClass("Place");
        shared.put("settlementNote", "Settlement facts");
        shared.put("divisionNote", "Division facts");
        var townInstance = instance("Q2", "Town", "Town");
        townInstance.put("townNote", "Subclass facts");
        var snapshot = dir.resolve("places.json").toFile();
        var declarations = dir.resolve("places.model.json").toFile();
        new GeneratedProjectModelStore().save(model, declarations);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(
                List.of(shared, townInstance), snapshot, model, List.of());
        var domain = DomainCatalog.open(snapshot, declarations, DomainStorage.in(dir.toFile()));
        var store = new ViewableStore();
        DomainModelSource.register(store, "Places", domain);
        var server = new ViewableHttpServer(store);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            var before = get(http, server, "/api/viewable/Places:Division/Q1");
            assertEquals("Places:Division", before.path("type").asText());
            assertField(before.path("fields"), "divisionNote", "settlementNote");

            var list = get(http, server, "/api/viewables?type=Places:Place");
            assertEquals("Places:Place", list.get(0).path("type").asText());
            assertEquals("Places:Town", list.get(1).path("type").asText());
            var requested = get(http, server, "/api/viewable/Places:Place/Q1");
            assertEquals("Places:Place", requested.path("type").asText());
            assertField(requested.path("fields"), "settlementNote", "divisionNote");
            assertEquals(before, get(http, server, "/api/viewable/Places:Division/Q1"));

            var subclass = get(http, server, "/api/viewable/Places:Place/Q2");
            assertEquals("Places:Town", subclass.path("type").asText());
            assertField(subclass.path("fields"), "townNote", "divisionNote");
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

    @Test void countryMapIsAvailableOnlyWhenItsConfiguredCodeHasACachedBoundary() throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Places");
        var country = model.getOrCreateClass("Place");
        model.rootClass(country);
        country.addField("code", FieldType.STRING, FieldCardinality.SINGLE);
        model.replaceDatasourceClass(null, new DatasourceClass("NaturalEarth",
                NaturalEarthDatasourceProvider.ID, List.of(NaturalEarthDatasourceProvider.COUNTRY)));
        OpenMapBinding.replace(country, OpenMapBinding.bind(country, new SourceRecipe(
                NaturalEarthDatasourceProvider.ID, NaturalEarthDatasourceProvider.COUNTRY,
                Map.of(NaturalEarthDatasourceProvider.CODE_FIELD, "code"))));
        var first = instance("Q1", "First", "Place");
        first.put("code", "AB");
        var second = instance("Q2", "Second", "Place");
        second.put("code", "ZZ");
        var declarations = dir.resolve("places.model.json").toFile();
        var snapshot = dir.resolve("places.json").toFile();
        new GeneratedProjectModelStore().save(model, declarations);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(
                List.of(first, second), snapshot, model, List.of());
        var store = new ViewableStore();
        DomainModelSource.register(store, "Places",
                DomainCatalog.open(snapshot, declarations, DomainStorage.in(dir.toFile())));
        var cache = new NaturalEarthData(dir.resolve("maps")) {
            @Override protected java.io.InputStream open() {
                throw new AssertionError("Opening a card or a map must never download a catalogue");
            }
        };
        var server = new ViewableHttpServer(store, cache);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            assertFalse(get(http, server, "/api/viewable/Places:Place/Q1").has("mapAvailable"));
            var withoutCache = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port()
                    + "/api/map/Q1?type=Places%3APlace")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(404, withoutCache.statusCode());
            Files.createDirectories(cache.cacheFile().getParent());
            String geoJson = """
                    {"type":"FeatureCollection","features":[
                     {"type":"Feature","properties":{"SUBUNIT":"First","ISO_A2":"AB"},
                      "geometry":{"type":"Polygon","coordinates":[[[16,46],[22,46],[22,48.5],[16,48.5],[16,46]]]}},
                     {"type":"Feature","properties":{"SUBUNIT":"Neighbor","ISO_A2":"CD"},
                      "geometry":{"type":"Polygon","coordinates":[[[15,46],[16,46],[16,48.5],[15,48.5],[15,46]]]}}]}
                    """;
            Files.writeString(cache.cacheFile(), geoJson);
            assertTrue(get(http, server, "/api/viewable/Places:Place/Q1").path("mapAvailable").asBoolean());
            assertFalse(get(http, server, "/api/viewable/Places:Place/Q2").has("mapAvailable"));
            var missing = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port()
                    + "/api/map/Q2?type=Places%3APlace")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(404, missing.statusCode());
            var map = get(http, server, "/api/map/Q1?type=Places%3APlace");
            assertTrue(map.path("viewBox").asText().startsWith("0 0 1024 "));
            assertFalse(map.at("/area/fillPath").asText().isBlank());
            assertEquals(1, map.path("land").size());
            assertEquals(NaturalEarthData.URL, map.at("/source/url").asText());
            assertFalse(map.has("sourceCard"));
            assertEquals(geoJson, Files.readString(cache.cacheFile()));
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
