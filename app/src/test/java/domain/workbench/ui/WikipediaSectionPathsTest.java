package domain.workbench.ui;

import domain.datasource.evidence.SourceDocument;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleSectionSpec;
import domain.datasource.wikipedia.discovery.WikipediaDiscoveryQuery;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WikipediaSectionPathsTest {
    @Test void retainedHeadingsShowDistinctArticleCoverageAndTheExactTextToBeRead() {
        var first = article("Q1", "First tree", section("Description", "Entire description",
                section("Bark", "Sample bark text.")), section("Appearance", "Second choice."));
        var sameArticle = article("Q2", "First tree", section("Unrelated", "Duplicate."));
        var second = article("Q3", "Second tree", section("Description", "Another description",
                section("Bark", "Other bark.")), section("Notes", ""));
        var unrelated = article("Q4", "Third tree", section("Bark", "Top-level bark."));
        var noArticle = new WikidataDynamicObject("Q5", "Missing article");

        var retained = WikipediaDiscoveryQuery.retained(
                WikipediaSectionPicker.retainedMembers(List.of(first, sameArticle, second, unrelated, noArticle)));
        var choices = WikipediaSectionPicker.choices(retained, List.of("description"));

        assertEquals(List.of("Description > Bark", "Appearance", "Bark"),
                choices.stream().map(WikipediaSectionPicker.SectionChoice::path).toList());
        var bark = choices.getFirst();
        assertEquals(2, bark.articles());
        assertEquals(3, bark.total());
        assertEquals("First tree", bark.exampleArticle());
        assertEquals(ArticleSectionSpec.parse(bark.path()).select(first.wikipediaArticle()).orElseThrow().text(),
                bark.exampleText());
        assertEquals(List.of(noArticle), WikipediaSectionPicker.unreadMembers(
                List.of(first, sameArticle, second, unrelated, noArticle)));
    }

    @Test void movingPathsChangesTheFallbackOrderAndReopensInThatOrder() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            String stored = "Description > Bark | Appearance";
            WikipediaSectionPathsInput editor = new WikipediaSectionPathsInput(stored, List::of, () -> null, () -> {});
            assertEquals(stored, editor.value(), "opening legacy paths leaves the recipe untouched");
            var list = descendants(editor, JList.class).getFirst();
            list.setSelectedIndex(1);
            descendants(editor, JButton.class).stream().filter(button -> "Up".equals(button.getText()))
                    .findFirst().orElseThrow().doClick();

            assertEquals("Appearance|Description > Bark", editor.value());
            var reopened = new WikipediaSectionPathsInput(editor.value(), List::of, () -> null, () -> {});
            assertEquals(editor.value(), reopened.value());
            var first = article("Q1", "Tree", section("Description", "Description",
                    section("Bark", "Bark text.")), section("Appearance", "Appearance text."));
            assertEquals("Appearance text.", ArticleSectionSpec.parse(reopened.value())
                    .select(first.wikipediaArticle()).orElseThrow().text());
        });
    }

    private static WikidataDynamicObject article(String qid, String title, WikipediaArticle.Section... sections) {
        var instance = new WikidataDynamicObject(qid, title);
        var document = new SourceDocument("Wikipedia", title, title,
                "https://en.wikipedia.org/wiki/" + title.replace(' ', '_'), "42", null, "2026-01-01T00:00:00Z");
        instance.wikipediaArticleEvidence(new WikipediaArticle(document, "", List.of(), List.of(sections)), true);
        return instance;
    }

    private static WikipediaArticle.Section section(String heading, String text, WikipediaArticle.Section... children) {
        var block = new WikipediaArticle.Block("Paragraph", WikipediaArticle.Block.Kind.PARAGRAPH,
                text, List.of(), 0, text.length());
        return new WikipediaArticle.Section(heading, 2, List.of(block), List.of(children), 0, text.length());
    }

    private static <T extends Component> List<T> descendants(Container root, Class<T> type) {
        List<T> result = new ArrayList<>();
        for (Component component : root.getComponents()) {
            if (type.isInstance(component)) result.add(type.cast(component));
            if (component instanceof Container child) result.addAll(descendants(child, type));
        }
        return result;
    }
}
