package domain.datasource.naturalearth;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

/** Public-domain Natural Earth river lines bundled by the published Wikidata ID. */
public record NaturalEarthRiverCourses(Map<String, Course> courses) {
    public record Course(String layer, List<List<double[]>> lines) {
        public String sourceUrl() {
            return "https://github.com/nvkelso/natural-earth-vector/blob/"
                    + NaturalEarthData.VERSION + "/geojson/" + layer;
        }
    }

    public static NaturalEarthRiverCourses bundled() {
        return Bundled.CATALOGUE;
    }

    private static final class Bundled {
        private static final NaturalEarthRiverCourses CATALOGUE = load();

        private static NaturalEarthRiverCourses load() {
            try (var stream = NaturalEarthRiverCourses.class.getResourceAsStream("river-courses.json")) {
                if (stream == null) throw new IOException("Missing Natural Earth river courses.");
                return new ObjectMapper().readValue(stream, NaturalEarthRiverCourses.class);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }
}
