package wikipedia;

import domain.datasource.evidence.InfoboxParameters;
import objectview.media.MediaValueData;

import java.util.List;
import java.util.Locale;

/** Image named by a native infobox parameter, on the same wiki as the article. */
public record WikipediaInfoboxImage(String parameter, String fileTitle) {
    public static WikipediaInfoboxImage first(InfoboxParameters infobox, List<String> parameters) {
        if (infobox == null) return null;
        for (String parameter : parameters) {
            String title = fileTitle(infobox.parameters().get(parameter));
            if (title != null) return new WikipediaInfoboxImage(parameter, title);
        }
        return null;
    }

    private static String fileTitle(String value) {
        if (value == null) return null;
        String name = value.replaceFirst("(?i)^\\s*(?:File|Image):", "").replace('_', ' ').strip();
        return name.matches("(?i)[^:/|\\[\\]{}<>]+\\.(svg|png|jpe?g|gif|webp)") ? "File:" + name : null;
    }

    public String filePage() {
        return WikipediaArticleClient.Site.WIKIPEDIA.pageUrl(fileTitle);
    }

    public MediaValueData media() {
        String name = fileTitle.substring("File:".length());
        // English Wikipedia resolves its own files as well as shared Commons files.
        return new MediaValueData(name,
                WikipediaArticleClient.Site.WIKIPEDIA.pageUrl("Special:FilePath/" + name),
                name.toLowerCase(Locale.ROOT).endsWith(".svg"));
    }
}
