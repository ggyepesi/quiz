package domain.datasource.wikidata;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

/** Bundled CC0 Wikidata P625 points with one best-ranked Earth location per item. */
public record WikidataCoordinateLocations(Map<String, Point> points) {
    public static final String RESOURCE = "settlement-coordinates.json";
    public record Point(double longitude, double latitude, String statement) { }

    public static WikidataCoordinateLocations bundled() {
        return Bundled.CATALOGUE;
    }

    private static final class Bundled {
        private static final WikidataCoordinateLocations CATALOGUE = load();

        private static WikidataCoordinateLocations load() {
            try (var stream = WikidataCoordinateLocations.class.getResourceAsStream(RESOURCE)) {
                if (stream == null) throw new IOException("Missing Wikidata settlement coordinates.");
                return new ObjectMapper().readValue(stream, WikidataCoordinateLocations.class);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }
}
