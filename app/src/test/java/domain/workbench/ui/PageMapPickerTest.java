package domain.workbench.ui;

import domain.datasource.text.LinkedListGroupDiscovery;
import domain.datasource.text.PageLinks;
import domain.datasource.text.PageLinksTest;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.SwingUtilities;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.BadLocationException;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLDocument;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class PageMapPickerTest {
    public static JComponent layoutFixture() throws Exception {
        return new PageMapPicker(PageLinksTest.exampleList(), LinkedListGroupDiscovery::isWikipediaArticle,
                LinkedListGroupDiscovery.MAX_ENTRIES, null, ignored -> {});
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
