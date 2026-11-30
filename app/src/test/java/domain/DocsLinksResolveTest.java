package domain;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The documentation pages link to each other and to the notes beside them, and those notes are
 * renamed and retired as the design moves; a broken link fails silently in a browser. Every
 * relative link in a documentation HTML page must name an existing file, and a fragment into one of these
 * HTML pages must name an element that exists there.
 */
class DocsLinksResolveTest {
    private static final Path DOCS = Path.of("../docs");

    @Test void everyRelativeLinkInTheDocumentationPagesResolves() throws IOException {
        List<String> broken = new ArrayList<>();
        for (Path page : htmlPages(DOCS)) {
            var document = Jsoup.parse(page.toFile(), "UTF-8");
            for (var link : document.select("a[href]")) {
                var local = LocalLink.resolve(page, link.attr("href"));
                if (local == null) continue;
                Path target = local.target();
                String fragment = local.href().getFragment();
                String where = DOCS.relativize(page) + " → " + link.attr("href");
                if (!Files.exists(target)) {
                    broken.add(where + " (no such file)");
                } else if (fragment != null && !fragment.isEmpty() && target.toString().endsWith(".html")
                        && Jsoup.parse(target.toFile(), "UTF-8").getElementById(fragment) == null) {
                    broken.add(where + " (no element with that id)");
                }
            }
        }
        assertEquals(List.of(), broken, "Broken links in the documentation pages");
    }

    static List<Path> htmlPages(Path docs) throws IOException {
        try (var files = Files.walk(docs)) {
            return files.filter(path -> path.toString().endsWith(".html") && Files.isRegularFile(path))
                    .sorted().toList();
        }
    }

    /** The same local target is used when discovering, rewriting and checking a link. */
    record LocalLink(Path target, URI href) {
        static LocalLink resolve(Path page, String href) {
            if (href.isBlank()) return null;
            URI uri = URI.create(href.strip().replace(" ", "%20"));
            if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getPath().startsWith("/")) return null;
            Path target = uri.getPath().isEmpty() ? page : page.getParent().resolve(uri.getPath()).normalize();
            return new LocalLink(target, uri);
        }

        String retarget(Path from, Path replacement) {
            String path = from.getParent().relativize(replacement).toString().replace('\\', '/');
            try {
                return new URI(null, null, path, null).toASCIIString()
                        + (href.getRawQuery() == null ? "" : "?" + href.getRawQuery())
                        + (href.getRawFragment() == null ? "" : "#" + href.getRawFragment());
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException("Cannot link to " + replacement, e);
            }
        }
    }
}
