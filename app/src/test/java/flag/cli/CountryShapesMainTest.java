package flag.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The country shapes replace the mapsicon copies, whose terms are not an open licence
 * (#605). Each shape is keyed by ISO 3166-1 code: Natural Earth files some parts under
 * another code (Saint Helena under the United Kingdom) or under none (Crimea), and those
 * used to vanish from every shape without a word.
 */
class CountryShapesMainTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void aPartIsDrawnUnderTheCodeIsoGivesIt() throws Exception {
        var shapes = CountryShapesMain.shapes(collection(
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
        var shapes = CountryShapesMain.shapes(collection(
                feature("Fiji", "FJ", square(179, -17)),
                feature("Fiji", "FJ", square(-180, -17))));
        var projected = CountryShapesMain.project(shapes.byCode().get("fj"));
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (var ring : projected) {
            for (double[] p : ring.points()) { min = Math.min(min, p[0]); max = Math.max(max, p[0]); }
        }
        assertTrue(max - min < 5, "Fiji spans " + (max - min) + " degrees instead of about two");
    }

    @Test void theSvgFillsTheSquareCanvasWithOneBlackPath() throws Exception {
        var svg = CountryShapesMain.svg(CountryShapesMain.shapes(collection(
                feature("Hungary", "HU", square(16, 46)))).byCode().get("hu"));
        assertTrue(svg.contains("viewBox=\"0 0 1024 1024\""), svg);
        assertTrue(svg.contains("Natural Earth"), svg);
        assertEquals(1, svg.split("<path ", -1).length - 1, svg);
    }

    @Test void aTinyIslandIsDrawnAsAVisibleDot() throws Exception {
        var shapes = CountryShapesMain.shapes(collection(
                feature("Kiribati", "KI", square(170, 1)),
                feature("Kiribati", "KI", tiny(-150, 2))));
        String svg = CountryShapesMain.svg(shapes.byCode().get("ki"));
        assertTrue(svg.contains("a6.0 6.0"), svg);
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
