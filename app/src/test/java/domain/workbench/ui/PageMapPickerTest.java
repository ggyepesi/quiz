package domain.workbench.ui;

import domain.datasource.text.LinkedListGroupDiscovery;
import domain.datasource.text.PageLinkMap;
import domain.datasource.text.PageLinks;
import domain.datasource.text.PageLinksTest;
import domain.build.DomainSave;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.PageMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.SwingUtilities;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.BadLocationException;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLDocument;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

public class PageMapPickerTest {
    public static JComponent layoutFixture() throws Exception {
        return new PageMapPicker(PageLinksTest.exampleList(), LinkedListGroupDiscovery::isWikipediaArticle,
                LinkedListGroupDiscovery.MAX_ENTRIES, null, null, ignored -> {});
    }

    public static JComponent savedMapLayoutFixture() throws Exception {
        return new PageMapPicker(PageLinksTest.anotherList(), LinkedListGroupDiscovery::isWikipediaArticle,
                LinkedListGroupDiscovery.MAX_ENTRIES, new PageLinkMap.Rules(".entry-name a[href]", ".reference a[href]"),
                null, ignored -> {});
    }

    @Test void clicksOnThePageSelectAnEntryFamilyAndAnArticleLink() throws Exception {
        var list = PageLinksTest.exampleList();
        var profile = PageLinksTest.exampleProfile();
        SwingUtilities.invokeAndWait(() -> {
            var entries = new PageLinkPicker(list, ignored -> true, 50, () -> {});
            assertNull(entries.selection());
            click(entries, "Ari");
            assertEquals("Ari", entries.example().name());
            assertEquals(List.of("Ari", "Bela", "Casey"),
                    entries.selection().matches().stream().map(PageLinks.Link::name).toList());

            var article = new PageLinkPicker(profile, LinkedListGroupDiscovery::isWikipediaArticle, 1, () -> {});
            assertNull(article.selection());
            click(article, "Wikipedia");
            assertEquals(List.of("https://en.wikipedia.org/wiki/Ari_North"),
                    article.selection().matches().stream().map(PageLinks.Link::url).toList());
            assertEquals(List.of("Wikipedia"), highlightedLinks(findPreview(article)));
        });
    }

    @Test void aSelectionHighlightsItsMatchesWithoutReloadingThePageAndHoverNamesTheDestination() throws Exception {
        var list = PageLinksTest.exampleList();
        SwingUtilities.invokeAndWait(() -> {
            var entries = new PageLinkPicker(list, ignored -> true, 50, () -> {});
            var pane = findPreview(entries);
            var document = pane.getDocument();
            assertEquals(0, pane.getHighlighter().getHighlights().length);
            click(entries, "Ari");
            assertSame(document, pane.getDocument(), "a selection keeps the rendered page");
            assertEquals(List.of("Ari", "Bela", "Casey"), highlightedLinks(pane));
            hover(pane, "Bela");
            assertEquals("https://example.test/entries/bela", pane.getToolTipText());
        });
    }

    @Test void aRuleHiddenByTheLimitIsExplainedInsteadOfReportedAsNoMatch() throws Exception {
        var list = PageLinksTest.exampleList();
        SwingUtilities.invokeAndWait(() -> {
            var entries = new PageLinkPicker(list, ignored -> true, 2, () -> {});
            click(entries, "Ari");
            assertNull(entries.selection());
            var matches = findText(entries, "page-map.matches");
            assertTrue(matches.getText().contains("more than 2 links"), matches.getText());
        });
    }

    @Test void reusingSavedRulesShowsTheNewEntriesAndProfileBeforeAccepting(@TempDir Path temp) throws Exception {
        var originalList = PageLinksTest.exampleList();
        var originalProfile = PageLinksTest.exampleProfile();
        var original = new AtomicReference<PageLinkMap>();
        SwingUtilities.invokeAndWait(() -> {
            var picker = new PageMapPicker(originalList, LinkedListGroupDiscovery::isWikipediaArticle,
                    LinkedListGroupDiscovery.MAX_ENTRIES, null, null, original::set);
            var entries = findPicker(picker);
            click(entries, "Ari");
            picker.showProfile(entries.example(), originalProfile);
            click(findPicker(picker), "Wikipedia");
            button(picker, "Use page map").doClick();
        });
        var saved = new PageMap("Profiles with Wikipedia links", original.get().rules());
        var model = new GeneratedProjectModel();
        model.name("Painting");
        model.addPageMap(saved);
        assertThrows(IllegalArgumentException.class, () -> model.addPageMap(
                new PageMap("profiles with wikipedia links", new PageLinkMap.Rules("a[href]", "a[href]"))));
        var sameRules = assertThrows(IllegalArgumentException.class, () -> model.addPageMap(
                new PageMap("Another name", saved.rules())));
        assertEquals("Page map “Profiles with Wikipedia links” already has these link rules.", sameRules.getMessage());
        var file = temp.resolve("models").resolve("Painting.model.json").toFile();
        new GeneratedProjectModelStore().save(model, file);
        var reloaded = new GeneratedProjectModelStore().load(file).pageMaps().getFirst();
        assertEquals(saved, reloaded);
        var other = new PageMap("Other list", new PageLinkMap.Rules("li > a[href]", "a.wiki[href]"));
        model.addPageMap(other);
        assertThrows(IllegalArgumentException.class, () -> model.replacePageMap(other,
                other.withRules(saved.rules())), "Editing a map may not copy another map's rules.");
        var renamed = other.withName("Renamed list");
        model.replacePageMap(other, renamed);
        assertEquals(List.of(saved.name(), "Renamed list"), model.pageMaps().stream().map(PageMap::name).toList());
        assertTrue(model.removePageMap(renamed));
        var withoutMaps = model.copy();
        withoutMaps.removePageMap(saved);
        assertEquals(DomainSave.signature(withoutMaps), DomainSave.signature(model),
                "A page map is Discovery configuration and leaves the instances current.");

        var list = PageLinksTest.anotherList();
        var profile = PageLinksTest.anotherProfile();
        var accepted = new AtomicReference<PageLinkMap>();
        SwingUtilities.invokeAndWait(() -> {
            var picker = new PageMapPicker(list, LinkedListGroupDiscovery::isWikipediaArticle,
                    LinkedListGroupDiscovery.MAX_ENTRIES, reloaded.rules(), null, accepted::set);
            assertEquals(List.of("Drew", "Elliot"), highlightedLinks(findPreview(picker)));
            assertNull(accepted.get());
            var sample = findPicker(picker).example();
            assertEquals("Drew", sample.name());
            assertEquals(profile.url(), sample.url());

            picker.showProfile(sample, profile);
            assertEquals(List.of("Wikipedia"), highlightedLinks(findPreview(picker)));
            assertEquals("https://en.wikipedia.org/wiki/Drew_West",
                    findPicker(picker).selection().matches().getFirst().url());
            assertNull(accepted.get());
            button(picker, "Use page map").doClick();
            assertEquals(new PageLinkMap(list.url(), reloaded.rules()), accepted.get());
        });
    }

    @Test void aSavedRuleWithNoUsableMatchesCannotAdvance() throws Exception {
        var list = PageLinksTest.anotherList();
        var profile = PageLinksTest.anotherProfile();
        SwingUtilities.invokeAndWait(() -> {
            var picker = new PageMapPicker(list, LinkedListGroupDiscovery::isWikipediaArticle,
                    LinkedListGroupDiscovery.MAX_ENTRIES, new PageLinkMap.Rules(".entry-name a[href]", ".missing a[href]"),
                    null, ignored -> fail("An unmatched profile cannot be accepted."));
            picker.showProfile(findPicker(picker).example(), profile);
            assertFalse(button(picker, "Use page map").isEnabled());
            assertTrue(findText(picker, "page-map.matches").getText().contains("no usable links"));
        });
    }

    private static PageLinkPicker findPicker(Container root) {
        return java.util.Arrays.stream(root.getComponents()).map(child -> child instanceof PageLinkPicker picker
                ? picker : child instanceof Container panel ? findPicker(panel) : null)
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    private static JButton button(Container root, String text) {
        return java.util.Arrays.stream(root.getComponents()).map(child -> child instanceof JButton button
                && text.equals(button.getText()) ? button : child instanceof Container panel ? button(panel, text) : null)
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    private static void hover(JEditorPane pane, String name) {
        var href = href(pane, name);
        var event = new HyperlinkEvent(pane, HyperlinkEvent.EventType.ENTERED, null, href);
        for (var listener : pane.getHyperlinkListeners()) listener.hyperlinkUpdate(event);
    }

    private static String href(JEditorPane pane, String name) {
        var document = (HTMLDocument) pane.getDocument();
        for (var link = document.getIterator(HTML.Tag.A); link.isValid(); link.next()) {
            try {
                String text = document.getText(link.getStartOffset(), link.getEndOffset() - link.getStartOffset());
                if (name.equals(text.strip())) return link.getAttributes().getAttribute(HTML.Attribute.HREF).toString();
            } catch (BadLocationException error) {
                throw new AssertionError(error);
            }
        }
        throw new AssertionError("No visible link: " + name);
    }

    private static javax.swing.JTextArea findText(Container root, String name) {
        for (Component child : root.getComponents()) {
            if (child instanceof javax.swing.JTextArea area && name.equals(area.getName())) return area;
            if (child instanceof Container container) {
                var area = findText(container, name);
                if (area != null) return area;
            }
        }
        return null;
    }

    private static void click(PageLinkPicker picker, String name) {
        var pane = findPreview(picker);
        assertNotNull(pane);
        var event = new HyperlinkEvent(pane, HyperlinkEvent.EventType.ACTIVATED, null, href(pane, name));
        for (var listener : pane.getHyperlinkListeners()) listener.hyperlinkUpdate(event);
    }

    private static List<String> highlightedLinks(JEditorPane pane) {
        var document = pane.getDocument();
        var result = new ArrayList<String>();
        for (var highlight : pane.getHighlighter().getHighlights()) {
            int start = highlight.getStartOffset();
            try {
                result.add(document.getText(start, highlight.getEndOffset() - start));
            } catch (BadLocationException error) {
                throw new AssertionError(error);
            }
        }
        return result;
    }

    private static JEditorPane findPreview(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JEditorPane pane && "page-map.preview".equals(pane.getName())) return pane;
            if (child instanceof Container container) {
                var pane = findPreview(container);
                if (pane != null) return pane;
            }
        }
        return null;
    }
}
