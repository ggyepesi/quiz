package quiz.web;

import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.config.DatasourceModelFixture;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.DatasourceClass;
import domain.datasource.api.SourceRecipe;
import domain.datasource.SettlementMapPoints;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthDatasourceProvider;
import domain.datasource.naturalearth.NaturalEarthMapFixture;
import domain.datasource.naturalearth.NaturalEarthOutlines;
import domain.datasource.naturalearth.NaturalEarthPlaces;
import domain.datasource.wikidata.WikidataCoordinateLocations;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static quiz.web.OpenMapServingTest.hasMap;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettlementMapServingTest {
    @TempDir Path cacheDirectory;

    @Test void servedMapsUseTheFirstAvailableSourceAndKeepItsCredit() throws Exception {
        var berlin = settlement("Q64", "Berlin");
        var budapest = settlement("Q1781", "A different caption");
        var aasiaat = settlement("Q211218", "Aasiaat");
        var excluded = List.of(settlement("Q999999999", "Berlin"), settlement("Q31493", "Abovyan"),
                settlement("Q119806208", "City of Francistown"), settlement("Q134178516", "Haarlem Jamborette"),
                settlement("Q31838618", "Bibakon"), settlement("Q31838645", "Setouakoton"),
                settlement("Q96279560", "Νήαρονς Κατ"), settlement("Q18808", "Pyongyang"));
        var reviewed = List.of(settlement("Q125562036", "Anigobwi"),
                settlement("Q798411", "Abbey of Saint Paul Outside the Walls"),
                settlement("Q131916944", "Burgemeesterskwartier (Alkmaar)"), settlement("Q5147809", "Coloane Village"),
                settlement("Q142136367", "costal azul"), settlement("Q134111624", "Q134111624"));
        var unconfigured = new WikidataDynamicObject("Q1781", "Budapest");
        unconfigured.type("Settlement");
        var cards = Stream.of(List.of(berlin, budapest, aasiaat, unconfigured), excluded, reviewed)
                .flatMap(List::stream).toList();
        var model = new GeneratedProjectModel();
        model.name("Countries");
        var place = model.getOrCreateClass("Place");
        model.rootClass(place);
        model.getOrCreateClass("Settlement");
        model.replaceDatasourceClass(null, new DatasourceClass("NaturalEarth",
                NaturalEarthDatasourceProvider.ID, List.of(NaturalEarthDatasourceProvider.SETTLEMENT)));
        DatasourceModelFixture.addMap(model, place, new SourceRecipe(
                NaturalEarthDatasourceProvider.ID, NaturalEarthDatasourceProvider.SETTLEMENT, Map.of()));
        var modelFile = cacheDirectory.resolve("countries.model.json").toFile();
        var snapshot = cacheDirectory.resolve("countries.snapshot.json").toFile();
        new GeneratedProjectModelStore().save(model, modelFile);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(cards, snapshot, model, List.of());
        var store = new ViewableStore();
        DomainModelSource.register(store, model.name(),
                DomainCatalog.open(snapshot, modelFile, DomainStorage.in(cacheDirectory.toFile())));
        var cache = new NaturalEarthData(cacheDirectory) {
            @Override protected java.io.InputStream open() {
                throw new AssertionError("Opening maps must not download boundary data");
            }
        };
        var bundled = SettlementMapPoints.bundled();
        var wikidataPoints = new HashMap<>(bundled.wikidata().points());
        wikidataPoints.put("Q64", new WikidataCoordinateLocations.Point(1, 1, "Q64$test"));
        var reviewedPoints = new HashMap<>(bundled.reviewed());
        var lowerPriorityPoint = new SettlementMapPoints.Point(1, 1, "Test source", "https://example.test/point");
        reviewedPoints.put("Q64", lowerPriorityPoint);
        reviewedPoints.put("Q211218", lowerPriorityPoint);
        var points = new SettlementMapPoints(new WikidataCoordinateLocations(wikidataPoints), reviewedPoints);
        var server = new ViewableHttpServer(store, cache, points);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            String card = "/api/viewable/Countries:Place/Q64";
            String point = "/api/map/Q64?type=Countries%3APlace";
            assertFalse(hasMap(get(http, server, card, 200)));
            get(http, server, point, 404);
            assertFalse(hasMap(get(http, server, "/api/viewable/Countries:Place/Q211218", 200)));
            assertFalse(hasMap(get(http, server, "/api/viewable/Countries:Place/Q125562036", 200)));

            Files.createDirectories(cache.cacheFile().getParent());
            Files.writeString(cache.cacheFile(), "{}");
            assertFalse(hasMap(get(http, server, card, 200)));
            String boundary = """
                    {"type":"FeatureCollection","features":[
                     {"type":"Feature","properties":{"SUBUNIT":"Near Berlin","ISO_A2":"DE"},
                      "geometry":{"type":"Polygon","coordinates":[[[12,51],[15,51],[15,54],[12,54],[12,51]]]}},
                     {"type":"Feature","properties":{"SUBUNIT":"Near Budapest","ISO_A2":"HU"},
                      "geometry":{"type":"Polygon","coordinates":[[[18,46],[20,46],[20,48],[18,48],[18,46]]]}},
                     {"type":"Feature","properties":{"SUBUNIT":"Near Aasiaat","ISO_A2":"GL"},
                      "geometry":{"type":"Polygon","coordinates":[[[-54,68],[-52,68],[-52,70],[-54,68]]]}},
                     {"type":"Feature","properties":{"SUBUNIT":"Nauru","ISO_A2":"NR"},
                      "geometry":{"type":"Polygon","coordinates":[[[166.8,-0.6],[167,-0.6],[167,-0.4],[166.8,-0.6]]]}}]}
                    """;
            Files.writeString(cache.cacheFile(), boundary);
            assertTrue(hasMap(get(http, server, card, 200)));
            assertFalse(hasMap(get(http, server, "/api/viewable/Countries:Settlement/Q1781", 200)));
            get(http, server, "/api/map/Q1781?type=Countries%3ASettlement", 404);
            assertTrue(hasMap(get(http, server, "/api/viewable/Countries:Place/Q1781", 200)));
            var budapestMap = get(http, server, "/api/map/Q1781?type=Countries%3APlace", 200);
            var expectedBudapest = NaturalEarthOutlines.pointMap(cache.cachedShapes().orElseThrow(), 19.081375, 47.501952);
            assertEquals(ViewableJson.mapper().valueToTree(expectedBudapest.land()), budapestMap.path("land"));
            assertEquals(NaturalEarthData.URL, budapestMap.at("/contextSource/url").asText());
            assertTrue(budapestMap.at("/appearanceOptions/placeNames").asBoolean());
            assertTrue(budapestMap.path("extents").isEmpty());
            assertFalse(budapestMap.has("background"));
            assertTrue(budapestMap.path("placeLabels").isEmpty());

            NaturalEarthMapFixture.writeRelief(cacheDirectory);
            var styled = get(http, server,
                    "/api/map/Q1781?type=Countries%3APlace&background=shaded-relief&placeNames=true", 200);
            assertEquals(budapestMap.path("point"), styled.path("point"));
            assertEquals(budapestMap.path("land"), styled.path("land"));
            assertEquals(budapestMap.path("source"), styled.path("source"));
            assertTrue(styled.at("/background/url").asText().startsWith("data:image/png;base64,"));
            var budapestLabel = StreamSupport.stream(styled.path("placeLabels").spliterator(), false)
                    .filter(label -> "Budapest".equals(label.path("text").asText())).findFirst().orElseThrow();
            assertEquals(expectedBudapest.point().get(0), budapestLabel.path("x").asDouble(), 0.000001);
            assertEquals(expectedBudapest.point().get(1), budapestLabel.path("y").asDouble(), 0.000001);
            for (var cardWithoutPoint : excluded) {
                var id = cardWithoutPoint.getIdentifier();
                assertFalse(hasMap(get(http, server, "/api/viewable/Countries:Place/" + id, 200)));
                get(http, server, "/api/map/" + id + "?type=Countries%3APlace", 404);
            }

            var map = get(http, server, point, 200);
            assertEquals("0 0 1024 640.0", map.path("viewBox").asText());
            assertEquals(512.0, map.path("point").get(0).asDouble());
            assertEquals(320.0, map.path("point").get(1).asDouble());
            assertEquals(1, map.path("land").size());
            assertEquals("Settlement point", map.at("/source/label").asText());
            assertEquals("https://www.naturalearthdata.com/downloads/10m-cultural-vectors/10m-populated-places/",
                    map.at("/source/url").asText());

            assertTrue(hasMap(get(http, server, "/api/viewable/Countries:Place/Q211218", 200)));
            var fallbackMap = get(http, server, "/api/map/Q211218?type=Countries%3APlace", 200);
            var expected = NaturalEarthOutlines.pointMap(
                    cache.cachedShapes().orElseThrow(), -52.869444444444, 68.709722222222);
            assertEquals(ViewableJson.mapper().valueToTree(expected.land()), fallbackMap.path("land"));
            assertEquals(map.path("point"), fallbackMap.path("point"));
            assertEquals("https://www.wikidata.org/w/rest.php/wikibase/v1/statements/q211218%24B344527A-FFEE-46BE-A4D5-B3F9D03E89CE",
                    fallbackMap.at("/source/url").asText());
            assertEquals("Wikidata coordinate (P625)", fallbackMap.at("/source/label").asText());

            for (var reviewedCard : reviewed) {
                var id = reviewedCard.getIdentifier();
                assertTrue(hasMap(get(http, server, "/api/viewable/Countries:Place/" + id, 200)), id);
                var reviewedMap = get(http, server, "/api/map/" + id + "?type=Countries%3APlace", 200);
                var reviewedPoint = bundled.reviewed().get(id);
                assertEquals(map.path("point"), reviewedMap.path("point"), id);
                assertEquals(reviewedPoint.sourceLabel(), reviewedMap.at("/source/label").asText(), id);
                assertEquals(reviewedPoint.sourceUrl(), reviewedMap.at("/source/url").asText(), id);
                if (id.equals("Q125562036")) {
                    var nauru = NaturalEarthOutlines.pointMap(cache.cachedShapes().orElseThrow(), 166.922699, -0.547213);
                    assertEquals(ViewableJson.mapper().valueToTree(nauru.land()), reviewedMap.path("land"));
                }
            }
            assertEquals(boundary, Files.readString(cache.cacheFile()));
        } finally {
            server.stop();
        }
    }

    @Test void theBundledReviewContainsExactlyTheSixApprovedIds() {
        assertEquals(Set.of("Q125562036", "Q798411", "Q131916944", "Q5147809", "Q142136367", "Q134111624"),
                SettlementMapPoints.bundled().reviewed().keySet());
    }

    @Test void onlyOneBestRankedEarthPointPerItemIsBundled() {
        var points = WikidataCoordinateLocations.bundled().points();
        assertEquals(417, points.size());
        var boujdour = points.get("Q599897");
        assertEquals(26.13333333, boujdour.latitude());
        assertEquals(-14.46666667, boujdour.longitude());
        assertEquals("Q599897$5D56D5A8-1C26-4EB3-98B5-297F8BA4B2EE", boujdour.statement());
        assertFalse(points.containsKey("Q31493")); // two normal-rank points
        assertFalse(points.containsKey("Q798411")); // no P625 statement
    }

    @Test void aWikidataIdWithConflictingCoordinatesDoesNotChooseOneByCaption() {
        var points = NaturalEarthPlaces.bundled();
        var budapest = points.match("Q1781").orElseThrow();
        assertEquals(19.081375, budapest.longitude());
        assertEquals(47.501952, budapest.latitude());
        assertTrue(points.match("Q18808").isEmpty());
        assertTrue(points.match("Q999999999").isEmpty());
    }

    private static JsonNode get(HttpClient http, ViewableHttpServer server, String path, int status)
            throws Exception {
        var uri = URI.create("http://127.0.0.1:" + server.port() + path);
        var result = http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, result.statusCode(), result::body);
        return ViewableJson.mapper().readTree(result.body());
    }

    private static WikidataDynamicObject settlement(String id, String name) {
        var value = new WikidataDynamicObject(id, name);
        value.type("Place");
        return value;
    }
}
