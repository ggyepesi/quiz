package domain.workbench.ui;

import domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleSectionSpec;
import domain.datasource.wikipedia.discovery.WikipediaDiscoveryQuery;
import domain.datasource.wikipedia.discovery.WikipediaDiscoveryQuery.Article;
import domain.runtime.WikidataDynamicObject;

import java.awt.Component;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Browses the same section text that field acquisition can read. */
final class WikipediaSectionPicker extends SourceChoicePicker<String> {
    private static final int PREVIEW_LENGTH = 1800;
    private final List<String> configured;

    WikipediaSectionPicker(List<String> configured) {
        super("Search headings");
        this.configured = List.copyOf(configured);
    }

    static void choose(Component parent, List<WikidataDynamicObject> members,
            List<String> configured, Consumer<String> add) {
        var picker = new WikipediaSectionPicker(configured);
        picker.showArticles(retainedArticles(members));
        picker.showDialog(parent, "Choose a Wikipedia section", null,
                new Manual<>("Enter a heading path such as Description > Bark.", picker::manualHeading), add);
    }

    private String manualHeading(String entered) {
        String path = headingPath(entered);
        if (path.contains("|")) throw new IllegalArgumentException("Enter one section path at a time.");
        if (configured.stream().anyMatch(path::equalsIgnoreCase)) {
            throw new IllegalArgumentException("That section is already in the list.");
        }
        return path;
    }

    void showArticles(List<Article> articles) {
        var headings = choices(articles, configured);
        long available = availableArticles(articles).size();
        String message = available == 0 ? "No retained articles for this field. You can enter a heading."
                : (headings.isEmpty() ? "No additional headings with text in " : "Sections from ")
                        + available + (available == 1 ? " article" : " articles");
        showChoices(headings.stream().map(heading -> new Choice<>(heading.path(), heading.path(),
                heading.articles() + " of " + heading.total() + " articles",
                heading.exampleArticle() + "\n\n" + heading.exampleText())).toList(), message);
    }

    static List<Article> retainedArticles(List<WikidataDynamicObject> members) {
        return WikipediaDiscoveryQuery.retained(
                members.stream().filter(value -> value.wikipediaArticle() != null).toList());
    }

    private static List<Article> availableArticles(List<Article> articles) {
        Set<String> seen = new HashSet<>();
        return articles.stream().filter(Article::available)
                .filter(article -> seen.add(article.article().document().documentId())).toList();
    }

    static List<SectionChoice> choices(List<Article> articles, List<String> configured) {
        var available = availableArticles(articles);
        Map<String, SectionChoice> byPath = new LinkedHashMap<>();
        Set<String> excluded = new HashSet<>();
        configured.forEach(path -> excluded.add(path.toLowerCase(Locale.ROOT)));
        for (var article : available) {
            var inArticle = new HashSet<String>();
            for (var passage : ArticleSectionSpec.passages(article.article())) {
                String path = passage.label();
                String key = path.toLowerCase(Locale.ROOT);
                if (path.isBlank() || path.contains("|") || excluded.contains(key) || !inArticle.add(key)) continue;
                byPath.compute(key, (ignored, choice) -> choice == null
                        ? new SectionChoice(path, 1, available.size(),
                                article.article().document().title(), excerpt(passage.text()))
                        : choice.anotherArticle());
            }
        }
        return byPath.values().stream().sorted(Comparator.comparingInt(SectionChoice::articles)
                .reversed().thenComparing(SectionChoice::path, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    private static String excerpt(String text) {
        return text.length() <= PREVIEW_LENGTH ? text : text.substring(0, PREVIEW_LENGTH) + "…";
    }

    record SectionChoice(String path, int articles, int total, String exampleArticle, String exampleText) {
        SectionChoice anotherArticle() {
            return new SectionChoice(path, articles + 1, total, exampleArticle, exampleText);
        }


    }
}
