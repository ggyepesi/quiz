package domain.workbench.ui;

import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleSectionSpec;
import domain.datasource.wikipedia.discovery.WikipediaDiscoveryQuery;
import domain.datasource.wikipedia.discovery.WikipediaStructureAnalysis;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikipediaSectionPathsTest {
    @Test void retainedHeadingsShowDistinctArticleCoverageAndTheExactTextToBeRead() {
        var first = article("Q1", "First tree", section("Description", "Entire description",
                section("Bark", "Sample bark text.")), section("Appearance", "Second choice."));
        var sameArticle = article("Q2", "First tree", section("Unrelated", "Duplicate."));
        var second = article("Q3", "Second tree", section("Description", "Another description",
                section("Bark", "Other bark.")), section("Notes", ""));
        var unrelated = article("Q4", "Third tree", section("Bark", "Top-level bark."));
        var noArticle = new WikidataDynamicObject("Q5", "Missing article");

        var retained = WikipediaSectionPicker.retainedArticles(
                List.of(first, sameArticle, second, unrelated, noArticle));
        var choices = WikipediaSectionPicker.choices(retained, List.of("description"));

        assertEquals(List.of("Description > Bark", "Appearance", "Bark"),
                choices.stream().map(WikipediaSectionPicker.SectionChoice::path).toList());
        var bark = choices.getFirst();
        assertEquals(2, bark.articles());
        assertEquals(3, bark.total());
        assertEquals("First tree", bark.exampleArticle());
        assertEquals(ArticleSectionSpec.parse(bark.path()).select(first.wikipediaArticle()).orElseThrow().text(),
                bark.exampleText());
    }

    @Test void coverageIncludesEveryRetainedArticle() {
        int retainedCount = WikipediaDiscoveryQuery.MAX_ARTICLES + 10;
        var members = new ArrayList<>(IntStream.rangeClosed(1, retainedCount)
                .mapToObj(index -> article("Q" + index, "Tree " + index,
                        section("Description", "Tree description."),
                        index == retainedCount
                                ? section("Bark", "Only the last retained article has this heading.")
                                : section("Notes", "")))
                .toList());
        IntStream.rangeClosed(retainedCount + 1, retainedCount + 20)
                .mapToObj(index -> new WikidataDynamicObject("Q" + index, "Tree " + index))
                .forEach(members::add);

        var choices = WikipediaSectionPicker.choices(WikipediaSectionPicker.retainedArticles(members), List.of());

        assertEquals(List.of("Description", "Bark"),
                choices.stream().map(WikipediaSectionPicker.SectionChoice::path).toList());
        assertEquals(retainedCount, choices.getFirst().articles());
        assertEquals(retainedCount, choices.getLast().total());
        assertEquals(1, choices.getLast().articles());
    }

    @Test void retainedInfoboxKeysCanBeChosenWithoutRetainingTheFullArticle() {
        var instance = new WikidataDynamicObject("Q1", "Tree");
        instance.infoboxParameters(InfoboxParameters.fromEnglishWikipedia("Infobox taxon",
                Map.of("name", "Tree"), Map.of("Conservation", "Least concern"), "Tree", "42"));
        var retained = WikipediaDiscoveryQuery.retained(List.of(instance));
        assertEquals(List.of("Infobox taxon.name", "Rendered.Conservation"),
                WikipediaStructureAnalysis.infoboxPatterns(retained, retained.size()).stream()
                        .map(pattern -> pattern.key()).toList());
    }

    @Test void typingFiltersFullHeadingPaths() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var tree = article("Q1", "First tree", section("Description", "Entire description",
                    section("Bark", "Description bark.")),
                    section("Uses", "Uses of the tree.", section("Bark", "Uses of bark.")));
            var sample = article("Q2", "Second tree", section("Description", "", section("Leaves", "Leaf text.")));
            var picker = new WikipediaSectionPicker(List.of());
            picker.showArticles(WikipediaSectionPicker.retainedArticles(List.of(tree)));
            var search = descendants(picker, JTextField.class).getFirst();
            var headings = descendants(picker, JList.class).getFirst();
            var preview = descendants(picker, JTextArea.class).getFirst();
            var use = descendants(picker, JButton.class).stream()
                    .filter(button -> "Use selected".equals(button.getText())).findFirst().orElseThrow();

            search.setText("DESCRIPTION>bar");
            assertEquals(1, headings.getModel().getSize());
            assertEquals("Description > Bark", ((SourceChoicePicker.Choice<?>) headings.getSelectedValue()).value());
            assertTrue(preview.getText().contains("Description bark."));
            assertTrue(use.isEnabled());

            search.setText("leaves");
            assertEquals(0, headings.getModel().getSize());
            assertEquals("", preview.getText());
            assertFalse(use.isEnabled());

            picker.showArticles(WikipediaSectionPicker.retainedArticles(List.of(tree, sample)));
            assertEquals("leaves", search.getText());
            assertEquals(1, headings.getModel().getSize());
            assertTrue(preview.getText().contains("Leaf text."));
            search.setText("");
            assertEquals(5, headings.getModel().getSize());
        });
    }

    @Test void movingPathsChangesTheFallbackOrderAndReopensInThatOrder() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            String stored = "Description > Bark | Appearance";
            WikipediaSectionPathsInput editor = new WikipediaSectionPathsInput(stored, List::of, () -> {});
            assertEquals(stored, editor.value(), "opening legacy paths leaves the recipe untouched");
            var list = descendants(editor, JList.class).getFirst();
            list.setSelectedIndex(1);
            descendants(editor, JButton.class).stream().filter(button -> "Up".equals(button.getText()))
                    .findFirst().orElseThrow().doClick();

            assertEquals("Appearance|Description > Bark", editor.value());
            var reopened = new WikipediaSectionPathsInput(editor.value(), List::of, () -> {});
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
