package domain.datasource.naturalearth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.api.MapGeometryLayers;
import wikidata.WikidataIds;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

/** Reads bundled Natural Earth polygon layers with published Wikidata identities. */
final class NaturalEarthPolygonLayers {
    private static final Map<String, Map<String, List<NaturalEarthOutlines.Ring>>> LAYERS = new ConcurrentHashMap<>();

    private NaturalEarthPolygonLayers() { }

    static MapGeometryLayers.Match<List<NaturalEarthOutlines.Ring>> match(
            List<MapGeometryLayers.Layer> layers, String qid) {
        return WikidataIds.isQid(qid) ? MapGeometryLayers.match(layers,
                layer -> LAYERS.computeIfAbsent(layer.resource(), NaturalEarthPolygonLayers::read).get(qid)) : null;
    }

    static void validate(MapGeometryLayers.Layer layer) {
        String resource = layer.resource();
        if (!resource.matches("[a-zA-Z0-9_-]+\\.geojson\\.gz")
                || NaturalEarthPolygonLayers.class.getResource(resource) == null) {
            throw new IllegalArgumentException("Choose a bundled Natural Earth GeoJSON resource for " + layer.name() + ".");
        }
    }

    private static Map<String, List<NaturalEarthOutlines.Ring>> read(String resource) {
        var byId = new LinkedHashMap<String, List<NaturalEarthOutlines.Ring>>();
        for (var feature : features(resource)) {
            var properties = feature.path("properties");
            String qid = properties.path("wikidataid").asText();
            if (!WikidataIds.isQid(qid)) continue;
            var rings = NaturalEarthOutlines.geometryRings(feature.path("geometry"), properties.path("name").asText(), "");
            if (!rings.isEmpty()) byId.computeIfAbsent(qid, ignored -> new ArrayList<>()).addAll(rings);
        }
        byId.replaceAll((qid, rings) -> List.copyOf(rings));
        return Map.copyOf(byId);
    }

    static JsonNode features(String resource) {
        try (var source = NaturalEarthPolygonLayers.class.getResourceAsStream(resource)) {
            if (source == null) throw new IOException("Resource is missing.");
            try (var gzip = new GZIPInputStream(source)) {
                var features = new ObjectMapper().readTree(gzip).path("features");
                if (!features.isArray()) throw new IOException("Expected a GeoJSON feature collection.");
                return features;
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Could not read the Natural Earth geometry layer " + resource
                    + ": " + failure.getMessage(), failure);
        }
    }
}
