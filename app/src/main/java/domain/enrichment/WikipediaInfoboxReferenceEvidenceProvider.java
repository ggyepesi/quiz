package domain.enrichment;

import domain.datasource.EntityRef;
import domain.datasource.SourceRef;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.ExtractedClaim;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.WikipediaFragment;
import objectview.Viewable;
import objectview.field.FieldKind;
import work.Query;
import work.QueryContext;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Interprets links already retained in one rendered infobox row as reference candidates.
 * The row is acquired by Generate or Enrich (the recipe is an infobox acquisition step that
 * fills no field); this provider only consumes it and never fetches the article itself.
 * The configured target class supplies the closed candidate universe: links which do not
 * resolve to one of those loaded instances are reported by the query summary and ignored.
 */
public final class WikipediaInfoboxReferenceEvidenceProvider
        implements EnrichmentProvider {
    static final String RECIPE_VERSION = "rendered-infobox-links-v1";

    private final InfoboxParameters.Key key;
    private final WikipediaLinkedReferenceResolver candidates;
    private final WikimediaEntityLookup lookup;
    private final domain.DomainModel domain;

    public WikipediaInfoboxReferenceEvidenceProvider(String configuredKey,
            Collection<? extends Viewable> loadedCandidates,
            domain.DomainModel domain) {
        this(configuredKey, loadedCandidates, domain,
                WikimediaEntityLookup.defaultFetcher());
    }

    WikipediaInfoboxReferenceEvidenceProvider(String configuredKey,
            Collection<? extends Viewable> loadedCandidates,
            domain.DomainModel domain,
            WikimediaEntityLookup.JsonFetcher fetcher) {
        key = InfoboxParameters.Key.parse(configuredKey);
        candidates = new WikipediaLinkedReferenceResolver(loadedCandidates);
        this.domain = domain;
        lookup = new WikimediaEntityLookup(fetcher);
    }

    @Override public String name() { return "Wikipedia infobox link evidence"; }

    @Override public boolean supports(EnrichmentRequest request) {
        return request != null && request.subject() != null
                && request.targetField() != null && !request.targetField().isBlank()
                && request.targetSchema() != null
                && request.targetSchema().collection()
                && request.targetSchema().valueKind() == FieldKind.REFERENCE
                && key != null && key.rendered()
                && fragment(request.infoboxParameters()) != null;
    }

    @Override public Query<EnrichmentProposal> discover(EnrichmentRequest request) {
        if (!supports(request)) {
            throw new IllegalArgumentException("Rendered infobox link evidence requires a "
                    + "retained rendered row and a reference-list target field");
        }
        return new Query<>() {
            private int linked;
            private int resolvedLinks;
            private int resolvedTargets;
            private int ambiguous;

            @Override public String purpose() {
                return "Resolve retained infobox links to loaded instances";
            }

            @Override public String skeleton() {
                return "Read links retained in " + key
                        + "; propose only loaded instances of the configured target class";
            }

            @Override public String queryType() { return "Retained Wikipedia evidence"; }

            @Override public String description() {
                return "Propose typed references for explicit review; create no entities";
            }

            @Override public Map<String, String> parameters() {
                return Map.of("field", request.targetField(), "infoboxRow", key.toString());
            }

            @Override public EnrichmentProposal execute(QueryContext context) throws Exception {
                WikipediaFragment row = fragment(request.infoboxParameters());
                linked = row == null ? 0 : row.links().size();
                WikipediaLinkedReferenceResolver.Resolution resolution =
                        candidates.resolveDetailed(
                                WikipediaLinkedReferenceResolver.fragmentLinks(row.links()),
                                lookup, context);
                List<WikipediaLinkedReferenceResolver.Match> matches =
                        resolution.matches();
                Set<String> current = FieldValueCompatibility.compatibleReferenceIds(
                        domain, request.targetSchema(), request.currentValue());
                List<EnrichmentProposal.FieldCandidate> fields = matches.stream()
                        .filter(match -> !current.contains(match.candidate().getIdentifier()))
                        .map(match -> candidate(request, row, match))
                        .toList();
                resolvedLinks = resolution.resolvedLinks();
                ambiguous = resolution.ambiguities().size();
                resolvedTargets = matches.size();
                return new EnrichmentProposal(request.subject(), List.of(), fields, List.of());
            }

            @Override public int rowCount(EnrichmentProposal result) {
                return result == null ? 0 : result.fields().size();
            }

            @Override public String summary(EnrichmentProposal result) {
                int proposed = rowCount(result);
                return linked + " retained link(s), " + resolvedLinks
                        + " resolved to " + resolvedTargets + " loaded target(s), "
                        + proposed + " proposed, "
                        + Math.max(0, linked - resolvedLinks - ambiguous) + " unresolved, "
                        + ambiguous + " ambiguous";
            }
        };
    }

    private EnrichmentProposal.FieldCandidate candidate(EnrichmentRequest request,
            WikipediaFragment row, WikipediaLinkedReferenceResolver.Match match) {
        Viewable value = match.candidate();
        String semantic = "field:" + request.targetField();
        InfoboxParameters parameters = request.infoboxParameters();
        String excerpt = row.text().isBlank()
                ? row.links().stream().map(link -> link.text().isBlank()
                        ? link.targetTitle() : link.text()).filter(text -> !text.isBlank())
                        .reduce((left, right) -> left + "; " + right).orElse(key.parameter())
                : row.text();
        SourceRef source = new SourceRef(parameters.document().kind(),
                parameters.document().sourceId(), parameters.document().url(), semantic,
                key.toString(), "linked target");
        ExtractedClaim claim = new ExtractedClaim(subjectRef(request), semantic, null,
                EntityRef.wikidata(value.getIdentifier()),
                List.of(EvidenceFragment.excerpt(parameters.document(),
                        "Infobox — " + key.parameter(), excerpt)),
                "linked target in rendered infobox row", RECIPE_VERSION, "", 0.92,
                List.of("The link identifies the entity; review decides whether the "
                        + "infobox row expresses this field role"));
        return new EnrichmentProposal.FieldCandidate(
                "infobox-link:" + request.subject().targetId() + ':'
                        + request.targetField() + ':' + value.getIdentifier(),
                "", request.targetField(), request.currentValue(), value, source,
                EnrichmentProposal.ReviewAction.ADD_TO_COLLECTION,
                null, true, List.of(claim));
    }

    private WikipediaFragment fragment(InfoboxParameters parameters) {
        if (parameters == null || key == null) return null;
        return parameters.renderedFragment(key);
    }

    private static EntityRef subjectRef(EnrichmentRequest request) {
        String id = request.subject().targetId() == null
                ? "" : request.subject().targetId().trim();
        return wikidata.WikidataIds.isQid(id) ? EntityRef.wikidata(id)
                : new EntityRef("domain:"
                        + request.subject().type().toLowerCase(Locale.ROOT), id);
    }
}
