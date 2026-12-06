package domain.datasource.wikipedia;

import domain.datasource.EntityRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceInstanceField;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.acquisition.AcquiredPopulation;
import domain.datasource.api.acquisition.AcquiringClassPopulationOperation;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.evidence.WikipediaArticle;
import domain.enrichment.WikimediaEntityLookup;
import domain.provenance.InstanceSources;
import domain.datasource.api.acquisition.PopulationSource;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.WikidataDynamicObject;
import wikipedia.WikipediaArticleClient;
import work.Query;
import work.QueryContext;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/** One named column in a structured article supplies candidates through its article links. */
public final class WikipediaTablePopulationOperation implements AcquiringClassPopulationOperation {
    public static final String ID = "table-column-population";
    public static final String ARTICLE = "article";
    public static final String COLUMN = "column";
    public static final String SOURCE_FIELD = "wikipediaPopulationSources";
    private static final int MAX_TITLES = 5_000;

    static final DatasourceInstanceField SOURCE = new DatasourceInstanceField() {
        @Override public String name() { return SOURCE_FIELD; }
        @Override public String label() { return "Wikipedia discovery sources"; }
        @Override public boolean instanceOrigin() { return true; }
        @Override public SourceValueSchema valueSchema() {
            return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, WikipediaDatasourceProvider.ID);
        }
        @Override public Class<InstanceSources.Entry> referenceType() { return InstanceSources.Entry.class; }
        @Override public Object value(Object source) {
            if (!(source instanceof WikidataDynamicObject instance)) return List.of();
            return instance.populationSources().stream()
                    .filter(record -> WikipediaDatasourceProvider.ID.equals(record.provenance()))
                    .map(InstanceSources::population).toList();
        }
    };

    private final WikipediaArticleClient articles;
    private final Function<Collection<String>, Query<Map<String, String>>> resolveTitles;

    public WikipediaTablePopulationOperation() {
        this(new WikipediaArticleClient(), new WikimediaEntityLookup()::qidsByWikipediaTitles);
    }

    WikipediaTablePopulationOperation(WikipediaArticleClient articles,
            Function<Collection<String>, Query<Map<String, String>>> resolveTitles) {
        this.articles = articles;
        this.resolveTitles = resolveTitles;
    }

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Find instances in a table column"; }
    @Override public BindingScope scope() { return BindingScope.CLASS_POPULATION; }

    @Override public ContributionMethod contributionMethod() {
        return new ContributionMethod("Wikipedia table column",
                "Reads links from cells under the chosen heading and resolves them to Wikidata items.");
    }

    @Override public String contributionInput(SourceBinding binding) {
        return binding.recipe().parameter(ARTICLE) + " · " + binding.recipe().parameter(COLUMN);
    }

    @Override public List<ParameterDescriptor> parameters() {
        return List.of(
                new ParameterDescriptor(ARTICLE, "Wikipedia article", ParameterDescriptor.Kind.TEXT,
                        true, "", List.of(), "The English Wikipedia article title."),
                new ParameterDescriptor(COLUMN, "Table column", ParameterDescriptor.Kind.TEXT,
                        true, "", List.of(), "Use the same column heading in every matching table."));
    }

    @Override public SourceValueSchema outputSchema() {
        return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, EntityRef.WIKIDATA);
    }

    @Override public PopulationAcquisition acquisition(SourceRecipe recipe) {
        String title = recipe.parameter(ARTICLE).strip();
        String column = recipe.parameter(COLUMN).strip();
        if (title.isBlank() || column.isBlank()) {
            throw new IllegalArgumentException("Enter a Wikipedia article and table column.");
        }
        Query<AcquiredPopulation> query = new Query<>() {
            @Override public String purpose() { return "Find candidates in a Wikipedia table column"; }
            @Override public String skeleton() { return "structured table cells → article titles → Wikidata QIDs"; }
            @Override public String queryType() { return "Wikipedia API"; }
            @Override public Map<String, String> parameters() { return Map.of("article", title, "column", column); }

            @Override public AcquiredPopulation execute(QueryContext context) throws Exception {
                var page = articles.structuredByTitle(title).execute(context);
                if (page == null) throw new IOException("Wikipedia article is unavailable: " + title);
                var article = page.article().structuredArticle();
                var selection = WikipediaTableRows.selectColumn(article, column);
                if (selection.matchingTables() == 0) {
                    throw new IOException("Wikipedia article has no table column named " + column + ": " + title);
                }
                var titles = selection.rows().stream().flatMap(row -> row.displayLinks().stream())
                        .map(link -> link.targetTitle()).distinct().toList();
                if (titles.size() > MAX_TITLES) {
                    throw new IOException("Wikipedia table column has more than " + MAX_TITLES + " linked titles.");
                }
                var qids = resolveTitles.apply(titles).execute(context);
                context.message(title + " (revision " + article.document().revision() + "): "
                        + selection.matchingTables() + " matching tables and " + titles.size() + " linked articles.");
                return new AcquiredPopulation(titles.stream().filter(qids::containsKey)
                        .map(qids::get).distinct().map(EntityRef::wikidata).toList(),
                        titles.stream().filter(link -> !qids.containsKey(link)).toList(),
                        sources(article, selection, qids));
            }

            @Override public int rowCount(AcquiredPopulation result) { return result.members().size(); }
        };
        return new PopulationAcquisition(EntityRef.WIKIDATA, title + " · " + column, query);
    }

    private static Map<EntityRef, List<PopulationSource>> sources(WikipediaArticle article,
            WikipediaTableRows.Selection selection, Map<String, String> qids) {
        String articleText = normalized(article.text());
        var tables = new LinkedHashMap<WikipediaArticle.ArticleTable, PopulationSource>();
        var nominations = new LinkedHashMap<EntityRef, List<PopulationSource>>();
        for (var row : selection.rows()) {
            for (var link : row.displayLinks()) {
                String qid = qids.get(link.targetTitle());
                if (qid == null) continue;
                var source = tables.computeIfAbsent(row.sourceTable(), table ->
                        tableSource(article, articleText, row.sectionPath(), table));
                var records = nominations.computeIfAbsent(EntityRef.wikidata(qid), ignored -> new ArrayList<>());
                if (!records.contains(source)) records.add(source);
            }
        }
        return nominations;
    }

    private static PopulationSource tableSource(WikipediaArticle article, String articleText,
            String section, WikipediaArticle.ArticleTable table) {
        var document = article.document();
        String revision = WikipediaCorrespondence.revisionUrl(document);
        String url = revision;
        if (!revision.isBlank() && !table.anchor().isBlank()) {
            url += "#" + encode(table.anchor());
        } else if (!revision.isBlank()) {
            // Many wikitables have no HTML id. A unique caption or cell text can
            // locate that same table in the versioned page using a browser text fragment.
            String text = table.caption();
            if (!uniqueIn(articleText, text)) {
                text = table.rows().stream().flatMap(row -> row.cells().stream())
                        .filter(cell -> !cell.header()).map(WikipediaArticle.TableCell::value)
                        .filter(value -> uniqueIn(articleText, value)).findFirst().orElse("");
            }
            if (!text.isBlank()) url += "#:~:text=" + encode(text.replaceAll("\\s+", " ").strip());
        }
        String tableLabel = table.caption().isBlank() ? section : table.caption();
        return new PopulationSource(WikipediaDatasourceProvider.ID,
                document.documentId() + "@" + document.revision() + ":" + table.start(),
                "Found in Wikipedia: " + document.title() + " · " + tableLabel + " table", url);
    }

    private static boolean uniqueIn(String articleText, String text) {
        String needle = normalized(text);
        if (needle.length() < 5) return false;
        int first = articleText.indexOf(needle);
        return first >= 0 && articleText.indexOf(needle, first + 1) < 0;
    }

    private static String normalized(String text) {
        return text.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static String encode(String fragment) {
        return URLEncoder.encode(fragment, StandardCharsets.UTF_8)
                .replace("+", "%20").replace("-", "%2D");
    }
}
