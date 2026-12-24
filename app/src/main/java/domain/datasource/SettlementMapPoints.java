package domain.datasource;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.naturalearth.NaturalEarthPlaces;
import domain.datasource.api.MapGeometryLayers;
import domain.datasource.wikidata.WikidataCoordinateLocations;
import domain.provenance.WikidataStatementSource;
import wikidata.WikidataIds;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

/** Offline settlement point readers. The datasource method declares their priority. */
public record SettlementMapPoints(WikidataCoordinateLocations wikidata, Map<String, Point> reviewed) {
    private static final String REVIEWED = "reviewed-settlement-points.json";
    public record Point(double longitude, double latitude, String sourceLabel, String sourceUrl) { }

    public static SettlementMapPoints bundled() {
        return Bundled.POINTS;
    }

    public static boolean supports(String resource) {
        return switch (resource) {
            case NaturalEarthPlaces.RESOURCE, WikidataCoordinateLocations.RESOURCE, REVIEWED -> true;
            default -> false;
        };
    }

    public MapGeometryLayers.Match<Point> match(List<MapGeometryLayers.Layer> layers, String qid) {
        return WikidataIds.isQid(qid) ? MapGeometryLayers.match(layers, layer -> point(layer.resource(), qid)) : null;
    }

    private Point point(String resource, String qid) {
        return switch (resource) {
            case NaturalEarthPlaces.RESOURCE -> NaturalEarthPlaces.bundled().match(qid)
                    .map(point -> new Point(point.longitude(), point.latitude(), null, null)).orElse(null);
            case WikidataCoordinateLocations.RESOURCE -> {
                var point = wikidata.points().get(qid);
                yield point == null ? null : new Point(point.longitude(), point.latitude(), null,
                        WikidataStatementSource.statementUrl(point.statement()));
            }
            case REVIEWED -> reviewed.get(qid);
            default -> throw new IllegalArgumentException("Unknown settlement coordinate layer: " + resource);
        };
    }

    private static final class Bundled {
        private static final SettlementMapPoints POINTS = load();

        private static SettlementMapPoints load() {
            try (var stream = SettlementMapPoints.class.getResourceAsStream(REVIEWED)) {
                if (stream == null) throw new IOException("Missing reviewed settlement map points.");
                Map<String, Point> reviewed = new ObjectMapper().readValue(stream, new TypeReference<>() { });
                return new SettlementMapPoints(WikidataCoordinateLocations.bundled(), Map.copyOf(reviewed));
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }
}
