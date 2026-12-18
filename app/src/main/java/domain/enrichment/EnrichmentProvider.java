package domain.enrichment;

import domain.enrichment.EnrichmentProposal;

import work.Query;

/**
 * Pluggable discovery source. Implementations may use linked data, an originating
 * record page, an API, or a search service, but all return the same review model.
 */
public interface EnrichmentProvider {

    String name();

    boolean supports(EnrichmentRequest request);

    /** This operation interprets retained article structure; acquisition happens once before review. */
    default boolean needsStructuredWikipediaArticle() { return false; }

    Query<EnrichmentProposal> discover(EnrichmentRequest request);
}
