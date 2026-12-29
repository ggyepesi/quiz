package wikipedia;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.evidence.ArticleIntroduction;

import java.io.EOFException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The shared batched MediaWiki introduction reader. */
public final class WikipediaIntroductions {
    private static final ObjectMapper JSON = new ObjectMapper();
    public static final int BATCH_SIZE = 20;

    private WikipediaIntroductions() { }

    public static batch.WorkUnit<Map<String, Introduction>> unit(
            List<String> titles, Fetcher fetcher) {
        return new batch.WorkUnit<>() {
            @Override public batch.WorkDescriptor descriptor() {
                String names = String.join("|", titles);
                return new batch.WorkDescriptor("wikipedia-article-introductions",
                        "article-introductions:" + names,
                        "Wikipedia introductions " + titles.size() + " articles",
                        Map.of("titles", names));
            }
            @Override public String request() { return url(titles); }
            @Override public Map<String, Introduction> execute() throws Exception {
                var root = JSON.readTree(fetcher.fetch(URI.create(url(titles))));
                if (root.has("error") || !root.path("query").path("pages").isArray()) {
                    throw new IOException("Wikipedia did not return article introductions: "
                            + root.path("error").path("info").asText("missing pages"));
                }
                if (root.has("continue")) {
                    throw new EOFException("Wikipedia returned only part of the introduction batch");
                }
                return parse(root, titles);
            }
            @Override public List<? extends batch.WorkUnit<Map<String, Introduction>>> split() {
                if (titles.size() < 2) return List.of();
                int middle = titles.size() / 2;
                return List.of(unit(titles.subList(0, middle), fetcher),
                        unit(titles.subList(middle, titles.size()), fetcher));
            }
        };
    }

    private static Map<String, Introduction> parse(JsonNode root, List<String> requested) throws EOFException {
        Map<String, String> aliases = new LinkedHashMap<>();
        for (JsonNode value : root.path("query").path("normalized")) {
            aliases.put(value.path("from").asText(""), value.path("to").asText(""));
        }
        for (JsonNode value : root.path("query").path("redirects")) {
            aliases.put(value.path("from").asText(""), value.path("to").asText(""));
        }
        Map<String, Introduction> pages = new LinkedHashMap<>();
        for (JsonNode page : root.path("query").path("pages")) {
            String title = page.path("title").asText("");
            if (page.path("missing").asBoolean(false)) {
                pages.put(title, new Introduction(null, ""));
                continue;
            }
            if (!page.path("extract").isTextual()) {
                throw new EOFException("Wikipedia did not return an introduction for " + title);
            }
            wikipedia.WikipediaArticleClient.ParsedArticleText parsed =
                    wikipedia.WikipediaArticleClient.parseArticleText(
                            page.path("extract").asText(""));
            String text = parsed.text();
            String revision = page.path("lastrevid").asText("");
            if (revision.isBlank() && page.path("revisions").isArray()
                    && !page.path("revisions").isEmpty()) {
                revision = page.path("revisions").get(0).path("revid").asText("");
            }
            ArticleIntroduction evidence = title.isBlank() || text.isBlank()
                    ? null : new ArticleIntroduction(text,
                    wikipedia.WikipediaArticleClient.sourceDocument(
                            title, revision, text, List.of(), parsed.links()), parsed.links());
            pages.put(title, new Introduction(evidence, page.path("pageprops").path("wikibase_item").asText("")));
        }
        Map<String, Introduction> out = new LinkedHashMap<>();
        for (String title : requested) {
            String actual = title;
            for (int i = 0; i < 4 && aliases.containsKey(actual); i++) {
                actual = aliases.get(actual);
            }
            var page = pages.get(actual);
            if (page == null) throw new EOFException("Wikipedia did not answer the title " + title);
            out.put(title, page);
        }
        return out;
    }

    private static String url(List<String> titles) {
        return "https://en.wikipedia.org/w/api.php?action=query"
                + "&prop=extracts%7Crevisions%7Cpageprops&ppprop=wikibase_item&exintro=1&exlimit=max&rvprop=ids"
                + "&redirects=1&format=json&formatversion=2&titles="
                + encode(String.join("|", titles));
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    public static String fetchRemote(URI uri) throws Exception {
        try (java.io.InputStream in = objectview.utils.UrlOpener.open(uri.toURL())) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @FunctionalInterface public interface Fetcher { String fetch(URI uri) throws Exception; }

    public record Introduction(ArticleIntroduction evidence, String qid) { }
}
