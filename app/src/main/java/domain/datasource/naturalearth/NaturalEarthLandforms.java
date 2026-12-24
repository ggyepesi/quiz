package domain.datasource.naturalearth;

import com.fasterxml.jackson.databind.JsonNode;
import domain.datasource.api.MapGeometryLayers;
import wikidata.WikidataIds;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Natural Earth's physical features with one unambiguous geometry per Wikidata item and kind. */
final class NaturalEarthLandforms {
    private static final Map<LayerKind, Map<String, Geometry>> LAYERS = new ConcurrentHashMap<>();

    enum Kind {
        PEAK("peak", "featurecla", "mountain", "wikidataid"),
        MOUNTAIN_RANGE("mountainRange", "FEATURECLA", "Range/mtn", "WIKIDATAID"),
        DESERT("desert", "FEATURECLA", "Desert", "WIKIDATAID");

        final String method;
        private final String classField;
        private final String featureClass;
        private final String idField;

        Kind(String method, String classField, String featureClass, String idField) {
            this.method = method;
            this.classField = classField;
            this.featureClass = featureClass;
            this.idField = idField;
        }
    }

    private record LayerKind(String resource, Kind kind) { }

    sealed interface Geometry permits Point, Area { }
    record Point(double longitude, double latitude) implements Geometry { }
    record Area(List<NaturalEarthOutlines.Ring> rings) implements Geometry { }

    private NaturalEarthLandforms() { }

    static MapGeometryLayers.Match<Geometry> match(Kind kind, List<MapGeometryLayers.Layer> layers, String qid) {
        return WikidataIds.isQid(qid) ? MapGeometryLayers.match(layers, layer ->
                LAYERS.computeIfAbsent(new LayerKind(layer.resource(), kind), NaturalEarthLandforms::index).get(qid)) : null;
    }

    private static Map<String, Geometry> index(LayerKind layer) {
        var kind = layer.kind();
        var byId = new HashMap<String, JsonNode>();
        var conflicts = new HashSet<String>();
        for (var feature : NaturalEarthPolygonLayers.features(layer.resource())) {
            var properties = feature.path("properties");
            String qid = properties.path(kind.idField).asText();
            if (!kind.featureClass.equals(properties.path(kind.classField).asText()) || !WikidataIds.isQid(qid)) continue;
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
