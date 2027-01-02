package domain.datasource.wikidata;

import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.DatasourceInstanceField;
import domain.datasource.api.ConfigurationElement;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.SourceReferenceSchema;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.acquisition.ClassPopulationOperation;
import domain.datasource.api.acquisition.AcquiringClassPopulationOperation;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.api.acquisition.PopulationRequest;
import domain.datasource.EntityRef;
import wikidata.WikidataIds;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * What Wikidata offers a class, as operations.
 *
 * <p>The second provider, and the one that tests the abstraction: Wikidata can be a
 * class's identity authority, supplying the identifier it is keyed by and the label its
 * instances display. It is not privileged by the contract; a Wikipedia-authoritative
 * class may instead choose that provider's durable page reference and title.
 *
 * <p>They can. Each is an offering with a scope saying where it may be bound and a
 * schema saying what it yields, so a class declaring its origin is choosing among these
 * rather than being told by the extraction layer which source it came from.
 *
 * <p>Only the first is not optional. An entity class without {@link #IDENTIFIER} has no
 * identity of its own; a class may perfectly well decline the label and compose one from
 * its fields, decline the aliases, or take the description and mark it minor.
 */
public final class WikidataDatasourceProvider implements DatasourceProvider {

    public static final String ID = "wikidata";

    /** The QID: what makes two instances the same instance. */
    public static final String IDENTIFIER = "identifier";
    /** The label, in a language preference — what an instance displays as its name. */
    public static final String LABEL = "label";
    public static final String ENTITY_LABEL_FIELD = "entity-label";
    /** The configured "Also known as" names. */
    public static final String ALIASES = "aliases";
    /** The short gloss under a label. */
    public static final String DESCRIPTION = "description";
    /** A statement property read as the configured value of one model field. */
    public static final String PROPERTY_VALUE = "property-value";
    public static final String COLLECTION_HOLDINGS = CollectionHoldingsPopulation.ID;
    public static final String ADDITIONAL_PROPERTY = "additionalProperty";
    public static final String ADDITIONAL_DIRECTION = "additionalDirection";
    public static final String ADDITIONAL_ABSENT_PROPERTY = "additionalAbsentProperty";
    public static final String QUANTITY_WITH_UNIT = "quantity-with-unit";
    public static final String DATE_WITH_FALLBACK = "date-with-fallback";
    public static final String FALLBACK_PROPERTY = "fallbackProperty";
    public static final String LATEST_DATED_QUANTITY = "latest-dated-quantity";
    public static final String DATE_QUALIFIER = "dateQualifier";
    public static final String SITELINK_COUNT = "sitelink-count";
    public static final String INCOMING_RELATION_COUNT = "incoming-relation-count";
    public static final String INHERITED_INCOMING_RELATION_COUNT =
            "inherited-incoming-relation-count";
    public static final String FAMILY_COMPUTED_FIELD = "wikidata-computed-field";
    public static final String RELATION_ROUTES = "relation-routes";
    public static final String RELATION_ROUTE_LABELS = "relation-route-labels";
    public static final String FAMILY_RELATION_ROUTE_FIELD =
            "wikidata-relation-route-field";
    public static final String ROUTES_PARAMETER = "routes";
    public static final String EXISTING_MEMBERS_ONLY = "existingMembersOnly";
    /** The article a Wikipedia operation needs to say anything about this entity. */
    public static final String SITELINK = "sitelink";
    public static final String ALIASES_FIELD = "alternateNames";
    public static final String SOURCE_FIELD = "wikidataSource";
    public static final String STATEMENTS_FIELD = "wikidataStatements";
    public static final String ROUTE_MATCHES_FIELD = "wikidataRelationRouteMatches";
    public static final String WIKIPEDIA_SOURCE_FIELD = "wikipediaSource";
    public static final String CATALOGUE_SOURCE = "catalogue";

    private static final DatasourceInstanceField SOURCE =
            new DatasourceInstanceField() {
                @Override public String name() { return SOURCE_FIELD; }
                @Override public String label() { return "Wikidata source"; }
                @Override public boolean instanceOrigin() { return true; }
                @Override public SourceValueSchema valueSchema() {
                    return SourceValueSchema.collection(
                            SourceValueKind.ENTITY_REFERENCE, ID);
                }
                @Override public Object value(Object source) {
                    if (!(source instanceof domain.runtime.WikidataDynamicObject o)) {
                        return List.of();
                    }
                    String qid = o.qid();
                    if (qid.isBlank()) return List.of();
                    var identity = new domain.provenance.WikidataSource(qid);
                    if (o.populationSources().isEmpty()) return List.of(identity);
                    var entries = new ArrayList<domain.provenance.Source>();
                    entries.add(identity);
                    o.populationSources().stream()
                            .filter(record -> ID.equals(record.provenance())
                                    || CATALOGUE_SOURCE.equals(record.provenance())
                                    || CollectionHoldingsPopulation.ID.equals(record.provenance())
                                    || record.citedPassage() != null)
                            .map(domain.provenance.InstanceSources::population).forEach(entries::add);
                    return List.copyOf(entries);
                }
            };

    private static final DatasourceInstanceField ALTERNATE_NAMES =
            new DatasourceInstanceField() {
                @Override public String name() { return ALIASES_FIELD; }
                @Override public String label() { return "Also known as"; }
                @Override public SourceValueSchema valueSchema() {
                    return SourceValueSchema.collection(SourceValueKind.LANGUAGE_TEXT);
                }
                @Override public objectview.field.FieldRole role() {
                    return objectview.field.FieldRole.NONE;
                }
                @Override public boolean minor() { return true; }
                @Override public Object value(Object source) {
                    return source instanceof domain.runtime.WikidataDynamicObject o
                            ? o.aliases() : List.of();
                }
            };

    private static final DatasourceInstanceField STATEMENTS =
            new DatasourceInstanceField() {
                @Override public String name() { return STATEMENTS_FIELD; }
                @Override public String label() { return "Wikidata statements"; }
                @Override public boolean sourceEntryEvidence() { return true; }
                @Override public SourceValueSchema valueSchema() {
                    return SourceValueSchema.collection(
                            SourceValueKind.ENTITY_REFERENCE, ID);
                }
                @Override public Object value(Object source) {
                    if (!(source instanceof domain.runtime.WikidataDynamicObject o)) {
                        return List.of();
                    }
                    return List.copyOf(o.wikidataStatementSources());
                }
            };

    public static final DatasourceInstanceField STATEMENT_CITATIONS = new DatasourceInstanceField() {
        @Override public String name() { return "wikidataCitations"; }
        @Override public String label() { return "Source"; }
        @Override public SourceValueSchema valueSchema() {
            return new SourceValueSchema(SourceValueKind.TEXT, false, "");
        }
        @Override public Object value(Object source) {
            return source instanceof domain.runtime.WikidataDynamicObject object
                    ? domain.provenance.WikidataStatementSource.citations(object.wikidataStatementSources()) : null;
        }
    };

    private static final DatasourceInstanceField ROUTE_MATCHES =
            new DatasourceInstanceField() {
                @Override public String name() { return ROUTE_MATCHES_FIELD; }
                @Override public String label() {
                    return "Wikidata relation route matches";
                }
                @Override public boolean sourceEntryEvidence() { return true; }
                @Override public SourceValueSchema valueSchema() {
                    return SourceValueSchema.collection(
                            SourceValueKind.ENTITY_REFERENCE, ID);
                }
                @Override public objectview.field.FieldRole role() {
                    return objectview.field.FieldRole.NONE;
                }
                @Override public Class<? extends objectview.Viewable> referenceType() {
                    return domain.provenance.WikidataRelationRouteMatch.class;
                }
                @Override public Object value(Object source) {
                    if (!(source instanceof domain.runtime.WikidataDynamicObject o)) {
                        return List.of();
                    }
                    return List.copyOf(o.wikidataRelationRouteMatches());
                }
            };

    /**
     * Membership by a statement: the instances whose {@code property} points at one of
     * {@code values}.
     *
     * <p>One offering rather than four, because it is one query. The model's membership
     * patterns — a type (P31), a type with its subclasses, a single-target relation, a
     * multi-target one — are configurations of this, differing in which property is
     * named and whether the subclass closure applies. Splitting them here would make the
     * catalogue describe the editor's vocabulary instead of the source's.
     */
    public static final String STATEMENT_MEMBERSHIP = "statement-membership";
    public static final String MEMBERSHIP_TYPES = "types";

    /** Membership by an explicit list of ids, for a population no statement selects. */
    public static final String SEED_LIST = "seed-list";

    private static final ParameterDescriptor LANGUAGES = new ParameterDescriptor(
            "languages", "Languages", ParameterDescriptor.Kind.TEXT, false,
            wikidata.WikidataLanguageDefaults.languages(),
            List.of(),
            "Language preference, most preferred first. mul is Wikidata's "
                    + "multilingual default and is many entities' only Latin-script name.");

    private static final ParameterDescriptor QUANTITY_DATE = ParameterDescriptor.reference(
            DATE_QUALIFIER, "Date qualifier", true, "P585",
            "Within the best Wikidata rank, choose the newest value by this date. "
                    + "Dated values take precedence over undated values of the same rank.",
            new SourceReferenceSchema(ID, SourceReferenceSchema.Kind.PROPERTY, false));

    private final List<DatasourceOperation> operations = List.of(
            new CollectionHoldingsPopulation(),
            new RankedCollectionPopulation(),
            new CurrentReferencePopulation(),
            offering(IDENTIFIER, "Wikidata id (QID)", BindingScope.CLASS_IDENTITY,
                    new SourceValueSchema(SourceValueKind.ENTITY_REFERENCE, false, ID),
                    List.of()),
            offering(LABEL, "Label", BindingScope.CLASS_NAMES,
                    new SourceValueSchema(SourceValueKind.LANGUAGE_TEXT, false, ""),
                    List.of(LANGUAGES)),
            new ComputedFieldOffering(ENTITY_LABEL_FIELD, "Label in a specific language", List.of(
                    new ParameterDescriptor("language", "Language code", ParameterDescriptor.Kind.TEXT,
                            true, "en", List.of(), "Read the exact label for this language."))),
            offering(ALIASES, "Also known as", BindingScope.CLASS_NAMES,
                    SourceValueSchema.collection(SourceValueKind.LANGUAGE_TEXT),
                    List.of(LANGUAGES)),
            new ComputedFieldOffering(DESCRIPTION, "Description", List.of(
                    new ParameterDescriptor("language", "Language code", ParameterDescriptor.Kind.TEXT,
                            false, "en", List.of(), "Read the Wikidata description in this language."))),
            offering(PROPERTY_VALUE, "Statement property", BindingScope.FIELD_VALUE,
                    new SourceValueSchema(SourceValueKind.MODEL_VALUE, true, ""),
                    List.of(
                            ParameterDescriptor.reference("property", "Property", true, "",
                                    "The Wikidata property supplying this field.",
                                    new SourceReferenceSchema(ID,
                                            SourceReferenceSchema.Kind.PROPERTY, false)),
                            ParameterDescriptor.reference(ADDITIONAL_PROPERTY, "Additional relationship", false, "",
                                    "Another Wikidata relationship supplying related instances.",
                                    new SourceReferenceSchema(ID, SourceReferenceSchema.Kind.PROPERTY, false)),
                            new ParameterDescriptor(ADDITIONAL_DIRECTION, "Additional direction",
                                    ParameterDescriptor.Kind.CHOICE, false, "",
                                    List.of("Outgoing", "Incoming"), "Direction from the starting instance."),
                            ParameterDescriptor.reference(ADDITIONAL_ABSENT_PROPERTY, "Related instance without", false, "",
                                    "The additional relationship keeps candidates without this property.",
                                    new SourceReferenceSchema(ID, SourceReferenceSchema.Kind.PROPERTY, false)),
                            ParameterDescriptor.reference(CatalogueReferenceFallback.PROPERTY,
                                    "Catalogue reference on property", false, "",
                                    "For related items without an English Wikipedia article, look for a catalogue URL "
                                            + "in the references of this Wikidata property.",
                                    new SourceReferenceSchema(ID, SourceReferenceSchema.Kind.PROPERTY, false)).inAdvancedSettings(),
                            new ParameterDescriptor(CatalogueReferenceFallback.PREFIXES, "Catalogue record URL prefixes",
                                    ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                                    "Space-separated record URL prefixes. Only references under these paths qualify.")
                                    .inAdvancedSettings(),
                            ParameterDescriptor.reference("valueQualifier", "Qualifier value", false, "",
                                    "Read this qualifier of the owner’s property at an owned component’s production site.",
                                    new SourceReferenceSchema(ID,
                                            SourceReferenceSchema.Kind.PROPERTY, false)),
                            new ParameterDescriptor("valueLanguage", "Value language",
                                    ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                                    "Optional language code for values constrained by "
                                            + "a P407 qualifier. Blank preserves all."),
                            ParameterDescriptor.reference("conditionQualifier",
                                    "Only statements with qualifier", false, "",
                                    "Read only the statements carrying this qualifier "
                                            + "with one of the allowed values.",
                                    new SourceReferenceSchema(ID,
                                            SourceReferenceSchema.Kind.PROPERTY, false)),
                            new ParameterDescriptor("conditionValues", "Allowed qualifier values",
                                    ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                                    "Space-separated QIDs the qualifier must have."),
                            new ParameterDescriptor("conditionAbsent", "Only without the qualifier",
                                    ParameterDescriptor.Kind.BOOLEAN, false, "", List.of(),
                                    "Read only the statements that do not carry the qualifier, "
                                            + "e.g. a head coach without an end time."))),
            new ComputedFieldOffering(QUANTITY_WITH_UNIT, "Quantity with unit", List.of(
                    ParameterDescriptor.reference("property", "Property", true, "",
                            "Read a Wikidata quantity with the unit of its statement.",
                            new SourceReferenceSchema(ID, SourceReferenceSchema.Kind.PROPERTY, false)))),
            new ComputedFieldOffering(DATE_WITH_FALLBACK, "Date with fallback", List.of(
                    ParameterDescriptor.reference("property", "Primary property", true, "",
                            "Read a date from this Wikidata property first.",
                            new SourceReferenceSchema(ID, SourceReferenceSchema.Kind.PROPERTY, false)),
                    ParameterDescriptor.reference(FALLBACK_PROPERTY, "Fallback property", true, "",
                            "Read this date property only when the primary property has no non-deprecated statement.",
                            new SourceReferenceSchema(ID, SourceReferenceSchema.Kind.PROPERTY, false)))),
            new ComputedFieldOffering(LATEST_DATED_QUANTITY, "Latest dated numeric value", List.of(
                    ParameterDescriptor.reference("property", "Property", true, "",
                            "Read a numeric value from this Wikidata property.",
                            new SourceReferenceSchema(ID, SourceReferenceSchema.Kind.PROPERTY, false)),
                    QUANTITY_DATE)),
            new RelationRoutesOffering(false), new RelationRoutesOffering(true),
            new ComputedFieldOffering(SITELINK_COUNT, "Sitelink count", List.of()),
            new ComputedFieldOffering(INCOMING_RELATION_COUNT,
                    "Incoming relation count", List.of(
                    ParameterDescriptor.reference("property", "Property", true, "",
                            "Count distinct entities whose statement points to this entity.",
                            new SourceReferenceSchema(ID,
                                    SourceReferenceSchema.Kind.PROPERTY, false)))),
            new ComputedFieldOffering(INHERITED_INCOMING_RELATION_COUNT,
                    "Inherited incoming relation count", List.of(
                    ParameterDescriptor.reference("property", "Property", true, "",
                            "Count distinct entities whose statement points to a loaded "
                                    + "instance that is a strict P279 descendant of this "
                                    + "entity. Descendants outside the loaded population "
                                    + "are not counted.",
                            new SourceReferenceSchema(ID,
                                    SourceReferenceSchema.Kind.PROPERTY, false)))),
            new StatementMembershipOffering(
                    BindingScope.CLASS_POPULATION,
                    SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, ID),
                    List.of(
                            ParameterDescriptor.reference("property", "Property", true,
                                    "P31",
                                    "The statement that makes an entity a member. P31 "
                                            + "for a type; any property for a relation.",
                                    new SourceReferenceSchema(ID,
                                            SourceReferenceSchema.Kind.PROPERTY, false)),
                            ParameterDescriptor.reference("values", "Values", false, "",
                                    "The QIDs the property must point at. Several means "
                                            + "membership by any of them. May be blank when "
                                            + "a qualifier condition selects the statement.",
                                    new SourceReferenceSchema(ID,
                                            SourceReferenceSchema.Kind.ENTITY, true)),
                            new ParameterDescriptor("includeSubclasses",
                                    "Include subclasses", ParameterDescriptor.Kind.BOOLEAN,
                                    false, "false", List.of(),
                                    "Follow P279 down from each value. Meaningful for a "
                                            + "type; not for a relation."),
                            new ParameterDescriptor("fromValues", "Follow property from selected subjects",
                                    ParameterDescriptor.Kind.BOOLEAN, false, "false", List.of(),
                                    "Use the entered entities as subjects and find the objects of their statements."),
                            ParameterDescriptor.reference(MEMBERSHIP_TYPES, "Types to keep", false, "",
                                    "Keep only direct instances of these types. Leave empty to accept any type.",
                                    new SourceReferenceSchema(ID, SourceReferenceSchema.Kind.ENTITY, true)),
                            ParameterDescriptor.reference("conditionProperty",
                                    "Qualifier property", false, "",
                                    "Restrict the statements using this qualifier.",
                                    new SourceReferenceSchema(ID,
                                            SourceReferenceSchema.Kind.PROPERTY, false)),
                            ParameterDescriptor.reference("conditionValues",
                                    "Allowed qualifier values", false, "",
                                    "Space-separated QIDs the qualifier must have.",
                                    new SourceReferenceSchema(ID,
                                            SourceReferenceSchema.Kind.ENTITY, true)),
                            new ParameterDescriptor("conditionAbsent", "Only without the qualifier",
                                    ParameterDescriptor.Kind.BOOLEAN, false, "false", List.of(),
                                    "For example, omit statements with an end time."))),
            new SeedListOffering(BindingScope.CLASS_POPULATION,
                    SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, ID),
                    List.of(ParameterDescriptor.reference("ids", "Ids", true, "",
                            "The QIDs that are members, named one by one.",
                            new SourceReferenceSchema(ID,
                                    SourceReferenceSchema.Kind.ENTITY, true)))),
            offering(SITELINK, "Wikipedia article", BindingScope.SOURCE_CORRESPONDENCE,
                    new SourceValueSchema(SourceValueKind.URL, false, ""),
                    List.of(new ParameterDescriptor(
                            "wiki", "Wiki", ParameterDescriptor.Kind.TEXT, false, "enwiki",
                            List.of(), "Which Wikipedia the article is taken from."))));

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Wikidata"; }
    @Override public List<? extends DatasourceOperation> operations() { return operations; }
    @Override public List<? extends DatasourceInstanceField> instanceFields() {
        return List.of(SOURCE, STATEMENTS);
    }

    @Override public List<? extends DatasourceInstanceField> declaredInstanceFields() {
        var declared = new java.util.ArrayList<DatasourceInstanceField>(instanceFields());
        declared.add(ALTERNATE_NAMES);
        declared.add(ROUTE_MATCHES);
        declared.add(new WikipediaArticleField("enwiki"));
        return List.copyOf(declared);
    }

    @Override public List<? extends DatasourceInstanceField> instanceFields(
            domain.datasource.api.SourceBinding binding) {
        if (binding == null || !ID.equals(binding.recipe().providerId())) {
            return List.of();
        }
        if (binding.target().slot() == domain.datasource.api.SourceBindingSlot.CLASS_ALIASES
                && ALIASES.equals(binding.recipe().operationId())) {
            return List.of(ALTERNATE_NAMES);
        }
        if (binding.target().scope() == BindingScope.FIELD_VALUE
                && RELATION_ROUTES.equals(binding.recipe().operationId())) {
            return List.of(ROUTE_MATCHES);
        }
        if (binding.target().scope() != BindingScope.SOURCE_CORRESPONDENCE
                || !SITELINK.equals(binding.recipe().operationId())) {
            return List.of();
        }
        String wiki = binding.recipe().parameter("wiki").trim();
        if (wiki.isBlank()) wiki = "enwiki";
        if (!"enwiki".equals(wiki)) {
            throw new IllegalArgumentException(
                    "Wikipedia source links currently support enwiki, not " + wiki);
        }
        return List.of(new WikipediaArticleField(wiki));
    }

    private record WikipediaArticleField(String wiki) implements DatasourceInstanceField {
        @Override public String name() { return WIKIPEDIA_SOURCE_FIELD; }
        @Override public String label() { return "Wikipedia source"; }
        @Override public boolean instanceOrigin() { return true; }
        @Override public SourceValueSchema valueSchema() {
            return new SourceValueSchema(SourceValueKind.ENTITY_REFERENCE, false,
                    domain.datasource.wikipedia.WikipediaDatasourceProvider.ID);
        }
        @Override public Object value(Object source) {
            if (!(source instanceof domain.runtime.WikidataDynamicObject o)) {
                return null;
            }
            String title = domain.provenance.WikipediaCorrespondence.title(o);
            return title.isBlank() ? null
                    : new domain.provenance.WikipediaSource(title, o.wikipediaArticle());
        }
    }

    private static DatasourceOperation offering(
            String id, String displayName, BindingScope scope,
            SourceValueSchema schema, List<ParameterDescriptor> parameters) {
        return new EntityOffering(id, displayName, scope, schema, parameters);
    }

    /**
     * An offering that needs no request of its own: it rides the entity read a
     * generation already performs, so binding it changes what is KEPT, not what is
     * fetched. That is why it is a plain declaration and not a query.
     */
    private record EntityOffering(
            String id, String displayName, BindingScope scope,
            SourceValueSchema outputSchema, List<ParameterDescriptor> parameters)
            implements DatasourceOperation {

        EntityOffering {
            parameters = List.copyOf(parameters == null ? List.of() : parameters);
        }

        @Override public Optional<MethodDeclaration> methodDeclaration() {
            if (!PROPERTY_VALUE.equals(id)) return Optional.empty();
            var arguments = new ArrayList<MethodArgument>();
            arguments.add(new MethodArgument("Item", "item", "Wikidata item matched by QID", "", false));
            for (var parameter : parameters) {
                String type = switch (parameter.kind()) {
                    case REFERENCE -> "Property";
                    case BOOLEAN -> "Boolean";
                    default -> "Text";
                };
                arguments.add(MethodArgument.parameter(type, parameter.key(), parameter));
            }
            return Optional.of(new MethodDeclaration("propertyValue", SourceBindingSlot.PRIMARY_FIELD_VALUE, arguments));
        }

        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            if (PROPERTY_VALUE.equals(id) && binding != null) {
                CatalogueReferenceFallback.from(binding.recipe());
                String qualifier = binding.recipe().parameter("valueQualifier");
                if (!qualifier.isBlank() && (!binding.target().contextual()
                        || !WikidataIds.isPid(qualifier))) {
                    throw new IllegalArgumentException(
                            "A property qualifier needs a valid PID and an owned component’s production site.");
                }
            }
            return DatasourceOperation.super.prepare(binding);
        }

        @Override public List<ConfigurationElement> configurationElements(SourceBinding binding) {
            var elements = DatasourceOperation.super.configurationElements(binding);
            if (!PROPERTY_VALUE.equals(id) || elements.isEmpty()) return elements;
            var settings = new ArrayList<>(elements.stream()
                    .filter(element -> !CatalogueReferenceFallback.isParameter(element.key())).toList());
            if (CatalogueReferenceFallback.isConfigured(binding.recipe())) {
                var catalogue = elements.stream()
                        .filter(element -> CatalogueReferenceFallback.isParameter(element.key())).toList();
                String summary = String.join(", ", catalogue.stream()
                        .map(ConfigurationElement::advancedSummary).toList());
                settings.add(new ConfigurationElement("catalogue-fallback", "Catalogue fallback", catalogue, summary));
            }
            return List.copyOf(settings);
        }

        @Override public ContributionMethod contributionMethod() {
            return switch (id) {
                case PROPERTY_VALUE -> new ContributionMethod("Statements",
                        "Matches the Wikidata item by QID and reads its configured properties.");
                case LABEL, ALIASES -> new ContributionMethod("Names",
                        "Matches the Wikidata item by QID and reads its names.");
                case IDENTIFIER -> new ContributionMethod("Wikidata QID",
                        "Uses the Wikidata item’s QID as its identity.");
                case SITELINK -> new ContributionMethod("Wikipedia article link",
                        "Matches the Wikidata item by QID and uses its Wikipedia sitelink.");
                default -> DatasourceOperation.super.contributionMethod();
            };
        }

        @Override public String contributionInput(SourceBinding binding) {
            return switch (id) {
                case PROPERTY_VALUE -> {
                    String property = binding.recipe().parameter("property");
                    String qualifier = binding.recipe().parameter("valueQualifier");
                    String additional = binding.recipe().parameter(ADDITIONAL_PROPERTY);
                    if (!additional.isBlank()) {
                        String direction = binding.recipe().parameter(ADDITIONAL_DIRECTION);
                        String absent = binding.recipe().parameter(ADDITIONAL_ABSENT_PROPERTY);
                        yield property + " and " + additional + " (" + direction
                                + (absent.isBlank() ? "" : ", related instance without " + absent) + ")";
                    }
                    yield qualifier.isBlank() ? property : property + " → qualifier " + qualifier;
                }
                case LABEL, ALIASES, IDENTIFIER, SITELINK -> displayName;
                default -> DatasourceOperation.super.contributionInput(binding);
            };
        }
    }

    public record ComputedFieldSpec(Kind kind, String propertyPid, String language,
            String dateQualifierPid, String fallbackPropertyPid) {
        public ComputedFieldSpec(Kind kind, String propertyPid, String language) {
            this(kind, propertyPid, language, "", "");
        }

        public ComputedFieldSpec(Kind kind, String propertyPid) {
            this(kind, propertyPid, "");
        }

        public enum Kind {
            SITELINKS, INCOMING_RELATION, INHERITED_INCOMING_RELATION, ENTITY_LABEL, DESCRIPTION,
            LATEST_QUANTITY, QUANTITY_WITH_UNIT, DATE_WITH_FALLBACK
        }
    }

    private record RelationRoutesOffering(boolean labels) implements DatasourceOperation {
        @Override public String id() { return labels ? RELATION_ROUTE_LABELS : RELATION_ROUTES; }
        @Override public String displayName() {
            return labels ? "Labels from related Wikidata items" : "Bounded relation routes";
        }
        @Override public ContributionMethod contributionMethod() {
            return new ContributionMethod("Relation routes",
                    "Starts at the item matched by QID and follows the configured statement paths.");
        }
        @Override public String contributionInput(SourceBinding binding) {
            var routes = routes(binding).routes();
            if (routes.stream().noneMatch(route -> route.membershipClaimKind() != null)) return "";
            return routes.stream().map(route -> route.label() + (route.membershipClaimKind() == null
                            ? "" : " (" + route.membershipClaimKind().label() + ")"))
                    .collect(java.util.stream.Collectors.joining("; "));
        }

        private static WikidataRelationRouteSpec routes(SourceBinding binding) {
            return WikidataRelationRouteSpec.parse(binding.recipe().parameter(ROUTES_PARAMETER));
        }

        @Override public String summary(domain.datasource.api.SourceBinding binding) {
            // A recipe still being configured is described, not thrown.
            if (unconfigured(binding)) return displayName() + " — not configured";
            int count = routes(binding).routes().size();
            return count + " bounded relation route" + (count == 1 ? "" : "s")
                    + (existingMembersOnly(binding) ? " to existing members" : "");
        }

        private static boolean unconfigured(domain.datasource.api.SourceBinding binding) {
            return binding.recipe().parameter(ROUTES_PARAMETER).isBlank();
        }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public SourceValueSchema outputSchema() {
            return labels ? SourceValueSchema.collection(SourceValueKind.TEXT)
                    : SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, ID);
        }
        @Override public List<ParameterDescriptor> parameters() {
            var routes = new ParameterDescriptor(ROUTES_PARAMETER, "Wikidata relationships",
                    ParameterDescriptor.Kind.RELATION_ROUTES, true, "", List.of(),
                    "Read each arrow in the direction of the Wikidata claim. For a path with "
                            + "several steps, each step starts where the previous one ended.");
            return labels ? List.of(routes, new ParameterDescriptor("language", "Label language",
                    ParameterDescriptor.Kind.TEXT, true, "en", List.of(),
                    "Read the related items’ labels in this language.")) : List.of(routes,
                    new ParameterDescriptor(EXISTING_MEMBERS_ONLY, "Link only to existing members",
                            ParameterDescriptor.Kind.BOOLEAN, false, "false", List.of(),
                            "Link only to instances already acquired for the field’s target class. "
                                    + "Other route matches remain as evidence.").inAdvancedSettings());
        }

        private boolean existingMembersOnly(SourceBinding binding) {
            return !labels && Boolean.parseBoolean(binding.recipe().parameter(EXISTING_MEMBERS_ONLY));
        }
        @Override public List<domain.datasource.api.ConfigurationElement>
                configurationElements(domain.datasource.api.SourceBinding binding) {
            if (unconfigured(binding)) return List.of(new domain.datasource.api.ConfigurationElement(
                    ROUTES_PARAMETER, "Wikidata relationships: not configured"));
            WikidataRelationRouteSpec spec = routes(binding);
            return java.util.stream.IntStream.range(0, spec.routes().size()).mapToObj(index -> {
                domain.datasource.graph.RelationRoute route = spec.routes().get(index);
                java.util.List<domain.datasource.api.ConfigurationElement> steps =
                        java.util.stream.IntStream.range(0, route.steps().size())
                                .mapToObj(stepIndex -> {
                                    domain.datasource.graph.RelationRoute.Step step =
                                            route.steps().get(stepIndex);
                                    return new domain.datasource.api.ConfigurationElement(
                                            "step:" + stepIndex,
                                            "Step " + (stepIndex + 1) + ": "
                                                    + step.direction().name().toLowerCase()
                                                    + " " + step.relation().relationId());
                                }).toList();
                return new domain.datasource.api.ConfigurationElement(
                        "route:" + route.id(), "Route: " + route.label(), steps);
            }).toList();
        }
        @Override public PreparedSourceOperation prepare(
                domain.datasource.api.SourceBinding binding) {
            WikidataRelationRouteSpec spec = routes(binding);
            if (labels) {
                String language = binding.recipe().parameter("language").strip();
                spec = new WikidataRelationRouteSpec(spec.routes(), language.isEmpty() ? "en" : language, false);
            } else if (existingMembersOnly(binding)) {
                spec = new WikidataRelationRouteSpec(spec.routes(), "", true);
            }
            String summary = spec.routes().stream()
                    .map(route -> route.label() + " (" + route.steps().size() + " step(s))")
                    .collect(java.util.stream.Collectors.joining(", "));
            return new PreparedSourceOperation(FAMILY_RELATION_ROUTE_FIELD,
                    "Wikidata relation routes", PreparedSourceOperation.Execution.ACQUIRE,
                    "Follow " + spec.routes().size() + " bounded route(s)"
                            + (spec.existingMembersOnly() ? " to existing members" : ""),
                    java.util.Map.of("routes", summary,
                            "output", binding.target().className() + "."
                                    + binding.target().fieldPath()), spec);
        }
    }

    private record ComputedFieldOffering(
            String id, String displayName, List<ParameterDescriptor> parameters)
            implements DatasourceOperation {
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public SourceValueSchema outputSchema() {
            if (DATE_WITH_FALLBACK.equals(id)) return new SourceValueSchema(SourceValueKind.DATE_TIME, false, "");
            return new SourceValueSchema(ENTITY_LABEL_FIELD.equals(id) || DESCRIPTION.equals(id)
                    ? SourceValueKind.LANGUAGE_TEXT : SourceValueKind.QUANTITY, false, "");
        }
        @Override public Optional<MethodDeclaration> methodDeclaration() {
            String method = switch (id) {
                case QUANTITY_WITH_UNIT -> "quantityWithUnit";
                case DATE_WITH_FALLBACK -> "dateWithFallback";
                default -> "";
            };
            if (method.isEmpty()) return Optional.empty();
            var arguments = new ArrayList<MethodArgument>();
            arguments.add(new MethodArgument("Item", "item", "Wikidata item matched by QID", "", false));
            parameters.forEach(parameter -> arguments.add(
                    MethodArgument.parameter("Property", parameter.key(), parameter)));
            return Optional.of(new MethodDeclaration(method, SourceBindingSlot.PRIMARY_FIELD_VALUE, arguments));
        }
        @Override public String contributionInput(SourceBinding binding) {
            if (DATE_WITH_FALLBACK.equals(id)) {
                return binding.recipe().parameter("property") + "; if missing, "
                        + binding.recipe().parameter(FALLBACK_PROPERTY);
            }
            if (!LATEST_DATED_QUANTITY.equals(id)) return DatasourceOperation.super.contributionInput(binding);
            return binding.recipe().parameter("property") + " by date " + dateQualifier(binding);
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            String language = binding.recipe().parameter("language").trim();
            if (ENTITY_LABEL_FIELD.equals(id)) {
                wikidata.query.LabelService.requireLanguageCode(language);
                language = language.toLowerCase(java.util.Locale.ROOT);
            }
            if (DESCRIPTION.equals(id)) {
                language = parameters.getFirst().effectiveValue(language).toLowerCase(java.util.Locale.ROOT);
                wikidata.query.LabelService.requireLanguageCode(language);
            }
            String property = binding.recipe().parameter("property").trim().toUpperCase();
            if ((INCOMING_RELATION_COUNT.equals(id)
                    || INHERITED_INCOMING_RELATION_COUNT.equals(id))
                    && !WikidataIds.isPid(property)) {
                throw new IllegalArgumentException("Invalid incoming relation property: "
                        + property);
            }
            if (QUANTITY_WITH_UNIT.equals(id) && (!WikidataIds.isPid(property)
                    || binding.target().contextual() || binding.target().fieldPath().contains("."))) {
                throw new IllegalArgumentException("A quantity with unit needs a property and a direct field of a Wikidata item.");
            }
            String dateQualifier = "";
            if (LATEST_DATED_QUANTITY.equals(id)) {
                dateQualifier = dateQualifier(binding);
                if (!WikidataIds.isPid(property) || !WikidataIds.isPid(dateQualifier)) {
                    throw new IllegalArgumentException("Choose a Wikidata property and a date qualifier.");
                }
                if (binding.target().contextual() || binding.target().fieldPath().contains(".")) {
                    throw new IllegalArgumentException("The latest dated value needs a direct field of a Wikidata item.");
                }
            }
            String fallbackProperty = "";
            if (DATE_WITH_FALLBACK.equals(id)) {
                fallbackProperty = binding.recipe().parameter(FALLBACK_PROPERTY).trim().toUpperCase();
                if (!WikidataIds.isPid(property) || !WikidataIds.isPid(fallbackProperty)
                        || property.equals(fallbackProperty) || binding.target().contextual()
                        || binding.target().fieldPath().contains(".")) {
                    throw new IllegalArgumentException(
                            "A date with fallback needs two distinct Wikidata properties and a direct date field.");
                }
            }
            ComputedFieldSpec.Kind kind = switch (id) {
                case SITELINK_COUNT -> ComputedFieldSpec.Kind.SITELINKS;
                case ENTITY_LABEL_FIELD -> ComputedFieldSpec.Kind.ENTITY_LABEL;
                case DESCRIPTION -> ComputedFieldSpec.Kind.DESCRIPTION;
                case INCOMING_RELATION_COUNT -> ComputedFieldSpec.Kind.INCOMING_RELATION;
                case INHERITED_INCOMING_RELATION_COUNT -> ComputedFieldSpec.Kind.INHERITED_INCOMING_RELATION;
                case QUANTITY_WITH_UNIT -> ComputedFieldSpec.Kind.QUANTITY_WITH_UNIT;
                case DATE_WITH_FALLBACK -> ComputedFieldSpec.Kind.DATE_WITH_FALLBACK;
                case LATEST_DATED_QUANTITY -> ComputedFieldSpec.Kind.LATEST_QUANTITY;
                default -> throw new IllegalArgumentException("Unknown Wikidata computed field: " + id);
            };
            var spec = new ComputedFieldSpec(kind, property, language, dateQualifier, fallbackProperty);
            String operation = switch (spec.kind()) {
                case SITELINKS -> "Read wikibase:sitelinks";
                case ENTITY_LABEL -> "Read the label in " + language;
                case DESCRIPTION -> "Read the description in " + language;
                case QUANTITY_WITH_UNIT -> "Read the best-ranked " + property + " quantity and its unit";
                case DATE_WITH_FALLBACK -> "Read " + property + " or " + fallbackProperty + " when absent";
                case LATEST_QUANTITY -> "Read the best-ranked " + property
                        + " value with the latest " + dateQualifier + " date";
                case INCOMING_RELATION ->
                        "Count distinct incoming " + property + " entities";
                case INHERITED_INCOMING_RELATION ->
                        "Count distinct incoming " + property
                                + " entities on loaded strict P279 descendants";
            };
            return new PreparedSourceOperation(FAMILY_COMPUTED_FIELD,
                    "Wikidata computed field", PreparedSourceOperation.Execution.ACQUIRE,
                    displayName, java.util.Map.of("operation", operation,
                            "output", binding.target().className() + "."
                                    + binding.target().fieldPath()), spec);
        }

        private static String dateQualifier(SourceBinding binding) {
            return QUANTITY_DATE.effectiveValue(binding.recipe().parameter(DATE_QUALIFIER))
                    .toUpperCase(java.util.Locale.ROOT);
        }
    }

    private record StatementMembershipOffering(
            BindingScope scope, SourceValueSchema outputSchema,
            List<ParameterDescriptor> parameters)
            implements ClassPopulationOperation, AcquiringClassPopulationOperation {

        StatementMembershipOffering {
            parameters = List.copyOf(parameters);
        }

        @Override public String id() { return STATEMENT_MEMBERSHIP; }
        @Override public String displayName() { return "Find instances by statement"; }
        @Override public Optional<MethodDeclaration> methodDeclaration() {
            return Optional.of(new MethodDeclaration("statementMembership", SourceBindingSlot.CLASS_POPULATION,
                    parameters.stream().map(parameter -> MethodArgument.parameter(switch (parameter.key()) {
                        case "property", "conditionProperty" -> "Property";
                        case "values", "conditionValues", MEMBERSHIP_TYPES -> "List<Item>";
                        default -> "Boolean";
                    }, parameter.key(), parameter)).toList()));
        }

        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            if (binding.target().slot() == SourceBindingSlot.CLASS_POPULATION
                    && binding.recipe().parameter(MEMBERSHIP_TYPES).isBlank()) {
                return ClassPopulationOperation.super.prepare(binding);
            }
            return AcquiringClassPopulationOperation.super.prepare(binding);
        }

        @Override public PopulationAcquisition acquisition(SourceRecipe recipe) {
            return StatementMembershipAcquisition.prepare(displayName(), recipe, selection(recipe),
                    qids(recipe.parameter(MEMBERSHIP_TYPES)));
        }
        @Override public ContributionMethod contributionMethod() {
            return new ContributionMethod("Statement rule", "Selects Wikidata items that match the configured statement.");
        }

        @Override public PopulationRequest selection(SourceRecipe recipe) {
            SourceRecipe safe = java.util.Objects.requireNonNull(recipe, "recipe");
            String property = safe.parameter("property").trim().toUpperCase();
            List<String> values = qids(safe.parameter("values"));
            boolean subclasses = Boolean.parseBoolean(safe.parameter("includeSubclasses"));
            wikidata.QualifierCondition condition = wikidata.QualifierCondition.of(
                    safe.parameter("conditionProperty"),
                    qids(safe.parameter("conditionValues")),
                    Boolean.parseBoolean(safe.parameter("conditionAbsent")));
            validateMembership(property, values, subclasses, condition);
            domain.datasource.api.acquisition.RelationCondition relationCondition = condition == null
                    ? null : new domain.datasource.api.acquisition.RelationCondition(
                            condition.qualifierPid(), condition.allowedQids().stream()
                                    .map(EntityRef::wikidata).toList(), condition.absent());
            return new PopulationRequest(PopulationRequest.Kind.RELATION, EntityRef.WIKIDATA, property,
                    values.stream().map(EntityRef::wikidata).toList(), subclasses,
                    relationCondition, Boolean.parseBoolean(safe.parameter("fromValues")));
        }

    }

    private record SeedListOffering(
            BindingScope scope, SourceValueSchema outputSchema,
            List<ParameterDescriptor> parameters)
            implements ClassPopulationOperation {

        SeedListOffering { parameters = List.copyOf(parameters); }
        @Override public String id() { return SEED_LIST; }
        @Override public String displayName() { return "Members by explicit list"; }
        @Override public boolean suppliesExplicitMembers() { return true; }

        @Override public PopulationRequest selection(SourceRecipe recipe) {
            SourceRecipe safe = java.util.Objects.requireNonNull(recipe, "recipe");
            return PopulationRequest.explicit(EntityRef.WIKIDATA,
                    qids(safe.parameter("ids")).stream()
                    .map(EntityRef::wikidata).toList());
        }

    }

    private static List<String> qids(String text) {
        if (text == null || text.isBlank()) return List.of();
        java.util.LinkedHashSet<String> result = new java.util.LinkedHashSet<>();
        for (String token : text.split("[,\\s|]+")) {
            String qid = token.trim().toUpperCase();
            if (qid.isBlank()) continue;
            if (!WikidataIds.isQid(qid)) {
                throw new IllegalArgumentException("Invalid Wikidata entity QID: " + token);
            }
            result.add(qid);
        }
        return List.copyOf(result);
    }

    /**
     * Subclass expansion bounds the OBJECT of the membership relation — the targets
     * and everything below them — so it says nothing about which relation reaches
     * them. It was refused here for anything but P31 while no run could perform a
     * closure at all; the membership backbone performs it now, for any property, and
     * refusing it kept "the subclasses of position" (P279 into Q4164871) from being
     * a population a class could have.
     */
    private static void validateMembership(String property, List<String> values,
            boolean subclasses, wikidata.QualifierCondition condition) {
        if (!WikidataIds.isPid(property)) {
            throw new IllegalArgumentException("Invalid Wikidata property: " + property);
        }
        if ((values == null || values.isEmpty()) && condition == null) {
            throw new IllegalArgumentException("At least one Wikidata value QID or a "
                    + "complete qualifier condition is required");
        }
        if (subclasses && (values == null || values.isEmpty())) {
            throw new IllegalArgumentException(
                    "Include subclasses needs at least one Wikidata value QID");
        }
        if (condition != null && !condition.complete()) {
            throw new IllegalArgumentException("Enter a qualifier property and allowed values, or select Only without the qualifier");
        }
        if (subclasses && condition != null) {
            throw new IllegalArgumentException(
                    "Include subclasses cannot be combined with a qualifier condition");
        }
    }

}
