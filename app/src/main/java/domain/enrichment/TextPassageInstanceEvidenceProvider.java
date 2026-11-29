package domain.enrichment;

import domain.datasource.text.TextDatasourceProvider;
import domain.datasource.text.TextSourceReader;
import domain.config.TextSource;
import domain.datasource.EntityRef;
import domain.datasource.SourceRef;
import domain.datasource.evidence.ContentDigest;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.ExtractedClaim;
import domain.datasource.evidence.TextPassages;
import domain.transform.DynamicViewable;
import objectview.Viewable;
import objectview.field.FieldKind;
import wikidata.WikidataIds;
import work.Query;
import work.QueryContext;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Proposes one target-class instance per passage of a source instance's text sources: the
 * recipe's text sources whose work is that instance.
 *
 * <p>Assembly only, over two separate constructs: {@link TextPassages} divides each page at
 * its authored divisions, and {@link LoadedNameMatches} proposes the loaded instances a
 * passage names uniquely. Every proposed instance is its own review decision and is never
 * bulk-accepted; a name several loaded instances share is a review warning, never a
 * reference (directive 9).</p>
 */
public final class TextPassageInstanceEvidenceProvider {
    static final String RECIPE_VERSION = "text-passage-instances-v1";

    private final TextDatasourceProvider.TextPassageInstanceSpec spec;
    private final List<TextSource> texts;
    private final List<String> missingTextSourceIds;
    private final LoadedNameMatches names;
    private final boolean linkNames;
    private final domain.DomainModel domain;

    /** {@code texts} are the text sources declared in or imported by the project. */
    public TextPassageInstanceEvidenceProvider(TextDatasourceProvider.TextPassageInstanceSpec spec,
            List<TextSource> texts, Collection<? extends Viewable> namedCandidates, String namedType,
            domain.DomainModel domain) {
        this.spec = java.util.Objects.requireNonNull(spec);
        this.texts = texts == null ? List.of() : texts.stream()
                .filter(text -> text != null && spec.textSources().contains(text.declarationId()))
                .toList();
        Set<String> missing = new LinkedHashSet<>(spec.textSources());
        this.texts.forEach(text -> missing.remove(text.declarationId()));
        this.missingTextSourceIds = List.copyOf(missing);
        this.names = LoadedNameMatches.of(namedCandidates, LoadedNameMatches::labelAndAliases);
        this.linkNames = namedType != null && !namedType.isBlank();
        this.domain = java.util.Objects.requireNonNull(domain);
    }

    /** Resolve the documents once. The confirmation and the worker both use this prepared work. */
    public Work forWork(String qid) {
        var sources = texts.stream().filter(text -> text.workQid().equalsIgnoreCase(qid))
                .map(TextSource::copy).toList();
        return new Work(qid, sources);
    }

    public final class Work implements EnrichmentProvider {
        private final String qid;
        private final List<TextSource> sources;

        private Work(String qid, List<TextSource> sources) {
            this.qid = qid;
            this.sources = sources;
        }

        public List<String> sourceDescriptions() {
            return sources.stream().map(TextSource::documentDescription).toList();
        }

        @Override public String name() { return "Text passage instances"; }

        @Override public boolean supports(EnrichmentRequest request) {
            return request != null && request.subject() != null && WikidataIds.isQid(qid)
                    && qid.equalsIgnoreCase(request.subject().id())
                    && request.targetSchema() != null && request.targetSchema().collection()
                    && request.targetSchema().valueKind() == FieldKind.REFERENCE
                    && spec.configured();
        }

        @Override public Query<EnrichmentProposal> discover(EnrichmentRequest request) {
            if (!supports(request)) {
                throw new IllegalArgumentException("Text passage instances require configured text "
                        + "sources for the selected work and a reference-list target field");
            }
            return passageQuery(request, sources);
        }
    }

    private Query<EnrichmentProposal> passageQuery(EnrichmentRequest request, List<TextSource> sources) {
        List<String> locations = sources.stream().flatMap(text -> text.pages().stream()).toList();
        return new Query<>() {
            private int passages;
            private int named;
            private int ambiguousNames;

            @Override public String purpose() { return "Propose one instance per text passage"; }
            @Override public String skeleton() {
                return "Read " + locations.size() + " configured location(s) in " + sources.size()
                        + " text source(s); use the authored divisions; propose an "
                        + "instance per passage and the loaded instances it names";
            }
            @Override public String queryType() { return "Configured text sources"; }
            @Override public String description() {
                return "Text passages of " + request.subject().displayName();
            }
            @Override public Map<String, String> parameters() {
                return Map.of("field", request.targetField(), "source locations", String.join(" | ", locations),
                        "text sources", String.join(" | ",
                                sources.stream().map(TextSource::name).toList()));
            }

            @Override public EnrichmentProposal execute(QueryContext context) throws Exception {
                if (!missingTextSourceIds.isEmpty()) {
                    throw new IllegalStateException("Text sources named by "
                            + request.subject().type() + "." + request.targetField()
                            + " are not declared or imported by this project: "
                            + String.join(", ", missingTextSourceIds));
                }
                String targetType = request.targetSchema().targetType() == null
                        ? "" : request.targetSchema().targetType().trim();
                Set<String> current = FieldValueCompatibility.compatibleReferenceIds(
                        domain, request.targetSchema(), request.currentValue());
                List<EnrichmentProposal.InstanceCandidate> instances = new ArrayList<>();
                List<EnrichmentProposal.FieldCandidate> fields = new ArrayList<>();
                for (TextSource text : sources) for (String title : text.pages()) {
                    context.cancellation().throwIfCancelled();
                    for (var passage : TextSourceReader.read(text, title, context)) {
                        passages++;
                        String instanceId = instanceId(request, passage.sourceKey());
                        if (current.contains(instanceId)) continue;
                        String label = passage.label();
                        EvidenceFragment fragment = passage.fragment();
                        var document = fragment.document();
                        SourceRef source = new SourceRef(document.kind(), document.sourceId(),
                                document.url(), "field:" + request.targetField(),
                                passage.citationLabel(), "text passage");
                        var matches = names.find(fragment.excerpt());
                        List<String> warnings = new ArrayList<>();
                        warnings.add("The source's own division bounds this passage; review decides "
                                + "whether it is one " + targetType);
                        for (var ambiguity : matches.ambiguous()) {
                            ambiguousNames++;
                            warnings.add("\"" + ambiguity.phrase() + "\" names "
                                    + ambiguity.candidates().size() + " loaded instances ("
                                    + String.join(", ", ambiguity.candidates().stream()
                                            .map(candidate -> candidate.getDisplayName()
                                                    + " " + candidate.getIdentifier()).toList())
                                    + "); none is proposed for it");
                        }
                        ExtractedClaim content = new ExtractedClaim(subjectRef(request),
                                "field:" + request.targetField(), fragment.excerpt(), null,
                                List.of(fragment), "authored text passage proposed as an instance",
                                RECIPE_VERSION, "", 0.5, warnings);
                        List<EnrichmentProposal.InstanceField> values = new ArrayList<>();
                        values.add(EnrichmentProposal.InstanceField.literal(spec.textField(), fragment.excerpt()));
                        values.add(EnrichmentProposal.InstanceField.references(spec.sourceField(),
                                List.of(new EnrichmentProposal.TypedReference(
                                        request.subject().type(), request.subject().targetId(),
                                        request.subject().displayName()))));
                        if (!spec.titleField().isBlank()) {
                            values.add(EnrichmentProposal.InstanceField.literal(spec.titleField(), label));
                        }
                        if (!spec.partField().isBlank()) {
                            values.add(EnrichmentProposal.InstanceField.literal(
                                    spec.partField(), passage.part()));
                        }
                        if (!spec.referencesField().isBlank() && linkNames
                                && !matches.hits().isEmpty()) {
                            values.add(EnrichmentProposal.InstanceField.references(spec.referencesField(),
                                    matches.hits().stream().map(hit ->
                                            EnrichmentProposal.TypedReference.to(hit.candidate())).toList()));
                            named += matches.hits().size();
                        }
                        instances.add(new EnrichmentProposal.InstanceCandidate(
                                "text-passage-instance:" + instanceId, targetType, instanceId, label,
                                values, source, List.of(content), false));
                        Viewable proposed = DynamicViewable.reference(instanceId, label, targetType);
                        fields.add(new EnrichmentProposal.FieldCandidate(
                                "text-passage-reference:" + instanceId, "", request.targetField(),
                                request.currentValue(), proposed, source,
                                EnrichmentProposal.ReviewAction.ADD_TO_COLLECTION, null, true,
                                List.of(new ExtractedClaim(subjectRef(request),
                                        "field:" + request.targetField(), null,
                                        new EntityRef("text-passage", instanceId), List.of(fragment),
                                        "reviewed text passage instance", RECIPE_VERSION, "", 0.5,
                                        List.of("Accepting the passage adds it to "
                                                + request.targetField())))));
                    }
                }
                return new EnrichmentProposal(request.subject(), List.of(), fields, List.of(), instances);
            }

            @Override public int rowCount(EnrichmentProposal result) {
                return result == null ? 0 : result.logicalChangeCount();
            }

            @Override public String summary(EnrichmentProposal result) {
                return passages + " passage(s) in " + locations.size() + " configured location(s); "
                        + rowCount(result) + " proposed; " + named + " suggested links to loaded instances"
                        + (ambiguousNames == 0 ? "" : "; " + ambiguousNames + " ambiguous name(s) left to review");
            }
        };
    }

    /** An edit to a passage's wording doesn't change its identity. */
    private static String instanceId(EnrichmentRequest request, String sourceKey) {
        String material = request.subject().type() + '\0' + request.subject().targetId() + '\0'
                + request.targetField() + '\0' + sourceKey;
        return "text-passage:" + ContentDigest.sha256(material).value().substring(0, 24);
    }

    private static EntityRef subjectRef(EnrichmentRequest request) {
        String id = request.subject().targetId() == null ? "" : request.subject().targetId().trim();
        return WikidataIds.isQid(id) ? EntityRef.wikidata(id)
                : new EntityRef("domain:" + request.subject().type().toLowerCase(Locale.ROOT), id);
    }
}
