package domain.datasource.wikipedia;

import domain.datasource.api.BindingScope;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import objectview.Viewable;
import work.Query;
import work.QueryContext;

import java.util.List;
import java.util.Map;

/**
 * One group per article section, holding the loaded members whose image is exactly a Commons file
 * shown in that section's lists. A file shared by several members, or shown only beside other
 * images, waits for review.
 */
public final class WikipediaSectionImageGroupOperation implements WikipediaGroupSource {
    public static final String ID = "article-section-image-groups";
    public static final String ARTICLE = "article";
    public static final String SECTIONS = "sections";
    public static final String MEMBER_IMAGE_FIELD = "memberImageField";

    private record Settings(String article, List<String> sections, String imageField) { }

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Groups from Wikipedia sections by image"; }
    @Override public BindingScope scope() { return BindingScope.GROUP_POPULATION; }
    @Override public List<ParameterDescriptor> parameters() {
        return List.of(WikipediaGroupListOperation.text(ARTICLE, "English Wikipedia article", true,
                        "Article title or Wikipedia URL."),
                // Headings such as "White, red" contain commas, so paths are separated by |.
                WikipediaGroupListOperation.text(SECTIONS, "Section paths", false,
                        "Separate paths with |. Use / between nested headings. Leave empty for every section with a match."),
                WikipediaGroupListOperation.text(MEMBER_IMAGE_FIELD, "Member image field", true,
                        "The image field on the member class whose Commons files the sections must show."));
    }

    @Override public SourceValueSchema outputSchema() { return SourceValueSchema.collection(SourceValueKind.GROUP); }
    @Override public String contributionInput(SourceBinding binding) { return binding.recipe().parameter(ARTICLE); }
    @Override public ContributionMethod contributionMethod() {
        return new ContributionMethod(displayName(),
                "Groups loaded members by the exact Commons files shown in each section. Unclear matches wait for review.");
    }

    @Override public PreparedSourceOperation prepare(SourceBinding binding) {
        return new PreparedSourceOperation(binding.recipe().providerId(), displayName(),
                PreparedSourceOperation.Execution.ACQUIRE, displayName(), binding.recipe().parameters(), null);
    }

    @Override public void validate(SourceRecipe recipe) { settings(recipe); }

    @Override public String memberImageField(SourceRecipe recipe) { return settings(recipe).imageField(); }

    private static Settings settings(SourceRecipe recipe) {
        return new Settings(WikipediaGroupListOperation.articleTitle(recipe.parameter(ARTICLE)),
                WikipediaGroupListOperation.terms(recipe.parameter(SECTIONS), "\\|"),
                recipe.parameter(MEMBER_IMAGE_FIELD).strip());
    }

    @Override public Query<Reading> query(SourceRecipe recipe, List<? extends Viewable> cards) {
        var settings = settings(recipe);
        var members = List.copyOf(cards);
        return new Query<>() {
            @Override public String purpose() { return displayName(); }
            @Override public String description() { return contributionMethod().how(); }
            @Override public String skeleton() { return "Wikipedia sections → matching Commons files on loaded members"; }
            @Override public Map<String, String> parameters() { return Map.of("Article", settings.article()); }
            @Override public Reading execute(QueryContext context) throws Exception {
                var article = WikipediaGroupListOperation.structuredArticle(settings.article(), context);
                return WikipediaGroupListOperation.reading(article,
                        WikipediaArticleMediaGroups.read(article, settings.sections(), settings.imageField(), members));
            }
            @Override public int rowCount(Reading reading) { return reading.groups().size(); }
        };
    }
}
