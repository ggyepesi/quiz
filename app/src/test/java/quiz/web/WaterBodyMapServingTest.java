package quiz.web;

import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.config.DatasourceClass;
import domain.config.DatasourceModelFixture;
import domain.config.GeneratedProjectModelStore;
import domain.config.OpenMapBinding;
import domain.datasource.api.MapGeometryLayers;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthMapFixture;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quiz.web.sources.DomainModelSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static quiz.web.OpenMapServingTest.hasMap;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WaterBodyMapServingTest {
    @Test void savedWaterBodyCardsUsePrimaryOutlinesBeforeRegionalLakeFallbacks(@TempDir Path temp) throws Exception {
        var storage = DomainStorage.in(temp.toFile());
        DatasourceModelFixture.copyTo(storage);
        var server = serveGeography(storage, List.of(water("Q6383", "Lake Balaton"),
                water("Q166", "Black Sea"), water("Q15523", "Lake Como"), water("Q14381", "Lake Lucerne"),
                water("Q329266", "Crater Lake"), water("Q14638254", "Percival Lakes"),
                water("Q2639916", "Lake Mogotoyevo"), water("Q999999999", "Lake Balaton")));
        try (var http = HttpClient.newHttpClient()) {
            var lake = checkMap(http, server, "Q6383", "ne_10m_lakes.geojson");
            var sea = checkMap(http, server, "Q166", "ne_10m_geography_marine_polys.geojson");
            assertNotEquals(lake.path("area"), sea.path("area"));
            checkMap(http, server, "Q15523", "ne_10m_lakes.geojson");
            var lucerne = checkMap(http, server, "Q14381", "ne_10m_lakes_europe.geojson");
            var crater = checkMap(http, server, "Q329266", "ne_10m_lakes_north_america.geojson");
            assertEquals("Regional lakes — Europe", lucerne.at("/presentation/fields/1/label").asText());
            assertEquals("Regional lakes — North America", crater.at("/presentation/fields/1/label").asText());
            assertEquals(5, lucerne.path("geometryLayers").size());
            assertEquals(lucerne.path("geometryLayers"), crater.path("geometryLayers"));
            String mapRequest = "/api/map/%s?type=Geography%%3ABodyOfWater";
            String europe = "ne_10m_lakes_europe.geojson.gz";
            assertEquals(europe, lucerne.path("geometryLayer").asText(), "The reported layer is the one that matched");
            var regionalComo = get(http, server, mapRequest.formatted("Q15523") + "&geometryLayer=" + europe, 200);
            assertEquals(europe, regionalComo.path("geometryLayer").asText());
            assertEquals(lucerne.path("geometryLayers"), regionalComo.path("geometryLayers"));
            assertEquals("Regional lakes — Europe", regionalComo.at("/presentation/fields/1/label").asText());
            get(http, server, mapRequest.formatted("Q14381") + "&geometryLayer=ne_10m_lakes.geojson.gz", 404);
            get(http, server, mapRequest.formatted("Q14381") + "&geometryLayer=missing.geojson.gz", 400);
            checkMap(http, server, "Q14381", "ne_10m_lakes_europe.geojson");
            assertNotEquals(lucerne.path("area"), crater.path("area"));
            checkMap(http, server, "Q14638254", "ne_10m_lakes_australia.geojson");
            NaturalEarthMapFixture.writeRelief(NaturalEarthData.in(storage).cacheFile().getParent().getParent());
            var styled = get(http, server,
                    "/api/map/Q6383?type=Geography%3ABodyOfWater&background=shaded-relief&placeNames=true", 200);
            assertEquals(lake.path("area"), styled.path("area"));
            assertTrue(styled.at("/background/terrain").asBoolean());
            assertTrue(styled.at("/appearance/placeNames").asBoolean());
            assertEquals("placeNamesSource", styled.at("/presentation/fieldTabs/1/fields/3").asText());
            for (String id : List.of("Q2639916", "Q999999999")) {
                assertFalse(hasMap(get(http, server, "/api/viewable/Geography:BodyOfWater/" + id, 200)));
                get(http, server, "/api/map/" + id + "?type=Geography%3ABodyOfWater", 404);
            }
        } finally {
            server.stop();
        }
    }

    @Test void changingTheSavedDatasourceLayersChangesMapAvailabilityAndPriority(@TempDir Path temp) throws Exception {
        var storage = DomainStorage.in(temp.toFile());
        DatasourceModelFixture.copyTo(storage);
        var store = new GeneratedProjectModelStore();
        var catalogue = store.load(storage.modelFile("Datasources"));
        var original = catalogue.findDatasourceClass("NaturalEarth");
        var revised = original.geometryLayers().get("waterBody").stream()
                .filter(layer -> !layer.resource().equals("ne_10m_lakes_north_america.geojson.gz"))
                .map(layer -> new MapGeometryLayers.Layer(3 - layer.priority(), layer.name(), layer.resource(), layer.sourceUrl()))
                .toList();
        var geometry = new LinkedHashMap<>(original.geometryLayers());
        geometry.put("waterBody", revised);
        catalogue.replaceDatasourceClass(original, new DatasourceClass(original.name(), original.providerId(),
                original.methodIds(), "", original.instanceFieldIds(), false, geometry));
        store.save(catalogue, storage.modelFile("Datasources"));

        var server = serveGeography(storage, List.of(water("Q15523", "Lake Como"), water("Q329266", "Crater Lake")));
        try (var http = HttpClient.newHttpClient()) {
            var lake = checkMap(http, server, "Q15523", "ne_10m_lakes_europe.geojson");
            assertEquals(ViewableJson.mapper().valueToTree(MapGeometryLayers.ordered(revised)), lake.path("geometryLayers"));
            assertFalse(hasMap(get(http, server, "/api/viewable/Geography:BodyOfWater/Q329266", 200)));
            get(http, server, "/api/map/Q329266?type=Geography%3ABodyOfWater", 404);
        } finally {
            server.stop();
        }
    }

    private static ViewableHttpServer serveGeography(DomainStorage storage, List<WikidataDynamicObject> waters) throws Exception {
        var repository = DomainStorage.in(Path.of("../data/wikidata").toFile());
        var modelFile = storage.modelFile("Geography");
        Files.createDirectories(modelFile.toPath().getParent());
        Files.copy(repository.modelFile("Geography").toPath(), modelFile.toPath());
        var model = new GeneratedProjectModelStore().load(modelFile);
        var binding = OpenMapBinding.calls(model, model.findClass("BodyOfWater")).getFirst().binding();
        assertEquals("waterBody", OpenMapBinding.declaration(model, binding).operationId());
        var snapshot = storage.snapshotFile(model.name());
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(waters, snapshot, model, List.of());
        var store = new ViewableStore();
        DomainModelSource.register(store, model.name(), DomainCatalog.open(snapshot, modelFile, storage));
        var cache = NaturalEarthData.in(storage).cacheFile();
        Files.createDirectories(cache.getParent());
        Files.writeString(cache, """
                {"type":"FeatureCollection","features":[
                 {"type":"Feature","properties":{"SUBUNIT":"Hungary","ISO_A2":"HU"},
                  "geometry":{"type":"Polygon","coordinates":[[[16,45],[23,45],[23,49],[16,49],[16,45]]]}}]}
                """);
        var server = new ViewableHttpServer(store, storage);
        server.start(0);
        return server;
    }

    private static JsonNode checkMap(HttpClient http, ViewableHttpServer server, String id, String layer) throws Exception {
        assertTrue(hasMap(get(http, server, "/api/viewable/Geography:BodyOfWater/" + id, 200)));
        var map = get(http, server, "/api/map/" + id + "?type=Geography%3ABodyOfWater", 200);
        assertFalse(map.at("/area/fillPath").asText().isBlank());
        assertEquals("Map", map.at("/presentation/fieldTabs/0/name").asText());
        assertEquals("Details", map.at("/presentation/fieldTabs/1/name").asText());
        assertEquals("map-drawing", map.at("/presentation/fields/0/kind").asText());
        var links = new ArrayList<String>();
        map.at("/presentation/fields").forEach(field -> {
            if ("link".equals(field.path("kind").asText())) links.add(field.path("url").asText());
        });
        assertEquals(List.of("https://github.com/nvkelso/natural-earth-vector/blob/v5.1.2/geojson/" + layer,
                NaturalEarthData.URL), links);
        return map;
    }

    private static WikidataDynamicObject water(String qid, String name) {
        var water = new WikidataDynamicObject(qid, name);
        water.type("BodyOfWater");
        return water;
    }

    private static JsonNode get(HttpClient http, ViewableHttpServer server, String path, int status) throws Exception {
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        return ViewableJson.mapper().readTree(response.body());
    }
}
