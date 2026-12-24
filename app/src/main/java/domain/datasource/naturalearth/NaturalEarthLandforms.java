package domain.datasource.naturalearth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import wikidata.WikidataIds;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Natural Earth's physical features with one unambiguous geometry per Wikidata item and kind. */
final class NaturalEarthLandforms {
    private static final String ELEVATIONS = "ne_10m_geography_regions_elevation_points";
    private static final String REGIONS = "ne_10m_geography_regions_polys";

    enum Kind {
        PEAK("peak", "Summit point", ELEVATIONS),
        MOUNTAIN_RANGE("mountainRange", "Mountain range outline", REGIONS),
        DESERT("desert", "Desert outline", REGIONS);

        final String method;
        final String sourceLabel;
        private final String layer;

        Kind(String method, String sourceLabel, String layer) {
            this.method = method;
            this.sourceLabel = sourceLabel;
            this.layer = layer;
        }

        String sourceUrl() {
            return "https://github.com/nvkelso/natural-earth-vector/blob/"
                    + NaturalEarthData.VERSION + "/geojson/" + layer + ".geojson";
        }
    }

    sealed interface Geometry permits Point, Area { }
    record Point(double longitude, double latitude) implements Geometry { }
    record Area(List<NaturalEarthOutlines.Ring> rings) implements Geometry { }

    private NaturalEarthLandforms() { }

    static Geometry match(Kind kind, String qid) {
        return WikidataIds.isQid(qid) ? Bundled.LANDFORMS.get(kind).get(qid) : null;
    }

    private static final class Bundled {
        private static final Map<Kind, Map<String, Geometry>> LANDFORMS = load();
    }

    private static Map<Kind, Map<String, Geometry>> load() {
        var matches = new EnumMap<Kind, Map<String, Geometry>>(Kind.class);
        try {
            var elevations = features(ELEVATIONS);
            var regions = features(REGIONS);
            matches.put(Kind.PEAK, index(elevations, "featurecla", "mountain", "wikidataid", Kind.PEAK));
            matches.put(Kind.MOUNTAIN_RANGE, index(regions, "FEATURECLA", "Range/mtn", "WIKIDATAID", Kind.MOUNTAIN_RANGE));
            matches.put(Kind.DESERT, index(regions, "FEATURECLA", "Desert", "WIKIDATAID", Kind.DESERT));
            return Map.copyOf(matches);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static JsonNode features(String layer) throws IOException {
        var resource = NaturalEarthLandforms.class.getResourceAsStream(layer + ".geojson.gz");
        if (resource == null) throw new IOException("Missing the Natural Earth " + layer + " map layer.");
        try (var source = resource; var gzip = new GZIPInputStream(source)) {
            var features = new ObjectMapper().readTree(gzip).path("features");
            if (!features.isArray()) throw new IOException("Invalid Natural Earth " + layer + " map layer.");
            return features;
        }
    }

    private static Map<String, Geometry> index(
            JsonNode features, String classField, String featureClass, String idField, Kind kind) {
        var byId = new HashMap<String, JsonNode>();
        var conflicts = new HashSet<String>();
        for (var feature : features) {
            var properties = feature.path("properties");
            String qid = properties.path(idField).asText();
            if (!featureClass.equals(properties.path(classField).asText()) || !WikidataIds.isQid(qid)) continue;
            var geometry = feature.path("geometry");
            var previous = byId.putIfAbsent(qid, geometry);
            if (previous != null && !previous.equals(geometry)) conflicts.add(qid);
        }
        conflicts.forEach(byId::remove);
        var matches = new HashMap<String, Geometry>();
        byId.forEach((qid, geometry) -> {
            var shape = kind == Kind.PEAK ? point(geometry) : area(geometry);
            if (shape != null) matches.put(qid, shape);
        });
        return Map.copyOf(matches);
    }

    private static Point point(JsonNode geometry) {
        var coordinates = geometry.path("coordinates");
        if (!"Point".equals(geometry.path("type").asText()) || !coordinates.path(0).isNumber()
                || !coordinates.path(1).isNumber()) return null;
        return new Point(coordinates.path(0).asDouble(), coordinates.path(1).asDouble());
    }

    private static Area area(JsonNode geometry) {
        var rings = NaturalEarthOutlines.geometryRings(geometry, "", "");
        return rings.isEmpty() ? null : new Area(List.copyOf(rings));
    }
}
