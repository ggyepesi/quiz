package quiz.web;

import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.build.DomainSave;
import domain.config.DatasourceModelFixture;
import domain.config.DatasourceResultViews;
import domain.config.DomainReference;
import domain.config.GeneratedProjectModelStore;
import domain.config.OpenMapBinding;
import domain.config.OnDemandFields;
import domain.curation.ManualCuration;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthMapFixture;
import domain.datasource.naturalearth.NaturalEarthRiverCourses;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import objectview.viewconfig.ViewConfig;
import quiz.web.sources.DomainModelSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static quiz.web.OpenMapServingTest.hasMap;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RiverMapServingTest {
    @TempDir Path cacheDirectory;

    @Test void onlySavedRiversWithAnExactCourseCanOpenTheSourcedMap() throws Exception {
        var danube = river("Q1653", "Danube");
        var nile = river("Q3392", "Nile");
        var sameName = river("Q999999999", "Danube");
        var colorado = river("Q1265", "Colorado River");
        var storage = DomainStorage.in(cacheDirectory.toFile());
        DatasourceModelFixture.copyTo(storage);
        var repo = DomainStorage.in(Path.of("../data/wikidata").toFile());
        var modelFile = storage.modelFile("Geography");
        Files.createDirectories(modelFile.toPath().getParent());
        Files.copy(repo.modelFile("Geography").toPath(), modelFile.toPath());
        var model = new GeneratedProjectModelStore().load(modelFile);
        var method = OpenMapBinding.declaration(model, OpenMapBinding.calls(model, model.findClass("River")).getFirst().binding());
        assertEquals("Datasources", method.owner().importedFrom());
        assertEquals("river", method.operationId());
        var previousModel = model.copy();
        previousModel.imports(List.of());
        previousModel.findClass("River").fields().removeIf(OnDemandFields::isOnDemand);
        assertFalse(DomainSave.signature(model).isBlank());
        assertEquals(DomainSave.signature(previousModel), DomainSave.signature(model));
        var wrongClass = new WikidataDynamicObject("Q584", "Rhine");
        wrongClass.type("BodyOfWater");
        var snapshot = storage.snapshotFile(model.name());
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(
                List.of(danube, nile, sameName, colorado, wrongClass), snapshot, model, List.of());
        var store = new ViewableStore();
        DomainModelSource.register(store, model.name(), DomainCatalog.open(snapshot, modelFile, storage));
        var cache = new NaturalEarthData(cacheDirectory) {
            @Override protected InputStream open() {
                throw new AssertionError("Opening a river map must not download boundary data");
            }
        };
        var server = new ViewableHttpServer(store, cache);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            String card = "/api/viewable/Geography:River/";
            String query = "?type=Geography%3ARiver";
            String maps = "/api/map/";
            assertFalse(hasMap(get(http, server, card + "Q1653", 200)));
            get(http, server, maps + "Q1653" + query, 404);

            Files.createDirectories(cache.cacheFile().getParent());
            Files.writeString(cache.cacheFile(), "{}");
            assertFalse(hasMap(get(http, server, card + "Q1653", 200)));

            String boundary = """
                    {"type":"FeatureCollection","features":[
                     {"type":"Feature","properties":{"SUBUNIT":"Switzerland","ISO_A2":"CH"},
                      "geometry":{"type":"Polygon","coordinates":[[[6,45],[11,45],[11,49],[6,49],[6,45]]]}}]}
                    """;
            Files.writeString(cache.cacheFile(), boundary);
            assertTrue(hasMap(get(http, server, card + "Q1653", 200)));
            var map = get(http, server, maps + "Q1653" + query, 200);
            assertEquals("0 0 1024 640.0", map.path("viewBox").asText());
            assertEquals(1, map.path("land").size());
            String course = map.path("course").asText();
            assertEquals(NaturalEarthRiverCourses.bundled().courses().get("Q1653").lines().size(),
                    course.chars().filter(c -> c == 'M').count());
            assertFalse(course.contains("Z"));
            assertEquals("https://github.com/nvkelso/natural-earth-vector/blob/v5.1.2/geojson/ne_10m_rivers_lake_centerlines_scale_rank.geojson",
                    map.at("/source/url").asText());
            assertEquals("Map", map.at("/presentation/fieldTabs/0/name").asText());
            assertEquals("map-drawing", map.at("/presentation/fields/0/kind").asText());
            assertEquals("Details", map.at("/presentation/fieldTabs/1/name").asText());
            assertEquals("source", map.at("/presentation/fieldTabs/1/fields/0").asText());
            NaturalEarthMapFixture.writeRelief(cacheDirectory);
            var styled = get(http, server, maps + "Q1653" + query + "&background=shaded-relief&placeNames=true", 200);
            assertEquals(course, styled.path("course").asText());
            assertTrue(styled.at("/background/terrain").asBoolean());
            assertFalse(styled.path("placeLabels").isEmpty());
            assertEquals("reliefSource", styled.at("/presentation/fieldTabs/1/fields/2").asText());

            var rivers = get(http, server, maps + "Q3392" + query, 200);
            assertEquals("ne_10m_rivers_lake_centerlines_scale_rank.geojson", rivers.path("geometryLayer").asText());
            assertEquals("Global rivers and lake centerlines", rivers.at("/source/label").asText());
            assertEquals(206, rivers.path("overlayChoices").size());
            assertEquals(51, rivers.at("/appearanceOptions/backgrounds").size());
            String layer = "ne_50m_coastline.geojson";
            Files.writeString(cache.cacheFile().resolveSibling(layer), """
                    {"type":"FeatureCollection","features":[
                     {"type":"Feature","properties":{},"geometry":
                      {"type":"LineString","coordinates":[[30,25],[31,29],[32,31]]}}]}
                    """);
            NaturalEarthMapFixture.writeRaster(cacheDirectory.resolve("50m_raster-NE1_50M_SR.zip"), "NE1_50M_SR",
                    new java.awt.image.BufferedImage(360, 180, java.awt.image.BufferedImage.TYPE_INT_RGB));
            var layered = get(http, server, maps + "Q3392" + query + "&overlay=" + layer + "&background=ne1_50m_sr", 200);
            assertEquals(rivers.path("course").asText(), layered.path("course").asText());
            assertEquals(rivers.path("geometryLayer"), layered.path("geometryLayer"));
            assertEquals("https://github.com/nvkelso/natural-earth-vector/blob/v5.1.2/geojson/" + layer,
                    layered.at("/overlay/source/url").asText());
            assertTrue(layered.at("/overlay/drawing/url").asText().startsWith("data:image/png;base64,"));
            assertTrue(layered.at("/background/url").asText().startsWith("data:image/png;base64,"));
            assertTrue(layered.path("presentation").findValuesAsText("url")
                    .contains("https://www.naturalearthdata.com/downloads/50m-raster-data/50m-natural-earth-1/"));
            get(http, server, maps + "Q3392" + query + "&overlay=unknown-layer", 400);
            for (String id : List.of("Q999999999", "Q1265")) {
                assertFalse(hasMap(get(http, server, card + id, 200)));
                get(http, server, maps + id + query, 404);
            }
            assertFalse(hasMap(get(http, server, "/api/viewable/Geography:BodyOfWater/Q584", 200)));
            get(http, server, maps + "Q584?type=Geography%3ABodyOfWater", 404);
            assertEquals(boundary, Files.readString(cache.cacheFile()));
        } finally {
            server.stop();
        }
    }

    @Test void aMapViewCanHideTheDrawingAndExposeOnlyTheConfiguredSourceField() throws Exception {
        var storage = DomainStorage.in(cacheDirectory.toFile());
        var repo = DomainStorage.in(Path.of("../data/wikidata").toFile());
        var modelStore = new GeneratedProjectModelStore();
        var model = modelStore.load(repo.modelFile("Geography"));
        var river = model.findClass("River");
        var binding = OpenMapBinding.calls(model, river).getFirst().binding();
        var declaration = OpenMapBinding.declaration(model, binding).owner();
        var view = ViewConfig.leaf();
        view.addField("source", ViewConfig.leaf());
        view.fieldTabs(List.of(new ViewConfig.Tab("Map", List.of("map")),
                new ViewConfig.Tab("Evidence", List.of("source", "contextSource"))));
        OnDemandFields.declared(model, river).getFirst().resultView(DatasourceResultViews.write(declaration, view));
        var modelFile = storage.modelFile(model.name());
        var snapshot = storage.snapshotFile(model.name());
        modelStore.save(model, modelFile);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(river("Q1653", "Danube")),
                snapshot, model, List.of());
        var store = new ViewableStore();
        DomainModelSource.register(store, model.name(), DomainCatalog.open(snapshot, modelFile, storage));
        var cache = new NaturalEarthData(cacheDirectory);
        Files.createDirectories(cache.cacheFile().getParent());
        Files.writeString(cache.cacheFile(), """
                {"type":"FeatureCollection","features":[
                 {"type":"Feature","properties":{"SUBUNIT":"Hungary","ISO_A2":"HU"},
                  "geometry":{"type":"Polygon","coordinates":[[[16,45],[23,45],[23,49],[16,49],[16,45]]]}}]}
                """);
        var server = new ViewableHttpServer(store, cache);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            var map = get(http, server, "/api/map/Q1653?type=Geography%3ARiver", 200);
            assertFalse(map.has("viewBox"));
            assertEquals(1, map.at("/presentation/fields").size());
            assertEquals("link", map.at("/presentation/fields/0/kind").asText());
            assertTrue(map.at("/presentation/fields/0/url").asText().contains("river"));
            assertEquals(1, map.at("/presentation/fieldTabs").size());
            assertEquals("Evidence", map.at("/presentation/fieldTabs/0/name").asText());
            assertEquals("source", map.at("/presentation/fieldTabs/0/fields/0").asText());
        } finally {
            server.stop();
        }
    }

    @Test void aReopenedRiverDrawsOnlyItsSavedCountryAndSettlementLinks() throws Exception {
        var storage = DomainStorage.in(cacheDirectory.toFile());
        DatasourceModelFixture.copyTo(storage);
        var repo = DomainStorage.in(Path.of("../data/wikidata").toFile());
        var modelStore = new GeneratedProjectModelStore();
        var snapshots = new WikidataDynamicObjectJsonStore();
        var store = new ViewableStore();
        for (String name : List.of("Countries", "Geography")) {
            var modelFile = storage.modelFile(name);
            var snapshot = storage.snapshotFile(name);
            Files.createDirectories(modelFile.toPath().getParent());
            Files.copy(repo.modelFile(name).toPath(), modelFile.toPath());
            var model = modelStore.load(modelFile);
            List<WikidataDynamicObject> cards;
            if (name.equals("Countries")) {
                var country = entity("Q28", "Hungary", "Country");
                country.put("isoCode", "HU");
                var other = entity("Q183", "Germany", "Country");
                other.put("isoCode", "DE");
                cards = List.of(country, other, entity("Q1781", "Budapest", "Settlement"),
                        entity("Q1741", "Vienna", "Settlement"));
            } else {
                var danube = river("Q1653", "Danube");
                danube.put("countries", List.of(WikidataDynamicObject.domainReference("Q28", "Hungary",
                        new DomainReference("Countries", "Country"))));
                var correctionSource = ManualCuration.fileForSnapshot(repo.snapshotFile(name));
                Files.copy(correctionSource.toPath(), ManualCuration.fileForSnapshot(snapshot).toPath());
                cards = List.of(danube, river("Q1675", "Aare"));
            }
            snapshots.saveWithFieldGraph(cards, snapshot, model, List.of());
            DomainModelSource.register(store, name, DomainCatalog.open(snapshot, modelFile, storage));
        }

        var curation = ManualCuration.forSnapshot(storage.snapshotFile("Geography"));
        var budapest = curation.corrections().stream()
                .filter(correction -> correction.qid().equals("Q1653")
                        && correction.field().equals("settlementsAlongTheRiver"))
                .findFirst().orElseThrow();
        assertEquals("https://en.wikipedia.org/w/index.php?title=Danube&oldid=1390460206",
                budapest.source().recordUrl());

        var cache = new NaturalEarthData(cacheDirectory) {
            @Override protected InputStream open() {
                throw new AssertionError("Opening a river map must not download boundary data");
            }
        };
        Files.createDirectories(cache.cacheFile().getParent());
        Files.writeString(cache.cacheFile(), """
                {"type":"FeatureCollection","features":[
                 {"type":"Feature","properties":{"SUBUNIT":"Hungary","ISO_A2":"HU"},
                  "geometry":{"type":"Polygon","coordinates":[[[16,45],[23,45],[23,49],[16,49],[16,45]]]}},
                 {"type":"Feature","properties":{"SUBUNIT":"Germany","ISO_A2":"DE"},
                  "geometry":{"type":"Polygon","coordinates":[[[8,46],[15,46],[15,50],[8,50],[8,46]]]}}]}
                """);
        var server = new ViewableHttpServer(store, cache);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            var danube = get(http, server, "/api/map/Q1653?type=Geography%3ARiver", 200);
            var context = danube.path("context");
            assertEquals(2, context.size());
            var hungary = context.get(0);
            assertEquals("Q28", hungary.at("/card/id").asText());
            assertFalse(hungary.path("outline").asText().isBlank());
            assertNotEquals(danube.path("viewBox").asText(), hungary.path("viewBox").asText());
            var city = context.get(1);
            assertEquals("Q1781", city.at("/card/id").asText());
            assertEquals("Settlement", city.at("/card/type").asText());
            assertEquals("Countries", city.at("/card/domain").asText());
            assertEquals(2, city.path("point").size());
            assertTrue(city.at("/source/url").asText().contains("populated-places"));
            assertTrue(get(http, server, "/api/map/Q1675?type=Geography%3ARiver", 200).path("context").isEmpty());
        } finally {
            server.stop();
        }
    }

    @Test void theBundledCoursesCoverTheAuditedCards() {
        var courses = NaturalEarthRiverCourses.bundled().courses();
        assertEquals(635, courses.size());
        assertTrue(courses.containsKey("Q1653"));
        assertTrue(courses.containsKey("Q3392"));
        assertFalse(courses.containsKey("Q1265"));
        assertFalse(courses.containsKey("Q216950"));
    }

    private static WikidataDynamicObject river(String id, String name) {
        return entity(id, name, "River");
    }

    private static WikidataDynamicObject entity(String id, String name, String type) {
        var value = new WikidataDynamicObject(id, name);
        value.type(type);
        return value;
    }

    private static JsonNode get(HttpClient http, ViewableHttpServer server, String path, int status) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + server.port() + path);
        var result = http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, result.statusCode(), result::body);
        return ViewableJson.mapper().readTree(result.body());
    }
}
