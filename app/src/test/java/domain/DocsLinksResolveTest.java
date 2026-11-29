package domain;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The documentation pages link to each other and to the notes beside them, and those notes are
 * renamed and retired as the design moves; a broken link fails silently in a browser. Every
 * relative link in docs/*.html must name an existing file, and a fragment into one of these
 * HTML pages must name an element that exists there.
 */
class DocsLinksResolveTest {
    private static final Path DOCS = Path.of("../docs");

    @Test void everyRelativeLinkInTheDocumentationPagesResolves() throws IOException {
        List<String> broken = new ArrayList<>();
        List<Path> pages;
        try (var files = Files.list(DOCS)) {
            pages = files.filter(path -> path.toString().endsWith(".html")).sorted().toList();
        }
        for (Path page : pages) {
            var document = Jsoup.parse(page.toFile(), "UTF-8");
            for (var link : document.select("a[href]")) {
                String href = link.attr("href").strip();
                if (href.isEmpty() || URI.create(href.replace(" ", "%20")).getScheme() != null) continue;
                int hash = href.indexOf('#');
                String file = hash < 0 ? href : href.substring(0, hash);
                String fragment = hash < 0 ? "" : href.substring(hash + 1);
                Path target = file.isEmpty() ? page : page.getParent().resolve(file).normalize();
                String where = DOCS.relativize(page) + " → " + href;
                if (!Files.exists(target)) {
                    broken.add(where + " (no such file)");
                } else if (!fragment.isEmpty() && target.toString().endsWith(".html")
                        && Jsoup.parse(target.toFile(), "UTF-8").getElementById(fragment) == null) {
                    broken.add(where + " (no element with that id)");
                }
            }
        }
        assertEquals(List.of(), broken, "Broken links in the documentation pages");
    }
}
