package domain.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A saved web page source with a non-HTTPS page used to stop the whole model from loading:
 * the record refused it while Jackson read the file. Like page maps, a broken source now
 * opens, the validator names it, Save refuses until it is repaired, and Remove takes it
 * out of the saved model.
 */
class WebPageSourcePersistenceTest {
    @Test void aBrokenSavedSourceOpensIsNamedAndBlocksSaveUntilRemoved(@TempDir Path temp) throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Web source fixture");
        var painter = new GeneratedClassModel("Painter");
        model.rootClass(painter);
        var good = new WebPageSource("Gallery", List.of("https://gallery.example/objects/13"), "Artist",
                WebPageSource.NameText.LINK_TEXT, painter.declarationId(), "Q5");
        model.putWebPageSource(null, good);
        var store = new GeneratedProjectModelStore();
        var file = temp.resolve("fixture.model.json").toFile();
        store.save(model, file);
        Files.writeString(file.toPath(), Files.readString(file.toPath())
                .replace("https://gallery.example/objects/13", "http://gallery.example/objects/13"));

        var reopened = store.load(file);
        var broken = reopened.webPageSources().getFirst();
        assertEquals("Enter an HTTPS source page URL: http://gallery.example/objects/13", broken.problem());
        assertTrue(GeneratedProjectModelValidator.validate(reopened).format().contains(
                "Web page source “Gallery”: Enter an HTTPS source page URL"));
        var refused = assertThrows(IOException.class, () -> store.save(reopened, file));
        assertTrue(refused.getMessage().contains("Web page sources"), refused.getMessage());
        assertThrows(IllegalArgumentException.class, () -> reopened.putWebPageSource(null,
                new WebPageSource("Other", List.of("ftp://x"), "Artist", WebPageSource.NameText.LINK_TEXT,
                        painter.declarationId(), "Q5")), "a new broken source is refused where it is applied");

        var museums = new WebPageSource("Museums", List.of("https://gallery.example/objects/13"), "Museum",
                WebPageSource.NameText.LINK_TEXT, painter.declarationId(), "q33506");
        assertEquals("Q33506", museums.matchType());
        assertTrue(wikidata.query.WikidataQueryBuilder.instancesNamed(List.of("Louvre"), museums.matchType(), 10)
                .contains("wd:Q33506"), "the lookup matches instances of the configured type");
        assertTrue(new WebPageSource("Other", List.of("https://gallery.example/objects/13"), "Artist",
                WebPageSource.NameText.LINK_TEXT, painter.declarationId(), "human").problem()
                .startsWith("Enter the Wikidata item"));

        reopened.removeWebPageSource(broken);
        store.save(reopened, file);
        assertEquals(List.of(), store.load(file).webPageSources());
    }
}
