package domain.datasource.wikipedia;

import domain.config.GeneratedClassModel;
import domain.datasource.api.BindingScope;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import objectview.Viewable;
import objectview.group.ViewableGroupFields;
import wikidata.WikidataIds;
import work.Query;
import work.QueryContext;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One group per article section, holding the loaded members whose image is exactly a Commons file
 * shown in that section's lists. An optional Wikidata relationship identifies named
 * entries for members that have no file match.
 */
public final class WikipediaSectionImageGroupOperation implements WikipediaGroupSource {
    public static final String ID = "article-section-image-groups";
    public static final String ARTICLE = "article";
    public static final String SECTIONS = "sections";
    public static final String MEMBER_IMAGE_FIELD = "memberImageField";
    public static final String GROUP_TEXT_FIELD = "groupTextField";
    public static final String SECTION_VALUES = "sectionValues";
    public static final String SKIP_EMPTY_SECTIONS = "skipEmptySections";
    public static final String NAMED_ENTRY_PROPERTY = "namedEntryProperty";
    public static final String NAMED_ENTRY_NOTES = "namedEntryNotes";

    private record Settings(String article, List<String> sections, String imageField,
                            String textField, Map<String, List<String>> sectionValues,
                            boolean skipEmptySections, String namedEntryProperty,
                            List<String> namedEntryNotes) { }

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Groups from Wikipedia sections by image"; }
    @Override public BindingScope scope() { return BindingScope.GROUP_POPULATION; }
    @Override public List<ParameterDescriptor> parameters() {
        return List.of(WikipediaGroupListOperation.text(ARTICLE, "English Wikipedia article", true,
                        "Article title or Wikipedia URL."),
                // Headings such as "White, red" contain commas, so paths are separated by |.
                WikipediaGroupListOperation.text(SECTIONS, "Section paths", false,
                        "Separate paths with |. Use / between nested headings. Leave empty when configuring section values."),
                WikipediaGroupListOperation.text(MEMBER_IMAGE_FIELD, "Member image field", true,
                        "The image field on the member class to match to Commons files in the sections."),
                WikipediaGroupListOperation.text(GROUP_TEXT_FIELD, "Group text field", false,
                        "Name the group field that holds the configured section values."),
                WikipediaGroupListOperation.text(SECTION_VALUES, "Section values", false,
                        "Enter section path = value, value. Separate entries with |."),
                new ParameterDescriptor(SKIP_EMPTY_SECTIONS, "Skip sections without matches",
                        ParameterDescriptor.Kind.BOOLEAN, false, "false", List.of(),
                        "Only show sections that match at least one loaded member."),
                WikipediaGroupListOperation.text(NAMED_ENTRY_PROPERTY, "Link from the member to the named item",
                        false, "Optional Wikidata property. A named row can link to the member itself or "
                                + "to a current item this property links to, such as a country’s flag."),
                WikipediaGroupListOperation.text(NAMED_ENTRY_NOTES, "Allowed notes after the name",
                        false, "Optional exact notes separated by |. Other notes, such as dates, "
                                + "leave the row out of named matching."));
    }

    @Override public SourceValueSchema outputSchema() { return SourceValueSchema.collection(SourceValueKind.GROUP); }
    @Override public String contributionInput(SourceBinding binding) { return binding.recipe().parameter(ARTICLE); }
    @Override public ContributionMethod contributionMethod() {
        return new ContributionMethod(displayName(),
                "Groups loaded members by exact Commons files and, when configured, "
                        + "by named entries whose linked item confirms the member. Unclear matches wait for review.");
    }

    @Override public PreparedSourceOperation prepare(SourceBinding binding) {
        return new PreparedSourceOperation(binding.recipe().providerId(), displayName(),
                PreparedSourceOperation.Execution.ACQUIRE, displayName(), binding.recipe().parameters(), null);
    }

    @Override public void validate(SourceRecipe recipe) { settings(recipe); }

    @Override public String memberImageField(SourceRecipe recipe) { return settings(recipe).imageField(); }

    @Override public List<String> groupTextFields(SourceRecipe recipe) {
        var field = settings(recipe).textField();
        return field.isEmpty() ? List.of() : List.of(field);
    }

    private static Settings settings(SourceRecipe recipe) {
        var paths = WikipediaGroupListOperation.terms(recipe.parameter(SECTIONS), "\\|");
        var field = recipe.parameter(GROUP_TEXT_FIELD).strip();
        var values = sectionValues(recipe.parameter(SECTION_VALUES));
        if (field.isEmpty() != values.isEmpty()) {
            throw new IllegalArgumentException("Enter both a group text field and its section values.");
        }
        if (!field.isEmpty() && (!field.matches("[A-Za-z_$][A-Za-z0-9_$]*")
                || GeneratedClassModel.isReservedFieldName(field)
                || ViewableGroupFields.reservedFieldName(field))) {
            throw new IllegalArgumentException("Choose an unused field name for the group text values.");
        }
        if (!paths.isEmpty() && !values.isEmpty()) {
            throw new IllegalArgumentException("Section values already select the sections. Clear Section paths.");
        }
        String namedProperty = recipe.parameter(NAMED_ENTRY_PROPERTY).strip();
        var namedNotes = WikipediaGroupListOperation.terms(recipe.parameter(NAMED_ENTRY_NOTES), "\\|");
        if (!namedProperty.isEmpty() && !WikidataIds.isPid(namedProperty)) {
            throw new IllegalArgumentException("Enter a Wikidata property for the link to the named item.");
        }
        if (namedProperty.isEmpty() && !namedNotes.isEmpty()) {
            throw new IllegalArgumentException("Choose the link to the named item before allowing notes.");
        }
        return new Settings(WikipediaGroupListOperation.articleTitle(recipe.parameter(ARTICLE)),
                values.isEmpty() ? paths : List.copyOf(values.keySet()),
                recipe.parameter(MEMBER_IMAGE_FIELD).strip(), field, values,
                Boolean.parseBoolean(recipe.parameter(SKIP_EMPTY_SECTIONS)), namedProperty, namedNotes);
    }

    private static Map<String, List<String>> sectionValues(String configured) {
        var values = new LinkedHashMap<String, List<String>>();
        for (String line : WikipediaGroupListOperation.terms(configured, "[|\\r\\n]+")) {
            String[] entry = line.split("=", 2);
            if (entry.length != 2 || entry[0].isBlank()) {
                throw new IllegalArgumentException("Enter each section value as section path = value, value.");
            }
            String section = entry[0].strip();
            var groupValues = WikipediaGroupListOperation.terms(entry[1], ",");
            if (groupValues.isEmpty() || values.putIfAbsent(section, groupValues) != null) {
                throw new IllegalArgumentException("Enter one list of values for section “" + section + "”.");
            }
        }
        return values;
    }

    @Override public Query<Reading> query(SourceRecipe recipe, List<? extends Viewable> cards) {
        var settings = settings(recipe);
        var members = List.copyOf(cards);
        return new Query<>() {
            @Override public String purpose() { return displayName(); }
            @Override public String description() { return contributionMethod().how(); }
            @Override public String skeleton() {
                return settings.namedEntryProperty().isEmpty()
                        ? "Wikipedia sections → matching Commons files on loaded members"
                        : "Wikipedia sections → matching Commons files or named entries for loaded members";
            }
            @Override public Map<String, String> parameters() { return Map.of("Article", settings.article()); }
            @Override public Reading execute(QueryContext context) throws Exception {
                var article = WikipediaGroupListOperation.structuredArticle(settings.article(), context);
                return WikipediaGroupListOperation.reading(article,
                        WikipediaArticleMediaGroups.read(article, settings.sections(), settings.imageField(), members,
                                settings.textField(), settings.sectionValues(), settings.skipEmptySections(),
                                settings.namedEntryProperty(), settings.namedEntryNotes(), context));
            }
            @Override public int rowCount(Reading reading) { return reading.groups().size(); }
        };
    }
}
