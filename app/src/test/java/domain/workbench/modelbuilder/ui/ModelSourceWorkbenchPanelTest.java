package domain.workbench.modelbuilder.ui;

import domain.workbench.ui.OrderedChoiceList;

import java.util.List;
import java.util.Map;
import domain.config.EntityBound;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.config.ClassKind;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.FieldSourceType;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.schema.FieldType;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.workbench.ui.DatasourceOperationForm;
import wikidata.ui.WikidataIdText;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.EntityKindRule;
import domain.config.CanonicalSpec;
import domain.config.StatementClassSource;
import domain.config.VocabularySelection;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JCheckBox;
import javax.swing.JEditorPane;
import javax.swing.JFrame;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.UIManager;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ModelSourceWorkbenchPanelTest {

    @Test void declaresAGroupAndCreatesItsMembersFieldFromABlankClass(@TempDir Path directory) throws Exception {
        var model = new GeneratedProjectModel();
        var star = model.rootClass();
        star.className("Star");
        var team = model.getOrCreateClass("SportTeam");
        var population = EntityBound.relation("P31", List.of("Q1"), false);
        star.membership(population);

        SwingUtilities.invokeAndWait(() -> {
            try (var editor = new ModelSourceWorkbenchPanel(model)) {
                editor.editWorkingConfiguration(null, ignored -> { });
                editor.edit(star);
                var group = namedComponent(editor, JCheckBox.class, "class.group");
                var field = namedComponent(editor, JComboBox.class, "class.groupMembersField");
                var name = namedComponent(editor, JTextField.class, "class.newMembersFieldName");
                var memberClass = namedComponent(editor, JComboBox.class, "class.newMembersClass");
                assertTrue(group.isVisible());
                assertFalse(group.isSelected());
                assertFalse(field.isVisible());

                group.doClick();
                assertTrue(field.isVisible());
                assertEquals("members", name.getText());
                assertTrue(namedComponent(editor, JLabel.class, "class.newMembersFieldNote").getText()
                        .contains("by hand"), "a new members field says how it is filled");
                assertTrue(editor.hasUnappliedEdits());
                assertFalse(editor.applyUnappliedEdits(), "the draft needs a member class");
                assertNull(star.groupSpec());
                assertTrue(star.fields().isEmpty());

                name.setText("teams");
                memberClass.setSelectedItem(team.className());
                assertTrue(editor.applyUnappliedEdits());
                assertEquals("teams", field.getSelectedItem());
                assertTrue(group.isSelected());
                assertFalse(editor.hasUnappliedEdits());
            }
        });

        var store = new GeneratedProjectModelStore();
        var file = directory.resolve("stars.model.json").toFile();
        store.save(model, file);
        var reopened = store.load(file).rootClass();
        assertEquals(ClassKind.SOURCE, reopened.classKind());
        assertEquals(population, reopened.membership());
        assertEquals("teams", reopened.groupSpec().membersField());
        assertEquals(1, reopened.fields().size());
        var members = reopened.fields().getFirst();
        assertEquals("teams", members.name());
        assertEquals(team.declarationId(), members.entityDeclarationId());
        assertEquals(FieldType.ENTITY, members.type());
        assertEquals(FieldCardinality.COLLECTION, members.cardinality());
        assertEquals(FieldSourceType.MANUAL, members.mapping().sourceType());
    }

    @Test void aGroupWithSeveralEligibleFieldsRequiresAnExplicitChoice() throws Exception {
        var model = new GeneratedProjectModel();
        var team = model.rootClass();
        team.className("SportTeam");
        team.addField("coaches", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName(model.getOrCreateClass("Person").className());
        team.addField("venues", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName(model.getOrCreateClass("Venue").className());

        SwingUtilities.invokeAndWait(() -> {
            try (var editor = new ModelSourceWorkbenchPanel(model)) {
                editor.editWorkingConfiguration(null, ignored -> { });
                editor.edit(team);
                namedComponent(editor, JCheckBox.class, "class.group").doClick();
                var members = namedComponent(editor, JComboBox.class, "class.groupMembersField");
                assertEquals("(choose a field)", members.getSelectedItem());
                assertFalse(editor.applyUnappliedEdits());
                assertNull(team.groupSpec());
                assertTrue(editor.hasUnappliedEdits());

                members.setSelectedItem("venues");
                assertTrue(editor.applyUnappliedEdits());
                assertEquals("venues", team.groupSpec().membersField());
                assertEquals(2, team.fields().size());
            }
        });
    }

    @Test void theMembersPickerTracksTheDraftSuperclass() throws Exception {
        var model = new GeneratedProjectModel();
        var star = model.rootClass();
        star.className("Star");
        var team = model.getOrCreateClass("SportTeam");
        team.addField("coaches", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName(model.getOrCreateClass("Person").className());
        var school = model.getOrCreateClass("School");
        school.addField("teachers", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Person");

        SwingUtilities.invokeAndWait(() -> {
            try (var editor = new ModelSourceWorkbenchPanel(model)) {
                editor.editWorkingConfiguration(null, ignored -> { });
                editor.edit(star);
                var superclass = namedComponent(editor, JComboBox.class, "class.superclass");
                var members = namedComponent(editor, JComboBox.class, "class.groupMembersField");
                superclass.setSelectedItem(team.className());
                namedComponent(editor, JCheckBox.class, "class.group").doClick();
                assertEquals("coaches", members.getSelectedItem());
                assertEquals("", star.baseClassName());

                superclass.setSelectedItem(school.className());
                assertEquals("(choose a field)", members.getSelectedItem());
                members.setSelectedItem("coaches");
                assertEquals("(choose a field)", members.getSelectedItem());
                members.setSelectedItem("teachers");
                assertTrue(editor.applyUnappliedEdits());
                assertEquals("School", star.baseClassName());
                assertEquals("teachers", star.groupSpec().membersField());
                assertTrue(star.fields().isEmpty(), "an inherited membership field is reused");
            }
        });
    }

    @Test void reviewMovesTheActualFieldEditorAndReturnsItWhenEitherWindowCloses() throws Exception {
        var host = new AtomicReference<ModelSourceWorkbenchPanel>();
        var editor = new AtomicReference<FieldSourcePanel>();
        var dock = new AtomicReference<Container>();
        var review = new AtomicReference<JDialog>();
        var floating = new AtomicReference<JDialog>();
        SwingUtilities.invokeAndWait(() -> {
            var model = new GeneratedProjectModel();
            var owner = model.rootClass();
            owner.className("DeityGroup");
            var workingField = owner.addField("workingField", FieldType.TEXT, FieldCardinality.SINGLE);
            var saved = model.copy();
            var savedField = saved.rootClass().addField("savedField", FieldType.ENTITY, FieldCardinality.COLLECTION);
            savedField.entityClassName(saved.getOrCreateClass("Deity").className());
            listedMembersSource(savedField);
            FieldSourceBindings.synchronizeForSave(saved);
            host.set(new ModelSourceWorkbenchPanel(model));
            host.get().edit(workingField);
            editor.set(component(host.get(), FieldSourcePanel.class));
            dock.set(editor.get().getParent());
            review.set(process.swing.Dialogs.reviewDialog(null, "Review membership"));
            var reviewContent = new JPanel();
            review.get().setContentPane(reviewContent);
            review.get().addNotify();

            host.get().openSavedFieldConfiguration(reviewContent, saved, savedField, "Saved settings");
            var child = (JDialog) SwingUtilities.getWindowAncestor(editor.get());
            assertSame(review.get(), child.getOwner());
            assertNotSame(dock.get(), editor.get().getParent());
            var tabs = (JTabbedPane) editor.get().getParent();
            assertEquals(List.of("Configuration", "Explanation"),
                    List.of(tabs.getTitleAt(0), tabs.getTitleAt(1)));
            assertSame(editor.get(), tabs.getComponentAt(0));
            assertSame(editor.get().explanationView(), tabs.getComponentAt(1));
            String explanation = component((Container) tabs.getComponentAt(1), JEditorPane.class).getText();
            assertTrue(explanation.contains("Field: DeityGroup.savedField"), explanation);
            assertFalse(explanation.contains("Effective class:"), explanation);
            assertEquals("DeityGroup.savedField", editor.get().relationRouteTargetName());
            var relationships = component(component(editor.get(), DatasourceOperationForm.class), WikidataIdText.class);
            assertTrue(relationships.isShowing(), "the Configuration tab lists the saved relationships immediately");
            assertTrue(relationships.plainText().contains("Listed members (Group-side list): This record → P527"));
            assertFalse(anyEditableText(editor.get()));
            assertSame(workingField, host.get().selected());

            host.get().openSavedFieldConfiguration(reviewContent, saved, savedField, "Saved settings");
            assertSame(child, SwingUtilities.getWindowAncestor(editor.get()));
            child.dispatchEvent(new WindowEvent(child, WindowEvent.WINDOW_CLOSING));
            assertSame(dock.get(), editor.get().getParent());
            assertEquals("DeityGroup.workingField", editor.get().relationRouteTargetName());
            var mainTabs = component(host.get(), JTabbedPane.class);
            String restored = component((Container) mainTabs.getComponentAt(1), JEditorPane.class).getText();
            assertTrue(restored.contains("Field: DeityGroup.workingField"), restored);

            host.get().openSavedFieldConfiguration(reviewContent, saved, savedField, "Saved settings");
            floating.set((JDialog) SwingUtilities.getWindowAncestor(editor.get()));
            review.get().dispose();
        });
        SwingUtilities.invokeAndWait(() -> {
            try {
                assertFalse(floating.get().isDisplayable());
                assertSame(dock.get(), editor.get().getParent());
                assertEquals("DeityGroup.workingField", editor.get().relationRouteTargetName());
            } finally {
                review.get().dispose();
                host.get().close();
            }
        });
    }

    @Test void configurationAndExplanationDescribeOnlyTheSelectedConstruct() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var model = new GeneratedProjectModel();
            var group = model.rootClass();
            group.className("DeityGroup");
            var deity = model.getOrCreateClass("Deity");
            var members = group.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);
            members.entityClassName(deity.className());
            group.groupSpec(new domain.config.GroupClassSpec("members"));
            members.corroboratedMembership(true);
            listedMembersSource(members);
            try (var host = new ModelSourceWorkbenchPanel(model)) {
                host.edit(group);
                var tabs = component(host, JTabbedPane.class);
                var explanation = (Container) tabs.getComponentAt(tabs.indexOfTab("Explanation"));
                String clazz = component(explanation, JEditorPane.class).getText();
                assertTrue(clazz.contains("Effective class: DeityGroup"), clazz);

                host.edit(members);
                var configuration = (Container) tabs.getComponentAt(tabs.indexOfTab("Configuration"));
                assertFalse(javax.swing.SwingUtilities.isDescendingFrom(
                        component(host, FieldSourcePanel.class).explanationView(), configuration));
                String field = component(explanation, JEditorPane.class).getText().replaceAll("\\s+", " ");
                assertTrue(field.contains("Field: DeityGroup.members"), field);
                assertTrue(field.contains("Agreement and group-side lists decide; review the rest"), field);
                assertTrue(field.contains("Applied source for DeityGroup.members"), field);
                assertFalse(field.contains("Effective class:"), field);
            }
        });
    }

    private static void listedMembersSource(domain.config.GeneratedFieldModel field) {
        FieldSourceBindings.put(field, new SourceBinding(
                SourceBindingTarget.fieldValue("DeityGroup", field.name(), SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe(WikidataDatasourceProvider.ID, WikidataDatasourceProvider.RELATION_ROUTES,
                        Map.of(WikidataDatasourceProvider.ROUTES_PARAMETER, """
                                [{"id":"list","label":"Listed members","steps":[
                                  {"relation":"P527","direction":"OUTGOING"}],"membershipClaimKind":"GROUP_LIST"}]
                                """))));
    }

    @Test void toWindowMovesTheLiveConfigurationAndBackReturnsTheSameTabs() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var model = new GeneratedProjectModel();
            var group = model.rootClass();
            group.className("DeityGroup");
            var owner = new JFrame("Project");
            try (var host = new ModelSourceWorkbenchPanel(model)) {
                owner.setContentPane(host);
                host.edit(group);
                var tabs = component(host, JTabbedPane.class);
                tabs.setSelectedIndex(tabs.indexOfTab("Explanation"));
                var originalParent = tabs.getParent();
                namedComponent(host, JButton.class, "detachable.toWindow").doClick();
                var window = (JDialog) SwingUtilities.getWindowAncestor(tabs);
                assertSame(owner, window.getOwner());
                assertTrue(window.getTitle().contains("DeityGroup"));
                assertEquals("Explanation", tabs.getTitleAt(tabs.getSelectedIndex()));
                namedComponent(window, JButton.class, "detachable.window.back").doClick();
                assertSame(originalParent, tabs.getParent());
                assertSame(owner, SwingUtilities.getWindowAncestor(tabs));
            } finally {
                owner.dispose();
            }
        });
    }

    @Test void choosingGraphKindCreatesAGraphClassAndOpensItsEditor() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel positionGraph = new GeneratedClassModel("PositionGraph");
        model.addClass(positionGraph);
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        panel.edit(positionGraph);

        classKindBox(panel).setSelectedItem(domain.config.ClassKind.GRAPH);

        assertEquals(domain.config.ClassKind.GRAPH, positionGraph.classKind());
        assertNull(positionGraph.graphSource(),
                "choosing the kind must not invent a start node before Apply graph");
        assertSame(positionGraph,
                component(panel, GraphConstraintsPanel.class).editing());
        assertTrue(component(panel, GraphConstraintsPanel.class).isVisible());
    }

    /**
     * Abandoning the Graph kind leaves the class, and the selector, as they were.
     *
     * <p>Becoming a graph class costs a class its own population — {@code
     * classKind(GRAPH)} clears the statement source, the population query, the seeds and
     * the membership rule, because a graph class is populated by its traversal. Owned
     * asks before doing that; Graph did it on the gesture. So choosing Graph on Position
     * to see what it was made Position a graph class: the combo read "Graph class" over
     * a class whose P31 membership had gone, with nothing to undo it.
     */
    @Test void abandoningTheGraphKindLeavesTheClassAndTheSelectorAlone() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel position = new GeneratedClassModel("Position");
        position.membership(domain.config.EntityBound.relation(
                "P31", java.util.List.of("Q114962596"), false));
        model.addClass(position);
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        panel.graphKindConfirmation(question -> {
            assertTrue(question.contains("its membership rule"),
                    "the question names what the class gives up: " + question);
            return false;
        });
        panel.edit(position);

        classKindBox(panel).setSelectedItem(domain.config.ClassKind.GRAPH);

        assertEquals(domain.config.ClassKind.SOURCE, position.classKind(),
                "a cancelled kind change is not a kind change");
        assertTrue(position.membership().bounded(),
                "and the population it would have cost is still there");
        assertEquals(domain.config.ClassKind.SOURCE,
                classKindBox(panel).getSelectedItem(),
                "the selector goes back to the kind the class actually is");
    }

    /** Confirmed, it proceeds — and a class with nothing to lose is not asked at all. */
    @Test void aClassWithNoPopulationOfItsOwnBecomesAGraphClassWithoutAQuestion() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel fresh = new GeneratedClassModel("PositionRelevance");
        model.addClass(fresh);
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        panel.graphKindConfirmation(question -> {
            throw new AssertionError("nothing is lost, so nothing is asked: " + question);
        });
        panel.edit(fresh);

        classKindBox(panel).setSelectedItem(domain.config.ClassKind.GRAPH);

        assertEquals(domain.config.ClassKind.GRAPH, fresh.classKind());
    }

    @Test void enablingTheWorkbenchDoesNotReopenAnImportedClassOrItsFields() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel local = new GeneratedClassModel("Nominee");
        model.rootClass(local);
        GeneratedClassModel imported = new GeneratedClassModel("Name");
        imported.importedFrom("Person");
        imported.alias("Structured name");
        var familyName = imported.addField(
                "familyName", FieldType.ENTITY, FieldCardinality.SINGLE);
        familyName.mapping().propertyPid("P734");
        model.addClass(imported);

        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        panel.edit(imported);
        panel.setEditingEnabled(true); // process/domain refresh: the former regression
        assertFalse(anyEditableText(component(panel, ClassSourcePanel.class)),
                "class name, alias and membership remain owned by the imported model");
        JTextComponent importedName = textContaining(
                component(panel, ClassSourcePanel.class), "Name");
        if (UIManager.getColor("TextField.inactiveBackground") != null) {
            assertEquals(UIManager.getColor("TextField.inactiveBackground"),
                    importedName.getBackground(),
                    "read-only text uses the platform's inactive appearance");
        }

        panel.edit(familyName);
        panel.setEditingEnabled(true);
        assertFalse(anyEditableText(component(panel, FieldSourcePanel.class)),
                "field name and property remain owned by the imported model");

        panel.edit(local);
        panel.setEditingEnabled(true);
        assertTrue(anyEditableText(component(panel, ClassSourcePanel.class)),
                "moving back to a local declaration restores its editor");
    }

    @Test void readOnlyTextRestoresItsOriginalAppearanceWhenUnlocked() {
        JTextField text = new JTextField("value");
        java.awt.Color originalBackground = text.getBackground();
        java.awt.Color originalForeground = text.getForeground();

        EditableComponents.setEditable(text, false);
        assertFalse(text.isEditable());
        EditableComponents.setEditable(text, true);

        assertTrue(text.isEditable());
        assertEquals(originalBackground, text.getBackground());
        assertEquals(originalForeground, text.getForeground());
    }

    @Test void unlockingAContainerDoesNotOpenDeclaredReadOnlyText() {
        JTextField name = new JTextField("Position");
        EditableComponents.keepReadOnly(name);

        EditableComponents.setEditable(name, false);
        EditableComponents.setEditable(name, true);

        assertFalse(name.isEditable(),
                "an informational field stays read-only when its editor is unlocked");
    }

    private static boolean anyEditableText(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JTextComponent text && text.isEditable()) return true;
            if (child instanceof Container container && anyEditableText(container)) return true;
        }
        return false;
    }

    private static JTextComponent textContaining(Container root, String value) {
        for (Component child : root.getComponents()) {
            if (child instanceof JTextComponent text && value.equals(text.getText())) {
                return text;
            }
            if (child instanceof Container container) {
                try { return textContaining(container, value); }
                catch (AssertionError ignored) { }
            }
        }
        throw new AssertionError("No text component contains " + value);
    }

    @Test void theDomainNodeHasAnOverviewRatherThanAStaleClassEditor() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.name("NobelPrizes");
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);

        panel.edit(model);

        assertSame(model, panel.selected());
        DomainOverviewPanel overview = component(panel, DomainOverviewPanel.class);
        assertTrue(overview.isVisible());
    }

    @Test void anExistingProjectCanBeChangedFromDomainToModelInItsOverview() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        int[] changes = { 0 };
        panel.afterChange(ignored -> changes[0]++);
        panel.edit(model);

        JComboBox<?> kind = namedComponent(panel, JComboBox.class, "project.kind");
        kind.setSelectedItem(GeneratedProjectModel.ProjectKind.MODEL);

        assertEquals(GeneratedProjectModel.ProjectKind.MODEL, model.projectKind());
        assertEquals(1, changes[0]);
    }

    @Test void modelsAndDomainsUseOneInstancePersistenceWorkflow() throws Exception {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/domain/workbench/modelbuilder/ui/ModelBuilderFrame.java"));

        assertFalse(source.contains("saveModelOnly"),
                "model instances must not be bypassed by a configuration-only save path");
        // That only serving registration differs is ProjectSaveTest's to show, by what
        // a save of each kind writes; here, that both kinds save through that operation.
        assertTrue(source.contains("domain.build.ProjectSave.plan("),
                "models and domains save through the one save operation");
    }

    private static <T extends Component> T namedComponent(
            Container root, Class<T> type, String name) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child) && name.equals(child.getName())) return type.cast(child);
            if (child instanceof Container container) {
                try { return namedComponent(container, type, name); }
                catch (AssertionError ignored) { }
            }
        }
        throw new AssertionError("No " + type.getSimpleName() + " named " + name);
    }

    @Test void aVocabularyUsesTheConfigurationAreaRatherThanAnExternalWindow() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        VocabularySelection categories = new VocabularySelection("Categories");
        model.addSelection(categories);
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        SelectionViewerPanel editor = new SelectionViewerPanel(model, null, null);
        panel.selectionEditor(editor);

        panel.edit(categories);

        assertSame(categories, panel.selected());
        assertTrue(editor.isVisible(), "the vocabulary editor is the visible config card");
        assertEquals(0, buttonsNamed(editor, "New", "Rename", "Delete"),
                "structural vocabulary actions belong to the model tree");
    }

    private static int buttonsNamed(Container root, String... names) {
        java.util.Set<String> wanted = java.util.Set.of(names);
        int count = 0;
        for (Component child : root.getComponents()) {
            if (child instanceof javax.swing.JButton button
                    && wanted.contains(button.getText())) count++;
            if (child instanceof Container container) count += buttonsNamed(container, names);
        }
        return count;
    }

    @Test void explorerToolsAreGroupedByDatasourceAndProgrammaticNavigationStillWorks() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel root = new GeneratedClassModel("Root");
        model.addClass(root);
        model.rootClass(root);
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);

        JTabbedPane sources = (JTabbedPane) panel.helperTools();
        assertEquals(2, sources.getTabCount());
        assertEquals("Wikidata", sources.getTitleAt(0));
        assertEquals("Wikipedia", sources.getTitleAt(1));

        panel.showProperties();
        assertEquals("Wikidata", sources.getTitleAt(sources.getSelectedIndex()));
        JTabbedPane wikidata = (JTabbedPane) sources.getSelectedComponent();
        assertEquals("Properties", wikidata.getTitleAt(wikidata.getSelectedIndex()));
        int entityRelations = wikidata.indexOfTab("Entity relations");
        assertTrue(entityRelations >= 0, "Entity relations tab is present");
        assertInstanceOf(EntityRelationDiscoveryPanel.class,
                wikidata.getComponentAt(entityRelations));
        int subclasses = wikidata.indexOfTab("Membership");
        assertTrue(subclasses >= 0, "membership discovery belongs to Explorer tools");
        assertInstanceOf(SubclassDiscoveryPanel.class,
                wikidata.getComponentAt(subclasses));
        int discover = wikidata.indexOfTab("Discover");
        assertTrue(discover >= 0);
        JTabbedPane discoveryKinds = tabbedPaneContaining(
                (Container) wikidata.getComponentAt(discover), "Relation routes");
        assertInstanceOf(RelationRouteDiscoveryPanel.class,
                discoveryKinds.getComponentAt(discoveryKinds.indexOfTab("Relation routes")));
    }

    private static JTabbedPane tabbedPaneContaining(Container root, String title) {
        for (Component child : root.getComponents()) {
            if (child instanceof JTabbedPane tabs && tabs.indexOfTab(title) >= 0) return tabs;
            if (child instanceof Container container) {
                try {
                    return tabbedPaneContaining(container, title);
                } catch (AssertionError ignored) { }
            }
        }
        throw new AssertionError("No tab named " + title);
    }

    @Test void aDiscoveredSubclassIsAddedOnlyByTheExplicitExplorerAction()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel position = new GeneratedClassModel("Position");
        position.membership(EntityBound.relation(
                "P31", List.of("Q4164871"), true));
        model.rootClass(position);
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        panel.edit(position);

        SubclassDiscoveryPanel explorer = panel.subclassDiscoveryPanel();
        explorer.acceptSubtypes(List.of(new wikidata.explore.query.result.MembershipTypeCandidate(
                "Q189290", "historical position",
                wikidata.explore.query.result.MembershipTypeCandidate.Origin.DIRECT_SUBTYPE,
                "Q4164871", 0, 0, 0, 84320, List.of())));
        SwingUtilities.invokeAndWait(() -> { });

        assertEquals(List.of("Q4164871"), position.membership().qids(),
                "viewing discovery results must not alter Source configuration");
        SwingUtilities.invokeAndWait(() -> {
            explorer.selectRows(1);
            explorer.addSelectedRows();
        });

        assertEquals(List.of("Q4164871", "Q189290"), position.membership().qids());
        assertEquals("P31", position.membership().relationPid());
        assertTrue(position.membership().includeDescendants(),
                "adding a target must preserve the configured closure choice");
    }

    @Test void editsSurviveNavigatingToAnotherModelNode() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        holding.statementSource(new StatementClassSource("P39"));
        holding.addField("position", FieldType.ENTITY, FieldCardinality.SINGLE);
        // A statement class states its key; nothing chooses one for it. This is what
        // the editor offers — the triple's own components — accepted explicitly.
        holding.canonical().keyFields().addAll(
                domain.config.StatementIdentity.structuralKey(holding));
        model.addClass(holding);
        model.rootClass(holding);
        GeneratedClassModel person = new GeneratedClassModel("Person");
        model.addClass(person);

        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        panel.edit(holding);
        // The DISPLAY-NAME combo by name, not "whichever combo contains position". The
        // identity editor offers the same field names, so a content search finds
        // whichever was added to the layout first — which is a property of the layout,
        // not of what this test is about.
        nameByField(panel, "position");
        panel.changeSelection(person);

        assertEquals(CanonicalSpec.DisplayNameMode.FIELD,
                holding.canonical().displayNameMode());
        assertEquals("position", holding.canonical().displayNameField());
    }

    @Test void modelRefreshDuringCommitDoesNotReenterSelectionChange() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        holding.statementSource(new StatementClassSource("P39"));
        holding.addField("position", FieldType.ENTITY, FieldCardinality.SINGLE);
        model.addClass(holding);
        model.rootClass(holding);
        GeneratedClassModel person = new GeneratedClassModel("Person");
        model.addClass(person);

        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        panel.edit(holding);
        AtomicInteger refreshes = new AtomicInteger();
        panel.afterChange(ignored -> {
            refreshes.incrementAndGet();
            // Mirrors ModelBuilderFrame.modelChanged(): refreshing the tree fires its
            // selection listener while the previous editor is still being committed.
            panel.changeSelection(person);
        });

        panel.changeSelection(person);

        assertEquals(1, refreshes.get());
    }

    @Test void confirmedDomainReplacementDoesNotCommitTheOldEditor() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel oldClass = new GeneratedClassModel("OldDomainClass");
        model.rootClass(oldClass);
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        panel.edit(oldClass);
        AtomicInteger commits = new AtomicInteger();
        panel.afterChange(ignored -> commits.incrementAndGet());

        panel.abandonEdits();
        GeneratedProjectModel replacement = new GeneratedProjectModel();
        GeneratedClassModel mythology = new GeneratedClassModel("Mythology");
        replacement.rootClass(mythology);
        replacement.addSelection(new VocabularySelection("Categories"));
        model.copyContentsFrom(replacement);
        panel.changeSelection(model.rootClass());

        assertEquals(0, commits.get(),
                "a tree event after replacement must not flush the old domain editor");
        assertSame(mythology, panel.selected());
    }

    @Test void removingTheSelectedClassDoesNotCommitItsOrphanedEditor() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel root = new GeneratedClassModel("Root");
        GeneratedClassModel laureate = new GeneratedClassModel("Laureate");
        model.rootClass(root);
        model.addClass(laureate);
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        panel.edit(laureate);
        AtomicInteger commits = new AtomicInteger();
        panel.afterChange(ignored -> commits.incrementAndGet());

        model.removeClass(laureate);
        panel.changeSelection(root);

        assertEquals(0, commits.get(),
                "tree navigation after remove must not apply the removed class");
        assertSame(root, panel.selected());
    }

    @SuppressWarnings("unchecked")
    private static JComboBox<String> comboContaining(Container root, String item) {
        for (Component component : root.getComponents()) {
            if (component instanceof JComboBox<?> combo) {
                for (int i = 0; i < combo.getItemCount(); i++) {
                    if (item.equals(combo.getItemAt(i))) {
                        return (JComboBox<String>) combo;
                    }
                }
            }
            if (component instanceof Container child) {
                try {
                    return comboContaining(child, item);
                } catch (AssertionError ignored) {
                    // Continue with the next branch of the component tree.
                }
            }
        }
        throw new AssertionError("No combo contains " + item);
    }

    /** Sampling asks what the selected class produces — it compiles that class and runs
     * its production route. The Explorer tools ask Wikidata about things the model does
     * not contain yet, which is the opposite question, so the sample belongs beside the
     * class's editor and explanation. Asserting the SIBLING tab titles is what makes
     * this a guard: moving the panel back under the Explorer fails it. */
    @Test void theSampleSitsBesideTheExplanationRatherThanAmongTheExplorerTools() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel history = new GeneratedClassModel("History");
        model.addClass(history);
        model.rootClass(history);

        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);

        JTabbedPane hosting = tabsHosting(panel, panel.samplePanel());
        assertEquals("Sample", hosting.getTitleAt(
                hosting.indexOfComponent(panel.samplePanel())));
        assertTrue(titles(hosting).contains("Explanation"),
                "the sample should sit with the class's own panels, but its siblings are "
                        + titles(hosting));
        assertTrue(titles(hosting).contains("Configuration"),
                "the sample should sit with the class's own panels, but its siblings are "
                        + titles(hosting));
    }

    /** The tabbed pane a component is a direct tab of. */
    private static JTabbedPane tabsHosting(Container root, Component tab) {
        for (Component child : root.getComponents()) {
            if (child instanceof JTabbedPane tabs
                    && tabs.indexOfComponent(tab) >= 0) return tabs;
            if (child instanceof Container container) {
                try { return tabsHosting(container, tab); }
                catch (AssertionError ignored) { }
            }
        }
        throw new AssertionError("No tabbed pane hosts " + tab.getClass().getSimpleName());
    }

    private static java.util.List<String> titles(JTabbedPane tabs) {
        java.util.List<String> titles = new java.util.ArrayList<>();
        for (int i = 0; i < tabs.getTabCount(); i++) titles.add(tabs.getTitleAt(i));
        return titles;
    }

    /**
     * Which editor shows a class is decided once, and the same decision says which
     * editor a flush writes. It was decided three ways: showing asked whether a
     * statement's property was filled in, flushing switched on the stored kind, and
     * the kind switcher hand-wrote a third chain. A statement class with no property
     * yet was shown in the Source editor and flushed through the Statement one.
     */
    @Test void aStatementClassWithoutItsPropertyIsShownInTheStatementEditor() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel nomination = new GeneratedClassModel("Nomination");
        nomination.statementSource(new StatementClassSource("", ""));
        nomination.classKind(domain.config.ClassKind.STATEMENT);
        model.rootClass(nomination);
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);

        panel.edit(nomination);

        assertTrue(component(panel, StatementSourcePanel.class).isVisible(),
                "the stored kind decides the editor, not whether a property is filled in");
        assertFalse(component(panel, ClassSourcePanel.class).isVisible());
    }

    /** Switching kind flushes the editor that is showing the class first. The switcher
     *  chose it by its own chain — a statement's filled-in property, then ownership —
     *  so a statement class with no property yet flushed the Source editor, and what
     *  was typed into the Statement editor was lost when the kind changed. */
    @Test void switchingKindKeepsWhatWasTypedIntoTheShowingEditor() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel nomination = new GeneratedClassModel("Nomination");
        nomination.statementSource(new StatementClassSource("", ""));
        nomination.classKind(domain.config.ClassKind.STATEMENT);
        model.rootClass(nomination);
        ModelSourceWorkbenchPanel panel = new ModelSourceWorkbenchPanel(model);
        panel.edit(nomination);

        aliasField(component(component(panel, StatementSourcePanel.class),
                ClassHeaderEditor.class)).setText("Nominations");
        kindBox(panel).setSelectedItem(domain.config.ClassKind.AGGREGATE);

        assertSame(domain.config.ClassKind.AGGREGATE, nomination.classKind());
        assertEquals("Nominations", nomination.alias());
    }

    @SuppressWarnings("unchecked")
    private static JComboBox<domain.config.ClassKind> kindBox(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JComboBox<?> box && box.getItemCount() > 0
                    && box.getItemAt(0) instanceof domain.config.ClassKind) {
                return (JComboBox<domain.config.ClassKind>) box;
            }
            if (child instanceof Container container) {
                JComboBox<domain.config.ClassKind> found = kindBox(container);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** The header's second text field is the alias; the first, the class name, is
     *  shown read-only. */
    private static JTextField aliasField(Container header) {
        List<JTextField> fields = new java.util.ArrayList<>();
        collectTextFields(header, fields);
        return fields.get(1);
    }

    private static void collectTextFields(Container root, List<JTextField> out) {
        for (Component child : root.getComponents()) {
            if (child instanceof JTextField field) out.add(field);
            else if (child instanceof Container container) collectTextFields(container, out);
        }
    }

    private static <T extends Component> T component(Container root, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof Container container) {
                try { return component(container, type); }
                catch (AssertionError ignored) { }
            }
        }
        throw new AssertionError("No " + type.getSimpleName());
    }

    @SuppressWarnings("unchecked")
    private static JComboBox<domain.config.ClassKind> classKindBox(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JComboBox<?> box && box.getItemCount() > 0
                    && box.getItemAt(0) instanceof domain.config.ClassKind) {
                return (JComboBox<domain.config.ClassKind>) box;
            }
            if (child instanceof Container nested) {
                try { return classKindBox(nested); }
                catch (AssertionError ignored) { }
            }
        }
        throw new AssertionError("No class-kind selector");
    }

    @Test void aFieldSampleUsesItsDeclaringClassRatherThanTheProjectRoot() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel history = new GeneratedClassModel("History");
        model.addClass(history);
        model.rootClass(history);
        GeneratedClassModel person = new GeneratedClassModel("Person");
        person.membership(EntityBound.relation("P31", List.of("Q5"), false));
        var spouse = person.addField(
                "spouse", FieldType.ENTITY, FieldCardinality.SINGLE);
        spouse.mapping().propertyPid("P26");
        model.addClass(person);

        assertEquals(person,
                ModelSourceWorkbenchPanel.fieldSampleContext(model, spouse).ownerClass());
        assertEquals("Q5",
                ModelSourceWorkbenchPanel.fieldSampleContext(model, spouse).ownerTypeQid());
    }

    @Test void aFieldSampleUsesAnEvidenceDerivedKindAsItsPopulation() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel person = new GeneratedClassModel("Person");
        var type = person.addField("type", FieldType.ENTITY, FieldCardinality.COLLECTION);
        type.mapping().propertyPid("P31");
        model.addClass(person);
        model.addEntityKindRule(new EntityKindRule("Person", java.util.List.of("Q5")));

        assertEquals("Q5",
                ModelSourceWorkbenchPanel.fieldSampleContext(model, type).ownerTypeQid());
    }

    /**
     * Names the edited class by one of its fields, through the shared editor.
     *
     * <p>Both controls, because the mode is stored rather than inferred from whether a
     * field happens to be selected: choosing a field while the class is named by its
     * label says which field to use IF it is named by a field, and nothing more.
     */
    /**
     * Names the edited class by one of its fields.
     *
     * <p>A name is an ordered list of fields now, the same control the key uses, so
     * naming by one field is a list of one — not a mode plus a field box.
     */
    @SuppressWarnings("unchecked")
    private static void nameByField(ModelSourceWorkbenchPanel panel, String field) {
        try {
            DisplayNameEditor editor = component(
                    component(panel, StatementSourcePanel.class),
                    DisplayNameEditor.class);
            OrderedChoiceList<String> fields =
                    (OrderedChoiceList<String>) box(editor, "fields");
            fields.show(java.util.List.of(field), java.util.List.of(field));
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static Object box(DisplayNameEditor editor, String name)
            throws ReflectiveOperationException {
        java.lang.reflect.Field field = DisplayNameEditor.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(editor);
    }
}
