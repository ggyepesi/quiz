package domain.datasource.naturalearth;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.api.MapViewOperation;

import java.awt.Shape;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Natural Earth's published city and town points indexed by their source Wikidata ID. */
public record NaturalEarthPlaces(String source, String license, Map<String, List<Point>> places,
                                 List<List<String>> scaleRanks) {
    public record Point(String name, double longitude, double latitude) { }

    public static final String PAGE = "https://www.naturalearthdata.com/downloads/10m-cultural-vectors/10m-populated-places/";
    public static final String RESOURCE = "settlement-points.json";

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

    /** Natural Earth's most prominent visible places get first choice of space in the frame. */
    List<MapViewOperation.Label> labels(NaturalEarthOutlines.FrameGrid grid, int maxRank, Shape excludedArea) {
        var labels = new ArrayList<MapViewOperation.Label>();
        var occupied = new ArrayList<Rectangle2D>();
        for (int rank = 0; rank <= maxRank && rank < scaleRanks.size(); rank++) {
            for (String id : scaleRanks.get(rank)) {
                var place = match(id).orElse(null);
                if (place == null) continue;
                var point = grid.apply(new double[]{place.longitude(), place.latitude()});
                if (excludedArea != null && excludedArea.contains(point[0], point[1])) continue;
                var label = new Rectangle2D.Double(point[0] - 4, point[1] - 12, 14 + place.name().length() * 7.0, 21);
                if (label.getMinX() < 0 || label.getMaxX() > grid.width()
                        || label.getMinY() < 0 || label.getMaxY() > grid.height()
                        || occupied.stream().anyMatch(label::intersects)) continue;
                occupied.add(label);
                labels.add(new MapViewOperation.Label(place.name(), point[0], point[1]));
            }
        }
        return List.copyOf(labels);
    }

    private static final class Bundled {
        private static final NaturalEarthPlaces CATALOGUE = load();

        private static NaturalEarthPlaces load() {
            try (var stream = NaturalEarthPlaces.class.getResourceAsStream(RESOURCE)) {
                if (stream == null) throw new IOException("Missing Natural Earth settlement points.");
                return new ObjectMapper().readValue(stream, NaturalEarthPlaces.class);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }
}
