package domain;

import domain.DocsLinksResolveTest.LocalLink;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.heading.anchor.HeadingAnchorExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static domain.DocsLinksResolveTest.htmlPages;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Markdown notes reachable from docs/index.html are rendered into HTML pages beside them,
 * so the documentation can be read in a browser from the index. The Markdown stays the one
 * source: CLAUDE.md and the rule files point to it, and every edit is made there. A page is
 * generated, never edited; this test fails when one is stale, missing or obsolete, or when an
 * HTML page still links the Markdown of a note that has a page. Write mode never replaces a
 * hand-authored page or removes an obsolete one. Regenerate with
 * {@code -Ddocs.html.write=true}.
 */
class DocsHtmlIsGeneratedTest {
    private static final Path DOCS = Path.of("../docs");
    private static final String GENERATED_PREFIX = "<!-- Generated from ";
    private static final String GENERATED_SUFFIX = " by DocsHtmlIsGeneratedTest. Edit the Markdown, then regenerate. -->";

    private static final Parser PARSER = Parser.builder()
            .extensions(List.of(TablesExtension.create())).build();
    private static final HtmlRenderer RENDERER = HtmlRenderer.builder()
            .extensions(List.of(TablesExtension.create(), HeadingAnchorExtension.create())).build();

    @Test void everyNoteReachableFromTheIndexHasACurrentPage() throws IOException {
        synchronize(DOCS.toAbsolutePath().normalize(), Boolean.getBoolean("docs.html.write"));
    }

    @Test void parsedLinksReachNotesThroughHandwrittenPagesAndIgnoreCodeExamples(@TempDir Path docs)
            throws IOException {
        Files.writeString(docs.resolve("index.html"), "<a href='guide.html'>Guide</a>");
        Files.writeString(docs.resolve("guide.html"), "<a href='first.html'>First note</a>");
        Files.writeString(docs.resolve("first.md"), """
                # First note

                [Reference link][reference] and [relative link](./next.md?mode=full#details).

                [reference]: referenced.md#reference-note

                ```markdown
                [Not a link](example.md)
                ```
                """);
        Files.writeString(docs.resolve("referenced.md"), "# Reference note");
        Files.writeString(docs.resolve("next.md"), "# Details");
        Files.writeString(docs.resolve("example.md"), "# Only mentioned in a code fence");

        synchronize(docs, true);
        var first = Jsoup.parse(docs.resolve("first.html").toFile(), "UTF-8");
        assertEquals(List.of("referenced.html#reference-note", "next.html?mode=full#details"),
                first.select("main a[href]").eachAttr("href"));
        assertTrue(Files.isRegularFile(docs.resolve("referenced.html")));
        assertTrue(Files.isRegularFile(docs.resolve("next.html")));
        assertFalse(Files.exists(docs.resolve("example.html")));
        synchronize(docs, false);
    }

    @Test void aHandwrittenCollisionStopsRegenerationBeforeAnyPageIsWritten(@TempDir Path docs)
            throws IOException {
        Files.writeString(docs.resolve("index.html"), """
                <a href="a-note.html">A note</a><a href="manual.html">Manual</a>
                """);
        Files.writeString(docs.resolve("a-note.md"), "# A note");
        Files.writeString(docs.resolve("manual.md"), "# Another note");
        String manual = "<h1>Handwritten original</h1>";
        Files.writeString(docs.resolve("manual.html"), manual);

        var failure = assertThrows(AssertionError.class, () -> synchronize(docs, true));
        assertTrue(failure.getMessage().contains("manual.html (handwritten HTML would be overwritten)"));
        assertEquals(manual, Files.readString(docs.resolve("manual.html")));
        assertFalse(Files.exists(docs.resolve("a-note.html")));
    }

    @Test void anUnlinkedGeneratedPageIsReportedAndNotRemoved(@TempDir Path docs) throws IOException {
        var index = docs.resolve("index.html");
        Files.writeString(index, "<a href='note.html'>Note</a>");
        Files.writeString(docs.resolve("note.md"), "# Note");
        synchronize(docs, true);
        var page = docs.resolve("note.html");
        String generated = Files.readString(page);
        Files.writeString(index, "<h1>Contents</h1>");

        for (boolean write : List.of(false, true)) {
            var failure = assertThrows(AssertionError.class, () -> synchronize(docs, write));
            assertTrue(failure.getMessage().contains("note.html (obsolete generated HTML"));
            assertEquals(generated, Files.readString(page));
        }
    }

    private static void synchronize(Path docs, boolean write) throws IOException {
        Map<Path, String> existing = new TreeMap<>();
        for (Path page : htmlPages(docs)) existing.put(page, Files.readString(page));
        var notes = reachableNotes(docs, existing);
        Map<Path, String> expected = new TreeMap<>();
        for (var note : notes.entrySet()) {
            Path source = note.getKey();
            expected.put(withExtension(source, ".html"), render(docs, source, note.getValue(), notes));
        }

        List<String> ownershipProblems = new ArrayList<>();
        for (Path page : expected.keySet()) {
            if (Files.isSymbolicLink(page)) {
                ownershipProblems.add(docs.relativize(page) + " (generated page must not be a symbolic link)");
            } else if (Files.exists(page) && !isGenerated(existing.get(page))) {
                ownershipProblems.add(docs.relativize(page) + " (handwritten HTML would be overwritten)");
            }
        }
        for (var entry : existing.entrySet()) {
            if (isGenerated(entry.getValue()) && !expected.containsKey(entry.getKey())) {
                ownershipProblems.add(docs.relativize(entry.getKey()) + " (obsolete generated HTML; remove or relink it)");
            }
        }
        assertEquals(List.of(), ownershipProblems, "Documentation output ownership problems");

        List<String> rawLinks = new ArrayList<>();
        for (var entry : existing.entrySet()) {
            Path page = entry.getKey();
            if (isGenerated(entry.getValue())) continue;
            for (var link : Jsoup.parse(entry.getValue()).select("a[href]")) {
                var local = LocalLink.resolve(page, link.attr("href"));
                if (local != null && notes.containsKey(local.target())) {
                    rawLinks.add(docs.relativize(page) + " → " + link.attr("href"));
                }
            }
        }
        assertEquals(List.of(), rawLinks, "Link the generated page, not its Markdown");

        List<String> stale = new ArrayList<>();
        for (var entry : expected.entrySet()) {
            Path page = entry.getKey();
            if (entry.getValue().equals(existing.get(page))) continue;
            if (write) Files.writeString(page, entry.getValue());
            else stale.add(docs.relativize(page).toString());
        }
        assertEquals(List.of(), stale, "Generated documentation pages are stale; re-run with -Ddocs.html.write=true");
    }

    /** Walk the actual links in source documents, not the links in yesterday's generated HTML. */
    private static Map<Path, Document> reachableNotes(Path docs, Map<Path, String> existing) throws IOException {
        Map<Path, Document> notes = new TreeMap<>();
        var visited = new HashSet<Path>();
        var todo = new ArrayDeque<Path>();
        todo.add(docs.resolve("index.html"));
        while (!todo.isEmpty()) {
            Path source = todo.remove();
            String html = existing.get(source);
            if (source.toString().endsWith(".html")) {
                Path markdown = withExtension(source, ".md");
                if (Files.isRegularFile(markdown) || isGenerated(html)) source = markdown;
            }
            if (!visited.add(source)) continue;
            Document document;
            if (source.toString().endsWith(".md") && Files.isRegularFile(source)) {
                document = Jsoup.parseBodyFragment(RENDERER.render(PARSER.parse(Files.readString(source))));
                notes.put(source, document);
            } else if (html != null && !isGenerated(html)) {
                document = Jsoup.parse(html);
            } else continue;
            for (var link : document.select("a[href]")) {
                var local = LocalLink.resolve(source, link.attr("href"));
                if (local != null && local.target().startsWith(docs)) todo.add(local.target());
            }
        }
        return notes;
    }

    private static String render(Path docs, Path source, Document body, Map<Path, Document> notes) {
        body.outputSettings().prettyPrint(false);
        for (var link : body.select("a[href]")) {
            var local = LocalLink.resolve(source, link.attr("href"));
            if (local != null && !local.href().getPath().isEmpty() && notes.containsKey(local.target())) {
                link.attr("href", local.retarget(source, withExtension(local.target(), ".html")));
            }
        }
        for (var table : body.select("table")) table.wrap("<div class=\"table-wrap\"></div>");
        var h1 = body.selectFirst("h1");
        String title = h1 == null ? withExtension(source, "").getFileName().toString() : h1.text();
        String index = source.getParent().relativize(docs.resolve("index.html")).toString().replace('\\', '/');
        String note = escape(docs.relativize(source).toString().replace('\\', '/'));
        return TEMPLATE.replace("{{title}}", escape(title)).replace("{{index}}", index)
                .replace("{{source}}", note).replace("{{marker}}", GENERATED_PREFIX + note + GENERATED_SUFFIX)
                .replace("{{body}}", body.body().html());
    }

    private static boolean isGenerated(String html) {
        return html != null && html.lines().limit(2)
                .anyMatch(line -> line.startsWith(GENERATED_PREFIX) && line.endsWith(GENERATED_SUFFIX));
    }

    private static Path withExtension(Path path, String extension) {
        String name = path.getFileName().toString();
        return path.resolveSibling(name.substring(0, name.lastIndexOf('.')) + extension);
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static final String TEMPLATE = """
            <!doctype html>
            {{marker}}
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>{{title}} · quiz docs</title>
              <style>
                :root { color-scheme: light; --paper: #f6f7f3; --card: #fff; --ink: #182721;
                  --muted: #485c51; --green: #176043; --line: #d6e1d9; --night: #143629; --code: #eef2ee; }
                @media (prefers-color-scheme: dark) {
                  :root:not([data-theme="light"]) { --paper: #121716; --card: #1a2120; --ink: #e3e9e6;
                    --muted: #9aa8a3; --green: #6cc4b2; --line: #2e3836; --night: #0e2219; --code: #222b29;
                    color-scheme: dark; }
                }
                :root[data-theme="dark"] { --paper: #121716; --card: #1a2120; --ink: #e3e9e6;
                  --muted: #9aa8a3; --green: #6cc4b2; --line: #2e3836; --night: #0e2219; --code: #222b29;
                  color-scheme: dark; }
                * { box-sizing: border-box; }
                body { margin: 0; background: var(--paper); color: var(--ink); font: 1rem/1.6 system-ui, sans-serif; }
                header { background: var(--night); color: #dcefe3; padding: .9rem 0; font-size: .9rem; }
                header a { color: #f4fff8; }
                .wrap { max-width: 56rem; margin: auto; padding: 0 1rem; }
                main { margin: 1.5rem auto 3rem; padding: clamp(1rem, 3vw, 2rem); background: var(--card);
                  border: 1px solid var(--line); border-radius: .8rem; }
                h1, h2, h3 { font-family: Georgia, serif; line-height: 1.2; }
                h1 { margin-top: 0; font-size: clamp(1.8rem, 1.3rem + 2.2vw, 2.6rem); overflow-wrap: anywhere; }
                a { color: var(--green); text-underline-offset: .18em; overflow-wrap: anywhere; }
                code { background: var(--code); padding: .05em .3em; border-radius: .25em; font-size: .9em; }
                pre { background: var(--code); padding: .8rem 1rem; border-radius: .5rem; overflow-x: auto; }
                pre code { background: none; padding: 0; }
                .table-wrap { overflow-x: auto; margin: 1rem 0; }
                table { border-collapse: collapse; min-width: 100%; font-size: .92rem; }
                th, td { border: 1px solid var(--line); padding: .4rem .6rem; text-align: left; vertical-align: top; }
                th { background: var(--code); }
                blockquote { margin: 1rem 0; padding: .2rem 1rem; border-left: 3px solid var(--green); color: var(--muted); }
                footer { color: var(--muted); font-size: .85rem; padding-bottom: 2rem; }
              </style>
            </head>
            <body>
              <header><div class="wrap"><a href="{{index}}">Documentation</a> · {{title}}</div></header>
              <div class="wrap">
                <main>
            {{body}}
                </main>
                <footer>Generated from <code>docs/{{source}}</code>; edit the Markdown, not this page.</footer>
              </div>
            </body>
            </html>
            """;
}
