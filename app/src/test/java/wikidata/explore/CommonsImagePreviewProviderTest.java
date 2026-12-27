package wikidata.explore;

import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import objectview.field.FieldPath;
import objectview.media.ImagePane;
import objectview.media.ImagePreviewProvider;
import objectview.media.MediaValueData;
import objectview.render.ValueRenderer;
import objectview.utils.BrowserLauncher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommonsImagePreviewProviderTest {
    @Test void theReopenedErmineCardUsesTheCommonsPreviewAndLinksToTheOriginal(@TempDir Path temp)
            throws Exception {
        String file = "Lady with an Ermine - Leonardo da Vinci - Google Art Project.jpg";
        String original = "https://commons.wikimedia.org/wiki/Special:FilePath/"
                + "Lady%20with%20an%20Ermine%20-%20Leonardo%20da%20Vinci%20-%20Google%20Art%20Project.jpg";
        var painting = new WikidataDynamicObject("Q474338", "Lady with an Ermine");
        painting.type("Painting");
        painting.put("image", new MediaValueData(file, original, false));
        var store = new WikidataDynamicObjectJsonStore();
        var snapshot = temp.resolve("painting.snapshot.json").toFile();
        store.save(List.of(painting), snapshot);
        var savedImage = store.load(snapshot).getFirst().get("image");

        assertEquals(original + "?width=500", ImagePreviewProvider.forSource(original));
        var opened = new ArrayList<String>();
        try (var browser = BrowserLauncher.replaceOpener(opened::add)) {
            SwingUtilities.invokeAndWait(() -> {
                var leaf = ValueRenderer.leaf("image", FieldPath.of("image"), savedImage);
                var pane = assertInstanceOf(ImagePane.class, leaf.getComponent(0));
                assertTrue(pane.getCachedImage().usesPreview());
                assertEquals(original, pane.mediaUrl());
                var item = assertInstanceOf(JMenuItem.class, pane.getComponentPopupMenu().getComponent(0));
                assertEquals("Open original image", item.getText());
                item.doClick();
            });
        }
        assertEquals(List.of(original), opened);
    }

    @Test void thePreviewKeepsLiteralPlusSignsAndLeavesOtherSourcesAlone() {
        var provider = new CommonsImagePreviewProvider();
        assertEquals("https://commons.wikimedia.org/wiki/Special:FilePath/A%2BB.png?width=500",
                provider.previewUrl("https://commons.wikimedia.org/wiki/Special:Redirect/file/A%2BB.png"));
        assertEquals("", provider.previewUrl("https://example.org/painting.jpg"));
        assertEquals("", provider.previewUrl("https://commons.wikimedia.org/wiki/Special:FilePath/Flag.svg"));
    }
}
