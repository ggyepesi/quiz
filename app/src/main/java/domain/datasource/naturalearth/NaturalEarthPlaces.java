package domain.datasource.naturalearth;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Natural Earth's published city and town points indexed by their source Wikidata ID. */
public record NaturalEarthPlaces(String source, String license, Map<String, List<Point>> places) {
    public record Point(String name, double longitude, double latitude) { }

    public static NaturalEarthPlaces bundled() {
        return Bundled.CATALOGUE;
    }

    /** A repeated identity can identify one point only if its coordinates agree. */
    public Optional<Point> match(String qid) {
        if (qid == null) return Optional.empty();
        var candidates = places.getOrDefault(qid, List.of());
        if (candidates.isEmpty()) return Optional.empty();
        var first = candidates.getFirst();
        return candidates.stream().allMatch(point -> point.longitude() == first.longitude()
                        && point.latitude() == first.latitude())
                ? Optional.of(first) : Optional.empty();
    }

    private static final class Bundled {
        private static final NaturalEarthPlaces CATALOGUE = load();

        private static NaturalEarthPlaces load() {
            try (var stream = NaturalEarthPlaces.class.getResourceAsStream("settlement-points.json")) {
                if (stream == null) throw new IOException("Missing Natural Earth settlement points.");
                return new ObjectMapper().readValue(stream, NaturalEarthPlaces.class);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }
}
