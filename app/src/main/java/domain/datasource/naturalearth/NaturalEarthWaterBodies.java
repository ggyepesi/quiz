package domain.datasource.naturalearth;

import com.fasterxml.jackson.databind.ObjectMapper;
import wikidata.WikidataIds;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Natural Earth's named lake and marine polygons indexed by their published Wikidata ID. */
final class NaturalEarthWaterBodies {
    private static final String LAKES = "ne_10m_lakes";
    private static final String MARINE_AREAS = "ne_10m_geography_marine_polys";

    record WaterBody(String layer, List<NaturalEarthOutlines.Ring> rings) {
        String sourceUrl() {
            return "https://github.com/nvkelso/natural-earth-vector/blob/"
                    + NaturalEarthData.VERSION + "/geojson/" + layer + ".geojson";
        }
    }

    private NaturalEarthWaterBodies() { }

    static WaterBody match(String qid) {
        return WikidataIds.isQid(qid) ? Bundled.BODIES.get(qid) : null;
    }

    private static final class Bundled {
        private static final Map<String, WaterBody> BODIES = load();

        private static Map<String, WaterBody> load() {
            try {
                var lakes = read(LAKES);
                var bodies = new LinkedHashMap<>(lakes);
                // Parts in one layer belong to the same outline. Competing layers leave the match open.
                read(MARINE_AREAS).forEach((qid, area) -> {
                    if (lakes.containsKey(qid)) bodies.remove(qid);
                    else bodies.put(qid, area);
                });
                return Map.copyOf(bodies);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        private static Map<String, WaterBody> read(String layer) throws IOException {
            var resource = NaturalEarthWaterBodies.class.getResourceAsStream(layer + ".geojson.gz");
            if (resource == null) throw new IOException("Missing the Natural Earth " + layer + " map layer.");
            try (var source = resource; var gzip = new GZIPInputStream(source)) {
                var features = new ObjectMapper().readTree(gzip).path("features");
                var byId = new LinkedHashMap<String, List<NaturalEarthOutlines.Ring>>();
                for (var feature : features) {
                    var properties = feature.path("properties");
                    String qid = properties.path("wikidataid").asText();
                    if (!WikidataIds.isQid(qid)) continue;
                    var rings = NaturalEarthOutlines.geometryRings(feature.path("geometry"),
                            properties.path("name").asText(), "");
                    if (!rings.isEmpty()) byId.computeIfAbsent(qid, ignored -> new ArrayList<>()).addAll(rings);
                }
                var result = new LinkedHashMap<String, WaterBody>();
                byId.forEach((qid, rings) -> result.put(qid, new WaterBody(layer, List.copyOf(rings))));
                return result;
            }
        }
    }
}
