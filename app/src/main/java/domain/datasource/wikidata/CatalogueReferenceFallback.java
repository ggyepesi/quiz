package domain.datasource.wikidata;

import domain.datasource.api.SourceRecipe;
import wikidata.WikidataIds;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Allows a related item without an article when a configured statement cites a catalogue record. */
public record CatalogueReferenceFallback(String property, List<String> urlPrefixes) {
    public static final String PROPERTY = "catalogueReferenceProperty";
    public static final String PREFIXES = "catalogueRecordPrefixes";

    public static boolean isParameter(String key) {
        return PROPERTY.equals(key) || PREFIXES.equals(key);
    }

    public CatalogueReferenceFallback {
        urlPrefixes = List.copyOf(urlPrefixes);
        if (!WikidataIds.isPid(property) || urlPrefixes.isEmpty()) {
            throw new IllegalArgumentException("Catalogue fallback needs a Wikidata property and record URL prefixes.");
        }
        for (String prefix : urlPrefixes) {
            URI url = URI.create(prefix);
            if (!("http".equals(url.getScheme()) || "https".equals(url.getScheme()))
                    || url.getHost() == null || url.getUserInfo() != null
                    || url.getPath().length() < 2 || !url.getPath().endsWith("/")
                    || url.getQuery() != null || url.getFragment() != null) {
                throw new IllegalArgumentException("Use an http or https catalogue record URL prefix ending in a slash.");
            }
        }
    }

    public static boolean isConfigured(SourceRecipe recipe) {
        return recipe != null && (!recipe.parameter(PROPERTY).isBlank() || !recipe.parameter(PREFIXES).isBlank());
    }

    public static CatalogueReferenceFallback from(SourceRecipe recipe) {
        if (!isConfigured(recipe)) return null;
        return new CatalogueReferenceFallback(recipe.parameter(PROPERTY), words(recipe.parameter(PREFIXES)));
    }

    public Map<String, String> parameters() {
        return Map.of(PROPERTY, property, PREFIXES, String.join(" ", urlPrefixes));
    }

    public String configurationProblem(boolean hasRankLimits, boolean requiresArticle) {
        return hasRankLimits && requiresArticle ? ""
                : "Catalogue fallback needs limits by parent rank and an English Wikipedia article requirement. "
                        + "Restore those settings or clear the catalogue fallback.";
    }

    /** Keep the cited record identity and use its HTTPS address when configured. */
    public String recordLink(String citedUrl) {
        if (!citedUrl.startsWith("http://")) return citedUrl;
        String secure = "https://" + citedUrl.substring("http://".length());
        return urlPrefixes.stream().anyMatch(secure::startsWith) ? secure : citedUrl;
    }

    private static List<String> words(String value) {
        return Arrays.stream(value.split("\\s+")).filter(word -> !word.isBlank()).distinct().toList();
    }
}
