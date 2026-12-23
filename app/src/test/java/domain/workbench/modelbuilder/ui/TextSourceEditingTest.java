package domain.workbench.modelbuilder.ui;

import domain.workbench.ui.OrderedChoiceList;

import domain.datasource.text.TextDatasourceProvider;
import domain.config.ClassKind;
import domain.config.ConfigurationReferenceInventory;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.TextSource;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.evidence.TextPassages;
import domain.datasource.perseus.PerseusTextClient;
import domain.datasource.schema.FieldType;
import domain.transform.DynamicViewable;
import domain.workbench.ui.FieldDefinitionPanel;
import domain.workbench.execution.ui.SwingQueryRunner;
import objectview.field.LinkedTextSequence;
import objectview.view.SearchableView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import wikidata.ui.WikidataLabelsForTests;
import wikidata.ui.WikidataLabels;
import work.QueryContext;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Text sources are edited where the project's declarations are: a text source has its own
 * editor, and the story recipe chooses the project's text sources by name while storing
 * their declaration ids. Before this, the recipe's ids could only be typed, and the field
 * editor showed the recipe as "None".
 */
class TextSourceEditingTest {

    @AfterEach void forgetSeededLabels() {
        WikidataLabelsForTests.reset();
    }

    private static final String TEXT_PASSAGE_RECIPE =
            "One target instance per passage of the work's text sources";
    private static final String GYLFAGINNING =
            "The Prose Edda (1916 translation by Arthur Gilchrist Brodeur)/Gylfaginning";

    private static GeneratedProjectModel project(TextSource text) {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel work = new GeneratedClassModel("Work");
        project.rootClass(work);
        project.addClass(new GeneratedClassModel("Character"));
        GeneratedClassModel story = new GeneratedClassModel("Story");
        story.classKind(ClassKind.SOURCE);
        project.addClass(story);
        story.addField("title", FieldType.TEXT, FieldCardinality.SINGLE);
        story.addField("text", FieldType.TEXT, FieldCardinality.SINGLE);
        story.addField("part", FieldType.TEXT, FieldCardinality.SINGLE);
        story.addField("work", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Work");
        story.addField("characters", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Character");
        work.addField("stories", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Story");
        project.addTextSource(text);
        return project;
    }

    private static TextSource proseEdda() {
        TextSource text = new TextSource("Prose Edda (Brodeur, 1916)");
        text.workQid("Q205882");
        text.pages(List.of(GYLFAGINNING));
        return text;
    }

    @Test void aStoryRecipeChoosesTextSourcesByNameAndStoresTheirIds() {
        TextSource text = proseEdda();
        GeneratedProjectModel project = project(text);
        GeneratedFieldModel stories = project.findClass("Work").fields().getFirst();
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(stories);

        panel.addCandidateEvidenceRecipe(TEXT_PASSAGE_RECIPE);
        OrderedChoiceList<String> sources = panel.textPassageSources();
        JComboBox<?> available = find(sources, JComboBox.class);
        assertEquals("Prose Edda (Brodeur, 1916) — Wikisource (English)", rendered(available, text.declarationId()),
                "the reader chooses a name, never an id");
        available.setSelectedItem(text.declarationId());
        button(sources, "Add").doClick();
        var boxes = panel.textPassageFieldBoxes();
        boxes.get(0).setSelectedItem("text");
        boxes.get(1).setSelectedItem("work");
        boxes.get(2).setSelectedItem("title");
        boxes.get(3).setSelectedItem("part");
        boxes.get(4).setSelectedItem("characters");
        button(panel, "Apply field source").doClick();

        var binding = FieldSourceBindings.bindings(stories, SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        var spec = TextDatasourceProvider.textPassageInstances(binding);
        assertEquals(List.of(text.declarationId()), spec.textSources());
        assertEquals(List.of("text", "work", "title", "part", "characters"),
                List.of(spec.textField(), spec.sourceField(), spec.titleField(), spec.partField(),
                        spec.referencesField()));

        FieldSourcePanel reopened = new FieldSourcePanel();
        reopened.setProjectModel(project);
        reopened.edit(stories);
        assertEquals(List.of(text.declarationId()), reopened.textPassageSources().chosen());
        assertEquals("part", reopened.textPassageFieldBoxes().get(3).getSelectedItem());
        assertEquals("characters", reopened.textPassageFieldBoxes().get(4).getSelectedItem());
    }

    @Test void aTextSourceTheProjectLacksIsShownAsMissingRatherThanBlank() {
        TextSource text = proseEdda();
        GeneratedProjectModel project = project(text);
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(project.findClass("Work").fields().getFirst());
        panel.textPassageSources().show(List.of("decl:gone"), List.of());

        JList<?> chosen = find(panel.textPassageSources(), JList.class);
        assertEquals("decl:gone (not declared or imported here)", rendered(chosen, "decl:gone"));
    }

    @Test void theTextSourceEditorWritesItsDraftOnlyWhenItDiffers() {
        TextSource text = proseEdda();
        TextSourceEditorPanel editor = new TextSourceEditorPanel();
        editor.edit(project(text), text);
        assertFalse(editor.differs(), "showing a text source changes nothing");
        assertFalse(editor.applyEdits());

        find(editor, JTextArea.class).setText(GYLFAGINNING + "\n\n  Second page  \n");
        assertTrue(editor.differs());
        assertTrue(editor.applyEdits());
        assertEquals(List.of(GYLFAGINNING, "Second page"), text.pages());
    }

    @Test void anImportedTextSourceIsNeverWritten() {
        TextSource text = proseEdda();
        text.importedFrom("NorseTexts");
        TextSourceEditorPanel editor = new TextSourceEditorPanel();
        editor.edit(project(text), text);
        find(editor, JTextArea.class).setText("Other page");

        assertFalse(editor.applyEdits());
        assertEquals(List.of(GYLFAGINNING), text.pages());
    }

    @Test void everyTextSourceSiteShowsItsBoundedScopeAndAnExampleWithoutEditingTheDeclaration() {
        var examples = Map.of(TextSource.Site.PERSEUS, "…:3.7.1, …:3.7.2; not fetched",
                TextSource.Site.WIKISOURCE, "Award collection/Preface → one passage for each of its section headings",
                TextSource.Site.WIKIPEDIA, "Award collection → one passage for each of its numbered chapters");
        var locations = Map.of(TextSource.Site.PERSEUS, "urn:cts:greekLit:tlg0012.tlg001.perseus-eng3:3.7",
                TextSource.Site.WIKISOURCE, "Award collection/Preface",
                TextSource.Site.WIKIPEDIA, "Award collection");
        // Every site the editor offers. A cited passage is not authored here: Discovery creates it
        // with its retained passage, so the editor leaves it out of its site list.
        for (var site : java.util.Arrays.stream(TextSource.Site.values())
                .filter(site -> site != TextSource.Site.CITED_PASSAGE).toList()) {
            TextSource text = new TextSource("Example edition");
            text.workQid("Q817383");
            text.site(site);
            text.pages(List.of(locations.get(site)));
            if (site == TextSource.Site.WIKISOURCE) text.division(TextPassages.Division.SECTIONS);
            var editor = new TextSourceEditorPanel();
            editor.edit(project(text), text);

            EditableComponents.setEditable(editor, true);
            selectOverview(editor);
            var overview = (JTextPane) named(editor, "textSource.overview");
            assertFalse(overview.isEditable());
            String shown = overview.getText();
            assertTrue(shown.contains("Form: Cited text passages from " + site.label()));
            assertTrue(shown.contains("Scope: Document or edition, not a corpus-wide search"));
            assertTrue(shown.contains("Work: Q817383"));
            assertTrue(shown.contains(locations.get(site)));
            assertTrue(shown.contains("Support: The wording at the cited location"));
            assertTrue(shown.contains("Permission: If a recipe names this source, Find data review"));
            assertTrue(shown.contains("created only when accepted"));
            String example = shown.lines().filter(line -> line.startsWith("Example:")).findFirst().orElseThrow();
            assertTrue(example.contains(locations.get(site)), example);
            assertTrue(example.contains(examples.get(site)), example);
            assertFalse(editor.differs());
            assertEquals(List.of(locations.get(site)), text.pages());
        }
    }

    @Test void theOverviewShowsAppliedLocationsWithoutDiscardingTheEditorDraft() {
        var text = proseEdda();
        var editor = new TextSourceEditorPanel();
        editor.edit(project(text), text);
        ((JTextArea) named(editor, "textSource.pages")).setText("Draft page");
        ((JComboBox<?>) named(editor, "textSource.division")).setSelectedItem(TextPassages.Division.SECTIONS);

        selectOverview(editor);
        var overview = (JTextPane) named(editor, "textSource.overview");
        assertTrue(overview.getText().contains("Example: " + GYLFAGINNING
                + " → one passage for each of its numbered chapters"));
        assertFalse(overview.getText().contains("Draft page"));
        assertTrue(editor.differs());
        assertEquals(List.of(GYLFAGINNING), text.pages());
        assertTrue(editor.applyEdits());
        assertTrue(overview.getText().contains("Example: Draft page → one passage for each of its section headings"));
    }

    @Test void theOverviewDoesNotInventAnExampleWithoutAValidLocator() {
        var text = new TextSource("Unconfigured edition");
        var project = project(text);
        var editor = new TextSourceEditorPanel();
        editor.edit(project, text);
        selectOverview(editor);
        var overview = (JTextPane) named(editor, "textSource.overview");
        assertTrue(overview.getText().contains("Example: " + text.locatorProblem()));

        text.site(TextSource.Site.PERSEUS);
        text.pages(List.of("not a chapter URN"));
        editor.edit(project, text);
        selectOverview(editor);
        assertTrue(overview.getText().contains("Example: " + text.locatorProblem()));
        assertFalse(overview.getText().contains("illustrative citations"));
    }

    private static void selectOverview(TextSourceEditorPanel editor) {
        var tree = editor.configurationTree();
        var overview = tree.nodes().stream().filter(node -> node.caption().equals("Overview"))
                .findFirst().orElseThrow();
        tree.select(overview.id());
    }

    @Test void browsingAndPreviewUseOneEditionReadAndOnlyAddChangesTheTextSource() throws Exception {
        String edition = "urn:cts:greekLit:tlg0548.tlg001.perseus-eng2";
        String configured = edition + ":2.5";
        String candidate = edition + ":2.6";
        var text = new TextSource("Library");
        text.site(TextSource.Site.PERSEUS);
        text.workQid("Q817383");
        text.pages(List.of(configured));
        var fetched = new AtomicInteger();
        var context = new QueryContext().with(PerseusTextClient.Fetcher.class, uri -> {
            fetched.incrementAndGet();
            return """
                    <TEI xmlns="http://www.tei-c.org/ns/1.0"><text><body xml:base="%s">
                      <div type="edition"><div subtype="book" n="2">
                        <div subtype="chapter" n="5"><div subtype="section" n="1"><p>Configured.</p></div></div>
                        <div subtype="chapter" n="6"><div subtype="section" n="2"><p>Preview this.</p></div></div>
                      </div></div>
                    </body></text></TEI>
                    """.formatted(edition);
        });
        var runner = new SwingQueryRunner(context, null);
        var panel = new AtomicReference<PerseusChapterBrowser>();
        SwingUtilities.invokeAndWait(() -> {
            var editor = new TextSourceEditorPanel();
            editor.edit(project(text), text);
            panel.set(new PerseusChapterBrowser(text, runner, chapter -> {
                assertTrue(editor.addPerseusChapter(chapter));
                assertFalse(editor.addPerseusChapter(chapter), "an already configured citation is not duplicated");
                assertFalse(editor.differs(), "the explicit add is applied, not another unsafe draft");
            }));
            assertEquals(0, fetched.get(), "opening and selection are not acquisition");
            button(panel.get(), "Load chapters").doClick();
        });
        var browser = panel.get();
        awaitEdt(() -> named(browser, "perseus.chapters") != null);
        SwingUtilities.invokeAndWait(() -> {
            var chapters = (SearchableView) named(browser, "perseus.chapters");
            var cards = chapters.cardList().getVirtualList().items();
            assertEquals(configured, ((DynamicViewable) cards.get(0)).getIdentifier());
            assertEquals("Configured", ((DynamicViewable) cards.get(0)).get("Status"));
            assertEquals(candidate, ((DynamicViewable) cards.get(1)).getIdentifier());
            chapters.renderContext().select(cards.get(1));
            assertFalse(button(browser, "Add chapter citation").isEnabled());
            assertEquals(List.of(configured), text.pages());
            button(browser, "Preview chapter").doClick();
        });
        awaitEdt(() -> button(browser, "Add chapter citation").isEnabled());
        SwingUtilities.invokeAndWait(() -> {
            var view = (SearchableView) named(browser, "perseus.sections");
            var section = (DynamicViewable) view.cardList().getVirtualList().items().getFirst();
            assertEquals("Preview this.", section.get("Text"));
            var citation = (LinkedTextSequence) section.get("Citation");
            assertEquals(candidate + ".2", citation.toString());
            assertEquals("https://scaife.perseus.org/reader/" + candidate + ".2/", citation.parts().getFirst().url());
            view.dispose();
            assertEquals(1, fetched.get(), "preview reuses the fetched edition");
            assertEquals(List.of(configured), text.pages(), "preview does not change configuration");
            button(browser, "Add chapter citation").doClick();
        });
        assertEquals(List.of(configured, candidate), text.pages());
    }

    private static void awaitEdt(BooleanSupplier ready) throws Exception {
        var complete = new java.util.concurrent.atomic.AtomicBoolean();
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            SwingUtilities.invokeAndWait(() -> complete.set(ready.getAsBoolean()));
            if (complete.get()) return;
            Thread.sleep(20);
        }
        throw new AssertionError("The chapter browser did not deliver its result");
    }

    @Test void renamingTheSelectedTextKeepsItsPageDraftUntilItIsApplied() {
        TextSource text = proseEdda();
        GeneratedProjectModel project = project(text);
        try (var workbench = new ModelSourceWorkbenchPanel(project)) {
            var tree = connectTree(project, workbench);
            tree.selectTextSource(text);
            var editor = find(workbench, TextSourceEditorPanel.class);
            var pages = find(editor, JTextArea.class);
            pages.setText("Draft page");

            assertTrue(project.renameTextSource(text.name(), "Brodeur's edition"));
            tree.refresh();
            tree.selectTextSource(text);

            assertSame(text, tree.selectedUserObject());
            assertEquals("Draft page", pages.getText());
            assertEquals(List.of(GYLFAGINNING), text.pages());
            assertTrue(workbench.hasUnappliedEdits());
            assertTrue(workbench.applyUnappliedEdits());
            assertEquals(List.of("Draft page"), text.pages());
        }
    }

    @Test void changingTheDraftTargetRefreshesDestinationsAndKeepsCompatibleEdits() {
        TextSource text = proseEdda();
        GeneratedProjectModel project = project(text);
        GeneratedClassModel otherStory = new GeneratedClassModel("OtherStory");
        otherStory.addField("body", FieldType.TEXT, FieldCardinality.SINGLE);
        otherStory.addField("work", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Work");
        project.addClass(otherStory);
        GeneratedFieldModel stories = project.findClass("Work").fields().getFirst();
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.targetClassCandidates(() -> List.of("Story", "OtherStory"));
        panel.edit(stories);
        panel.addCandidateEvidenceRecipe(TEXT_PASSAGE_RECIPE);
        chooseTextSource(panel, text);
        var destinations = panel.textPassageFieldBoxes();
        destinations.get(0).setSelectedItem("text");
        destinations.get(1).setSelectedItem("work");

        var target = find(panel, FieldDefinitionPanel.class).targetTypeBox();
        ((JTextField) target.getEditor().getEditorComponent()).setText("OtherStory");

        assertEquals("Story", stories.entityClassName(), "the target is still a draft");
        assertEquals(List.of(text.declarationId()), panel.textPassageSources().chosen());
        assertEquals("work", destinations.get(1).getSelectedItem());
        assertEquals("text (unavailable for this target)", rendered(destinations.getFirst(), "text"));
        assertEquals("body", destinations.getFirst().getItemAt(1));
        destinations.getFirst().setSelectedItem("body");
        button(panel, "Apply field source").doClick();

        assertEquals("OtherStory", stories.entityClassName());
        var binding = FieldSourceBindings.bindings(stories, SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        assertEquals("body", TextDatasourceProvider.textPassageInstances(binding).textField());
    }

    @Test void aSourceUsedByLinkOpensTheSpecificRecipeOnItsField() {
        TextSource text = proseEdda();
        TextSource other = new TextSource("Another edition");
        GeneratedProjectModel project = project(text);
        project.addTextSource(other);
        var stories = project.findClass("Work").fields().getFirst();
        try (var workbench = new ModelSourceWorkbenchPanel(project)) {
            var tree = connectTree(project, workbench);
            tree.selectField(stories);
            var fieldPanel = find(workbench, FieldSourcePanel.class);
            for (TextSource source : List.of(other, text)) {
                fieldPanel.addCandidateEvidenceRecipe(TEXT_PASSAGE_RECIPE);
                chooseTextSource(fieldPanel, source);
                fieldPanel.textPassageFieldBoxes().get(0).setSelectedItem("text");
                fieldPanel.textPassageFieldBoxes().get(1).setSelectedItem("work");
            }
            button(fieldPanel, "Apply field source").doClick();
            tree.selectTextSource(text);
            var configuration = find(workbench, TextSourceEditorPanel.class).configurationTree();
            var usedBy = configuration.nodes().stream()
                    .filter(node -> node.caption().equals("Used by")).findFirst().orElseThrow();
            assertEquals(1, usedBy.children().size());
            var reference = usedBy.children().getFirst();
            assertTrue(reference.caption().contains("Work.stories"));
            configuration.select(reference.id());
            assertSame(text, workbench.selected(), "selecting a reference only inspects it");
            assertTrue(configuration.openReferenceButton().isEnabled());
            configuration.openReferenceButton().doClick();

            assertSame(stories, workbench.selected());
            assertEquals(reference.referenceTarget(),
                    fieldPanel.configurationTree().selectedNode().bindingSite().bindingSite());
            assertEquals(List.of(text.declarationId()), fieldPanel.textPassageSources().chosen());
            assertTrue(ConfigurationReferenceInventory.of(project)
                    .referencesToTextSource(text).stream()
                    .anyMatch(use -> use.source().equals(reference.referenceTarget())));
        }
    }

    @Test void changingTheSiteDropsPerseusDivisionButPreservesTheMediaWikiDraftUntilApply() {
        TextSource text = proseEdda();
        text.division(TextPassages.Division.SECTIONS);
        var project = project(text);
        var editor = new TextSourceEditorPanel();
        editor.edit(project, text);
        var site = (JComboBox<?>) named(editor, "textSource.site");
        var division = (JComboBox<?>) named(editor, "textSource.division");
        assertTrue(division.isVisible());
        assertEquals(TextPassages.Division.SECTIONS, division.getSelectedItem());

        site.setSelectedItem(TextSource.Site.PERSEUS);
        assertFalse(division.isVisible());
        assertEquals(TextPassages.Division.SECTIONS, text.division(), "inspection doesn't change the model");
        site.setSelectedItem(TextSource.Site.WIKISOURCE);
        assertTrue(division.isVisible());
        assertFalse(editor.differs(), "switching the draft back restores its division");

        site.setSelectedItem(TextSource.Site.PERSEUS);
        ((JTextArea) named(editor, "textSource.pages"))
                .setText("urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:2.5");
        assertTrue(editor.applyEdits());
        assertEquals(TextSource.Site.PERSEUS, text.site());
        assertNull(text.division(), "Apply removes the setting for a site that doesn't use it");
        assertTrue(text.isConfigured());
        assertFalse(editor.differs(), "Apply leaves no unapplied draft");
        editor.edit(project, text);
        assertFalse(division.isVisible());
        assertFalse(editor.differs(), "opening a Perseus source does not manufacture a draft");
    }

    @Test void theTextSourcesSectionShowsOnlyTheSelectionPrompt() {
        TextSource text = proseEdda();
        GeneratedProjectModel project = project(text);
        try (var workbench = new ModelSourceWorkbenchPanel(project)) {
            workbench.edit(text);
            var editor = find(workbench, TextSourceEditorPanel.class);
            assertTrue(editor.configurationTree().isVisible());

            workbench.changeSelection(SingleRootClassModelPanel.ConfigurationSection.TEXT_SOURCES);
            assertFalse(editor.configurationTree().isVisible());
            assertEquals("Select a text source.", find(editor, javax.swing.JLabel.class).getText());
            assertFalse(workbench.hasUnappliedEdits());
        }
    }

    @Test void theWorkUsesTheLabelledWikidataLinkAndTheSharedChangeAndSetActions() {
        TextSource text = proseEdda();
        text.workQid("Q999999991");
        GeneratedProjectModel project = project(text);
        WikidataLabels.seed(Map.of("Q999999991", "Prose Edda"));
        TextSourceEditorPanel editor = new TextSourceEditorPanel();
        editor.edit(project, text);
        var work = find(editor, WikidataSingleIdEditor.class);

        assertEquals("Prose Edda (Q999999991)", work.valueText().shownText());
        assertTrue(work.valueText().getText().contains("https://www.wikidata.org/wiki/Q999999991"));
        work.changeButton().doClick();
        work.draftField().setText("q205874");
        assertFalse(editor.differs(), "Change alone does not set a new QID");
        work.setButton().doClick();
        assertTrue(editor.differs());
        assertEquals("Q999999991", text.workQid());
        assertTrue(editor.applyEdits());
        assertEquals("Q205874", text.workQid());
        work.changeButton().doClick();
        work.draftField().setText("Q5");
        editor.edit(project, text);
        assertFalse(work.draftField().getParent().isVisible(), "loading a declaration closes the inline draft");
        assertEquals("Q205874", work.valueText().plainText());
    }

    private static void chooseTextSource(FieldSourcePanel panel, TextSource text) {
        var sources = panel.textPassageSources();
        find(sources, JComboBox.class).setSelectedItem(text.declarationId());
        button(sources, "Add").doClick();
    }

    private static SingleRootClassModelPanel connectTree(
            GeneratedProjectModel project, ModelSourceWorkbenchPanel workbench) {
        var tree = new SingleRootClassModelPanel(project, true);
        tree.addTreeSelectionListener(event -> {
            Object selection = tree.selectedUserObject();
            if (SingleRootClassModelPanel.isConfigurable(selection)) workbench.changeSelection(selection);
        });
        workbench.onConfigurationNavigation(tree::selectConstruct);
        workbench.afterChange(ignored -> tree.refresh());
        return tree;
    }

    private static String rendered(JComboBox<?> box, Object value) {
        @SuppressWarnings("unchecked") var renderer = (javax.swing.ListCellRenderer<Object>) box.getRenderer();
        return ((javax.swing.JLabel) renderer.getListCellRendererComponent(
                new JList<>(), value, 0, false, false)).getText();
    }

    private static String rendered(JList<?> list, Object value) {
        @SuppressWarnings("unchecked") var renderer = (javax.swing.ListCellRenderer<Object>) list.getCellRenderer();
        return ((javax.swing.JLabel) renderer.getListCellRendererComponent(
                new JList<>(), value, 0, false, false)).getText();
    }

    private static AbstractButton button(Container root, String text) {
        for (Component child : root.getComponents()) {
            if (child instanceof AbstractButton button && text.equals(button.getText())) return button;
            if (child instanceof Container container) {
                try {
                    return button(container, text);
                } catch (AssertionError notHere) {
                    // keep looking
                }
            }
        }
        throw new AssertionError("no button " + text);
    }

    private static Component named(Container root, String name) {
        for (Component child : root.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container childContainer) {
                Component nested = named(childContainer, name);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static <T extends Component> T find(Container root, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof Container container) {
                try {
                    return find(container, type);
                } catch (AssertionError notHere) {
                    // keep looking
                }
            }
        }
        throw new AssertionError("no " + type.getSimpleName());
    }
}
