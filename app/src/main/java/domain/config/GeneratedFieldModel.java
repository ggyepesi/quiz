package domain.config;

import domain.datasource.schema.FieldType;

import java.util.ArrayList;
import java.util.List;
import domain.datasource.api.SourceBinding;
import domain.datasource.graph.GraphExpansionPolicy;

public class GeneratedFieldModel {

    private String name;
    private FieldType type = FieldType.AUTO;
    private String entityClassName = "";
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    private String entityDeclarationId = "";
    /** ENTITY values whose class the model deliberately does not name — see
     *  {@link FieldDefinition#unclassedEntity()}. */
    private boolean unclassedEntity;
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    private String mapKeyClassName = "";

    public String mapKeyClassName() { return DeclarationIds.clean(mapKeyClassName); }
    public void mapKeyClassName(String name) { mapKeyClassName = DeclarationIds.clean(name); }

    private FieldCardinality cardinality = FieldCardinality.SINGLE;
    private FieldRenderMode renderMode = FieldRenderMode.AUTO;
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
    private boolean hiddenByDefault;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private com.fasterxml.jackson.databind.JsonNode resultView;
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private CollectionChart collectionChart;
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private LinkPopulationBound linkPopulationBound;

    public LinkPopulationBound linkPopulationBound() { return linkPopulationBound; }
    public void linkPopulationBound(LinkPopulationBound value) { linkPopulationBound = value; }

    public CollectionChart collectionChart() { return collectionChart; }
    public void collectionChart(CollectionChart value) { collectionChart = value; }

    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private GraphExpansionPolicy graphExpansionPolicy;
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
    private boolean corroboratedMembership;
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    private String membershipTemplateId = "";
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    private String membershipValueField = "";
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    private String membershipMapField = "";

    public boolean corroboratedMembership() { return corroboratedMembership; }
    public void corroboratedMembership(boolean value) { corroboratedMembership = value; }

    public String membershipTemplateId() { return DeclarationIds.clean(membershipTemplateId); }

    public String membershipValueField() { return DeclarationIds.clean(membershipValueField); }

    public String membershipMapField() { return DeclarationIds.clean(membershipMapField); }
    public void membershipMapField(String field) { membershipMapField = DeclarationIds.clean(field); }

    /** Read groups as links, or collect a text field from those groups. */
    public void groupMembershipSource(GroupTemplate template, String valueField) {
        membershipTemplateId = template.id();
        membershipValueField = DeclarationIds.clean(valueField);
        boolean links = membershipValueField.isEmpty();
        type(links ? FieldType.ENTITY : FieldType.STRING);
        cardinality(FieldCardinality.COLLECTION);
        unclassedEntity(links);
        renderMode(links ? FieldRenderMode.REFERENCE : FieldRenderMode.AUTO);
    }

    public String groupMembershipDescription(GroupTemplate template) {
        String valueField = membershipValueField();
        String members = membershipMapField().isEmpty()
                ? "this instance" : "the keys of " + membershipMapField();
        return valueField.isEmpty()
                ? "Links to the " + template.name() + " groups that list " + members + " in Members."
                : "Collects distinct values from “" + valueField + "” on the " + template.name()
                    + " groups that list " + members + " in Members.";
    }

    public static GeneratedFieldModel groupMembership(String name, GroupTemplate template) {
        var field = new GeneratedFieldModel();
        field.name(name);
        field.groupMembershipSource(template, "");
        return field;
    }

    // When true the field's property is a membership constraint: its triple is
    // emitted non-OPTIONAL, so only entities that actually have the property
    // are kept (e.g. require an IAU abbreviation P1813 to drop the 4 non-
    // standard constellations from the 92 P31=Q8928 hits down to the IAU 88).
    private boolean required = false;

    // Post-transform expectation for a reified/statement class's field (#96):
    // NONE (no check) / EXPECTED (keep + report the missing) / REQUIRED (drop the
    // missing). Distinct from `required` above, which is a SPARQL-time membership
    // constraint. null = NONE, @JsonInclude(NON_NULL) so existing models are
    // byte-identical until a field opts in.
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private FieldExpectation expectation = null;

    // Optional numeric filter on this (numeric) property — keep only entities
    // whose value satisfies the comparison, e.g. apparentMagnitude <= 3 to keep
    // bright/notable stars. Null operator = no filter.
    private domain.compile.filter.WikidataValueFilterOperator filterOperator;
    private Double filterValue;

    // Whether the relationship inherits the referenced class's membership restriction.
    private EdgeMembershipMode edgeMembership = EdgeMembershipMode.INHERIT;

    // Unit symbol for a quantity field (e.g. "K", "g/cm³"), resolved once for
    // the whole field — Wikidata's truthy value drops it. Blank = dimensionless.
    private String unit = "";

    private final FieldSourceMapping mapping = new FieldSourceMapping();
    // Optional fallback source, consulted per instance only when the primary yields no
    // usable value (a true Wikidata→DBpedia route for enrichment). Null (not an empty
    // mapping) when unset, and @JsonInclude(NON_NULL), so existing snapshots that predate
    // it stay byte-identical until a field opts in.
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private FieldSourceMapping fallbackMapping;
    /** Optional additive Wikipedia-category relation; null preserves old model JSON. */
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private WikipediaCategoryRule wikipediaCategoryRule;
    /** Provider-neutral source configuration. Legacy mappings remain projections while
     *  existing editors and compilers migrate; {@link FieldSourceBindings} owns sync. */
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    private final List<SourceBinding> sourceBindings = new ArrayList<>();
    /** Source overrides for fields of the owned component this field produces. */
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    private final List<OwnedFieldSource> ownedFieldSources = new ArrayList<>();
    private final List<GeneratedFieldModel> fields = new ArrayList<>();

    // For deserialization (GeneratedProjectModelStore).
    public GeneratedFieldModel() {
        this("field", FieldType.AUTO, FieldCardinality.SINGLE);
    }

    public GeneratedFieldModel(
            String name,
            FieldType type,
            FieldCardinality cardinality) {

        this.name = name == null || name.isBlank() ? "field" : name.trim();
        this.type = type == null ? FieldType.AUTO : type;
        this.cardinality =
                cardinality == null ? FieldCardinality.SINGLE : cardinality;
        // FieldSourceMapping is shared with class membership, whose natural default is
        // item → root. A field's natural/default property value is the opposite: the
        // member holds the claim. Incoming fields are an explicit authored choice.
        // This also matches RuleIncludedField's default and prevents an unspecified
        // field from being owned by both the incoming-query and outgoing-claims paths.
        this.mapping.direction(RuleDirection.ROOT_TO_ITEM);
    }

    public static GeneratedFieldModel nameField() {
        GeneratedFieldModel f =
                new GeneratedFieldModel(
                        "name",
                        FieldType.STRING,
                        FieldCardinality.SINGLE);
        f.mapping().productionKind(FieldProductionKind.INLINE_VALUE);
        return f;
    }

    public String name() { return name; }

    public void name(String name) {
        this.name = name == null || name.isBlank() ? "field" : name.trim();
    }

    public FieldType type() { return type; }

    public void type(FieldType type) {
        this.type = type == null ? FieldType.AUTO : type;
    }

    public boolean unclassedEntity() { return unclassedEntity; }

    public void unclassedEntity(boolean value) {
        this.unclassedEntity = value;
        if (value) {
            entityClassName = "";
            entityDeclarationId = "";
        }
    }

    public String entityClassName() { return entityClassName; }

    public void entityClassName(String entityClassName) {
        this.entityClassName =
                entityClassName == null ? "" : entityClassName.trim();
        this.entityDeclarationId = "";
    }

    public String entityDeclarationId() {
        return entityDeclarationId == null ? "" : entityDeclarationId.trim();
    }
    public void entityDeclarationId(String value) {
        entityDeclarationId = value == null ? "" : value.trim();
    }
    void entityReference(String id, String name) {
        entityDeclarationId = DeclarationIds.clean(id);
        entityClassName = name == null ? "" : name.trim();
    }

    public FieldCardinality cardinality() { return cardinality; }

    public void cardinality(FieldCardinality cardinality) {
        this.cardinality =
                cardinality == null ? FieldCardinality.SINGLE : cardinality;
    }

    public FieldRenderMode renderMode() {
        return renderMode;
    }

    public void renderMode(FieldRenderMode renderMode) {
        this.renderMode =
                renderMode == null ? FieldRenderMode.AUTO : renderMode;
    }

    public boolean hiddenByDefault() { return hiddenByDefault; }

    public void hiddenByDefault(boolean value) { hiddenByDefault = value; }

    public com.fasterxml.jackson.databind.JsonNode resultView() { return resultView; }

    public void resultView(com.fasterxml.jackson.databind.JsonNode view) {
        resultView = view == null ? null : view.deepCopy();
    }

    public GraphExpansionPolicy graphExpansionPolicy() {
        return graphExpansionPolicy == null
                ? GraphExpansionPolicy.NONE : graphExpansionPolicy;
    }

    public void graphExpansionPolicy(GraphExpansionPolicy value) {
        graphExpansionPolicy = value == null || value == GraphExpansionPolicy.NONE
                ? null : value;
    }

    public boolean renderAsReference() {
        return renderMode == FieldRenderMode.REFERENCE;
    }

    public boolean renderInline() {
        return renderMode.inline();
    }

    public boolean required() { return required; }

    public void required(boolean required) { this.required = required; }

    /** Post-transform expectation (never null; null storage means NONE). */
    public FieldExpectation expectation() {
        return expectation == null ? FieldExpectation.NONE : expectation;
    }

    public void expectation(FieldExpectation e) {
        this.expectation = (e == null || e == FieldExpectation.NONE) ? null : e;
    }

    public domain.compile.filter.WikidataValueFilterOperator filterOperator() {
        return filterOperator;
    }

    public void filterOperator(
            domain.compile.filter.WikidataValueFilterOperator op) {
        this.filterOperator = op;
    }

    public Double filterValue() { return filterValue; }

    public void filterValue(Double v) { this.filterValue = v; }

    public boolean hasValueFilter() {
        return filterOperator != null && filterValue != null;
    }

    public EdgeMembershipMode edgeMembership() {
        return edgeMembership == null ? EdgeMembershipMode.INHERIT : edgeMembership;
    }

    public void edgeMembership(EdgeMembershipMode mode) {
        this.edgeMembership = mode == null ? EdgeMembershipMode.INHERIT : mode;
    }

    public String unit() {
        return unit == null ? "" : unit;
    }

    public void unit(String unit) {
        this.unit = unit == null ? "" : unit.trim();
    }

    public GeneratedFieldModel copy() {
        GeneratedFieldModel c =
                new GeneratedFieldModel(name, type, cardinality);

        c.entityClassName = entityClassName;
        c.mapKeyClassName = mapKeyClassName;
        c.entityDeclarationId = entityDeclarationId;
        c.unclassedEntity = unclassedEntity;
        c.renderMode = renderMode;
        c.hiddenByDefault = hiddenByDefault;
        c.resultView(resultView);
        c.collectionChart = collectionChart;
        c.linkPopulationBound = linkPopulationBound;
        c.graphExpansionPolicy = graphExpansionPolicy;
        c.corroboratedMembership = corroboratedMembership;
        c.membershipTemplateId = membershipTemplateId;
        c.membershipValueField = membershipValueField;
        c.membershipMapField = membershipMapField;
        c.required = required;
        c.expectation = expectation;
        c.filterOperator = filterOperator;
        c.filterValue = filterValue;
        c.edgeMembership = edgeMembership;
        c.unit = unit;
        c.mapping.copyFrom(mapping);
        if (fallbackMapping != null) {
            c.fallbackMapping = new FieldSourceMapping();
            c.fallbackMapping.copyFrom(fallbackMapping);
        }
        if (wikipediaCategoryRule != null) {
            c.wikipediaCategoryRule = wikipediaCategoryRule.copy();
        }
        c.sourceBindings.addAll(sourceBindings);
        ownedFieldSources.stream().filter(java.util.Objects::nonNull)
                .map(OwnedFieldSource::copy).forEach(c.ownedFieldSources::add);

        for (GeneratedFieldModel f : fields) {
            if (f != null) {
                c.fields.add(f.copy());
            }
        }

        return c;
    }

    public FieldSourceMapping mapping() { return mapping; }

    /** The fallback source, or null when none is configured. */
    public FieldSourceMapping fallbackMapping() { return fallbackMapping; }

    public void fallbackMapping(FieldSourceMapping fallback) {
        this.fallbackMapping = fallback;
    }

    /** The fallback mapping, creating an empty one to configure if absent. */
    public FieldSourceMapping ensureFallbackMapping() {
        if (fallbackMapping == null) {
            fallbackMapping = new FieldSourceMapping();
        }
        return fallbackMapping;
    }

    public WikipediaCategoryRule wikipediaCategoryRule() { return wikipediaCategoryRule; }

    public void wikipediaCategoryRule(WikipediaCategoryRule value) {
        wikipediaCategoryRule = value;
    }

    public WikipediaCategoryRule ensureWikipediaCategoryRule() {
        if (wikipediaCategoryRule == null) wikipediaCategoryRule = new WikipediaCategoryRule();
        return wikipediaCategoryRule;
    }

    public List<SourceBinding> sourceBindings() { return sourceBindings; }

    public List<OwnedFieldSource> ownedFieldSources() { return ownedFieldSources; }

    public List<GeneratedFieldModel> fields() { return fields; }

    public FieldDefinition definition() {
        return new FieldDefinition(name, type, entityClassName, cardinality, renderMode,
                unclassedEntity, hiddenByDefault);
    }

    public void definition(FieldDefinition definition) {
        if (definition == null) return;
        name(definition.name());
        type(definition.type());
        unclassedEntity(definition.unclassedEntity());
        entityClassName(definition.entityClassName());
        cardinality(definition.cardinality());
        renderMode(definition.renderMode());
        hiddenByDefault(definition.hiddenByDefault());
    }

    public boolean collection() {
        return cardinality.isCollection();
    }

    public boolean isNameField() {
        return "name".equalsIgnoreCase(name);
    }

    public String displayType() {
        String base =
                switch (type) {
                    case STRING -> "String";
                    case IMAGE -> "Image";
                    case MAP_VIEW -> "Map view";
                    case ENTITY -> entityClassName == null || entityClassName.isBlank()
                            ? (renderAsReference() ? "Viewable" : "Object")
                            : entityClassName;
                    case NUMBER -> "Number";
                    case DATE -> "Date";
                    case TEXT -> "Text";
                    case BOOLEAN -> "Boolean";
                    case AUTO -> entityClassName == null || entityClassName.isBlank()
                            ? "Auto"
                            : entityClassName;
                };

        if (cardinality == FieldCardinality.MAP) return "Map<" + mapKeyClassName() + ", " + base + ">";
        return collection() ? "List<" + base + ">" : base;
    }

    @Override
    public String toString() {
        String s = displayType() + " " + name;

        if (renderMode == FieldRenderMode.REFERENCE) {
            s += " [reference]";
        } else if (renderInline()) {
            s += " [" + renderMode + "]";
        }

        if (required) {
            s += " [required]";
        }

        return s;
    }
}
