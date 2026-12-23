package domain.datasource;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.naturalearth.NaturalEarthPlaces;
import domain.datasource.wikidata.WikidataCoordinateLocations;
import domain.provenance.WikidataStatementSource;
import wikidata.WikidataIds;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

/** Offline points for saved Settlement cards, in source priority order. */
public record SettlementMapPoints(WikidataCoordinateLocations wikidata, Map<String, Point> reviewed) {
    public record Point(double longitude, double latitude, String sourceLabel, String sourceUrl) { }

    public static SettlementMapPoints bundled() {
        return Bundled.POINTS;
    }

    public Point match(String qid) {
        if (!WikidataIds.isQid(qid)) return null;
        var naturalEarth = NaturalEarthPlaces.bundled().match(qid);
        if (naturalEarth.isPresent()) {
            var point = naturalEarth.get();
            return new Point(point.longitude(), point.latitude(), "Settlement point",
                    "https://www.naturalearthdata.com/downloads/10m-cultural-vectors/10m-populated-places/");
        }
        var point = wikidata.points().get(qid);
        if (point != null) {
            return new Point(point.longitude(), point.latitude(), "Wikidata coordinate (P625)",
                    WikidataStatementSource.statementUrl(point.statement()));
        }
        return reviewed.get(qid);
    }

    private static final class Bundled {
        private static final SettlementMapPoints POINTS = load();

        private static SettlementMapPoints load() {
            try (var stream = SettlementMapPoints.class.getResourceAsStream("reviewed-settlement-points.json")) {
                if (stream == null) throw new IOException("Missing reviewed settlement map points.");
                Map<String, Point> reviewed = new ObjectMapper().readValue(stream, new TypeReference<>() { });
                return new SettlementMapPoints(WikidataCoordinateLocations.bundled(), Map.copyOf(reviewed));
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }
}
