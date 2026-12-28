package domain.datasource.wikipedia;

import domain.datasource.EntityRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.acquisition.AcquiredPopulation;
import domain.datasource.api.acquisition.AcquiringClassPopulationOperation;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.api.acquisition.PopulationSource;
import domain.datasource.evidence.WikipediaArticle;
import domain.enrichment.WikimediaEntityLookup;
import domain.provenance.WikipediaCorrespondence;
import wikidata.WikidataLanguageDefaults;
import wikipedia.WikipediaArticleClient;
import work.Query;
import work.QueryContext;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** One authored roster list nominates exact Wikidata identities for class acquisition. */
public final class WikipediaListPopulationOperation implements AcquiringClassPopulationOperation {
    public static final String ID = "article-list-population";
    private static final String ARTICLE = "article";
    private static final String EDITION = "edition";
    private static final String SECTION = "section";
    private static final int MAX_ITEMS = 5_000;

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Find instances in a Wikipedia list"; }
    @Override public BindingScope scope() { return BindingScope.CLASS_POPULATION; }
    @Override public SourceValueSchema outputSchema() {
        return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, EntityRef.WIKIDATA);
    }

    @Override public ContributionMethod contributionMethod() {
        return new ContributionMethod("Wikipedia roster",
                "Reads one structured list and resolves each standalone article link to a Wikidata item.");
    }

    @Override public String contributionInput(SourceBinding binding) {
        return describe(binding.recipe());
    }

    @Override public List<ParameterDescriptor> parameters() {
        return List.of(
                WikipediaGroupListOperation.text(ARTICLE, "Wikipedia article", true, "The article title in this edition."),
                new ParameterDescriptor(EDITION, "Wikipedia language code", ParameterDescriptor.Kind.TEXT,
                        true, WikidataLanguageDefaults.CODE, List.of(),
                        "The edition containing the roster, for example en or eo."),
                WikipediaGroupListOperation.text(SECTION, "Section heading", true,
                        "The exact heading of the section containing one list of linked names."));
    }

    @Override public PopulationAcquisition acquisition(SourceRecipe recipe) {
        String title = recipe.parameter(ARTICLE).strip();
        String heading = recipe.parameter(SECTION).strip();
        String edition = recipe.parameter(EDITION).strip();
        if (title.isBlank() || heading.isBlank()) {
            throw new IllegalArgumentException("Enter a Wikipedia article title and section heading.");
        }
        var site = WikipediaArticleClient.Site.wikipedia(edition);
        var query = new Query<AcquiredPopulation>() {
            @Override public String purpose() { return "Read the " + heading + " list in " + title; }
            @Override public String queryType() { return "Wikipedia API"; }
            @Override public String skeleton() { return "Article list items → linked articles → Wikidata IDs"; }
            @Override public Map<String, String> parameters() { return recipe.parameters(); }

            @Override public AcquiredPopulation execute(QueryContext context) throws Exception {
                return context.step(purpose(), queryType(), skeleton(), parameters(), step -> {
                    var articleClient = context.optional(WikipediaArticleClient.class);
                    if (articleClient == null) articleClient = new WikipediaArticleClient();
                    var article = articleClient.requiredStructuredArticle(site, title, context);
                    var section = section(article, heading);
                    var lists = section.blocks().stream()
                            .filter(block -> block.list() != null && !block.element().contains(".references"))
                            .map(WikipediaArticle.Block::list).toList();
                    if (lists.size() != 1) {
                        throw new IOException("Expected one list under " + heading + " in " + title
                                + ". Found " + lists.size() + ".");
                    }
                    var items = lists.getFirst().items();
                    if (items.isEmpty() || items.size() > MAX_ITEMS) {
                        throw new IOException("The list under " + heading + " must have 1 to " + MAX_ITEMS + " items.");
                    }
                    var result = resolve(edition, article, section, items, context);
                    step.summary(items.size() + " list entries, " + result.members().size()
                            + " distinct Wikidata IDs, " + result.unresolvedSourceRecords().size() + " to review");
                    return result;
                });
            }

            @Override public int rowCount(AcquiredPopulation result) { return result.members().size(); }
        };
        return new PopulationAcquisition(EntityRef.WIKIDATA, describe(recipe), query);
    }

    private static String describe(SourceRecipe recipe) {
        return recipe.parameter(ARTICLE).strip() + " · " + recipe.parameter(SECTION).strip();
    }

    private static WikipediaArticle.Section section(WikipediaArticle article, String heading) throws IOException {
        var matches = sections(article.sections())
                .filter(section -> section.heading().equals(heading)).toList();
        if (matches.size() != 1) {
            throw new IOException("Expected one section named " + heading + " in "
                    + article.document().title() + ". Found " + matches.size() + ".");
        }
        return matches.getFirst();
    }

    private static Stream<WikipediaArticle.Section> sections(List<WikipediaArticle.Section> list) {
        return list.stream().flatMap(section -> Stream.concat(Stream.of(section), sections(section.sections())));
    }

    private static AcquiredPopulation resolve(String edition, WikipediaArticle article, WikipediaArticle.Section section,
            List<WikipediaArticle.ListItem> items, QueryContext context) throws Exception {
        var titles = new LinkedHashMap<String, List<String>>();
        var unresolved = new ArrayList<String>();
        for (var item : items) {
            if (item.lists().isEmpty() && item.links().size() == 1
                    && item.value().equals(item.links().getFirst().text())) {
                titles.computeIfAbsent(item.links().getFirst().targetTitle(), ignored -> new ArrayList<>())
                        .add(item.value());
            } else {
                unresolved.add(item.value());
            }
        }
        var lookup = context.optional(WikimediaEntityLookup.class);
        if (lookup == null) lookup = new WikimediaEntityLookup();
        var qids = lookup.qidsByWikipediaTitles(edition, titles.keySet()).execute(context);
        var sources = new LinkedHashMap<EntityRef, List<PopulationSource>>();
        var document = article.document();
        String fragment = section.anchor().isBlank() ? "" : new URI(null, null, null, section.anchor()).toASCIIString();
        String url = WikipediaCorrespondence.revisionUrl(document) + fragment;
        var citation = new PopulationSource(WikipediaDatasourceProvider.ID, url,
                "Found in Wikipedia: " + document.title() + " · " + section.heading(), url);
        for (var entry : titles.entrySet()) {
            String qid = qids.get(entry.getKey());
            if (qid == null) unresolved.addAll(entry.getValue());
            else sources.putIfAbsent(EntityRef.wikidata(qid), List.of(citation));
        }
        return new AcquiredPopulation(List.copyOf(sources.keySet()), unresolved, sources);
    }
}
