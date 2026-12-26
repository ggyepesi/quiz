package domain.datasource.naturalearth;

import com.fasterxml.jackson.databind.JsonNode;
import domain.datasource.api.MapGeometryLayers;
import wikidata.WikidataIds;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Natural Earth's physical features with one unambiguous geometry per Wikidata item and kind. */
final class NaturalEarthLandforms {
    private static final Map<LayerKind, Index> LAYERS = new ConcurrentHashMap<>();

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
    private record Index(Map<String, Geometry> geometries, Set<String> candidateIds,
                         Map<String, String> englishNames) { }

    sealed interface Geometry permits Point, Area { }
    record Point(double longitude, double latitude) implements Geometry { }
    record Area(List<NaturalEarthOutlines.Ring> rings) implements Geometry { }

    private NaturalEarthLandforms() { }

    static void validate(Kind kind, MapGeometryLayers.Layer layer) {
        NaturalEarthPolygonLayers.validate(layer);
        if (index(kind, layer).geometries().isEmpty()) {
            throw new IllegalArgumentException("Layer “" + layer.name()
                    + "” has no usable geometry with a Wikidata ID for NaturalEarth." + kind.method + ".");
        }
    }

    static MapGeometryLayers.Match<Geometry> match(Kind kind, List<MapGeometryLayers.Layer> layers, String qid) {
        return WikidataIds.isQid(qid) ? MapGeometryLayers.match(layers, layer ->
                index(kind, layer).geometries().get(qid)) : null;
    }

    static List<String> candidateIds(Kind kind, List<MapGeometryLayers.Layer> layers) {
        return layers.stream().flatMap(layer -> index(kind, layer).candidateIds().stream())
                .distinct().sorted().toList();
    }

    static String englishName(Kind kind, MapGeometryLayers.Layer layer, String qid) {
        return index(kind, layer).englishNames().get(qid);
    }

    private static Index index(Kind kind, MapGeometryLayers.Layer layer) {
        return LAYERS.computeIfAbsent(new LayerKind(layer.resource(), kind), NaturalEarthLandforms::index);
    }

    private static Index index(LayerKind layer) {
        var kind = layer.kind();
        var byId = new HashMap<String, JsonNode>();
        var namesById = new HashMap<String, Set<String>>();
        var conflicts = new HashSet<String>();
        for (var feature : NaturalEarthPolygonLayers.features(layer.resource())) {
            var properties = feature.path("properties");
            String qid = properties.path(kind.idField).asText();
            if (!kind.featureClass.equals(properties.path(kind.classField).asText()) || !WikidataIds.isQid(qid)) continue;
            var geometry = feature.path("geometry");
            String english = properties.path("name_en").asText().strip();
            if (!english.isEmpty()) namesById.computeIfAbsent(qid, ignored -> new HashSet<>()).add(english);
            var previous = byId.putIfAbsent(qid, geometry);
            if (previous != null && !previous.equals(geometry)) conflicts.add(qid);
        }
        var matches = new HashMap<String, Geometry>();
        byId.forEach((qid, geometry) -> {
            if (conflicts.contains(qid)) return;
            var shape = kind == Kind.PEAK ? point(geometry) : area(geometry);
            if (shape != null) matches.put(qid, shape);
        });
        var englishNames = new HashMap<String, String>();
        namesById.forEach((qid, names) -> {
            if (names.size() == 1) englishNames.put(qid, names.iterator().next());
        });
        return new Index(Map.copyOf(matches), Set.copyOf(byId.keySet()), Map.copyOf(englishNames));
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
