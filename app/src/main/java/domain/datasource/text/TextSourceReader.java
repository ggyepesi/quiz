package domain.datasource.text;

import domain.config.TextSource;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.TextPassages;
import domain.datasource.perseus.PerseusTextClient;
import wikipedia.WikipediaArticleClient;
import work.QueryContext;

import java.util.List;
import java.util.regex.Pattern;

/** Reads the authored divisions of the edition selected by a text-source declaration. */
public final class TextSourceReader {
    private TextSourceReader() { }

    public record Passage(String sourceKey, String label, String part, String citationLabel,
                          EvidenceFragment fragment) { }

    public static Passage readPublicationPage(String url, int page, String title, QueryContext context)
            throws Exception {
        return PublicationPdf.read(url, page, title, context);
    }

    public static List<Passage> read(TextSource source, String location, QueryContext context)
            throws Exception {
        return switch (source.site()) {
            case WIKIPEDIA -> readMediaWiki(WikipediaArticleClient.Site.WIKIPEDIA, source, location, context);
            case WIKISOURCE -> readMediaWiki(WikipediaArticleClient.Site.WIKISOURCE, source, location, context);
            case PERSEUS -> readPerseus(source, location, context);
            case CITED_PASSAGE -> readRetained(source, location);
        };
    }

    private static List<Passage> readRetained(TextSource source, String location) {
        var fragment = source.retainedPassage();
        if (fragment == null || !source.pages().contains(location)) return List.of();
        return List.of(new Passage(source.declarationId(), source.name(), fragment.section(),
                location, fragment));
    }

    private static List<Passage> readPerseus(TextSource source, String location, QueryContext context)
            throws Exception {
        return new PerseusTextClient().chapter(location, source.name(), context).stream().map(fragment -> {
            String citation = fragment.section();
            String number = citation.substring(citation.lastIndexOf(':') + 1);
            return new Passage("perseus" + '\0' + citation, caption(source.name(), number, fragment.excerpt()),
                    location, citation + " — " + fragment.document().title(), fragment);
        }).toList();
    }

    private static List<Passage> readMediaWiki(WikipediaArticleClient.Site site,
            TextSource source, String location, QueryContext context) throws Exception {
        var client = context.optional(WikipediaArticleClient.class);
        if (client == null) client = new WikipediaArticleClient();
        var page = client.structuredByTitle(site, location).execute(context);
        var article = page == null ? null : page.article().structuredArticle();
        if (article == null) return List.of();
        String part = location.substring(location.lastIndexOf('/') + 1);
        return TextPassages.divide(article, source.division()).stream().map(passage -> new Passage(
                site.host() + '\0' + location + '\0' + passage.label(),
                caption(part, passage.label(), passage.text()), part,
                location + " — " + passage.label(),
                EvidenceFragment.positioned(article.document(), passage.label(),
                        passage.start(), passage.text()))).toList();
    }

    private static String caption(String part, String number, String prose) {
        String text = prose.replaceFirst("^" + Pattern.quote(number)
                + "\\.\\s*", "").replace('\n', ' ').trim();
        int sentence = text.indexOf(". ");
        if (sentence > 0) text = text.substring(0, sentence + 1);
        if (text.length() > 90) text = text.substring(0, 87).trim() + "…";
        return part + " " + number + (text.isBlank() ? "" : " — " + text);
    }
}
