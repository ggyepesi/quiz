package domain.datasource.wikipedia;

import domain.datasource.api.ConfigurationElement;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceOperation.ContributionMethod;
import domain.datasource.evidence.CategoryMembership;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.TextPassages;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.DatasourceInstanceField;
import domain.runtime.WikidataDynamicObject;

import domain.datasource.api.BindingScope;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.SourceReferenceSchema;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceEffect;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceInputRequirement;
import domain.datasource.api.ModelConfigurationReference;
import domain.membership.CorroboratedMembership.Kind;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Wikipedia capabilities exposed without application-side provider branching. */
public final class WikipediaDatasourceProvider implements DatasourceProvider {
    public static final String ID = "wikipedia";

    /** The article itself, which everything else about an entity rides. */
    public static final String ARTICLE = "article";
    /** The infobox on that article, as versioned structured values rather than prose. */
    public static final String INFOBOX = "infobox";
    /** One configured source parameter or rendered row interpreted as a model field value. */
    public static final String INFOBOX_PARAMETER = "infobox-parameter";
    public static final String INFOBOX_IMAGE = "infobox-image";
    public static final String FAMILY_INFOBOX_FIELD = "wikipedia-infobox-field";
    /** Links retained in one rendered infobox row, proposed as typed references. */
    public static final String INFOBOX_ROW_LINKS = "infobox-row-links";
    public static final String MEMBERSHIP_CLAIM_KIND = "membershipClaimKind";
    public static final String APPLY_INFOBOX_LINKS_DURING_BUILD = "applyDuringBuild";
    public static final String ADD_PUBLISHED_INFOBOX_LINKS = "addPublishedLinksFromRetainedRow";
    public static final String FILL_MISSING_INFOBOX_STATEMENT = "fillMissingStatement";
    public static final String AUTHORITATIVE_INFOBOX_OWNER_QID = "authoritativeOwnerQid";
    public static final String PREFER_INFOBOX_STATEMENT_MAP = "preferInfoboxStatementMap";
    public static final String INFOBOX_OWNERS_FOR_REVIEW = "ownersForReview";
    public static final String INFOBOX_STATEMENT_QUALIFIER_FIELD = "statementQualifierField";
    public static final String INFOBOX_STATEMENT_QUALIFIER_VALUE = "statementQualifierValue";
    public static final String INFOBOX_STATEMENT_QUALIFIER_HEADINGS = "statementQualifierHeadings";
    public static final String INFOBOX_ONLY_NAMED_OWNER = "onlyNamedOwner";
    public static final String INFOBOX_EXCLUDED_TITLES = "excludedArticleTitles";
    /** Links from one explicitly selected sentence, added to loaded instances during Build. */
    public static final String ARTICLE_SENTENCE_LINKS = "article-sentence-links";
    public static final String SENTENCE_OWNER_QID = "ownerQid";
    public static final String SENTENCE_PREFIX = "sentencePrefix";
    /** Links from one explicitly selected column of a retained article table. */
    public static final String ARTICLE_TABLE_COLUMN_LINKS = "article-table-column-links";
    public static final String FAMILY_ARTICLE_TABLE_COLUMN_LINKS =
            "wikipedia-article-table-column-links";
    /** Typed model instances proposed from the data rows of one retained article table. */
    public static final String ARTICLE_TABLE_ROW_INSTANCES = "article-table-row-instances";
    public static final String FAMILY_ARTICLE_TABLE_ROW_INSTANCES =
            "wikipedia-article-table-row-instances";
    public static final String TABLE_SECTION = "section";
    public static final String TABLE_NAME = "table";
    public static final String TABLE_COLUMN = "column";
    public static final String TABLE_ROW_OWNER_QID = "ownerQid";
    public static final String TABLE_ROW_CONTEXT_COLUMN = "contextColumn";
    public static final String TABLE_ROW_TARGET_CLASS = "rowTargetClass";
    public static final String TABLE_ROW_DETAILS_FIELD = "rowDetailsField";
    public static final String TABLE_ROW_SOURCE_FIELD = "rowSourceField";
    public static final String TABLE_ROW_REFERENCES_FIELD = "rowReferencesField";
    /** The article's lead text, without later sections. */
    public static final String ARTICLE_INTRODUCTION = "article-introduction";
    public static final String ARTICLE_INTRODUCTION_LABEL = "Article introduction";
    public static final String ARTICLE_TEXT_PROJECTION = "projection";
    public static final String FAMILY_ARTICLE_INTRODUCTION_FIELD =
            "wikipedia-article-introduction-field";
    public static final String ARTICLE_SECTION_TEXT = "article-section-text";
    public static final String ARTICLE_SECTION_TEXT_LABEL = "Text from a selected section";
    public static final String ARTICLE_SECTION_PATHS = "sectionPaths";
    public static final String FAMILY_ARTICLE_SECTION_FIELD = "wikipedia-article-section-field";
    /** Exact mentions in a retained introduction proposed for review as references. */
    public static final String ARTICLE_INTRODUCTION_MENTIONS =
            "article-introduction-mentions";
    public static final String INTRODUCTION_LINK_AFTER = "linkAfter";
    public static final String FAMILY_ARTICLE_INTRODUCTION_MENTIONS =
            "wikipedia-article-introduction-mentions";
    /** Bounded, section-labelled full-article prose proposed for review as text. */
    public static final String ARTICLE_PASSAGES = "article-passages";
    public static final String FAMILY_ARTICLE_PASSAGES = "wikipedia-article-passages";
    /** Reviewable target-class instances, one per bounded article passage. */
    public static final String ARTICLE_PASSAGE_INSTANCES = "article-passage-instances";
    public static final String FAMILY_ARTICLE_PASSAGE_INSTANCES =
            "wikipedia-article-passage-instances";
    public static final String PASSAGE_TEXT_FIELD = "passageTextField";
    public static final String PASSAGE_SOURCE_FIELD = "passageSourceField";
    public static final String PASSAGE_BLOCK_KIND = "blockKind";
    public static final int MAX_ARTICLE_PASSAGES = 40;
    public static final int MAX_ARTICLE_PASSAGE_CHARACTERS = 20_000;

    private final List<DatasourceOperation> operations = List.of(
            new WikipediaCategoryPopulationOperation(),
            new WikipediaTablePopulationOperation(),
            new WikipediaListPopulationOperation(),
            new WikipediaGroupListOperation(),
            new WikipediaSectionImageGroupOperation(),
            new WikipediaCategoryDiscoveryOperation(),
            new InfoboxParameter(),
            new InfoboxImage(),
            new InfoboxRowLinks(),
            new ArticleSentenceLinks(),
            new ArticleTableColumnLinks(),
            new WikipediaTableReferenceFieldOperation(),
            new ArticleTableRowInstances(),
            new ArticleIntroduction(),
            new ArticleSectionText(),
            new ArticleIntroductionMentions(),
            new ArticlePassages(),
            new ArticlePassageInstances(),
            document(ARTICLE, "Article",
                    "Retrieve the article an entity corresponds to, with the digest that "
                            + "says which revision was read."),
            document(INFOBOX, "Infobox values",
                    "The template parameters and rendered label/value rows — structured "
                            + "evidence versioned independently of surrounding prose."));

    private static final ContributionMethod ARTICLE_VALUES = new ContributionMethod(
            "Article content", "Reads configured parts of the article.");

    private record InfoboxParameter() implements DatasourceOperation {
        private static final String ARTICLE_INPUT = "Linked English Wikipedia article";
        private static final ParameterDescriptor PROPERTY = new ParameterDescriptor("property",
                "Template.parameter or Rendered.label", ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                "The source parameter or rendered label/value row supplying this field.");

        @Override public ContributionMethod contributionMethod() { return ARTICLE_VALUES; }
        @Override public String contributionInput(SourceBinding binding) {
            var key = InfoboxParameters.Key.parse(infoboxParameter(binding));
            return key == null ? "" : "Infobox: " + key.parameter();
        }
        @Override public String reads(SourceBinding binding) {
            String parameter = infoboxParameter(binding);
            return "English Wikipedia infobox value "
                    + (parameter == null ? "(not configured)" : parameter);
        }
        @Override public String id() { return INFOBOX_PARAMETER; }
        @Override public String displayName() { return "Infobox value"; }
        @Override public Optional<MethodDeclaration> methodDeclaration() {
            return Optional.of(new MethodDeclaration("infoboxValue", SourceBindingSlot.PRIMARY_FIELD_VALUE, List.of(
                    new MethodArgument("Article", "article", ARTICLE_INPUT, "", false),
                    MethodArgument.parameter("Text", PROPERTY.key(), PROPERTY))));
        }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(PROPERTY);
        }
        @Override public SourceValueSchema outputSchema() {
            return new SourceValueSchema(SourceValueKind.MODEL_VALUE, true, "");
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            String parameter = infoboxParameter(binding);
            // A recipe still being filled in is DESCRIBED, not thrown. Every operation
            // compiles a plan, so throwing here takes Generate, Enrich and Remap down
            // at their first line with a stack trace instead of a run that says which
            // field is unfinished and carries on without it.
            if (parameter == null) return new PreparedSourceOperation(
                    FAMILY_INFOBOX_FIELD, "Wikipedia infobox field",
                    PreparedSourceOperation.Execution.RETAIN,
                    "Incomplete Wikipedia infobox recipe at "
                            + binding.target().className() + "."
                            + binding.target().fieldPath(),
                    java.util.Map.of(), null);
            return new PreparedSourceOperation(FAMILY_INFOBOX_FIELD,
                    "Wikipedia infobox field", PreparedSourceOperation.Execution.ACQUIRE,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " — native Infobox " + parameter,
                    java.util.Map.of(
                            "input", ARTICLE_INPUT,
                            "operation", "Parse " + parameter + " from versioned infoboxes",
                            "output", "Fill values according to the configured source slot"),
                    new InfoboxValueSpec(parameter, true), articleCorrespondence());
        }
    }

    private record InfoboxImage() implements DatasourceOperation {
        @Override public String id() { return INFOBOX_IMAGE; }
        @Override public String displayName() { return "Infobox image"; }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public ContributionMethod contributionMethod() { return ARTICLE_VALUES; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(new ParameterDescriptor("parameters", "Image parameters in order",
                    ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                    "Comma-separated parameter names, for example logo, logo_image."));
        }
        @Override public SourceValueSchema outputSchema() {
            return new SourceValueSchema(SourceValueKind.MEDIA, false, "");
        }
        @Override public String reads(SourceBinding binding) {
            return "The first image file named by these English Wikipedia infobox parameters: "
                    + binding.recipe().parameter("parameters");
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            List<String> names = java.util.Arrays.stream(binding.recipe().parameter("parameters").split(","))
                    .map(String::strip).filter(name -> !name.isEmpty()).distinct().toList();
            if (names.isEmpty()) return new PreparedSourceOperation(FAMILY_INFOBOX_FIELD,
                    displayName(), PreparedSourceOperation.Execution.RETAIN,
                    "Choose at least one infobox image parameter", java.util.Map.of(), null);
            return new PreparedSourceOperation(FAMILY_INFOBOX_FIELD, displayName(),
                    PreparedSourceOperation.Execution.ACQUIRE,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " — " + String.join(", ", names),
                    java.util.Map.of("input", "The linked English Wikipedia article",
                            "operation", reads(binding), "output", "One image file"),
                    new InfoboxImageSpec(names), articleCorrespondence());
        }
    }

    private record InfoboxRowLinks() implements DatasourceOperation {
        @Override public ContributionMethod contributionMethod() {
            return new ContributionMethod("Infobox row links", "Reads links from the configured infobox row.");
        }

        @Override public String contributionInput(SourceBinding binding) {
            var key = InfoboxParameters.Key.parse(infoboxRowLinks(binding));
            var claim = infoboxMembershipClaimKind(binding);
            return key == null ? "" : "Infobox row: " + key.parameter()
                    + (claim == null ? "" : " (" + claim.label() + ")");
        }
        /** The stored claim kind reads in the editors' words, not as its saved value. */
        @Override public List<ConfigurationElement> configurationElements(SourceBinding binding) {
            return DatasourceOperation.super.configurationElements(binding).stream()
                    .filter(element -> !ADD_PUBLISHED_INFOBOX_LINKS.equals(element.key())
                            || addsPublishedInfoboxLinks(binding))
                    .filter(element -> !PREFER_INFOBOX_STATEMENT_MAP.equals(element.key())
                            && !INFOBOX_OWNERS_FOR_REVIEW.equals(element.key()) || prefersInfoboxStatementMap(binding))
                    .map(element -> !MEMBERSHIP_CLAIM_KIND.equals(element.key()) ? element
                            : new ConfigurationElement(element.key(), "Membership claim: "
                                    + (infoboxMembershipClaimKind(binding) == Kind.GROUP_LIST
                                            ? "Group-side list" : "not set"), List.of(), element.advancedSummary()))
                    .toList();
        }
        /** The row is retained by acquisition and reviewed in Find data; opted in, Build
         *  adds its exact links, and for a named owner replaces that owner's list. */
        @Override public SourceEffect effect(SourceBinding binding) {
            String key = infoboxRowLinks(binding);
            if (prefersInfoboxStatementMap(binding)) {
                return SourceEffect.of("English Wikipedia infobox row " + key + " preferred over Wikidata statements",
                        List.of(SourceEffect.Stage.BUILD, SourceEffect.Stage.ENRICH),
                        SourceEffect.change(SourceEffect.Kind.RETAIN), SourceEffect.change(SourceEffect.Kind.REPLACE));
            }
            if (addsPublishedInfoboxLinks(binding)) {
                var add = SourceEffect.change(SourceEffect.Kind.ADD);
                return new SourceEffect("Retained English Wikipedia infobox row " + key,
                        List.of(SourceEffect.during(SourceEffect.Stage.GENERATE, add),
                                SourceEffect.during(SourceEffect.Stage.ENRICH, add),
                                SourceEffect.during(SourceEffect.Stage.FIND_DATA,
                                        SourceEffect.change(SourceEffect.Kind.PROPOSE))));
            }
            if (fillsMissingInfoboxStatement(binding)) {
                return SourceEffect.of("English Wikipedia infobox row " + key + " when the relationship list is empty",
                        List.of(SourceEffect.Stage.BUILD), SourceEffect.change(SourceEffect.Kind.RETAIN),
                        SourceEffect.change(SourceEffect.Kind.ADMIT), SourceEffect.change(SourceEffect.Kind.FILL));
            }
            String owner = authoritativeInfoboxOwnerQid(binding);
            String scope = infoboxOwnerScope(binding);
            var retain = scope.isEmpty() ? SourceEffect.change(SourceEffect.Kind.RETAIN)
                    : SourceEffect.change(SourceEffect.Kind.RETAIN, scope);
            var activities = new ArrayList<>(List.of(
                    SourceEffect.during(SourceEffect.Stage.GENERATE, retain),
                    SourceEffect.during(SourceEffect.Stage.ENRICH, retain),
                    SourceEffect.during(SourceEffect.Stage.FIND_DATA,
                            SourceEffect.change(SourceEffect.Kind.PROPOSE))));
            if (applyInfoboxLinksDuringBuild(binding)) {
                var changes = new ArrayList<>(List.of(retain));
                if (scope.isEmpty()) changes.add(SourceEffect.change(SourceEffect.Kind.ADD));
                if (!owner.isEmpty()) changes.add(SourceEffect.change(SourceEffect.Kind.REPLACE, owner));
                activities.add(new SourceEffect.Activity(SourceEffect.Stage.BUILD, changes));
            }
            return new SourceEffect("English Wikipedia infobox row "
                    + (key == null ? "(not configured)" : key)
                    + membershipClaimDescription(binding), activities);
        }
        @Override public String id() { return INFOBOX_ROW_LINKS; }
        @Override public String displayName() { return "Rendered infobox row links"; }
        @Override public String summary(SourceBinding binding) {
            String key = infoboxRowLinks(binding);
            if (addsPublishedInfoboxLinks(binding)) {
                return "Add missing published links from retained " + key + " on this class";
            }
            if (fillsMissingInfoboxStatement(binding)) {
                return "Fill missing relationship from " + key + " during Build";
            }
            if (prefersInfoboxStatementMap(binding)) {
                return "Prefer " + key + " with Wikidata fallback";
            }
            String owner = authoritativeInfoboxOwnerQid(binding);
            return "Infobox row links" + (key == null ? " — incomplete" : " — " + key)
                    + membershipClaimDescription(binding)
                    + (!applyInfoboxLinksDuringBuild(binding) ? ""
                            : owner.isEmpty() ? " — add during Build"
                            : " — replace for " + owner + " during Build"
                                    + (infoboxOwnerScope(binding).isEmpty() ? "; add for other owners" : ""));
        }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(new ParameterDescriptor("property", "Rendered infobox row",
                    ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                    "The rendered infobox row whose retained article links are read."),
                    new ParameterDescriptor(MEMBERSHIP_CLAIM_KIND, "Membership claim",
                            ParameterDescriptor.Kind.CHOICE, false, "", List.of(Kind.GROUP_LIST.name()),
                            "Declare this row as a group-side list for corroborated membership. "
                                    + "Leave unset for an ordinary evidence recipe."),
                    new ParameterDescriptor(APPLY_INFOBOX_LINKS_DURING_BUILD,
                            "Add exact links during Build", ParameterDescriptor.Kind.BOOLEAN,
                            false, "false", List.of(),
                            "Add links to uniquely resolved, already-loaded compatible "
                                    + "instances. Keep current values unless an owner is named below."),
                    new ParameterDescriptor(ADD_PUBLISHED_INFOBOX_LINKS,
                            "Add missing links to published cards from retained rows",
                            ParameterDescriptor.Kind.BOOLEAN, false, "false", List.of(),
                            "During Generate or Enrich, read the retained row on direct instances of this class. "
                                    + "Add links only to the field's published population."),
                    new ParameterDescriptor(FILL_MISSING_INFOBOX_STATEMENT,
                            "Fill a missing relationship during Build", ParameterDescriptor.Kind.BOOLEAN,
                            false, "false", List.of(),
                            "When the relationship list is empty, load the one linked item if needed "
                                    + "and create the same relationship used by the reciprocal fields."),
                    new ParameterDescriptor(AUTHORITATIVE_INFOBOX_OWNER_QID,
                            "Replace from row for owner QID", ParameterDescriptor.Kind.TEXT,
                            false, "", List.of(),
                            "For this owner only, the row's resolved links replace the list. "
                                    + "Stop Build if the row cannot be resolved completely."),
                    new ParameterDescriptor(PREFER_INFOBOX_STATEMENT_MAP,
                            "Prefer infobox with Wikidata fallback", ParameterDescriptor.Kind.BOOLEAN,
                            false, "false", List.of(),
                            "A resolved row supplies the relationship list. Keep the Wikidata list if the row is absent or unresolved."),
                    new ParameterDescriptor(INFOBOX_OWNERS_FOR_REVIEW, "Owner QIDs to leave for review",
                            ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                            "Space-separated owner QIDs. Enrich keeps their saved relationships."),
                    new ParameterDescriptor(INFOBOX_STATEMENT_QUALIFIER_FIELD,
                            "Qualifier field on the relationship", ParameterDescriptor.Kind.TEXT,
                            false, "", List.of(), "Set this qualifier on each relationship created from the row."),
                    new ParameterDescriptor(INFOBOX_STATEMENT_QUALIFIER_VALUE,
                            "Default qualifier value", ParameterDescriptor.Kind.TEXT,
                            false, "", List.of(), "Wikidata item used for links without a configured heading."),
                    new ParameterDescriptor(INFOBOX_STATEMENT_QUALIFIER_HEADINGS,
                            "Qualifier values by heading", ParameterDescriptor.Kind.TEXT,
                            false, "", List.of(), "Exact headings and Wikidata items, written as heading=QID pairs separated by semicolons."),
                    new ParameterDescriptor(INFOBOX_ONLY_NAMED_OWNER, "Read only the named owner",
                            ParameterDescriptor.Kind.BOOLEAN, false, "false", List.of(),
                            "Use this recipe only for the owner whose list it replaces."),
                    new ParameterDescriptor(INFOBOX_EXCLUDED_TITLES, "Ignore links to these articles during Build",
                            ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                            "Article titles separated by semicolons. Use for links that explain the row, such as a standard."));
        }
        @Override public SourceValueSchema outputSchema() {
            return SourceValueSchema.collection(
                    SourceValueKind.ENTITY_REFERENCE, domain.datasource.EntityRef.WIKIDATA);
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            String parameter = infoboxRowLinks(binding);
            if (parameter == null) return new PreparedSourceOperation(
                    FAMILY_INFOBOX_FIELD, "Wikipedia infobox evidence",
                    PreparedSourceOperation.Execution.RETAIN,
                    "Incomplete rendered-infobox link recipe at "
                            + binding.target().className() + "."
                            + binding.target().fieldPath(),
                    java.util.Map.of(), null);
            return new PreparedSourceOperation(FAMILY_INFOBOX_FIELD,
                    "Wikipedia infobox evidence",
                    fillsMissingInfoboxStatement(binding) ? PreparedSourceOperation.Execution.RETAIN
                            : PreparedSourceOperation.Execution.ACQUIRE,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " — " + summary(binding),
                    java.util.Map.of(
                            "input", infoboxOwnerScope(binding).isEmpty()
                                    ? "Versioned rendered infobox row on each reachable entity"
                                    : "Versioned rendered infobox row on " + infoboxOwnerScope(binding),
                            "operation", addsPublishedInfoboxLinks(binding) || prefersInfoboxStatementMap(binding)
                                    ? "Resolve retained article titles to Wikidata IDs"
                                    : "Retain its linked Wikipedia article targets",
                            "output", applyInfoboxLinksDuringBuild(binding) || addsPublishedInfoboxLinks(binding)
                                    ? summary(binding)
                                    : "Propose loaded target-class instances for review"),
                    new InfoboxValueSpec(parameter, false), articleCorrespondence());
        }
    }

    private record ArticleSentenceLinks() implements DatasourceOperation {
        /** Build only: reads and keeps the owner's article, adds that sentence's links. */
        @Override public SourceEffect effect(SourceBinding binding) {
            var spec = articleSentenceLinks(binding);
            String owner = spec == null ? "" : spec.ownerQid();
            return withStructuredRetention(binding, SourceEffect.of("English Wikipedia article sentence"
                            + (spec == null || !spec.configured() ? " (not configured)" : ": " + spec.description()),
                    List.of(SourceEffect.Stage.BUILD),
                    SourceEffect.change(SourceEffect.Kind.RETAIN, owner),
                    SourceEffect.change(SourceEffect.Kind.ADD, owner)));
        }
        @Override public String id() { return ARTICLE_SENTENCE_LINKS; }
        @Override public String displayName() { return "Article sentence links during Build"; }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public String summary(SourceBinding binding) {
            var spec = articleSentenceLinks(binding);
            return displayName() + " — " + (spec == null || !spec.configured() ? "incomplete"
                    : spec.ownerQid() + " — " + spec.description());
        }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(
                    ParameterDescriptor.reference(SENTENCE_OWNER_QID, "Owner QID", true, "",
                            "Only this loaded owner is checked.",
                            new domain.datasource.api.SourceReferenceSchema("wikidata",
                                    domain.datasource.api.SourceReferenceSchema.Kind.ENTITY, false)),
                    new ParameterDescriptor(TABLE_SECTION, "Section path",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "Exact section path, separated by >."),
                    new ParameterDescriptor(SENTENCE_PREFIX, "Sentence starts with",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "The opening words of one sentence that explicitly lists the members."));
        }
        @Override public SourceValueSchema outputSchema() {
            return SourceValueSchema.collection(
                    SourceValueKind.ENTITY_REFERENCE, domain.datasource.EntityRef.WIKIDATA);
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            // Build reads the owner's structured article when none is retained, so the
            // plan must say it acquires; RETAIN would tell the reader nothing is fetched.
            return new PreparedSourceOperation(ARTICLE_SENTENCE_LINKS, displayName(),
                    PreparedSourceOperation.Execution.ACQUIRE,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " — " + summary(binding),
                    java.util.Map.of("input", "The configured owner's structured Wikipedia article",
                            "operation", "Select links from one explicit sentence in the named section",
                            "output", "Add only already-loaded compatible targets; review ambiguity"),
                    articleSentenceLinks(binding), articleCorrespondence());
        }
    }

    public record ArticleSentenceLinkSpec(String ownerQid, String sectionPath, String prefix) {
        public boolean configured() {
            return wikidata.WikidataIds.isQid(ownerQid) && !sectionPath.isBlank() && !prefix.isBlank();
        }
        public String description() { return sectionPath + " — sentence starting “" + prefix + "”"; }
    }

    /** A structured table column is authored source structure, but its links still
     * nominate references for review; they never admit or mutate model instances. */
    private record ArticleTableColumnLinks() implements DatasourceOperation {
        @Override public SourceEffect effect(SourceBinding binding) {
            return withStructuredRetention(binding, reviewProposals(reads(binding)));
        }

        @Override public String id() { return ARTICLE_TABLE_COLUMN_LINKS; }
        @Override public String displayName() { return "Article table-column links"; }
        @Override public String summary(SourceBinding binding) {
            ArticleTableColumnLinkSpec spec = articleTableColumnLinks(binding);
            return "Table-column links" + (spec == null ? " — incomplete"
                    : " — " + spec.description());
        }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(
                    new ParameterDescriptor(TABLE_SECTION, "Section path",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "Exact heading path shown by Wikipedia Discovery, separated by >."),
                    new ParameterDescriptor(TABLE_NAME, "Table caption or name",
                            ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                            "Optional exact table caption/name; blank uses every matching table in the section."),
                    new ParameterDescriptor(TABLE_COLUMN, "Column header",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "Exact header of the column whose retained links are reviewed."));
        }
        @Override public SourceValueSchema outputSchema() {
            return SourceValueSchema.collection(
                    SourceValueKind.ENTITY_REFERENCE, domain.datasource.EntityRef.WIKIDATA);
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            ArticleTableColumnLinkSpec spec = new ArticleTableColumnLinkSpec(
                    binding.recipe().parameter(TABLE_SECTION),
                    binding.recipe().parameter(TABLE_NAME),
                    binding.recipe().parameter(TABLE_COLUMN));
            return new PreparedSourceOperation(FAMILY_ARTICLE_TABLE_COLUMN_LINKS,
                    "Wikipedia article table-column links",
                    PreparedSourceOperation.Execution.RETAIN,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " — review typed links from " + spec.description(),
                    java.util.Map.of(
                            "input", "One retained versioned structured Wikipedia article per selected member",
                            "operation", "Select the configured section, table and column without reparsing flattened text",
                            "output", "Propose links that resolve to loaded instances of the field's target class"),
                    spec, articleCorrespondence());
        }
    }

    public record ArticleTableColumnLinkSpec(
            String sectionPath, String table, String column) {
        public ArticleTableColumnLinkSpec {
            sectionPath = sectionPath == null ? "" : sectionPath.trim();
            table = table == null ? "" : table.trim();
            column = column == null ? "" : column.trim();
        }
        public boolean configured() {
            return !sectionPath.isBlank() && !column.isBlank();
        }
        public String description() {
            return "section ‘" + sectionPath + "’"
                    + (table.isBlank() ? "" : ", table ‘" + table + "’")
                    + ", column ‘" + column + "’";
        }
    }

    /** One explicitly selected table row becomes one reviewable typed instance. */
    private record ArticleTableRowInstances() implements DatasourceOperation {
        /** Each row or entry is a review card; an instance exists only once accepted. */
        @Override public SourceEffect effect(SourceBinding binding) {
            var spec = tableRowInstanceSpec(binding.recipe());
            return withStructuredRetention(binding, SourceEffect.of("English Wikipedia table: " + spec.description(),
                    List.of(SourceEffect.Stage.FIND_DATA),
                    SourceEffect.change(SourceEffect.Kind.CREATE_ON_ACCEPT, spec.ownerQid())));
        }
        @Override public String id() { return ARTICLE_TABLE_ROW_INSTANCES; }
        @Override public String displayName() { return "Article table-row instances"; }
        @Override public String summary(SourceBinding binding) {
            ArticleTableRowInstanceSpec spec = articleTableRowInstances(binding);
            return "Table rows" + (spec == null ? " — incomplete"
                    : " — " + spec.description());
        }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(
                    new ParameterDescriptor(TABLE_SECTION, "Section path",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "Exact heading path shown by Wikipedia Discovery, separated by >."),
                    new ParameterDescriptor(TABLE_NAME, "Table caption or name",
                            ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                            "Optional exact table caption/name."),
                    new ParameterDescriptor(TABLE_COLUMN, "Display column",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "Exact header whose cell labels each proposed row instance."),
                    ParameterDescriptor.reference(TABLE_ROW_OWNER_QID, "Owner QID", false, "",
                            "Optionally restrict this recipe to one loaded owner.",
                            new SourceReferenceSchema("wikidata", SourceReferenceSchema.Kind.ENTITY, false)),
                    new ParameterDescriptor(TABLE_ROW_CONTEXT_COLUMN, "Paired context column",
                            ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                            "Read repeated display/context columns in pairs, split lettered entries, "
                                    + "and retain the context on each proposed entry."),
                    new ParameterDescriptor(TABLE_ROW_TARGET_CLASS, "Concrete row class",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "The field target class or one of its subclasses."),
                    new ParameterDescriptor(TABLE_ROW_DETAILS_FIELD, "Row details field",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "Text-list field receiving every non-empty column as Header: value."),
                    new ParameterDescriptor(TABLE_ROW_SOURCE_FIELD, "Source instance field",
                            ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                            "Optional reference-list field receiving the instance whose article owns the row."),
                    new ParameterDescriptor(TABLE_ROW_REFERENCES_FIELD,
                            "Resolved references field", ParameterDescriptor.Kind.TEXT,
                            false, "", List.of(),
                            "Optional reference-list field receiving loaded instances linked from the display cell."));
        }
        @Override public SourceValueSchema outputSchema() {
            return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, "model");
        }
        @Override public List<domain.datasource.api.ConfigurationElement>
                configurationElements(SourceBinding binding) {
            ArticleTableRowInstanceSpec spec = articleTableRowInstances(binding);
            if (spec == null) return DatasourceOperation.super.configurationElements(binding);
            List<domain.datasource.api.ConfigurationElement> location = new ArrayList<>();
            location.add(new domain.datasource.api.ConfigurationElement(
                    TABLE_SECTION, "Section: " + spec.sectionPath()));
            if (!spec.table().isBlank()) {
                location.add(new domain.datasource.api.ConfigurationElement(
                        TABLE_NAME, "Table: " + spec.table()));
            }
            location.add(new domain.datasource.api.ConfigurationElement(
                    TABLE_COLUMN, "Display column: " + spec.displayColumn()));
            if (!spec.ownerQid().isEmpty()) location.add(new domain.datasource.api.ConfigurationElement(
                    TABLE_ROW_OWNER_QID, "Owner QID: " + spec.ownerQid()));
            if (spec.pairedEntries()) location.add(new domain.datasource.api.ConfigurationElement(
                    TABLE_ROW_CONTEXT_COLUMN, "Paired context column: " + spec.contextColumn()));
            List<domain.datasource.api.ConfigurationElement> mapping = new ArrayList<>();
            mapping.add(new domain.datasource.api.ConfigurationElement(
                    TABLE_ROW_TARGET_CLASS, "Row class: " + spec.targetClass()));
            mapping.add(new domain.datasource.api.ConfigurationElement(
                    TABLE_ROW_DETAILS_FIELD, "Row details: " + spec.detailsField()));
            if (!spec.sourceField().isBlank()) {
                mapping.add(new domain.datasource.api.ConfigurationElement(
                        TABLE_ROW_SOURCE_FIELD, "Source instance: " + spec.sourceField()));
            }
            if (!spec.referencesField().isBlank()) {
                mapping.add(new domain.datasource.api.ConfigurationElement(
                        TABLE_ROW_REFERENCES_FIELD,
                        "Resolved links: " + spec.referencesField()));
            }
            return List.of(
                    new domain.datasource.api.ConfigurationElement(
                            "location", "Article table", location),
                    new domain.datasource.api.ConfigurationElement(
                            "mapping", "Field mapping", mapping));
        }
        @Override public List<ModelConfigurationReference> configurationReferences(
                SourceBinding binding) {
            ArticleTableRowInstanceSpec spec = tableRowInstanceSpec(binding.recipe());
            if (spec.targetClass().isBlank()) return List.of();
            List<ModelConfigurationReference> references = new ArrayList<>();
            references.add(ModelConfigurationReference.classParameterReference(
                    spec.targetClass(), "concrete row class",
                    TABLE_ROW_TARGET_CLASS, true));
            if (!spec.detailsField().isBlank()) {
                references.add(ModelConfigurationReference.fieldParameterReference(
                        spec.targetClass(), spec.detailsField(), "row details field",
                        TABLE_ROW_TARGET_CLASS, TABLE_ROW_DETAILS_FIELD, true));
            }
            if (!spec.sourceField().isBlank()) {
                references.add(ModelConfigurationReference.fieldParameterReference(
                        spec.targetClass(), spec.sourceField(), "source instance field",
                        TABLE_ROW_TARGET_CLASS, TABLE_ROW_SOURCE_FIELD, true));
            }
            if (!spec.referencesField().isBlank()) {
                references.add(ModelConfigurationReference.fieldParameterReference(
                        spec.targetClass(), spec.referencesField(),
                        "resolved references field", TABLE_ROW_TARGET_CLASS,
                        TABLE_ROW_REFERENCES_FIELD, false));
            }
            return List.copyOf(references);
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            ArticleTableRowInstanceSpec spec = tableRowInstanceSpec(binding.recipe());
            return new PreparedSourceOperation(FAMILY_ARTICLE_TABLE_ROW_INSTANCES,
                    "Wikipedia article table-row instances",
                    PreparedSourceOperation.Execution.RETAIN,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " — review one " + spec.targetClass()
                            + (spec.pairedEntries() ? " per entry from " : " per row from ")
                            + spec.description(),
                    java.util.Map.of(
                            "input", "One retained versioned structured Wikipedia article per selected member",
                            "operation", "Select configured data rows without reparsing flattened text",
                            "output", "Create " + spec.targetClass() + " instances, fill "
                                    + spec.detailsField()
                                    + (spec.sourceField().isBlank() ? "" : " and " + spec.sourceField())
                                    + (spec.referencesField().isBlank() ? ""
                                    : ", and resolve display-cell links into "
                                            + spec.referencesField())),
                    spec, articleCorrespondence());
        }
    }

    public record ArticleTableRowInstanceSpec(
            String sectionPath,
            String table,
            String displayColumn,
            String targetClass,
            String detailsField,
            String sourceField,
            String referencesField,
            String ownerQid,
            String contextColumn) {
        public ArticleTableRowInstanceSpec(String sectionPath, String table, String displayColumn,
                String targetClass, String detailsField, String sourceField, String referencesField) {
            this(sectionPath, table, displayColumn, targetClass, detailsField, sourceField,
                    referencesField, "", "");
        }
        public ArticleTableRowInstanceSpec {
            sectionPath = clean(sectionPath);
            table = clean(table);
            displayColumn = clean(displayColumn);
            targetClass = clean(targetClass);
            detailsField = clean(detailsField);
            sourceField = clean(sourceField);
            referencesField = clean(referencesField);
            ownerQid = clean(ownerQid);
            contextColumn = clean(contextColumn);
        }
        public boolean pairedEntries() { return !contextColumn.isEmpty(); }
        public boolean appliesTo(String qid) { return ownerQid.isEmpty() || ownerQid.equals(qid); }
        public boolean configured() {
            return !sectionPath.isBlank() && !displayColumn.isBlank()
                    && !targetClass.isBlank() && !detailsField.isBlank()
                    && (ownerQid.isEmpty() || wikidata.WikidataIds.isQid(ownerQid))
                    && (!pairedEntries() || !displayColumn.equalsIgnoreCase(contextColumn));
        }
        public String description() {
            return "section ‘" + sectionPath + "’"
                    + (table.isBlank() ? "" : ", table ‘" + table + "’")
                    + ", display column ‘" + displayColumn + "’"
                    + (pairedEntries() ? " paired with ‘" + contextColumn + "’" : "")
                    + (ownerQid.isEmpty() ? "" : ", owner " + ownerQid);
        }
    }

    /** One infobox acquisition declaration: the key and whether its text fills a field. */
    public record InfoboxValueSpec(String key, boolean fillField) {
        public InfoboxValueSpec {
            key = key == null ? "" : key.trim();
        }
    }

    public record InfoboxImageSpec(List<String> parameters) {
        public InfoboxImageSpec { parameters = List.copyOf(parameters); }
    }

    private record ArticleIntroduction() implements DatasourceOperation {
        @Override public ContributionMethod contributionMethod() { return ARTICLE_VALUES; }
        @Override public String contributionInput(SourceBinding binding) {
            return articleTextProjection(binding).displayName();
        }
        @Override public String id() { return ARTICLE_INTRODUCTION; }
        @Override public String displayName() { return ARTICLE_INTRODUCTION_LABEL; }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(new ParameterDescriptor(ARTICLE_TEXT_PROJECTION,
                    "Part of the introduction", ParameterDescriptor.Kind.CHOICE, false,
                    ArticleTextProjection.INTRODUCTION.name(),
                    java.util.Arrays.stream(ArticleTextProjection.values())
                            .map(Enum::name).toList(),
                    "Use the complete introduction, its first paragraph, or its first "
                            + "sentence. The target field assigns the semantic meaning."));
        }
        @Override public SourceValueSchema outputSchema() {
            return new SourceValueSchema(SourceValueKind.MODEL_VALUE, false, "");
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            ArticleTextProjection projection = articleTextProjection(binding);
            return new PreparedSourceOperation(FAMILY_ARTICLE_INTRODUCTION_FIELD,
                    "Wikipedia — " + displayName(),
                    PreparedSourceOperation.Execution.ACQUIRE,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " — English Wikipedia " + projection.displayName(),
                    java.util.Map.of(
                            "input", "Wikipedia article linked from the entity ID",
                            "operation", "Read the " + projection.displayName(),
                            "output", "Fill the configured text field"),
                    projection, articleCorrespondence());
        }
    }

    private record ArticleSectionText() implements DatasourceOperation {
        @Override public String id() { return ARTICLE_SECTION_TEXT; }
        @Override public String displayName() { return ARTICLE_SECTION_TEXT_LABEL; }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public ContributionMethod contributionMethod() { return ARTICLE_VALUES; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(new ParameterDescriptor(ARTICLE_SECTION_PATHS, "Section paths",
                    ParameterDescriptor.Kind.SECTION_PATHS, true, "", List.of(),
                    "Reads the first listed section that has text in each article."));
        }
        @Override public SourceValueSchema outputSchema() {
            return new SourceValueSchema(SourceValueKind.LONG_TEXT, false, "");
        }
        @Override public SourceEffect effect(SourceBinding binding) {
            return SourceEffect.of(reads(binding),
                    List.of(SourceEffect.Stage.GENERATE, SourceEffect.Stage.ENRICH),
                    SourceEffect.change(SourceEffect.Kind.FILL));
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            var spec = ArticleSectionSpec.parse(binding.recipe().parameter(ARTICLE_SECTION_PATHS));
            if (spec.paths().isEmpty()) {
                throw new IllegalArgumentException("Enter at least one Wikipedia section path.");
            }
            return new PreparedSourceOperation(FAMILY_ARTICLE_SECTION_FIELD, displayName(),
                    PreparedSourceOperation.Execution.ACQUIRE, reads(binding), Map.of(
                            "input", "The linked English Wikipedia article",
                            "operation", "Read the first matching section: " + String.join(" | ", spec.paths()),
                            "output", "Fill the text field with the section's own prose"),
                    spec, articleCorrespondence());
        }
    }

    public record ArticleSectionSpec(List<String> paths) {
        public ArticleSectionSpec { paths = List.copyOf(paths); }

        public static ArticleSectionSpec parse(String value) {
            return new ArticleSectionSpec(Arrays.stream(value.split("\\|"))
                    .map(String::strip).filter(path -> !path.isEmpty()).distinct().toList());
        }

        public String encode() { return String.join("|", paths); }

        public static List<TextPassages.Passage> passages(WikipediaArticle article) {
            return TextPassages.divide(article, TextPassages.Division.SECTIONS);
        }

        public java.util.Optional<TextPassages.Passage> select(WikipediaArticle article) {
            var passages = passages(article);
            return paths.stream().flatMap(path -> passages.stream()
                    .filter(passage -> passage.label().equalsIgnoreCase(path))).findFirst();
        }
    }

    public enum ArticleTextProjection {
        INTRODUCTION("complete article introduction") {
            @Override public String project(domain.datasource.evidence.ArticleIntroduction value) {
                return value == null ? "" : value.text();
            }
        },
        LEAD_PARAGRAPH("lead paragraph") {
            @Override public String project(domain.datasource.evidence.ArticleIntroduction value) {
                return value == null ? "" : value.leadParagraph();
            }
        },
        LEAD_SENTENCE("lead sentence") {
            @Override public String project(domain.datasource.evidence.ArticleIntroduction value) {
                return value == null ? "" : value.leadSentence();
            }
        };

        private final String displayName;

        ArticleTextProjection(String displayName) { this.displayName = displayName; }
        public String displayName() { return displayName; }
        public abstract String project(domain.datasource.evidence.ArticleIntroduction value);
    }

    /**
     * A curation recipe, not an automatic value acquisition. The retained introduction
     * is interpreted against instances already admitted to the field's target class;
     * matches are review candidates and therefore remain RETAIN work in generation.
     */
    private record ArticleIntroductionMentions() implements DatasourceOperation {
        @Override public SourceEffect effect(SourceBinding binding) {
            return reviewProposals(reads(binding));
        }
        @Override public String id() { return ARTICLE_INTRODUCTION_MENTIONS; }
        @Override public String displayName() { return "Article introduction mentions"; }
        @Override public String summary(SourceBinding binding) {
            String phrase = introductionLinkAfter(binding);
            return phrase.isEmpty() ? "Introduction mentions"
                    : "Introduction links immediately after “" + phrase + "”";
        }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(new ParameterDescriptor(INTRODUCTION_LINK_AFTER, "Link after phrase",
                    ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                    "Optional. Only propose article links immediately after these words."));
        }
        @Override public SourceValueSchema outputSchema() {
            return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, "wikidata");
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            String phrase = introductionLinkAfter(binding);
            return new PreparedSourceOperation(FAMILY_ARTICLE_INTRODUCTION_MENTIONS,
                    "Wikipedia article introduction mentions",
                    PreparedSourceOperation.Execution.RETAIN,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " — " + summary(binding) + " for review",
                    java.util.Map.of(
                            "input", (phrase.isEmpty() ? "Retained versioned article introduction"
                                    : "Versioned introduction links, read on request")
                                    + " and loaded instances of the field's target class",
                            "operation", phrase.isEmpty() ? "Find exact display-label mentions"
                                    : "Find introduction links immediately after “" + phrase + "”",
                            "output", "Propose matching references for explicit review"),
                    new ArticleIntroductionMentionSpec(phrase),
                    articleCorrespondence());
        }
    }

    /** A blank phrase selects the ordinary mention review. */
    public record ArticleIntroductionMentionSpec(String linkAfter) { }

    /** Explicit curation over one bounded full article. It retains prose as prose: no
     * entity or event is inferred merely because the article names it. */
    private record ArticlePassages() implements DatasourceOperation {
        @Override public SourceEffect effect(SourceBinding binding) {
            return withStructuredRetention(binding, reviewProposals(reads(binding)));
        }

        @Override public String id() { return ARTICLE_PASSAGES; }
        @Override public String displayName() { return "Bounded article passages"; }
        @Override public String summary(SourceBinding binding) {
            return "Article " + articlePassageSpec(binding).description();
        }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            List<String> choices = new ArrayList<>();
            choices.add("ALL");
            java.util.Arrays.stream(
                            domain.datasource.evidence.WikipediaArticle.Block.Kind.values())
                    .map(Enum::name).forEach(choices::add);
            return List.of(new ParameterDescriptor(PASSAGE_BLOCK_KIND,
                    "Article block kind", ParameterDescriptor.Kind.CHOICE, false,
                    "ALL", choices,
                    "Keep every bounded content passage, or only one structural kind "
                            + "such as CAPTION."));
        }
        @Override public SourceValueSchema outputSchema() {
            return new SourceValueSchema(SourceValueKind.MODEL_VALUE, false, "");
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            ArticlePassageSpec spec = articlePassageSpec(binding);
            return new PreparedSourceOperation(FAMILY_ARTICLE_PASSAGES,
                    "Wikipedia article passages",
                    PreparedSourceOperation.Execution.RETAIN,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " — review bounded text from the full article",
                    java.util.Map.of(
                            "input", "One versioned full Wikipedia article per selected member",
                            "operation", "Keep at most " + MAX_ARTICLE_PASSAGES + " "
                                    + spec.description() + " and "
                                    + MAX_ARTICLE_PASSAGE_CHARACTERS + " characters",
                            "output", "Propose section-labelled text for explicit review"),
                    spec,
                    articleCorrespondence());
        }
    }

    public record ArticlePassageSpec(
            domain.datasource.evidence.WikipediaArticle.Block.Kind blockKind) {
        public boolean filtered() { return blockKind != null; }
        public String description() {
            return filtered() ? blockKind.name().toLowerCase(java.util.Locale.ROOT) + " blocks"
                    : "content passages";
        }
    }

    /**
     * The field receives references to reviewed instances of its declared target class.
     * The target class says where passage text and the source instance are stored; no
     * class or field name is inferred by the provider.
     */
    private record ArticlePassageInstances() implements DatasourceOperation {
        @Override public SourceEffect effect(SourceBinding binding) {
            return withStructuredRetention(binding, SourceEffect.of(summary(binding), List.of(SourceEffect.Stage.FIND_DATA),
                    SourceEffect.change(SourceEffect.Kind.CREATE_ON_ACCEPT)));
        }
        @Override public String id() { return ARTICLE_PASSAGE_INSTANCES; }
        @Override public String displayName() { return "Article passage instances"; }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(
                    new ParameterDescriptor(PASSAGE_TEXT_FIELD, "Passage text field",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "Text field on the proposed target-class instance"),
                    new ParameterDescriptor(PASSAGE_SOURCE_FIELD, "Source instance field",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "Reference field on the proposed instance that receives the source"));
        }
        @Override public SourceValueSchema outputSchema() {
            return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, "model");
        }
        @Override public List<ModelConfigurationReference> configurationReferences(
                SourceBinding binding) {
            ArticlePassageInstanceSpec spec = new ArticlePassageInstanceSpec(
                    binding.recipe().parameter(PASSAGE_TEXT_FIELD),
                    binding.recipe().parameter(PASSAGE_SOURCE_FIELD));
            List<ModelConfigurationReference> references = new ArrayList<>();
            if (!spec.textField().isBlank()) {
                references.add(ModelConfigurationReference.bindingTargetField(
                        spec.textField(), "passage text field", true));
            }
            if (!spec.sourceField().isBlank()) {
                references.add(ModelConfigurationReference.bindingTargetField(
                        spec.sourceField(), "source instance field", true));
            }
            return List.copyOf(references);
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            ArticlePassageInstanceSpec spec = new ArticlePassageInstanceSpec(
                    binding.recipe().parameter(PASSAGE_TEXT_FIELD),
                    binding.recipe().parameter(PASSAGE_SOURCE_FIELD));
            return new PreparedSourceOperation(FAMILY_ARTICLE_PASSAGE_INSTANCES,
                    "Wikipedia article passage instances",
                    PreparedSourceOperation.Execution.RETAIN,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " — review one target-class instance per bounded passage",
                    java.util.Map.of(
                            "input", "One versioned full Wikipedia article per selected member",
                            "operation", "Propose one instance per bounded content passage",
                            "output", "Fill " + spec.textField() + " with the passage and "
                                    + spec.sourceField() + " with the selected source instance"),
                    spec, articleCorrespondence());
        }
    }

    public record ArticlePassageInstanceSpec(String textField, String sourceField) {
        public ArticlePassageInstanceSpec {
            textField = textField == null ? "" : textField.trim();
            sourceField = sourceField == null ? "" : sourceField.trim();
        }
        public boolean configured() {
            return !textField.isBlank() && !sourceField.isBlank();
        }
    }

    private static List<SourceInputRequirement> articleCorrespondence() {
        return List.of(new SourceInputRequirement(domain.datasource.EntityRef.WIKIDATA,
                SourceInputRequirement.Kind.ARTICLE_CORRESPONDENCE));
    }

    /**
     * The infobox value this binding makes a field take, or null if it makes it
     * take none.
     *
     * <p>ONE predicate, because three things ask the same question: the plan message
     * counts these bindings, the phase explanation describes them before the run, and
     * acquisition performs them. Derived separately, a run can disagree with its own
     * description — and the description is what the reader trusts, because it arrives
     * first.
     */
    public static String infoboxParameter(SourceBinding binding) {
        if (binding == null || binding.target() == null) return null;
        if (binding.target().scope() != BindingScope.FIELD_VALUE) return null;
        SourceBindingSlot slot = binding.target().slot();
        if (slot != SourceBindingSlot.PRIMARY_FIELD_VALUE
                && slot != SourceBindingSlot.FALLBACK_FIELD_VALUE) return null;
        SourceRecipe recipe = binding.recipe();
        if (recipe == null || !ID.equals(recipe.providerId())
                || !INFOBOX_PARAMETER.equals(recipe.operationId())) return null;
        String parameter = recipe.parameter("property");
        return parameter == null || parameter.isBlank() ? null : parameter;
    }

    /** The rendered-row key whose retained links this candidate-evidence binding reads. */
    public static String infoboxRowLinks(SourceBinding binding) {
        if (!infoboxRowLinkOperation(binding)) return null;
        String parameter = binding.recipe().parameter("property");
        InfoboxParameters.Key key = InfoboxParameters.Key.parse(parameter);
        return key != null && key.rendered() ? parameter : null;
    }

    /** Whether this is the operation, including an incomplete recipe an editor must show. */
    public static boolean infoboxRowLinkOperation(SourceBinding binding) {
        if (binding == null || binding.target() == null
                || binding.target().scope() != BindingScope.FIELD_VALUE
                || binding.target().slot() != SourceBindingSlot.CANDIDATE_EVIDENCE) {
            return false;
        }
        SourceRecipe recipe = binding.recipe();
        return recipe != null && ID.equals(recipe.providerId())
                && INFOBOX_ROW_LINKS.equals(recipe.operationId());
    }

    public static boolean applyInfoboxLinksDuringBuild(SourceBinding binding) {
        return infoboxRowLinkOperation(binding)
                && (fillsMissingInfoboxStatement(binding)
                    || prefersInfoboxStatementMap(binding)
                    || Boolean.parseBoolean(binding.recipe().parameter(APPLY_INFOBOX_LINKS_DURING_BUILD)));
    }

    public static boolean addsPublishedInfoboxLinks(SourceBinding binding) {
        return infoboxRowLinkOperation(binding)
                && Boolean.parseBoolean(binding.recipe().parameter(ADD_PUBLISHED_INFOBOX_LINKS));
    }

    public static boolean fillsMissingInfoboxStatement(SourceBinding binding) {
        return infoboxRowLinkOperation(binding)
                && Boolean.parseBoolean(binding.recipe().parameter(FILL_MISSING_INFOBOX_STATEMENT));
    }

    public static Kind infoboxMembershipClaimKind(SourceBinding binding) {
        return infoboxRowLinkOperation(binding) && Kind.GROUP_LIST.name().equals(
                binding.recipe().parameter(MEMBERSHIP_CLAIM_KIND)) ? Kind.GROUP_LIST : null;
    }

    private static String membershipClaimDescription(SourceBinding binding) {
        return infoboxMembershipClaimKind(binding) == Kind.GROUP_LIST ? " — group-side membership list" : "";
    }

    private static SourceEffect reviewProposals(String reads) {
        return SourceEffect.of(reads, List.of(SourceEffect.Stage.FIND_DATA),
                SourceEffect.change(SourceEffect.Kind.PROPOSE));
    }

    private static SourceEffect withStructuredRetention(SourceBinding binding, SourceEffect effect) {
        return structuredArticleScope(binding).map(owner -> {
            var activities = new ArrayList<SourceEffect.Activity>();
            activities.add(SourceEffect.during(SourceEffect.Stage.ENRICH,
                    SourceEffect.change(SourceEffect.Kind.RETAIN, owner)));
            activities.addAll(effect.activities());
            return new SourceEffect(effect.reads(), activities);
        }).orElse(effect);
    }

    /**
     * Which owner needs a structured article for a configured recipe. Empty Optional
     * means no such input; an empty QID means all matching instances of the declared field owner.
     */
    public static java.util.Optional<String> structuredArticleScope(SourceBinding binding) {
        var sentence = articleSentenceLinks(binding);
        if (sentence != null && sentence.configured()) return java.util.Optional.of(sentence.ownerQid());
        var rows = articleTableRowInstances(binding);
        if (rows != null && rows.configured()) return java.util.Optional.of(rows.ownerQid());
        var columns = articleTableColumnLinks(binding);
        if (columns != null && columns.configured() || articlePassages(binding)
                || articlePassageInstances(binding) != null) return java.util.Optional.of("");
        return java.util.Optional.empty();
    }

    public static ArticleSentenceLinkSpec articleSentenceLinks(SourceBinding binding) {
        if (binding == null || binding.target().slot() != SourceBindingSlot.CANDIDATE_EVIDENCE
                || !ID.equals(binding.recipe().providerId())
                || !ARTICLE_SENTENCE_LINKS.equals(binding.recipe().operationId())) return null;
        var recipe = binding.recipe();
        return new ArticleSentenceLinkSpec(recipe.parameter(SENTENCE_OWNER_QID).trim(),
                recipe.parameter(TABLE_SECTION).trim(), recipe.parameter(SENTENCE_PREFIX).trim());
    }

    public static String authoritativeInfoboxOwnerQid(SourceBinding binding) {
        return infoboxRowLinkOperation(binding)
                ? binding.recipe().parameter(AUTHORITATIVE_INFOBOX_OWNER_QID).trim() : "";
    }

    public static boolean prefersInfoboxStatementMap(SourceBinding binding) {
        return infoboxRowLinkOperation(binding)
                && Boolean.parseBoolean(binding.recipe().parameter(PREFER_INFOBOX_STATEMENT_MAP));
    }

    public static List<String> infoboxOwnersForReview(SourceBinding binding) {
        if (!prefersInfoboxStatementMap(binding)) return List.of();
        return Arrays.stream(binding.recipe().parameter(INFOBOX_OWNERS_FOR_REVIEW).split("[\\s,;]+"))
                .filter(id -> !id.isBlank()).distinct().toList();
    }

    public static String infoboxOwnerScope(SourceBinding binding) {
        return infoboxRowLinkOperation(binding)
                && Boolean.parseBoolean(binding.recipe().parameter(INFOBOX_ONLY_NAMED_OWNER))
                ? authoritativeInfoboxOwnerQid(binding) : "";
    }

    public static List<WikipediaArticle.ArticleLink> infoboxBuildLinks(
            SourceBinding binding, List<WikipediaArticle.ArticleLink> links) {
        if (!infoboxRowLinkOperation(binding)) return links;
        var excluded = Arrays.stream(binding.recipe().parameter(INFOBOX_EXCLUDED_TITLES).split(";"))
                .map(WikipediaDatasourceProvider::articleKey).filter(title -> !title.isEmpty())
                .collect(java.util.stream.Collectors.toSet());
        return links.stream().filter(link -> !excluded.contains(articleKey(link.targetTitle()))).toList();
    }

    private static String articleKey(String title) {
        return title.replace('_', ' ').strip().toLowerCase(java.util.Locale.ROOT);
    }

    public static ArticleTableColumnLinkSpec articleTableColumnLinks(
            SourceBinding binding) {
        if (!articleTableColumnLinkOperation(binding)) return null;
        SourceRecipe recipe = binding.recipe();
        ArticleTableColumnLinkSpec spec = new ArticleTableColumnLinkSpec(
                recipe.parameter(TABLE_SECTION), recipe.parameter(TABLE_NAME),
                recipe.parameter(TABLE_COLUMN));
        return spec.configured() ? spec : null;
    }

    public static ArticleTableRowInstanceSpec articleTableRowInstances(
            SourceBinding binding) {
        if (!articleTableRowInstanceOperation(binding)) return null;
        ArticleTableRowInstanceSpec spec = tableRowInstanceSpec(binding.recipe());
        return spec.configured() ? spec : null;
    }

    private static ArticleTableRowInstanceSpec tableRowInstanceSpec(SourceRecipe recipe) {
        return new ArticleTableRowInstanceSpec(
                recipe.parameter(TABLE_SECTION), recipe.parameter(TABLE_NAME),
                recipe.parameter(TABLE_COLUMN), recipe.parameter(TABLE_ROW_TARGET_CLASS),
                recipe.parameter(TABLE_ROW_DETAILS_FIELD),
                recipe.parameter(TABLE_ROW_SOURCE_FIELD),
                recipe.parameter(TABLE_ROW_REFERENCES_FIELD), recipe.parameter(TABLE_ROW_OWNER_QID),
                recipe.parameter(TABLE_ROW_CONTEXT_COLUMN));
    }

    /** Whether this is the operation, including an incomplete recipe the editor shows. */
    public static boolean articleTableRowInstanceOperation(SourceBinding binding) {
        if (binding == null || binding.target() == null
                || binding.target().scope() != BindingScope.FIELD_VALUE
                || binding.target().slot() != SourceBindingSlot.CANDIDATE_EVIDENCE) {
            return false;
        }
        SourceRecipe recipe = binding.recipe();
        return recipe != null && ID.equals(recipe.providerId())
                && ARTICLE_TABLE_ROW_INSTANCES.equals(recipe.operationId());
    }

    /** Whether this is the operation, including an incomplete recipe the editor shows. */
    public static boolean articleTableColumnLinkOperation(SourceBinding binding) {
        if (binding == null || binding.target() == null
                || binding.target().scope() != BindingScope.FIELD_VALUE
                || binding.target().slot() != SourceBindingSlot.CANDIDATE_EVIDENCE) {
            return false;
        }
        SourceRecipe recipe = binding.recipe();
        return recipe != null && ID.equals(recipe.providerId())
                && ARTICLE_TABLE_COLUMN_LINKS.equals(recipe.operationId());
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    public static boolean articleIntroduction(SourceBinding binding) {
        if (binding == null || binding.target() == null
                || binding.target().scope() != BindingScope.FIELD_VALUE) return false;
        SourceBindingSlot slot = binding.target().slot();
        if (slot != SourceBindingSlot.PRIMARY_FIELD_VALUE
                && slot != SourceBindingSlot.FALLBACK_FIELD_VALUE) return false;
        SourceRecipe recipe = binding.recipe();
        return recipe != null && ID.equals(recipe.providerId())
                && ARTICLE_INTRODUCTION.equals(recipe.operationId());
    }

    /** The configured projection of the one retained introduction, or null when this
     * binding is not the article-text operation. Blank legacy recipes mean the complete
     * introduction. */
    public static ArticleTextProjection articleTextProjection(SourceBinding binding) {
        if (!articleIntroduction(binding)) return null;
        String configured = binding.recipe().parameter(ARTICLE_TEXT_PROJECTION);
        if (configured == null || configured.isBlank()) {
            return ArticleTextProjection.INTRODUCTION;
        }
        try {
            return ArticleTextProjection.valueOf(configured.trim());
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(
                    "Unknown Wikipedia article-text projection: " + configured, invalid);
        }
    }

    public static boolean articleIntroductionMentions(SourceBinding binding) {
        if (binding == null || binding.target() == null
                || binding.target().scope() != BindingScope.FIELD_VALUE
                || binding.target().slot() != SourceBindingSlot.CANDIDATE_EVIDENCE) {
            return false;
        }
        SourceRecipe recipe = binding.recipe();
        return recipe != null && ID.equals(recipe.providerId())
                && ARTICLE_INTRODUCTION_MENTIONS.equals(recipe.operationId());
    }

    public static String introductionLinkAfter(SourceBinding binding) {
        return articleIntroductionMentions(binding)
                ? binding.recipe().parameter(INTRODUCTION_LINK_AFTER).strip() : "";
    }

    public static boolean articlePassages(SourceBinding binding) {
        if (binding == null || binding.target() == null
                || binding.target().scope() != BindingScope.FIELD_VALUE
                || binding.target().slot() != SourceBindingSlot.CANDIDATE_EVIDENCE) {
            return false;
        }
        SourceRecipe recipe = binding.recipe();
        return recipe != null && ID.equals(recipe.providerId())
                && ARTICLE_PASSAGES.equals(recipe.operationId());
    }

    public static ArticlePassageSpec articlePassageSpec(SourceBinding binding) {
        if (!articlePassages(binding)) return new ArticlePassageSpec(null);
        String configured = binding.recipe().parameter(PASSAGE_BLOCK_KIND).trim();
        if (configured.isBlank() || configured.equalsIgnoreCase("ALL")) {
            return new ArticlePassageSpec(null);
        }
        try {
            return new ArticlePassageSpec(
                    domain.datasource.evidence.WikipediaArticle.Block.Kind.valueOf(
                            configured.toUpperCase(java.util.Locale.ROOT)));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(
                    "Unknown Wikipedia article block kind: " + configured, invalid);
        }
    }

    public static ArticlePassageInstanceSpec articlePassageInstances(SourceBinding binding) {
        if (!articlePassageInstanceOperation(binding)) return null;
        SourceRecipe recipe = binding.recipe();
        ArticlePassageInstanceSpec spec = new ArticlePassageInstanceSpec(
                recipe.parameter(PASSAGE_TEXT_FIELD),
                recipe.parameter(PASSAGE_SOURCE_FIELD));
        return spec.configured() ? spec : null;
    }

    /** Whether this is the passage-instance operation, including an incomplete recipe
     * that the editor must still be able to display and repair. */
    public static boolean articlePassageInstanceOperation(SourceBinding binding) {
        if (binding == null || binding.target() == null
                || binding.target().scope() != BindingScope.FIELD_VALUE
                || binding.target().slot() != SourceBindingSlot.CANDIDATE_EVIDENCE) {
            return false;
        }
        SourceRecipe recipe = binding.recipe();
        return recipe != null && ID.equals(recipe.providerId())
                && ARTICLE_PASSAGE_INSTANCES.equals(recipe.operationId());
    }

    /** The category interpretation declared at this field target, if any. */
    public record CategoryRule(
            String pattern, String policy, List<CategoryMapping> mappings) {
        public CategoryRule {
            pattern = pattern == null ? "" : pattern;
            policy = policy == null || policy.isBlank() ? "REVIEW" : policy;
            mappings = mappings == null ? List.of() : List.copyOf(mappings);
        }

        public String description() {
            List<String> parts = new ArrayList<>();
            if (!pattern.isBlank()) parts.add("‘" + pattern + "’");
            if (!mappings.isEmpty()) parts.add(mappings.size() + " exact mapping(s)");
            return String.join(" plus ", parts);
        }
    }

    public record CategoryMapping(String category, String valueQid) { }

    /** One codec for the provider-neutral source recipe. ModelBuilder fields and
     * Transform curation both write through it, and {@link #categoryRule(SourceBinding)}
     * is the one inverse. */
    public static Map<String, String> categoryParameters(CategoryRule rule) {
        if (rule == null) return Map.of();
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put(WikipediaCategoryDiscoveryOperation.PATTERN, rule.pattern());
        parameters.put(WikipediaCategoryDiscoveryOperation.POLICY, rule.policy());
        parameters.put(WikipediaCategoryDiscoveryOperation.MAPPING_COUNT,
                Integer.toString(rule.mappings().size()));
        for (int index = 0; index < rule.mappings().size(); index++) {
            CategoryMapping mapping = rule.mappings().get(index);
            parameters.put(WikipediaCategoryDiscoveryOperation.mappingCategory(index),
                    mapping.category());
            parameters.put(WikipediaCategoryDiscoveryOperation.mappingValueQid(index),
                    mapping.valueQid());
        }
        return parameters;
    }

    /** Where category membership carries the field's value. A rule needs either one
     * valid {@code <value>} template or at least one valid exact category-to-QID
     * mapping; otherwise it names no acquisition. */
    public static final String VALUE_PLACEHOLDER = "<value>";

    public static CategoryRule categoryRule(SourceBinding binding) {
        if (binding == null || binding.target() == null
                || binding.target().scope() != BindingScope.FIELD_VALUE
                || binding.target().slot() != SourceBindingSlot.CATEGORY_EVIDENCE) {
            return null;
        }
        SourceRecipe recipe = binding.recipe();
        if (recipe == null || !ID.equals(recipe.providerId())
                || !WikipediaCategoryDiscoveryOperation.ID.equals(recipe.operationId())) {
            return null;
        }
        String pattern = recipe.parameter(WikipediaCategoryDiscoveryOperation.PATTERN);
        List<CategoryMapping> mappings = categoryMappings(recipe);
        // A pattern still being typed matches nothing, and admitting it cost a whole
        // pool's sitelinks and categories on the Enrich path, which acquires BEFORE it
        // compiles — so the model was refused only after the fetching was done.
        boolean patternConfigured = pattern != null && !pattern.isBlank()
                && pattern.split(java.util.regex.Pattern.quote(VALUE_PLACEHOLDER), -1)
                        .length - 1 == 1;
        if (!patternConfigured && mappings.isEmpty()) {
            return null;
        }
        // The policy default is stated here as a STRING rather than reached for as
        // CategoryCandidatePolicy.REVIEW: this package describes sources for any model
        // and must not depend on one. The descriptor declares the same default.
        String policy = recipe.parameter(WikipediaCategoryDiscoveryOperation.POLICY);
        if (policy == null || policy.isBlank()) policy = "REVIEW";
        return new CategoryRule(patternConfigured ? pattern : "", policy, mappings);
    }

    private static List<CategoryMapping> categoryMappings(SourceRecipe recipe) {
        int count;
        try {
            count = Integer.parseInt(recipe.parameter(
                    WikipediaCategoryDiscoveryOperation.MAPPING_COUNT));
        } catch (RuntimeException ignored) {
            count = 0;
        }
        List<CategoryMapping> mappings = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            String category = recipe.parameter(
                    WikipediaCategoryDiscoveryOperation.mappingCategory(index));
            String qid = recipe.parameter(
                    WikipediaCategoryDiscoveryOperation.mappingValueQid(index));
            if (category != null && !category.isBlank()
                    && wikidata.WikidataIds.isQid(qid)) {
                mappings.add(new CategoryMapping(category.trim(), qid.trim().toUpperCase()));
            }
        }
        return mappings;
    }

    public static final String CATEGORIES_FIELD = "wikipediaCategories";

    private static final DatasourceInstanceField CATEGORIES = new DatasourceInstanceField() {
        @Override public String name() { return CATEGORIES_FIELD; }
        @Override public String label() { return "Wikipedia categories"; }
        @Override public SourceValueSchema valueSchema() {
            return SourceValueSchema.collection(SourceValueKind.TEXT);
        }
        @Override public Object value(Object source) {
            if (!(source instanceof WikidataDynamicObject owner)) return List.of();
            var article = owner.wikipediaArticle();
            // A retained article already includes its visible categories at that revision.
            // Use the separate category response when no structured article is retained.
            return article == null
                    ? owner.categoryMemberships().stream().map(CategoryMembership::category).distinct().toList()
                    : article.categories();
        }
    };

    @Override public String id() { return ID; }

    @Override public List<? extends DatasourceInstanceField> declaredInstanceFields() {
        return List.of(WikipediaTablePopulationOperation.SOURCE, CATEGORIES);
    }

    @Override public List<? extends DatasourceInstanceField> instanceFields(SourceBinding binding) {
        if (binding == null || !ID.equals(binding.recipe().providerId())) return List.of();
        String operation = binding.recipe().operationId();
        if (WikipediaTablePopulationOperation.ID.equals(operation)
                || WikipediaListPopulationOperation.ID.equals(operation)) return declaredInstanceFields();
        // Section fields can still display category evidence already present on a saved
        // article. A category population reads members of one category and retains none.
        if (WikipediaCategoryDiscoveryOperation.ID.equals(operation)
                || ARTICLE_SECTION_TEXT.equals(operation)
                || structuredArticleScope(binding).isPresent()) return List.of(CATEGORIES);
        return List.of();
    }
    @Override public String displayName() { return "Wikipedia"; }
    @Override public List<? extends DatasourceOperation> operations() { return operations; }

    private static DatasourceOperation document(
            String id, String displayName, String help) {
        return new DocumentEvidence(id, displayName, help);
    }

    /**
     * Evidence retrieved about an entity, not a value of one of its fields.
     *
     * <p>It describes a document — what the source said, and when — which a configured
     * recipe then interprets into field values. Keeping the two apart is what lets a
     * category mean whatever the field's declared rule says it means, rather than
     * whatever the reader of the acquisition code assumed.
     *
     * <p>Bound at a class, because retrieval is per entity and needs the correspondence
     * Wikidata's sitelink supplies. Nothing here can be bound to a field: a document is
     * not a field value, and {@link SourceValueKind#DOCUMENT} says so. Until a document
     * family is bound to the shared runner this remains a RETAIN declaration, rather
     * than pretending a dead query method makes it executable.
     */
    private record DocumentEvidence(String id, String displayName, String help)
            implements DatasourceOperation {

        @Override public BindingScope scope() { return BindingScope.DOCUMENT_EVIDENCE; }

        @Override public List<ParameterDescriptor> parameters() {
            return List.of(new ParameterDescriptor("wiki", "Wiki",
                            ParameterDescriptor.Kind.TEXT, false, "enwiki", List.of(),
                            "Which Wikipedia the document is read from."));
        }

        @Override public List<SourceReferenceSchema> inputReferences() {
            return List.of(new SourceReferenceSchema(
                    ID, SourceReferenceSchema.Kind.RECORD, true));
        }

        @Override public SourceValueSchema outputSchema() {
            return new SourceValueSchema(SourceValueKind.DOCUMENT, false, "");
        }

    }
}
