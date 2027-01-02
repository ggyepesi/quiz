package domain.runtime;

import domain.config.DomainReference;
import domain.datasource.EntityRef;
import domain.provenance.InstanceSources;
import domain.provenance.QualifierSources;
import domain.provenance.CitedText;
import domain.datasource.api.acquisition.PopulationSource;
import domain.datasource.SourceRef;
import domain.datasource.evidence.ExtractedClaim;
import domain.datasource.evidence.SourceDocument;
import com.fasterxml.jackson.annotation.JsonIgnore;
import objectview.annotations.Hidden;
import objectview.field.DynamicFields;
import objectview.field.FieldSchema;
import objectview.field.FieldRef;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import objectview.field.ReflectionFieldSet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dynamic Wikidata-backed object.
 *
 * Core semantic rule:
 *   one ⟨logical type, identifier⟩ -> one WikidataDynamicObject
 *
 * Repeated field values are merged:
 *   0 values  -> absent
 *   1 value   -> scalar
 *   2+ values -> List
 */
@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
public class WikidataDynamicObject extends objectview.ViewableAdapter
        implements DynamicFields, DomainReference.Link {

    // The stable logical identity — assigned at creation (a qid for a Wikidata
    // entity, a local key for a manual instance). Datasource provenance is the
    // declared field below, never an invented entry in the dynamic field map.
    @Hidden
    private String identifier = "";
    @Hidden
    private String name = "";

    /** Projected from the accepted-instance sidecar, not written into the snapshot. */
    @objectview.annotations.Label("Accepted source")
    @objectview.annotations.Role(objectview.field.FieldRole.PROVENANCE)
    @JsonIgnore
    private transient LinkedTextSequence acceptedSource;

    @Hidden private transient InstanceSources.Entry acceptedRecord;

    public void acceptedRecord(domain.curation.ValueSource value) {
        acceptedSource = value == null ? null : value.recordLink();
        acceptedRecord = InstanceSources.accepted(value, acceptedSource);
    }

    @Hidden private transient FieldSet sourceProjection;
    @Hidden private transient volatile java.util.function.UnaryOperator<FieldSet> groupCardFields;

    /** The selected group supplies view-only fields on its existing record card. */
    public void groupCardFields(java.util.function.UnaryOperator<FieldSet> fields) {
        groupCardFields = fields;
    }

    @Override public FieldSet fields() {
        if (sourceProjection == null) {
            FieldSet backing = super.fields();
            FieldSchema original = InstanceSources.backingSchema(dynamicFieldSchema);
            if (original != null) backing = new objectview.field.SchemaFieldSet(backing, original);
            sourceProjection = InstanceSources.fields(backing, () -> acceptedRecord, fields -> {
                var overlay = groupCardFields;
                return overlay == null ? fields : overlay.apply(fields);
            });
        }
        return sourceProjection;
    }
    public LinkedTextSequence acceptedSource() { return acceptedSource; }

    public static FieldRef acceptedSourceField() { return AcceptedSourceDeclaration.FIELD; }

    private static final class AcceptedSourceDeclaration {
        private static final FieldRef FIELD =
                new ReflectionFieldSet(new WikidataDynamicObject()).field(InstanceSources.ACCEPTED_FIELD);
    }

    // Only installed on a staged copy used for field review. A provider reports the
    // source at the point where it supplies the value, even when a fallback writes it.
    @Hidden private transient FieldRead fieldRead;

    private static final class FieldRead {
        final String field;
        SourceRef source;
        SourceDocument document;
        List<ExtractedClaim> claims;
        boolean answered;
        boolean failed;

        FieldRead(String field) { this.field = field; }
    }

    public void captureFieldSource(String field) { fieldRead = new FieldRead(field); }

    public boolean capturesFieldSource(String field) {
        return fieldRead != null && fieldRead.field.equals(field);
    }

    public void recordFieldSource(String field, SourceRef source) {
        recordFieldSource(field, source, null);
    }

    public void recordFieldSource(String field, SourceRef source, SourceDocument document) {
        if (!capturesFieldSource(field)) return;
        fieldRead.source = source;
        fieldRead.document = document;
        fieldRead.claims = null;
    }

    /** A merged value retains its own evidence alongside the other contributions. */
    public void recordFieldClaim(String field, SourceRef source, ExtractedClaim claim) {
        if (!capturesFieldSource(field)) return;
        if (!source.equals(fieldRead.source) || fieldRead.claims == null) {
            recordFieldSource(field, source);
            fieldRead.claims = new ArrayList<>();
        }
        fieldRead.claims.add(claim);
    }

    public SourceRef capturedFieldSource() { return fieldRead == null ? null : fieldRead.source; }
    public SourceDocument capturedFieldDocument() { return fieldRead == null ? null : fieldRead.document; }
    public List<ExtractedClaim> capturedFieldClaims() {
        return fieldRead == null || fieldRead.claims == null
                ? List.of() : List.copyOf(fieldRead.claims);
    }

    public void recordFieldAnswer(String field, boolean answered) {
        if (!capturesFieldSource(field)) return;
        if (answered) fieldRead.answered = true;
        else fieldRead.failed = true;
    }

    public boolean capturedFieldAnswered() { return fieldRead != null && fieldRead.answered; }
    public boolean capturedFieldFailed() { return fieldRead != null && fieldRead.failed; }

    /** Entity aliases are identity metadata from wbgetentities, not claim fields. */
    @Hidden
    private List<String> aliases = new ArrayList<>();

    /** The datasource-declared entity provenance. A QID entity has exactly this
     * source even when statements also prove how one of its fields was acquired. */
    @objectview.annotations.Label("Wikidata source")
    @objectview.annotations.Role(objectview.field.FieldRole.PROVENANCE)
    @objectview.annotations.Reference
    @JsonIgnore
    private final List<domain.provenance.WikidataSource> wikidataSource = new ArrayList<>();

    /** Retained statement evidence is provenance too, but never the entity source.
     * Snapshots store this compactly and reconstruct the visible field on load. */
    @objectview.annotations.Label("Wikidata statements")
    @objectview.annotations.Role(objectview.field.FieldRole.PROVENANCE)
    @objectview.annotations.Reference
    @JsonIgnore
    private final List<domain.provenance.WikidataStatementSource> wikidataStatements =
            new ArrayList<>();

    /** Which configured bounded routes reached which terminal values for this owner. */
    @objectview.annotations.Label("Wikidata relation route matches")
    @objectview.annotations.Reference
    @JsonIgnore
    private final List<domain.provenance.WikidataRelationRouteMatch> wikidataRelationRouteMatches =
            new ArrayList<>();

    @Hidden @JsonIgnore
    private final Map<String, domain.membership.CorroboratedMembership.Decision> membershipDecisions =
            new LinkedHashMap<>();

    public Map<String, domain.membership.CorroboratedMembership.Decision> membershipDecisions() {
        return Map.copyOf(membershipDecisions);
    }

    public void membershipDecisions(Map<String, domain.membership.CorroboratedMembership.Decision> values) {
        membershipDecisions.clear();
        if (values != null) membershipDecisions.putAll(values);
    }

    public void membershipDecision(String field, domain.membership.CorroboratedMembership.Decision value) {
        if (value == null) membershipDecisions.remove(field);
        else membershipDecisions.put(field, value);
    }

    /** Acquired source facts, kept outside the rendered field graph until a configured
     * recipe interprets them. */
    @Hidden
    private List<domain.datasource.evidence.CategoryMembership> categoryMemberships =
            new ArrayList<>();
    @Hidden
    private boolean categoryMembershipsAnswered;

    /** The native infobox read from the same article, kept the same way and for the
     * same reason: a parameter is what the page said, not yet what a field holds. */
    @Hidden
    private domain.datasource.evidence.InfoboxParameters infoboxParameters;
    @Hidden
    private boolean infoboxAnswered;
    @Hidden
    private boolean renderedInfoboxAnswered;

    /** The linked article's introduction, retained as versioned evidence before a
     *  configured field recipe interprets it. */
    @Hidden
    private domain.datasource.evidence.ArticleIntroduction articleIntroduction;
    @Hidden
    private boolean articleIntroductionAnswered;

    /** The complete structured article, retained only after an explicit acquisition. */
    @Hidden
    private domain.datasource.evidence.WikipediaArticle wikipediaArticle;
    @Hidden
    private boolean wikipediaArticleAnswered;

    /** The configured English Wikipedia correspondence retained from wbgetentities. */
    @Hidden
    private String enwikiTitle = "";

    @Hidden
    private List<PopulationSource> populationSources = List.of();

    public List<PopulationSource> populationSources() { return populationSources; }

    public void addPopulationSources(List<PopulationSource> sources) {
        if (sources.isEmpty()) return;
        var merged = new LinkedHashMap<String, PopulationSource>();
        populationSources.forEach(source -> merged.put(source.id(), source));
        sources.forEach(source -> merged.putIfAbsent(source.id(), source));
        populationSources = List.copyOf(merged.values());
    }

    @Hidden
    private List<QualifierSources.Assertion> qualifierSources = List.of();

    public List<QualifierSources.Assertion> qualifierSources() { return qualifierSources; }

    public void addQualifierSources(java.util.Collection<QualifierSources.Assertion> sources) {
        if (sources.isEmpty()) return;
        var merged = new java.util.LinkedHashSet<>(qualifierSources);
        merged.addAll(sources);
        qualifierSources = List.copyOf(merged);
    }

    @Hidden
    private final Map<String, List<CitedText>> citedText = new LinkedHashMap<>();

    public Map<String, List<CitedText>> citedText() { return Map.copyOf(citedText); }

    public List<CitedText> citedText(String field) {
        return citedText.getOrDefault(field, List.of());
    }

    public void citedText(String field, List<CitedText> entries) {
        if (entries.isEmpty()) citedText.remove(field);
        else citedText.put(field, List.copyOf(entries));
    }

    public void mergeCitedText(Map<String, List<CitedText>> sources) {
        sources.forEach((field, entries) -> {
            var combined = new java.util.LinkedHashSet<>(citedText(field));
            combined.addAll(entries);
            citedText(field, List.copyOf(combined));
        });
    }

    @Hidden
    private final Map<String, List<domain.provenance.TableRowEvidence>> tableRowEvidence = new LinkedHashMap<>();

    public boolean hasTableRowEvidence() { return !tableRowEvidence.isEmpty(); }

    public Map<String, List<domain.provenance.TableRowEvidence>> tableRowEvidence() {
        return Map.copyOf(tableRowEvidence);
    }

    public void tableRowEvidence(String field, List<domain.provenance.TableRowEvidence> rows) {
        if (rows.isEmpty()) tableRowEvidence.remove(field);
        else tableRowEvidence.put(field, List.copyOf(rows));
    }

    @Hidden
    @JsonIgnore
    private String referenceLabel;

    private final Map<String, Object> dynamicFields = new LinkedHashMap<>();

    /** Values reconstructed from configured datasource declarations for the current
     * runtime. They are visible through ObjectView but are not snapshot data: the
     * persisted source facts above reconstruct them after the next load. */
    @Hidden
    @JsonIgnore
    private transient Map<String, Object> runtimeFields;

    @Hidden
    @JsonIgnore
    private transient Map<String, Object> viewFields;

    @Hidden
    @JsonIgnore
    private String type;

    @Hidden
    @JsonIgnore
    private final java.util.Set<String> directClasses = new java.util.LinkedHashSet<>();

    @Hidden
    @JsonIgnore
    private String typeKey;

    @Hidden
    @JsonIgnore
    private boolean valueObject;
    private transient boolean part;

    @Hidden
    @JsonIgnore
    private transient FieldSchema dynamicFieldSchema;

    @Hidden
    @JsonIgnore
    private transient Map<String, FieldOrigin> fieldOrigins;

    // Set only when wbgetentities explicitly returns {"missing":""}. A blank/QID
    // label is not evidence of a dead entity: the label request may have been
    // rate-limited or interrupted while the reference itself is perfectly valid.
    @Hidden
    @JsonIgnore
    private transient boolean wikidataEntityMissing;

    // Why a field is empty, when the SOURCE said so explicitly (unknown / none). Not
    // transient: it is an answer the extraction obtained, so it belongs in the snapshot
    // beside the values — a run that has to re-derive it is a run that will keep
    // offering an uncurable gap. Absent = no claim about absence was made.
    @Hidden
    private Map<String, FieldStatus> fieldStatuses;

    public WikidataDynamicObject() { }

    public WikidataDynamicObject(String identifier, String name) {
        String id = normalizeIdentifier(identifier);
        this.identifier = id == null ? "" : id;
        this.name = name == null || name.isBlank() ? this.identifier : name;
        if (domain.provenance.WikidataSource.isQid(this.identifier)) {
            wikidataSource.add(new domain.provenance.WikidataSource(this.identifier));
        }
    }

    private static final Map<String, WikidataDynamicObject> CACHE =
            new ConcurrentHashMap<>();

    public static WikidataDynamicObject canonical(String name, String qid) {
        if (qid == null || qid.isBlank()) {
            throw new IllegalArgumentException("null/blank id");
        }
        return CACHE.computeIfAbsent(qid,
                key -> new WikidataDynamicObject(key, name));
    }

    @Override public String getIdentifier() {
        return identifier == null || identifier.isBlank() ? name : identifier;
    }

    @Override public String getDisplayName() {
        return name == null || name.isBlank() ? identifier : name;
    }

    public List<String> aliases() { return List.copyOf(aliases); }

    public void aliases(java.util.Collection<String> values) {
        aliases.clear();
        if (values == null) return;
        for (String value : values) {
            if (value != null && !value.isBlank() && !aliases.contains(value.trim())) {
                aliases.add(value.trim());
            }
        }
    }

    public List<domain.provenance.WikidataStatementSource> wikidataStatementSources() {
        return List.copyOf(wikidataStatements);
    }

    public void wikidataStatementSources(
            java.util.Collection<domain.provenance.WikidataStatementSource> values) {
        wikidataStatements.clear();
        if (values == null) return;
        for (domain.provenance.WikidataStatementSource value : values) {
            addWikidataStatementSource(value);
        }
    }

    public void addWikidataStatementSource(domain.provenance.WikidataStatementSource value) {
        if (value == null) return;
        for (int index = 0; index < wikidataStatements.size(); index++) {
            domain.provenance.WikidataStatementSource existing = wikidataStatements.get(index);
            if (existing.statement().equals(value.statement())) {
                wikidataStatements.set(index, existing.merge(value));
                return;
            }
        }
        wikidataStatements.add(value);
    }

    /** The executor's own matches for one owner class and field, never a reconstruction
     *  from statement properties. Discovery and membership explanation both read this. */
    public List<domain.provenance.WikidataRelationRouteMatch> wikidataRelationRouteMatches(
            String ownerClass, String field) {
        return wikidataRelationRouteMatches().stream()
                .filter(match -> match.ownerClass().equals(ownerClass) && match.field().equals(field))
                .toList();
    }

    public List<domain.provenance.WikidataRelationRouteMatch> wikidataRelationRouteMatches() {
        return List.copyOf(wikidataRelationRouteMatches);
    }

    public void wikidataRelationRouteMatches(
            java.util.Collection<domain.provenance.WikidataRelationRouteMatch> values) {
        wikidataRelationRouteMatches.clear();
        if (values == null) return;
        values.forEach(this::addWikidataRelationRouteMatch);
    }

    public void addWikidataRelationRouteMatch(
            domain.provenance.WikidataRelationRouteMatch value) {
        if (value == null) return;
        for (int index = 0; index < wikidataRelationRouteMatches.size(); index++) {
            domain.provenance.WikidataRelationRouteMatch existing =
                    wikidataRelationRouteMatches.get(index);
            if (existing.getIdentifier().equals(value.getIdentifier())) {
                wikidataRelationRouteMatches.set(index, existing.merge(value));
                return;
            }
        }
        wikidataRelationRouteMatches.add(value);
    }

    public void clearWikidataRelationRouteMatches(String ownerClass, String field) {
        wikidataRelationRouteMatches.removeIf(value ->
                java.util.Objects.equals(value.ownerClass(), ownerClass)
                        && java.util.Objects.equals(value.field(), field));
    }

    public List<domain.datasource.evidence.CategoryMembership> categoryMemberships() {
        return List.copyOf(categoryMemberships);
    }

    public void categoryMemberships(
            java.util.Collection<domain.datasource.evidence.CategoryMembership> values) {
        categoryMemberships.clear();
        if (values != null) values.stream().filter(java.util.Objects::nonNull)
                .distinct().forEach(categoryMemberships::add);
        categoryMembershipsAnswered = true;
    }

    public boolean categoryMembershipsAnswered() { return categoryMembershipsAnswered; }

    public domain.datasource.evidence.InfoboxParameters infoboxParameters() {
        return infoboxParameters;
    }

    /** Records what the article's infobox said, including that it said nothing: an
     *  article without an infobox has been asked and must not be asked again. */
    public void infoboxParameters(domain.datasource.evidence.InfoboxParameters value) {
        infoboxEvidence(value, true,
                value != null && !value.renderedFields().isEmpty());
    }

    public boolean infoboxAnswered() { return infoboxAnswered; }

    /** Records which two representations the request actually read. */
    public void infoboxEvidence(domain.datasource.evidence.InfoboxParameters value,
            boolean parametersAnswered, boolean renderedAnswered) {
        infoboxParameters = mergeInfobox(infoboxParameters, value);
        infoboxAnswered |= parametersAnswered;
        renderedInfoboxAnswered |= renderedAnswered;
    }

    public boolean renderedInfoboxAnswered() { return renderedInfoboxAnswered; }

    public domain.datasource.evidence.ArticleIntroduction articleIntroduction() {
        return articleIntroduction;
    }

    public boolean articleIntroductionAnswered() { return articleIntroductionAnswered; }

    /** Records both a supplied introduction and the explicit answer that an article
     *  had no non-blank introduction. */
    public void articleIntroductionEvidence(
            domain.datasource.evidence.ArticleIntroduction value, boolean answered) {
        if (value != null) articleIntroduction = value;
        articleIntroductionAnswered |= answered;
    }

    public domain.datasource.evidence.WikipediaArticle wikipediaArticle() {
        return wikipediaArticle;
    }

    public boolean wikipediaArticleAnswered() { return wikipediaArticleAnswered; }

    /**
     * Retains the explicitly fetched structured article. It is the article's sections,
     * blocks and links, and never a second source of the introduction: that is retained
     * only by {@link #articleIntroductionEvidence}, from the one batched lead route. Deriving
     * it here as well gave one revision two introductions whose text and offsets differed
     * by route, and every mention and claim built on them with it (#448).
     */
    public void wikipediaArticleEvidence(
            domain.datasource.evidence.WikipediaArticle value, boolean answered) {
        if (value != null) wikipediaArticle = value;
        wikipediaArticleAnswered |= answered;
    }

    private static domain.datasource.evidence.InfoboxParameters mergeInfobox(
            domain.datasource.evidence.InfoboxParameters existing,
            domain.datasource.evidence.InfoboxParameters acquired) {
        if (existing == null) return acquired;
        if (acquired == null) return existing;
        java.util.Map<String, String> parameters = new java.util.LinkedHashMap<>(
                existing.parameters());
        parameters.putAll(acquired.parameters());
        java.util.Map<String, domain.datasource.evidence.WikipediaFragment> rendered =
                new java.util.LinkedHashMap<>(existing.renderedValues());
        rendered.putAll(acquired.renderedValues());
        String template = acquired.template().isBlank()
                ? existing.template() : acquired.template();
        return new domain.datasource.evidence.InfoboxParameters(
                template, parameters, java.util.Map.of(), rendered, acquired.document());
    }

    public String enwikiTitle() {
        return enwikiTitle == null ? "" : enwikiTitle;
    }

    public void enwikiTitle(String value) {
        enwikiTitle = value == null ? "" : value.trim();
    }

    /** A PART of another object — an owned component, carrying its owner's identity.
     *  It is in the pool because it is reachable, not because it is a root, so it is
     *  never served as a dataset of its own. It carries its owner's display name unless
     *  its class declares a canonical name of its own. */
    @Override public boolean isPart() { return part; }

    public void part(boolean value) { this.part = value; }

    // Identity is the stable `identifier`, never the source, so value-equality is safe.
    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof WikidataDynamicObject w)) return false;
        return identifier != null && !identifier.isBlank()
                && identifier.equals(w.identifier)
                && java.util.Objects.equals(typeKey(), w.typeKey());
    }

    @Override public int hashCode() {
        return identifier == null || identifier.isBlank()
                ? System.identityHashCode(this)
                : java.util.Objects.hash(typeKey(), identifier);
    }

    /** The Wikidata QID when this object's stable identity IS a QID; else "".
     *  For a Wikidata entity the identity and the source key coincide, so the qid
     *  is read straight from identity — it is never a stored source descriptor. */
    public String qid() {
        return domain.provenance.WikidataSource.isQid(identifier) ? identifier : "";
    }

    /** Stored source identity, which can also be a local record key. */
    public String sourceIdentity() {
        String qid = qid();
        return qid.isEmpty() ? identifier : EntityRef.WIKIDATA + ":" + qid;
    }

    public String wikidataUrl() {
        String qid = qid();
        return qid.isEmpty() ? "" : "https://www.wikidata.org/wiki/" + qid;
    }

    public String getQid() { return qid(); }

    public boolean isWikidataEntityMissing() { return wikidataEntityMissing; }

    /** Records that the source explicitly reported {@code field} as unknown / none. */
    public void fieldStatus(String field, FieldStatus status) {
        if (field == null || field.isBlank()) return;
        if (status == null) {
            if (fieldStatuses != null) fieldStatuses.remove(field);
            return;
        }
        if (fieldStatuses == null) fieldStatuses = new java.util.LinkedHashMap<>();
        fieldStatuses.put(field, status);
    }

    /** What the source said about this field's emptiness, or null when it said nothing
     *  — which is the ordinary "not known" gap. */
    public FieldStatus fieldStatus(String field) {
        return fieldStatuses == null || field == null ? null : fieldStatuses.get(field);
    }

    public Map<String, FieldStatus> fieldStatuses() {
        return fieldStatuses == null ? Map.of() : Map.copyOf(fieldStatuses);
    }

    public void fieldStatuses(Map<String, FieldStatus> statuses) {
        fieldStatuses = statuses == null || statuses.isEmpty()
                ? null : new java.util.LinkedHashMap<>(statuses);
    }

    public void wikidataEntityMissing(boolean missing) {
        this.wikidataEntityMissing = missing;
    }

    public String getUrl() { return wikidataUrl(); }

    @Override public String getReferenceLabel() {
        if (referenceLabel != null && !referenceLabel.isBlank()) return referenceLabel;
        return getName();
    }

    public void referenceLabel(String referenceLabel) {
        this.referenceLabel = referenceLabel == null ? "" : referenceLabel;
    }

    public String displayLabel() { return getDisplayName(); }

    public void name(String name) {
        // Presentation only. Identity (the qid) is stable and set at construction.
        this.name = name == null || name.isBlank() ? identifier : name;
    }

    public Map<String, Object> dynamicFields() { return dynamicFields; }

    @Override public Map<String, Object> dynamicFieldValues() { return dynamicFields; }

    @Override public Map<String, Object> viewFieldValues() {
        if (runtimeFields == null || runtimeFields.isEmpty()) return dynamicFields;
        if (viewFields == null) viewFields = new RuntimeFieldMap(dynamicFields, runtimeFields);
        return viewFields;
    }

    /** Replace the transient fields supplied by the currently compiled model. */
    public void runtimeFields(Map<String, Object> values) {
        runtimeFields = values == null || values.isEmpty()
                ? null : new LinkedHashMap<>(values);
        viewFields = null;
    }

    /** Add one computed value to this view without storing a second copy of its source data. */
    public void runtimeFieldValue(String field, Object value) {
        if (runtimeFields == null) runtimeFields = new LinkedHashMap<>();
        runtimeFields.put(field, value);
        viewFields = null;
    }

    /** Read a view-only value from the current stored fields, without writing it to the pool. */
    public void runtimeFieldProjection(String field,
            java.util.function.Function<Map<String, Object>, Object> projection) {
        if (runtimeFields == null) runtimeFields = new LinkedHashMap<>();
        runtimeFields.put(field, new RuntimeProjection(projection, true));
        viewFields = null;
    }

    /** A view-only value that is available even when its source is empty. */
    public void runtimeDerivedValue(String field, java.util.function.Supplier<Object> value) {
        if (runtimeFields == null) runtimeFields = new LinkedHashMap<>();
        runtimeFields.put(field, new RuntimeProjection(stored -> value.get(), false));
        viewFields = null;
    }

    /** A derived collection used only while its configured source has supplied no values. */
    public void runtimeCollectionFallback(String field, List<?> fallback) {
        if (runtimeFields == null) runtimeFields = new LinkedHashMap<>();
        runtimeFields.put(field, new RuntimeProjection(stored -> {
            Object value = stored.get(field);
            return value instanceof Collection<?> values && !values.isEmpty() ? value : fallback;
        }, false));
        viewFields = null;
    }

    private record RuntimeProjection(java.util.function.Function<Map<String, Object>, Object> read,
                                     boolean requiresStoredValue) { }

    @Override public FieldSchema dynamicFieldSchema() { return dynamicFieldSchema; }

    public void dynamicFieldSchema(FieldSchema schema) {
        dynamicFieldSchema = InstanceSources.schema(schema);
        sourceProjection = null;
    }

    /** Read-through map: persisted domain values retain their order, and configured
     * runtime values supplement/override them without making writes persistent. */
    private static final class RuntimeFieldMap
            extends java.util.AbstractMap<String, Object> {
        private final Map<String, Object> stored;
        private final Map<String, Object> runtime;

        private RuntimeFieldMap(Map<String, Object> stored, Map<String, Object> runtime) {
            this.stored = stored;
            this.runtime = runtime;
        }

        @Override public Object get(Object key) {
            Object value = runtime.containsKey(key) ? runtime.get(key) : stored.get(key);
            return value instanceof RuntimeProjection projection ? projection.read().apply(stored) : value;
        }

        @Override public boolean containsKey(Object key) {
            Object view = runtime.get(key);
            return view instanceof RuntimeProjection projection
                    ? !projection.requiresStoredValue() || stored.containsKey(key)
                    : runtime.containsKey(key) || stored.containsKey(key);
        }

        @Override public java.util.Set<Entry<String, Object>> entrySet() {
            Map<String, Object> merged = new LinkedHashMap<>(stored);
            runtime.forEach((key, value) -> {
                if (value instanceof RuntimeProjection projection) {
                    if (!projection.requiresStoredValue() || stored.containsKey(key)) merged.put(key, get(key));
                } else {
                    merged.put(key, value);
                }
            });
            return java.util.Collections.unmodifiableMap(merged).entrySet();
        }
    }

    public void type(String type) {
        this.type = type;
        if (type != null && !type.isBlank()) directClasses.add(type);
    }

    /**
     * Restamps every class claim a rename moved, old name to new, all at once, so a
     * swap of two names cannot chain. The type key follows when it is a class name;
     * an owned part's site key is composed elsewhere and set by its owner.
     *
     * <p>This changes {@link #hashCode()}: a caller rebuilds any hashed collection
     * holding the object rather than patching it.
     */
    public void renameClasses(java.util.Map<String, String> renames) {
        if (renames == null || renames.isEmpty()) return;
        java.util.List<String> claims = new java.util.ArrayList<>(directClasses);
        directClasses.clear();
        claims.forEach(claim -> directClasses.add(renames.getOrDefault(claim, claim)));
        if (type != null) type = renames.getOrDefault(type, type);
        if (typeKey != null) typeKey = renames.getOrDefault(typeKey, typeKey);
        if (!wikidataRelationRouteMatches.isEmpty()) {
            wikidataRelationRouteMatches(wikidataRelationRouteMatches.stream()
                    .map(match -> match.withOwnerClass(renames.getOrDefault(match.ownerClass(), match.ownerClass())))
                    .toList());
        }
    }

    public void assignClass(String className) {
        if (className != null && !className.isBlank()) {
            directClasses.add(className);
            if (type == null || type.isBlank()) type = className;
        }
    }

    @Override public void absorbClasses(
            objectview.Viewable source,
            java.util.function.Function<String, String> baseType) {
        if (source == null) return;
        source.directClassNames().forEach(this::assignClass);

        String stableBase = identityTypeName();
        String concrete = !java.util.Objects.equals(typeName(), stableBase)
                ? typeName()
                : java.util.Objects.equals(source.identityTypeName(), stableBase)
                        && !java.util.Objects.equals(source.typeName(), stableBase)
                        ? source.typeName() : null;
        if (concrete != null && directClasses.contains(concrete)) {
            directClasses.remove(stableBase);
            type = concrete;
        }
        if (baseType == null || directClasses.size() < 2) return;

        java.util.LinkedHashSet<String> inherited = new java.util.LinkedHashSet<>();
        for (String candidate : directClasses) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (String ancestor = baseType.apply(candidate);
                 ancestor != null && seen.add(ancestor);
                 ancestor = baseType.apply(ancestor)) {
                if (directClasses.contains(ancestor)) inherited.add(ancestor);
            }
        }
        directClasses.removeAll(inherited);
        String deepest = null;
        int deepestDepth = -1;
        for (String candidate : directClasses) {
            int depth = 0;
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (String current = candidate; current != null && seen.add(current);
                 current = baseType.apply(current)) depth++;
            if (depth > deepestDepth) {
                deepest = candidate;
                deepestDepth = depth;
            }
        }
        if (deepest != null) type = deepest;
    }

    public void assignSubclass(String className, String baseClassName) {
        if ((typeKey == null || typeKey.isBlank()) && type != null && !type.isBlank()) {
            typeKey = type;
        }
        if (baseClassName != null) directClasses.remove(baseClassName);
        assignClass(className);
        if (className != null && !className.isBlank()) type = className;
    }

    /**
     * Whether {@code className} is generation plumbing rather than a model class.
     *
     * <p>A reify stamps its discovered subjects with an internal load type
     * ({@code __subject_Nomination}) to source on, and {@link quiz.web.ViewableJson}
     * already hides the matching {@code __}-prefixed field keys. The same rule decides
     * class names, and it is spelled here — on the object that carries them — so the
     * save path, the schema graph and the un-stamp cannot disagree about it.</p>
     */
    public static boolean isInternalClassName(String className) {
        return className != null && className.startsWith("__");
    }

    /**
     * Retracts one class claim without changing this entity's stable identity type.
     *
     * <p>{@link #removeClass(String)} is the ordinary representation change: when it removes
     * the identity class, the identity follows the remaining representation. Narrowing is
     * different. It answers only whether this entity belongs to one output population, while
     * a later additive graph still has to recognise the entity it was acquired as. Other
     * direct class memberships therefore remain, and ⟨typeKey, id⟩, equality and hash stay
     * unchanged.</p>
     */
    public void retractClassMembership(String className) {
        if (className == null || className.isBlank()) return;
        String identity = typeKey();
        directClasses.remove(className);
        if (type == null || type.isBlank() || className.equals(type)) {
            type = directClasses.isEmpty() ? null : directClasses.iterator().next();
        }
        typeKey = identity;
    }

    public void removeClass(String className) {
        if (className == null || className.isBlank()) {
            return;
        }
        directClasses.remove(className);
        if (type == null || type.isBlank() || className.equals(type)) {
            type = directClasses.isEmpty() ? null : directClasses.iterator().next();
        }
        if (typeKey == null || typeKey.isBlank() || className.equals(typeKey)) {
            typeKey = type;
        }
    }

    public void directClasses(java.util.Collection<String> classNames) {
        directClasses.clear();
        if (classNames != null) {
            classNames.stream().filter(java.util.Objects::nonNull)
                    .map(String::trim).filter(name -> !name.isBlank())
                    .forEach(directClasses::add);
        }
        if (directClasses.isEmpty() && type != null && !type.isBlank()) {
            directClasses.add(type);
        }
    }

    @Override public java.util.Set<String> directClassNames() {
        if (!directClasses.isEmpty()) return java.util.Collections.unmodifiableSet(
                new java.util.LinkedHashSet<>(directClasses));
        // typeName() can display the Java carrier for an unclassified reference.
        // That display fallback is not membership evidence.
        return hasTypeStamp() ? java.util.Set.of(type) : java.util.Set.of();
    }

    public String typeKey() {
        return typeKey != null && !typeKey.isBlank() ? typeKey : typeName();
    }

    @Override public String identityTypeName() { return typeKey(); }

    /** A link to a typed instance whose fields and admission belong to another store. */
    public static WikidataDynamicObject typedReference(String identifier, String label, String type) {
        var reference = new WikidataDynamicObject(identifier, label);
        reference.typeKey(type);
        reference.typedReference = true;
        return reference;
    }

    @Hidden
    private boolean typedReference;

    boolean hasTypedReferenceIdentity() { return typedReference; }

    /** A link to a saved instance of another domain: identity, caption and its stored
     *  address. Its fields belong to the card in that domain. */
    public static WikidataDynamicObject domainReference(String identifier, String label,
                                                        DomainReference address) {
        var reference = typedReference(identifier, label, address.qualifiedName());
        reference.domainReference = address;
        return reference;
    }

    @Hidden
    private DomainReference domainReference;

    @Override public DomainReference domainReference() { return domainReference; }

    @Override public boolean navigationOnly() { return domainReference != null; }

    public void typeKey(String typeKey) { this.typeKey = typeKey; }

    public boolean isValueObject() { return valueObject; }

    public void valueObject(boolean valueObject) { this.valueObject = valueObject; }

    public boolean hasTypeStamp() { return type != null && !type.isBlank(); }

    @Override public String typeName() {
        return type == null || type.isBlank() ? getClass().getSimpleName() : type;
    }

    public Object get(String fieldName) { return dynamicFields.get(fieldName); }

    public void remove(String fieldName) {
        if (fieldName != null) dynamicFields.remove(fieldName);
    }

    public void put(String fieldName, Object value) {
        if (fieldName == null || fieldName.isBlank() || value == null) return;
        dynamicFields.put(fieldName, value);
    }

    public void recordOrigin(String fieldName, FieldOrigin origin) {
        if (fieldName == null || fieldName.isBlank() || origin == null) return;
        if (fieldOrigins == null) fieldOrigins = new java.util.HashMap<>();
        fieldOrigins.put(fieldName, origin);
    }

    public FieldOrigin origin(String fieldName) {
        return fieldOrigins == null ? null : fieldOrigins.get(fieldName);
    }

    /**
     * A copy of everything that makes this object ITSELF — identity, class stamps,
     * whether it is a part, aliases and acquired evidence — carrying NO field values.
     *
     * <p>It lives here because it is a question only this class can answer. A copier
     * enumerating the state from outside copies what it knows about on the day it was
     * written, and every field added afterwards is silently dropped. That is what
     * happened: {@code part} was not carried, so a deep copy of a loaded snapshot
     * presented its owned components as ordinary entities, the kind classifier restamped
     * them and overwrote the production site their type key names, and owned composition
     * — unable to find a part it had already made — manufactured a second one for the
     * same owner on every Remap.
     *
     * <p>The caller supplies the field values, which is the one thing this does not
     * copy: a graph copier has to rewire references to their own clones as it goes.
     */
    public WikidataDynamicObject copyWithoutFields() {
        WikidataDynamicObject copy = new WikidataDynamicObject(identifier, name);
        copy.type = type;
        copy.typeKey = typeKey;
        copy.directClasses.addAll(directClasses);
        copy.valueObject = valueObject;
        copy.part = part;
        copy.referenceLabel = referenceLabel;
        copy.acceptedSource = acceptedSource;
        copy.acceptedRecord = acceptedRecord;
        copy.typedReference = typedReference;
        copy.domainReference = domainReference;
        copy.aliases = new ArrayList<>(aliases);
        copy.categoryMemberships = new ArrayList<>(categoryMemberships);
        copy.categoryMembershipsAnswered = categoryMembershipsAnswered;
        copy.infoboxParameters = infoboxParameters;
        copy.infoboxAnswered = infoboxAnswered;
        copy.renderedInfoboxAnswered = renderedInfoboxAnswered;
        copy.articleIntroduction = articleIntroduction;
        copy.articleIntroductionAnswered = articleIntroductionAnswered;
        copy.wikipediaArticle = wikipediaArticle;
        copy.wikipediaArticleAnswered = wikipediaArticleAnswered;
        copy.enwikiTitle = enwikiTitle;
        copy.populationSources = populationSources;
        copy.qualifierSources = qualifierSources;
        copy.citedText.putAll(citedText);
        copy.tableRowEvidence.putAll(tableRowEvidence);
        // Provenance is a declared field, but unlike domain references its values are
        // immutable source descriptors. Carry the exact values here; PoolCopy only
        // rewires the dynamic domain-field graph supplied by its caller.
        copy.wikidataSource.clear();
        copy.wikidataSource.addAll(wikidataSource);
        copy.wikidataStatements.clear();
        copy.wikidataStatements.addAll(wikidataStatements);
        copy.wikidataRelationRouteMatches.clear();
        copy.wikidataRelationRouteMatches.addAll(wikidataRelationRouteMatches);
        copy.membershipDecisions.putAll(membershipDecisions);
        copy.wikidataEntityMissing = wikidataEntityMissing;
        copy.dynamicFieldSchema = dynamicFieldSchema;
        copy.fieldStatuses = fieldStatuses == null
                ? null : new LinkedHashMap<>(fieldStatuses);
        copy.fieldOrigins = fieldOrigins == null
                ? null : new LinkedHashMap<>(fieldOrigins);
        return copy;
    }

    public Map<String, FieldOrigin> fieldOrigins() {
        return fieldOrigins == null ? Map.of() : fieldOrigins;
    }

    public void merge(String fieldName, Object value) {
        if (fieldName == null || fieldName.isBlank() || value == null) return;
        Object existing = dynamicFields.get(fieldName);
        if (existing == null) {
            dynamicFields.put(fieldName, value);
            return;
        }
        if (sameValue(existing, value)) return;
        if (existing instanceof List<?> existingList) {
            @SuppressWarnings("unchecked") List<Object> list = (List<Object>) existingList;
            addIfMissing(list, value);
            return;
        }
        List<Object> list = new ArrayList<>();
        list.add(existing);
        addIfMissing(list, value);
        dynamicFields.put(fieldName, list);
    }

    /** A declared collection keeps its shape when only one value has arrived. */
    public void mergeCollection(String fieldName, java.util.Collection<?> values) {
        if (values.isEmpty()) return;
        Object existing = get(fieldName);
        List<Object> merged = new ArrayList<>();
        if (existing instanceof java.util.Collection<?> collection) merged.addAll(collection);
        else if (existing != null) merged.add(existing);
        for (Object value : values) {
            if (value != null) addIfMissing(merged, value);
        }
        if (!merged.isEmpty()) put(fieldName, merged);
    }

    private static String normalizeIdentifier(String identifier) {
        return identifier == null ? null : identifier.strip().trim();
    }

    private static void addIfMissing(List<Object> list, Object value) {
        for (Object item : list) if (sameValue(item, value)) return;
        list.add(value);
    }

    private static boolean sameValue(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a instanceof WikidataDynamicObject wa
                && b instanceof WikidataDynamicObject wb) {
            return safe(wa.getIdentifier()).equals(safe(wb.getIdentifier()));
        }
        if (a instanceof objectview.media.MediaValue ma
                && b instanceof objectview.media.MediaValue mb) {
            return safe(ma.mediaUrl()).equals(safe(mb.mediaUrl()))
                    && safe(ma.mediaLabel()).equals(safe(mb.mediaLabel()));
        }
        return a.equals(b);
    }

    private static String safe(String s) { return s == null ? "" : s; }

    @Override public String toString() {
        String id = getIdentifier();
        return name + (id == null || id.isBlank() ? "" : " (" + id + ")");
    }
}
