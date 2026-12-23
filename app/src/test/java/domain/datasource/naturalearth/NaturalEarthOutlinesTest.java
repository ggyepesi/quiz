package domain.datasource.naturalearth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The country shapes replace the mapsicon copies, whose terms are not an open licence
 * (#605). Each shape is keyed by ISO 3166-1 code: Natural Earth files some parts under
 * another code (Saint Helena under the United Kingdom) or under none (Crimea), and those
 * used to vanish from every shape without a word.
 */
class NaturalEarthOutlinesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void aPartIsDrawnUnderTheCodeIsoGivesIt() throws Exception {
        var shapes = NaturalEarthOutlines.shapes(collection(
                feature("England", "GB", square(0, 50)),
                feature("Saint Helena", "GB", square(-5, -16)),
                feature("Ukraine", "UA", square(30, 48)),
                feature("Crimea", "-99", square(34, 45)),
                feature("Bir Tawil", "-99", square(33, 21))));

        assertEquals(Set.of("gb", "sh", "ua"), shapes.byCode().keySet());
        assertEquals(1, shapes.byCode().get("gb").size());
        assertEquals(2, shapes.byCode().get("ua").size(), "Crimea belongs to Ukraine");
        assertEquals(List.of("Bir Tawil"), shapes.uncoded(), "An unassigned area is reported, not dropped silently");
    }

    @Test void aShapeAcrossTheAntimeridianStaysOneShape() throws Exception {
        var shapes = NaturalEarthOutlines.shapes(collection(
                feature("Fiji", "FJ", square(179, -17)),
                feature("Fiji", "FJ", square(-180, -17))));
        var projected = NaturalEarthOutlines.project(shapes.byCode().get("fj"));
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (var ring : projected) {
            for (double[] p : ring.points()) { min = Math.min(min, p[0]); max = Math.max(max, p[0]); }
        }
        assertTrue(max - min < 5, "Fiji spans " + (max - min) + " degrees instead of about two");
    }

    @Test void theSvgFillsTheSquareCanvasWithOneBlackPath() throws Exception {
        var svg = NaturalEarthOutlines.svg(NaturalEarthOutlines.shapes(collection(
                feature("Hungary", "HU", square(16, 46)))).byCode().get("hu"));
        assertTrue(svg.contains("viewBox=\"0 0 1024 1024\""), svg);
        assertTrue(svg.contains("Natural Earth"), svg);
        assertEquals(1, svg.split("<path ", -1).length - 1, svg);
    }

    /** An archipelago of specks is drawn as dots so it stays visible; a speck beside a
     *  real main body is below the drawing's resolution and adds nothing. */
    @Test void onlyAnArchipelagoOfSpecksIsDrawnAsDots() throws Exception {
        var atolls = NaturalEarthOutlines.shapes(collection(
                feature("Tokelau", "TK", tiny(-172, -9)),
                feature("Tokelau", "TK", tiny(-171.2, -8.5))));
        String archipelago = NaturalEarthOutlines.svg(atolls.byCode().get("tk"));
        assertEquals(2, archipelago.split("a12\\.0 12\\.0", -1).length / 2, archipelago);
        assertEquals(2, NaturalEarthOutlines.countryMap(atolls, "tk").outline().chars()
                .filter(character -> character == 'M').count());
        assertTrue(NaturalEarthOutlines.countryMap(atolls, "tk").outline().contains("a12.0 12.0"));

        var island = NaturalEarthOutlines.shapes(collection(
                feature("Mauritius", "MU", square(57, -20)),
                feature("Mauritius", "MU", tiny(57.5, -19.6))));
        String body = NaturalEarthOutlines.svg(island.byCode().get("mu"));
        assertFalse(body.contains("a12.0 12.0"), body);
        assertFalse(NaturalEarthOutlines.countryMap(island, "mu").outline().contains("a12.0 12.0"));
    }

    /** A distant island used to shrink the main body to a speck (France with Clipperton). */
    @Test void aDistantIslandIsLeftOutsideTheFrameAndNamed() throws Exception {
        var shapes = NaturalEarthOutlines.shapes(collection(
                feature("France", "FR", ring(-4, 43, 8)),
                feature("Corsica", "FR", ring(5.5, 42, 1)),
                feature("Clipperton Island", "FR", tiny(-109, 10))));
        var framed = NaturalEarthOutlines.frame(NaturalEarthOutlines.project(shapes.byCode().get("fr")));

        assertEquals(java.util.Set.of("France", "Corsica"),
                framed.drawn().stream().map(NaturalEarthOutlines.Ring::part).collect(java.util.stream.Collectors.toSet()));
        assertEquals(List.of("Clipperton Island"), framed.omitted());
        assertTrue(NaturalEarthOutlines.svg(shapes.byCode().get("fr"))
                .contains("Outside the frame, not drawn: Clipperton Island."));
    }

    private static JsonNode collection(String... features) throws Exception {
        return JSON.readTree("{\"type\":\"FeatureCollection\",\"features\":[" + String.join(",", features) + "]}");
    }

    private static String feature(String subunit, String code, String polygon) {
        return "{\"type\":\"Feature\",\"properties\":{\"SUBUNIT\":\"" + subunit + "\",\"ISO_A2_EH\":\"" + code
                + "\",\"ISO_A2\":\"" + code + "\"},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[" + polygon + "]}}";
    }

    private static String square(double lon, double lat) {
        return ring(lon, lat, 1);
    }

    private static String tiny(double lon, double lat) {
        return ring(lon, lat, 0.001);
    }

    private static String ring(double lon, double lat, double size) {
        return "[[" + lon + "," + lat + "],[" + (lon + size) + "," + lat + "],[" + (lon + size) + "," + (lat + size)
                + "],[" + lon + "," + (lat + size) + "],[" + lon + "," + lat + "]]";
    }
}
