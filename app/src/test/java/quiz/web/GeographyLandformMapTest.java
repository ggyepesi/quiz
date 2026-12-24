package quiz.web;

import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.config.DatasourceModelFixture;
import domain.config.GeneratedProjectModelStore;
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static quiz.web.OpenMapServingTest.hasMap;

class GeographyLandformMapTest {
    private static final String RELIEF_SOURCE =
            "https://www.naturalearthdata.com/downloads/10m-raster-data/10m-shaded-relief/";

    private record Landform(String type, String id, String name, String layer) {
        WikidataDynamicObject fixture() {
            var item = new WikidataDynamicObject(id, name);
            item.type(type);
            return item;
        }

        String path() { return "/api/map/" + id + "?type=Geography%3A" + type + "&field=openMap"; }
        String card() { return "/api/viewable/Geography:" + type + "/" + id; }
    }

    @Test void reopenedGeographyCardsUseOnlyAnUnambiguousIdAndExposeTheNaturalEarthLayer(@TempDir Path temp)
            throws Exception {
        var storage = DomainStorage.in(temp.toFile());
        DatasourceModelFixture.copyTo(storage);
        var modelFile = storage.modelFile("Geography");
        Files.createDirectories(modelFile.toPath().getParent());
        Files.copy(Path.of("../data/wikidata/geography/geography.model.json"), modelFile.toPath());
        var model = new GeneratedProjectModelStore().load(modelFile);

        String pointLayer = "ne_10m_geography_regions_elevation_points";
        String areaLayer = "ne_10m_geography_regions_polys";
        var everest = new Landform("Peak", "Q513", "Different summit caption", pointLayer);
        var himalayas = new Landform("MountainRange", "Q5451", "Himalayas", areaLayer);
        var sahara = new Landform("Desert", "Q6583", "Sahara", areaLayer);
        var k2 = new Landform("Peak", "Q43512", "K2", pointLayer);
        var sameName = new Landform("Peak", "Q999999999", "Mount Everest", pointLayer);
        var ambiguous = new Landform("Peak", "Q522586", "Mount Olympus", pointLayer);
        var wrongKind = new Landform("MountainRange", "Q42070", "Gobi Desert", areaLayer);
        var fixtures = List.of(everest, himalayas, sahara, k2, sameName, ambiguous, wrongKind)
                .stream().map(Landform::fixture).toList();
        var snapshot = storage.snapshotFile(model.name());
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(fixtures, snapshot, model, List.of());
        var domain = DomainCatalog.open(snapshot, modelFile, storage);
        var store = new ViewableStore();
        DomainModelSource.register(store, model.name(), domain);

        var cache = NaturalEarthData.in(storage).cacheFile();
        Files.createDirectories(cache.getParent());
        Files.writeString(cache, """
                {"type":"FeatureCollection","features":[
                 {"type":"Feature","properties":{"SUBUNIT":"Nepal","ISO_A2":"NP"},
                  "geometry":{"type":"Polygon","coordinates":[[[84,26],[88,26],[88,29],[84,29],[84,26]]]}},
                 {"type":"Feature","properties":{"SUBUNIT":"Chad","ISO_A2":"TD"},
                  "geometry":{"type":"Polygon","coordinates":[[[14,12],[23,12],[23,23],[14,23],[14,12]]]}}]}
                """);
        NaturalEarthMapFixture.writeRelief(cache.getParent().getParent());
        var server = new ViewableHttpServer(store, storage);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            var peak = checkMap(http, server, everest);
            assertEquals(512.0, peak.at("/point/0").asDouble());
            assertEquals(320.0, peak.at("/point/1").asDouble());
            assertFalse(peak.has("area"));
            assertEquals(86.880596, peak.at("/presentation/fields/2/value").asDouble());
            assertEquals("shaded-relief", peak.at("/appearance/background").asText());
            assertTrue(peak.at("/background/terrain").asBoolean());
            assertTrue(peak.at("/background/url").asText().startsWith("data:image/png;base64,"));
            assertEquals("plain", peak.at("/appearanceOptions/backgrounds/0/id").asText());
            var plain = get(http, server, everest.path() + "&background=plain", 200);
            assertEquals("plain", plain.at("/appearance/background").asText());
            assertFalse(plain.has("background"));
            assertEquals(peak.path("point"), plain.path("point"));
            assertTrue(checkMap(http, server, k2).has("point"));
            for (var landform : List.of(himalayas, sahara)) {
                var area = checkMap(http, server, landform);
                assertFalse(area.at("/area/fillPath").asText().isBlank());
                assertFalse(area.has("point"));
                assertFalse(area.has("background"));
            }
            for (var landform : List.of(sameName, ambiguous, wrongKind)) {
                assertFalse(hasMap(get(http, server, landform.card(), 200)));
                get(http, server, landform.path(), 404);
            }
        } finally {
            server.stop();
        }
    }

    private static JsonNode checkMap(HttpClient http, ViewableHttpServer server, Landform landform) throws Exception {
        assertTrue(hasMap(get(http, server, landform.card(), 200)));
        var map = get(http, server, landform.path(), 200);
        assertEquals("Map", map.at("/presentation/fieldTabs/0/name").asText());
        assertEquals("Details", map.at("/presentation/fieldTabs/1/name").asText());
        var links = new ArrayList<String>();
        map.at("/presentation/fields").forEach(field -> {
            if ("link".equals(field.path("kind").asText())) links.add(field.path("url").asText());
        });
        var expectedLinks = new ArrayList<>(List.of("https://github.com/nvkelso/natural-earth-vector/blob/v5.1.2/geojson/"
                + landform.layer() + ".geojson", NaturalEarthData.URL));
        if ("Peak".equals(landform.type())) expectedLinks.add(RELIEF_SOURCE);
        assertEquals(expectedLinks, links);
        return map;
    }

    private static JsonNode get(HttpClient http, ViewableHttpServer server, String path, int status) throws Exception {
        var response = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response::body);
        return ViewableJson.mapper().readTree(response.body());
    }
}
