package domain.transform.ui;

import domain.datasource.SourceRef;
import domain.datasource.evidence.InfoboxParameters;
import domain.enrichment.EnrichmentProposal;
import domain.enrichment.EnrichmentProvider;
import domain.enrichment.EnrichmentRequest;
import domain.enrichment.FieldValueCompatibility;
import domain.enrichment.WikimediaEntityLookup;
import wikidata.WikidataIds;
import domain.config.FieldSourceMapping;
import domain.config.FieldSourceType;
import work.Query;
import work.QueryContext;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Fills a field directly from one versioned native Wikipedia Infobox value. */
final class WikipediaInfoboxEnrichmentProvider implements EnrichmentProvider {
    private final String key;
    private final String label;
    private final domain.DomainModel domain;

    WikipediaInfoboxEnrichmentProvider(
            FieldSourceMapping source, domain.DomainModel domain) {
        this.domain = java.util.Objects.requireNonNull(domain);
        key = source != null && source.sourceType() == FieldSourceType.WIKIPEDIA_INFOBOX
                ? source.propertyPid() : "";
        label = source == null ? "" : source.propertyLabel();
    }

    @Override public String name() { return "Wikipedia infobox values"; }
    @Override public boolean supports(EnrichmentRequest request) {
        return request != null && request.subject() != null
                && WikidataIds.isQid(request.subject().id())
                && InfoboxParameters.Key.parse(key) != null;
    }

    @Override public Query<EnrichmentProposal> discover(EnrichmentRequest request) {
        if (!supports(request)) throw new IllegalArgumentException(
                "Wikipedia infobox discovery needs a QID and an infobox value key");
        return new Query<>() {
            @Override public String purpose() { return "Read a native Wikipedia infobox value"; }
            @Override public String skeleton() {
                return "QID -> Wikipedia article -> Infobox value";
            }
            @Override public String queryType() { return "Wikipedia API"; }
            @Override public String description() { return key; }
            @Override public Map<String, String> parameters() {
                return Map.of("qid", request.subject().id(), "parameter", key);
            }
            @Override public EnrichmentProposal execute(QueryContext context) throws Exception {
                var entity = new WikimediaEntityLookup().byQid(request.subject().id())
                        .execute(context);
                String title = entity == null ? ""
                        : entity.sitelink(wikidata.WikidataLanguageDefaults.wikipediaSite());
                if (title == null || title.isBlank()) return empty(request);
                var infobox = new wikipedia.WikipediaInfoboxClient().byTitle(title).execute(context);
                if (infobox == null) return empty(request);
                // Whether this page's infobox is the template the key names is the key's
                // own question, asked the same way the domain-scale acquisition asks it.
                return proposal(request, infobox,
                        infobox.valueOf(InfoboxParameters.Key.parse(key)));
            }
            @Override public int rowCount(EnrichmentProposal result) {
                return result == null ? 0 : result.fields().size();
            }
        };
    }

    private EnrichmentProposal proposal(EnrichmentRequest request,
            InfoboxParameters infobox, String lexical) {
        if (lexical == null || lexical.isBlank()) return empty(request);
        String identityId = "wikipedia-infobox";
        SourceRef source = new SourceRef("Wikipedia", request.subject().id(),
                infobox.document().url(), key, label, infobox.document().revision());
        var identity = new EnrichmentProposal.IdentityCandidate(identityId,
                request.subject().displayName(), List.of(), "Native Wikipedia infobox",
                source, 0.85, List.of("Read from " + key));
        Object value = DBpediaFieldEnrichmentProvider.typedValue(request, lexical);
        String incompatibility = FieldValueCompatibility.problem(
                domain, request.targetSchema(), value);
        var action = incompatibility != null ? EnrichmentProposal.ReviewAction.IGNORE
                : request.collection() ? EnrichmentProposal.ReviewAction.ADD_TO_COLLECTION
                : request.currentValue() == null ? EnrichmentProposal.ReviewAction.FILL_IF_EMPTY
                : EnrichmentProposal.ReviewAction.REPLACE;
        var field = new EnrichmentProposal.FieldCandidate(
                "wikipedia-infobox-" + Integer.toHexString(key.toLowerCase(Locale.ROOT).hashCode()),
                identityId, request.targetField(), request.currentValue(), value, source,
                action, incompatibility, request.collection());
        return new EnrichmentProposal(request.subject(), List.of(identity), List.of(field), List.of());
    }

    private static EnrichmentProposal empty(EnrichmentRequest request) {
        return new EnrichmentProposal(request.subject(), List.of(), List.of(), List.of());
    }
}
