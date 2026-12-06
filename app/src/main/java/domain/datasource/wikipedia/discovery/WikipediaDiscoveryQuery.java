package domain.datasource.wikipedia.discovery;

import domain.build.WikipediaArticleCorrespondence;
import domain.datasource.evidence.InfoboxParameters;
import domain.provenance.WikipediaCorrespondence;
import wikidata.explore.query.logical.StepGenerationLog;
import wikidata.query.core.WikidataAccess;
import wikipedia.WikipediaArticleClient;
import domain.datasource.evidence.WikipediaArticle;
import domain.transform.discovery.WikipediaArticleFetchQuery;
import domain.runtime.WikidataDynamicObject;
import work.Query;
import work.QueryContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads the two existing structured views of each explicitly selected Wikipedia page.
 * The article client owns sections/blocks/links/categories and the infobox parser owns
 * native parameters/rendered rows; both read one parse response, so one request and one
 * revision per article. This query only keeps them together for comparison.
 */
public final class WikipediaDiscoveryQuery
        implements Query<List<WikipediaDiscoveryQuery.Article>> {
    public static final int MAX_ARTICLES = 50;

    private final List<WikidataDynamicObject> instances;
    private final WikipediaArticleClient articles;
    private final boolean resolveMissingSitelinks;

    public WikipediaDiscoveryQuery(List<WikidataDynamicObject> instances) {
        this(instances, null, false);
    }

    WikipediaDiscoveryQuery(List<WikidataDynamicObject> instances,
            wikipedia.WikipediaArticleClient articles) {
        this(instances, articles, false);
    }

    private WikipediaDiscoveryQuery(List<WikidataDynamicObject> instances,
            WikipediaArticleClient articles, boolean resolveMissingSitelinks) {
        this.instances = selected(instances);
        this.articles = articles;
        this.resolveMissingSitelinks = resolveMissingSitelinks;
    }

    /** Preview-only discovery, including when a loaded QID has no retained sitelink. */
    public static WikipediaDiscoveryQuery sample(List<WikidataDynamicObject> instances) {
        return new WikipediaDiscoveryQuery(instances, null, true);
    }

    @Override public String purpose() {
        return resolveMissingSitelinks ? "Fetch a Wikipedia article sample" : "Inspect selected Wikipedia articles";
    }

    @Override public String skeleton() {
        return "selected instances -> one parse per article (structure + infobox) -> comparison";
    }

    @Override public String queryType() { return "Wikipedia API"; }

    @Override public String description() {
        return "Read exactly the selected English Wikipedia pages without inferring fields";
    }

    @Override public Map<String, String> parameters() {
        return Map.of("selectedArticles", Integer.toString(instances.size()),
                "maximum", Integer.toString(MAX_ARTICLES));
    }

    @Override public List<Article> execute(QueryContext context) throws Exception {
        List<WikidataDynamicObject> selected = instances;
        var access = context.optional(WikidataAccess.class);
        if (resolveMissingSitelinks && access != null
                && instances.stream().anyMatch(value -> WikipediaCorrespondence.title(value).isBlank())) {
            selected = instances.stream().map(WikidataDynamicObject::copyWithoutFields).toList();
            var copies = selected;
            context.step("Resolve Wikipedia article titles", "Wikidata API",
                    "Read English Wikipedia sitelinks for the selected instances",
                    Map.of("instances", Integer.toString(copies.size())), step -> {
                        var titles = WikipediaArticleCorrespondence.byTitle(
                                copies, access.api(), StepGenerationLog.of(context, step));
                        step.summary(titles.size() + " article title(s) resolved");
                        return titles;
                    });
        }
        var fetcher = context.optional(WikipediaArticleClient.Fetcher.class);
        WikipediaArticleClient client = articles != null ? articles : fetcher == null
                ? new WikipediaArticleClient() : new WikipediaArticleClient(fetcher);
        List<WikipediaArticleFetchQuery.Result> fetched =
                new WikipediaArticleFetchQuery(selected, client).execute(context);
        List<Article> result = new ArrayList<>();
        for (WikipediaArticleFetchQuery.Result value : fetched) {
            result.add(new Article(value.instance(), value.title(), value.article(),
                    value.available() ? value.infobox() : null,
                    value.available() ? value.elements() : null, value.problem()));
        }
        return List.copyOf(result);
    }

    @Override public int rowCount(List<Article> result) {
        return result == null ? 0 : result.size();
    }

    @Override public String summary(List<Article> result) {
        List<Article> values = result == null ? List.of() : result;
        long articles = values.stream().filter(Article::available).count();
        long infoboxes = values.stream().filter(value -> value.infobox() != null).count();
        return "Fetched " + articles + " of " + values.size()
                + " selected structured article(s) and " + infoboxes + " infobox(es).";
    }

    /** Builds offline comparison input without the request limit for fetching new articles. */
    public static List<Article> retained(List<WikidataDynamicObject> instances) {
        return distinctInstances(instances).stream()
                .map(value -> new Article(value,
                        WikipediaCorrespondence.title(value),
                        value.wikipediaArticle(), value.infoboxParameters(),
                        value.wikipediaArticle() == null
                                ? "No structured Wikipedia article is retained." : ""))
                .toList();
    }

    private static List<WikidataDynamicObject> selected(
            List<WikidataDynamicObject> instances) {
        List<WikidataDynamicObject> values = distinctInstances(instances);
        if (values.size() > MAX_ARTICLES) {
            throw new IllegalArgumentException("Wikipedia discovery accepts at most "
                    + MAX_ARTICLES + " explicitly selected articles; " + values.size()
                    + " were selected.");
        }
        return values;
    }

    private static List<WikidataDynamicObject> distinctInstances(List<WikidataDynamicObject> instances) {
        return instances == null ? List.of()
                : instances.stream().filter(java.util.Objects::nonNull).distinct().toList();
    }

    /**
     * {@code elements} is the structural-HTML-element inventory of the fetched HTML, or null
     * when this article was not fetched in this run: a retained article keeps only the
     * blocks its structure chose, so it cannot say what was dropped.
     */
    public record Article(
            WikidataDynamicObject instance,
            String title,
            WikipediaArticle article,
            InfoboxParameters infobox,
            List<wikipedia.ArticleElementInventory.ElementKind> elements,
            String problem) {
        public Article(WikidataDynamicObject instance, String title,
                       WikipediaArticle article, InfoboxParameters infobox, String problem) {
            this(instance, title, article, infobox, null, problem);
        }

        public Article {
            elements = elements == null ? null : List.copyOf(elements);
            instance = java.util.Objects.requireNonNull(instance);
            title = title == null ? "" : title.trim();
            problem = problem == null ? "" : problem.trim();
        }
        public boolean available() { return article != null; }
    }
}
