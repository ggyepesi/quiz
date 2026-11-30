package domain;

import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.heading.anchor.HeadingAnchorExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The Markdown notes reachable from docs/index.html are rendered into HTML pages beside them,
 * so the documentation can be read in a browser from the index. The Markdown stays the one
 * source: CLAUDE.md and the rule files point to it, and every edit is made there. A page is
 * generated, never edited; this test fails when one is stale, missing, or when an HTML page
 * still links the Markdown of a note that has a page. Regenerate with
 * {@code -Ddocs.html.write=true}.
 */
class DocsHtmlIsGeneratedTest {
    private static final Path DOCS = Path.of("../docs");
    private static final Pattern MD_LINK = Pattern.compile("\\]\\(([a-z0-9][a-z0-9-]*)\\.md(?:#[^)]*)?\\)");
    private static final Pattern INDEX_LINK = Pattern.compile("href=\"([a-z0-9][a-z0-9-]*)\\.(?:md|html)[\"#]");

    private static final Parser PARSER = Parser.builder()
            .extensions(List.of(TablesExtension.create())).build();
    private static final HtmlRenderer RENDERER = HtmlRenderer.builder()
            .extensions(List.of(TablesExtension.create(), HeadingAnchorExtension.create())).build();

    @Test void everyNoteReachableFromTheIndexHasACurrentPage() throws IOException {
        var notes = reachableNotes();
        boolean write = Boolean.getBoolean("docs.html.write");
        List<String> stale = new ArrayList<>();
        for (String note : notes) {
            Path page = DOCS.resolve(note + ".html");
            String html = render(note, notes);
            if (write) {
                Files.writeString(page, html);
            } else if (!Files.exists(page) || !Files.readString(page).equals(html)) {
                stale.add(page.getFileName().toString());
            }
        }
        assertEquals(List.of(), stale, "Generated documentation pages are stale; re-run with -Ddocs.html.write=true");
        assertEquals(List.of(), markdownLinksToPages(notes),
                "Link the generated page, not its Markdown");
    }

    /** The index's notes, plus every note they link to in turn. */
    static TreeSet<String> reachableNotes() throws IOException {
        var notes = new TreeSet<String>();
        var todo = new ArrayDeque<String>();
        var index = INDEX_LINK.matcher(Files.readString(DOCS.resolve("index.html")));
        while (index.find()) todo.add(index.group(1));
        while (!todo.isEmpty()) {
            String note = todo.poll();
            Path source = DOCS.resolve(note + ".md");
            if (!Files.exists(source) || !notes.add(note)) continue;
            var links = MD_LINK.matcher(Files.readString(source));
            while (links.find()) todo.add(links.group(1));
        }
        return notes;
    }

    private static String render(String note, TreeSet<String> notes) throws IOException {
        String markdown = Files.readString(DOCS.resolve(note + ".md"));
        Document body = Jsoup.parseBodyFragment(RENDERER.render(PARSER.parse(markdown)));
        body.outputSettings().prettyPrint(false);
        for (var link : body.select("a[href]")) {
            String href = link.attr("href");
            int hash = href.indexOf('#');
            String path = hash < 0 ? href : href.substring(0, hash);
            if (path.endsWith(".md") && notes.contains(path.substring(0, path.length() - 3))) {
                link.attr("href", path.substring(0, path.length() - 3) + ".html"
                        + (hash < 0 ? "" : href.substring(hash)));
            }
        }
        for (var table : body.select("table")) table.wrap("<div class=\"table-wrap\"></div>");
        var h1 = body.selectFirst("h1");
        String title = h1 == null ? note : h1.text();
        return TEMPLATE.replace("{{title}}", escape(title)).replace("{{source}}", note + ".md")
                .replace("{{body}}", body.body().html());
    }

    /** HTML pages that still link a note's Markdown although the note has a page. */
    private static List<String> markdownLinksToPages(TreeSet<String> notes) throws IOException {
        List<String> found = new ArrayList<>();
        try (var files = Files.list(DOCS)) {
            for (Path page : files.filter(path -> path.toString().endsWith(".html")).sorted().toList()) {
                for (var link : Jsoup.parse(page.toFile(), "UTF-8").select("a[href]")) {
                    String href = link.attr("href");
                    String path = href.contains("#") ? href.substring(0, href.indexOf('#')) : href;
                    if (path.endsWith(".md") && !path.contains("/")
                            && notes.contains(path.substring(0, path.length() - 3))) {
                        found.add(page.getFileName() + " → " + href);
                    }
                }
            }
        }
        return found;
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static final String TEMPLATE = """
            <!doctype html>
            <!-- Generated from {{source}} by DocsHtmlIsGeneratedTest. Edit the Markdown, then regenerate. -->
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
              <header><div class="wrap"><a href="index.html">Documentation</a> · {{title}}</div></header>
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
