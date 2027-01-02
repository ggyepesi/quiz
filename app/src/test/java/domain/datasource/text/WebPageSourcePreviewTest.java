package domain.datasource.text;

import domain.build.DomainSave;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.WebPageSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.FakeWikidataSparqlClient;
import wikidata.query.core.WikidataAccess;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WebPageSourcePreviewTest {
    @Test void aReopenedRuleReadsOtherPagesAndKeepsCitationsAndAmbiguities(@TempDir Path temp) throws Exception {
        String first = "https://gallery.example/objects/13";
        String second = "https://gallery.example/objects/17";
        String third = "https://gallery.example/objects/22";
        String noCredit = "https://gallery.example/objects/25";
        String unreadable = "https://gallery.example/objects/29";
        var model = new GeneratedProjectModel();
        model.name("Source preview fixture");
        var target = new GeneratedClassModel("Painter");
        model.rootClass(target);
        String signature = DomainSave.signature(model);
        assertFalse(signature.isBlank());
        var source = new WebPageSource("Gallery", List.of(first), "Artist", WebPageSource.NameText.LINK_TEXT,
                target.declarationId(), "Q5");
        model.putWebPageSource(null, source);
        assertEquals(signature, DomainSave.signature(model));

        var store = new GeneratedProjectModelStore();
        var file = temp.resolve("fixture.model.json").toFile();
        store.save(model, file);
        var reopened = store.load(file);
        assertEquals(List.of(source), reopened.webPageSources());
        assertEquals("Painter", reopened.findClassById(source.classDeclarationId()).className());
        var edited = new WebPageSource(source.name(), List.of(first, second, third, noCredit, unreadable),
                source.fieldLabel(), source.nameText(), source.classDeclarationId(), source.matchType());
        reopened.putWebPageSource(source, edited);
        Map<String, String> html = Map.of(
                first, page("First work", "<table><tr><th>Artist</th><td><a href='/1'>Ada Ács</a> 1930–2001</td></tr></table>"),
                second, page("Second work", "<dl><dt>Artist</dt><dd><a href='/1'>Ada Ács</a></dd>"
                        + "<dt>Artist</dt><dd><a href='/2'>Lili Farkas</a></dd></dl>"),
                third, page("Third work", "<table><tr><th>Artist</th><td><a href='/3'>Dora Takács</a></td></tr></table>"),
                noCredit, page("Untitled work", "<table><tr><th>Title</th><td>Untitled</td></tr></table>"));
        var preview = new WebPageSourcePreview(edited, Set.of("Q1", "Q3"), url -> {
            if (url.equals(unreadable)) throw new IOException("Unavailable");
            return html.get(url).getBytes(StandardCharsets.UTF_8);
        });
        try (var sparql = new FakeWikidataSparqlClient()
                .row(row("Ada Ács", "Q1")).row(row("Lili Farkas", "Q2"))
                .row(row("Dora Takács", "Q3")).row(row("Dora Takács", "Q4"))) {
            var report = preview.execute(WikidataAccess.of(sparql, null).bind());
            var ada = report.matches().getFirst();
            assertTrue(ada.saved());
            assertEquals(List.of(first, second), ada.citations().stream().map(c -> c.document().url()).toList());
            assertEquals("Artist\nAda Ács 1930–2001", ada.citations().getFirst().excerpt());
            var lili = report.matches().get(1);
            assertTrue(lili.missing());
            assertEquals("Q2", lili.candidates().getFirst().qid());
            assertEquals(second, lili.citations().getFirst().document().url());
            var dora = report.matches().getLast();
            assertFalse(dora.saved());
            assertFalse(dora.missing());
            assertEquals(List.of("Q3", "Q4"), dora.candidates().stream().map(WebPageSourcePreview.Identity::qid).toList());
            assertEquals(List.of(noCredit, unreadable), report.issues().stream().map(WebPageSourcePreview.Issue::url).toList());
        }
        assertEquals(List.of(source), store.load(file).webPageSources(), "Preview must never write the model");
    }

    private static String page(String title, String body) {
        return "<html><title>" + title + "</title><body>" + body + "</body></html>";
    }

    private static Map<String, String> row(String name, String qid) {
        return Map.of("citedName", name, "item", "http://www.wikidata.org/entity/" + qid, "label", name);
    }
}
