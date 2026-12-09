package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.build.GenerationPipeline;
import domain.compile.transform.ModelInverts;
import domain.compile.transform.ProductCompiler;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GroupClassSpec;
import domain.datasource.schema.FieldType;
import domain.provenance.InstanceSources;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import domain.workbench.execution.GenerationRunState;
import objectview.Viewable;
import objectview.demo.MultiView;
import objectview.field.FieldPath;
import objectview.field.FieldProperties;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import objectview.render.Card;
import objectview.render.CollectionHeader;
import objectview.render.GroupMembersView;
import objectview.render.GroupView;
import objectview.render.TextBlock;
import objectview.render.TextRow;
import objectview.search.MultiSearchBar;
import objectview.view.SearchableView;
import objectview.virtual.VirtualizedCardList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import process.swing.DetachablePanel;
import wikidata.explore.query.result.ObjectQueryResult;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.border.TitledBorder;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import javax.swing.tree.DefaultMutableTreeNode;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowEvent;
import java.awt.event.MouseEvent;
import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class GroupInstancesPresentationTest {
    @ParameterizedTest
    @ValueSource(strings = {"Canidae", "Mammals"})
    void aSpeciesCanOpenItsSubspeciesBranchAndRemainAnOrdinaryMember(String project, @TempDir File directory)
            throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var model = new GeneratedProjectModelStore().load(storage.modelFileOf(project));
        boolean combined = "Mammals".equals(project);
        String cards = model.rootClass().className();
        var genus = instance("Q12061410", "Taxon", "Lycaon");
        var species = instance("Q173651", cards, "African wild dog");
        var subspecies = instance("Q20907543", combined ? cards : "Taxon", "Cape wild dog");
        species.put("parentTaxa", List.of(genus));
        subspecies.put("parentTaxa", List.of(species));
        var pool = List.of(genus, species, subspecies);
        ModelInverts.apply(model, pool, null);
        var domain = ProductCompiler.compile(model, pool);
        assertEquals(combined ? List.of("Q173651", "Q20907543") : List.of("Q173651"), domain.instancesOf(cards).stream()
                .map(Viewable::getIdentifier).toList());

        var window = projectInstances(model, domain, new File(directory, project + ".model.json"));
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(combined ? 2 : 1, window.view().displayedObjectsByType().get(cards).size());
            var outline = taxonGroup(window);
            var genusGroup = outline.getRootGroup().getChildren().iterator().next();
            assertEquals("Lycaon", genusGroup.getDisplayName());
            var speciesGroup = genusGroup.getChildren().iterator().next();
            var speciesMember = genusGroup.getMembers().iterator().next();
            assertEquals("African wild dog", speciesGroup.getDisplayName());
            assertSame(speciesMember, speciesGroup.getKeyRef());
            var groupItems = combined ? speciesGroup.getMembers() : speciesGroup.getChildren();
            assertEquals(List.of("Cape wild dog"), groupItems.stream()
                    .map(Viewable::getDisplayName).toList());
            var context = window.view().activeRenderContext();
            assertTrue(context.focusTopLevel(speciesGroup));
            assertSame(speciesGroup, outline.selectedGroup());
            assertSame(speciesGroup, speciesGroup.groupCardTarget());
            assertEquals(cards, speciesMember.identityTypeName());
            assertEquals("Taxon", speciesGroup.identityTypeName());

            var groupTabs = find(outline, JTabbedPane.class, tabs -> "objectview.group.tabs".equals(tabs.getName()));
            assertNotNull(groupTabs);
            assertTrue(context.focusTopLevel(genusGroup));
            var childView = (SearchableView) groupTabs.getComponentAt(0);
            assertEquals(List.of("Q173651"), childView.cardList().getVirtualList().items().stream()
                    .map(Viewable::getIdentifier).toList());

            var panel = window.view();
            panel.setSize(1200, 800);
            find(panel, MultiView.class, value -> true).visibleSections(Set.of(cards));
            layout(panel);
            var ordinary = find(panel, VirtualizedCardList.class,
                    list -> list.items().contains(speciesMember));
            assertNotNull(ordinary);
            var card = (Card) ordinary.ensureVisible(speciesMember);
            assertNotNull(find(card, TextRow.class, row -> row.matchesRenderedText(List.of("Lycaon"), false)),
                    "the species card shows its parent taxon");
            assertNull(find(card, TextRow.class, row -> row.represents(FieldPath.of("childTaxa"))));
            assertNull(find(card, CollectionHeader.class, header -> FieldPath.of("childTaxa")
                    .equals(header.getClientProperty(FieldProperties.FIELD_PATH_PROPERTY))));
        });
    }

    @Test void showInstancesRemembersTheFocusedTaxonOnlyForItsProject(@TempDir File directory)
            throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var model = new GeneratedProjectModelStore().load(storage.modelFileOf("Mammals"));
        var ancestor = instance("Q1", "Taxon", "Carnivora");
        var felidae = instance("Q2", "Taxon", "Felidae");
        var panthera = instance("Q3", "Taxon", "Panthera");
        var lion = instance("Q140", "Mammal", "Lion");
        ancestor.put("childTaxa", List.of(felidae));
        felidae.put("childTaxa", List.of(panthera));
        panthera.put("childTaxa", List.of(lion));
        var domain = ProductCompiler.compile(model, List.of(ancestor, felidae, panthera, lion));
        var project = new File(directory, "mammals.model.json");
        var copy = new File(directory, "mammals-copy.model.json");
        var preferences = InstancesWindow.groupFocusPreferences(project, "Taxon");
        var copyPreferences = InstancesWindow.groupFocusPreferences(copy, "Taxon");

        try {
            var first = projectInstances(model, domain, project);
            SwingUtilities.invokeAndWait(() -> {
                var group = taxonGroup(first);
                var outline = find(group, GroupMembersView.class, view -> true).groups();
                var parent = group.getRootGroup().getChildren().iterator().next();
                var branch = parent.getChildren().iterator().next();
                assertEquals("Felidae", branch.getDisplayName());
                assertTrue(outline.selectGroup(branch, false));
                groupButton(group, "Focus on group").doClick(0);
                assertEquals("Felidae", outlineRoot(group));
                assertTrue(group.getTree().getRowCount() > 1, "the branch includes its descendants");
                groupButton(group, "Show full outline").doClick(0);
                assertEquals("Taxon groups", outlineRoot(group));
                groupButton(group, "Return to Felidae").doClick(0);
                assertEquals("Felidae", outlineRoot(group));
            });

            var reopened = projectInstances(model, domain, project);
            var copied = projectInstances(model, domain, copy);
            SwingUtilities.invokeAndWait(() -> {
                var group = taxonGroup(reopened);
                assertEquals("Felidae", outlineRoot(group));
                assertEquals("Felidae", group.selectedGroup().getDisplayName());
                assertEquals("Taxon groups", outlineRoot(taxonGroup(copied)));
                groupButton(group, "Clear focus").doClick(0);
                assertEquals("Taxon groups", outlineRoot(group));
            });
            var cleared = projectInstances(model, domain, project);
            SwingUtilities.invokeAndWait(() -> assertEquals("Taxon groups", outlineRoot(taxonGroup(cleared))));
        } finally {
            preferences.removeNode();
            copyPreferences.removeNode();
        }
    }

    private static InstancesWindow projectInstances(GeneratedProjectModel model, DomainModel domain,
            File file) throws Exception {
        var window = new InstancesWindow(null, model, new GenerationRunState(), null,
                () -> { }, ignored -> { }, () -> file, ignored -> { });
        SwingUtilities.invokeAndWait(() -> {
            window.instanceDomain(domain);
            window.refresh();
        });
        return window;
    }

    private static GroupView taxonGroup(InstancesWindow window) {
        var group = find(window.view(), GroupView.class,
                view -> view.getRootGroup().getDisplayName().equals("Taxon groups"));
        assertNotNull(group);
        return group;
    }

    private static JButton groupButton(GroupView group, String label) {
        var button = find(group, JButton.class, value -> value.isVisible() && label.equals(value.getText()));
        assertNotNull(button, label);
        return button;
    }

    private static String outlineRoot(GroupView group) {
        var root = (DefaultMutableTreeNode) group.getTree().getModel().getRoot();
        return group.getViewableGroup(root).getDisplayName();
    }

    @Test void groupFieldsShowsAnUnfilledDeclaredRankCollectionWhenEmptyFieldsAreOn(@TempDir File directory)
            throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var modelFile = storage.modelFileOf("Mammals");
        var model = new GeneratedProjectModelStore().load(modelFile);
        var taxon = instance("Q2082668", "Taxon", "Mammaliaformes");
        var species = instance("Q140", "Mammal", "Lion");
        taxon.put("childTaxa", List.of(species));
        var snapshot = new File(directory, "mammals.snapshot.json");
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(taxon, species), snapshot, model);
        var domain = DomainCatalog.open(snapshot, modelFile, storage);
        var panel = new QueryObjectResultPanel();
        SwingUtilities.invokeAndWait(() ->
                ProjectInstancesPresentation.showSaved(panel, model, domain, List.of()));

        SwingUtilities.invokeAndWait(() -> {
            panel.setSize(1200, 800);
            find(panel, MultiView.class, view -> true).visibleSections(Set.of("Taxon"));
            layout(panel);
            var group = find(panel, GroupView.class,
                    view -> view.getRootGroup().getDisplayName().equals("Taxon groups"));
            assertNotNull(group);
            group.getTree().setSelectionRow(1);
            var selected = group.selectedGroup();
            assertEquals("Q2082668", selected.getIdentifier());
            var fields = FieldSet.of(selected);
            assertTrue(fields.has("taxonomicRanks"), "the imported class declares the rank collection");
            assertNull(fields.read("taxonomicRanks"));
            var host = find(group, GroupMembersView.class, view -> true);
            assertTrue(host.groups().setGroupDetailsExpanded(selected, true));
            var tabs = find(group, JTabbedPane.class,
                    view -> "objectview.group.tabs".equals(view.getName()));
            assertEquals("Group fields", tabs.getTitleAt(tabs.getSelectedIndex()));
            assertGroupCardInTab(tabs, "Q2082668");
            var rank = FieldPath.of("taxonomicRanks");
            Predicate<CollectionHeader> rankHeader = header ->
                    rank.equals(header.getClientProperty(FieldProperties.FIELD_PATH_PROPERTY));

            var showEmpty = find(panel, JCheckBox.class,
                    value -> "Show empty fields".equals(value.getText()));
            assertFalse(showEmpty.isSelected());
            assertNull(find((Container) tabs.getSelectedComponent(), CollectionHeader.class, rankHeader));
            showEmpty.doClick();
            var header = find((Container) tabs.getSelectedComponent(), CollectionHeader.class, rankHeader);
            assertNotNull(header);
            assertEquals("0 items", header.getToolTipText());
            showEmpty.doClick();
            assertNull(find((Container) tabs.getSelectedComponent(), CollectionHeader.class, rankHeader));
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPopulatedBaseHasAnOutlineWhenEveryCardIsClassified(boolean reopened) throws Exception {
        var model = new GeneratedProjectModel();
        var base = model.rootClass();
        base.className("Country");
        base.seedQids().addAll(List.of("Q1", "Q2", "Q3"));
        for (var name : List.of("UNMember", "OtherCountry", "Territory")) {
            var subclass = new GeneratedClassModel(name);
            subclass.baseClassName(base.className());
            model.addClass(subclass);
        }
        var members = List.of(instance("Q1", "UNMember", "First Country"),
                instance("Q2", "OtherCountry", "Second Country"),
                instance("Q3", "Territory", "Territory"));
        var panel = new QueryObjectResultPanel();
        var pipeline = new GenerationPipeline();
        var runtime = reopened ? null : pipeline.buildRuntime(model);
        try {
            var generated = reopened ? List.<Viewable>of() : pipeline.materialize(runtime, members);
            SwingUtilities.invokeAndWait(() -> {
                if (reopened) {
                    var domain = ProductCompiler.compile(model, members);
                    ProjectInstancesPresentation.showSaved(panel, model, domain, List.of());
                } else {
                    ProjectInstancesPresentation.show(panel, model,
                            new ObjectQueryResult(generated, runtime.generatedClass(), runtime.source()),
                            List.of(), null);
                }
            });
            SwingUtilities.invokeAndWait(() -> {
                var outline = find(panel, GroupView.class,
                        view -> "All Country".equals(view.getRootGroup().getDisplayName()));
                assertNotNull(outline, "All Country owns a group view even without a direct Country card");
                var groups = outline.getRootGroup().getChildren();
                assertEquals(Set.of("UNMember", "OtherCountry", "Territory"), Set.copyOf(groups.stream()
                        .map(Viewable::getDisplayName).toList()));
                assertEquals(3, panel.displayedObjectsByType().get("Country").size());
                assertTrue(groups.stream().allMatch(group -> group.getMembers().size() == 1));
            });
        } finally {
            if (runtime != null) runtime.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void groupMemberFieldsComeFromTheDeclaredClassWithEmptyFieldsHidden(boolean reopened) throws Exception {
        var model = new GeneratedProjectModel();
        var taxon = model.rootClass();
        taxon.className("Taxon");
        taxon.addField("childTaxa", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Taxon");
        taxon.addField("rank", FieldType.STRING, FieldCardinality.SINGLE);
        taxon.addField("taxonomicRanks", FieldType.STRING, FieldCardinality.COLLECTION);
        taxon.addField("parentTaxa", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Taxon");
        taxon.addField("description", FieldType.STRING, FieldCardinality.SINGLE);
        var taxonGroup = new GeneratedClassModel("TaxonGroup");
        taxonGroup.baseClassName("Taxon");
        taxonGroup.groupSpec(new GroupClassSpec("childTaxa"));
        model.addClass(taxonGroup);
        var tree = new GeneratedClassModel("Tree");
        tree.baseClassName("Taxon");
        tree.addField("commonName", FieldType.STRING, FieldCardinality.SINGLE);
        model.addClass(tree);

        var parent = instance("Q1", "TaxonGroup", "Family");
        var sibling = instance("Q3", "Taxon", "Another genus");
        var member = instance("Q2", "Tree", "Genus");
        parent.put("childTaxa", List.of(sibling, member));
        sibling.put("recordOnly", "Unmodeled field");
        member.put("rank", "genus");
        member.put("taxonomicRanks", "genus");
        member.put("parentTaxa", parent);
        member.put("commonName", "Fir");
        var panel = new QueryObjectResultPanel();
        List<WikidataDynamicObject> instances = List.of(parent, sibling, member);
        var pipeline = new GenerationPipeline();
        var runtime = reopened ? null : pipeline.buildRuntime(model);
        var generated = reopened ? List.<Viewable>of() : pipeline.materialize(runtime, instances);
        SwingUtilities.invokeAndWait(() -> {
            if (reopened) {
                var domain = ProductCompiler.compile(model, instances);
                ProjectInstancesPresentation.showSaved(panel, model, domain, List.of());
            } else {
                ProjectInstancesPresentation.show(panel, model,
                        new ObjectQueryResult(generated, runtime.generatedClass(), runtime.source()),
                        List.of(), null);
            }
        });

        SwingUtilities.invokeAndWait(() -> {
            var group = find(panel, GroupView.class,
                    value -> value.getRootGroup().getDisplayName().equals("All Taxon"));
            assertNotNull(group);
            var groupings = group.getRootGroup().getChildren().stream()
                    .filter(child -> "TaxonGroup groups".equals(child.getDisplayName())).findFirst().orElseThrow();
            var family = groupings.getChildren().iterator().next();
            assertTrue(find(group, GroupMembersView.class, value -> true).selectGroup(family, true));
            var members = find(group, SearchableView.class, value -> true);
            assertNotNull(members);
            var view = members.configState().view();
            assertNotNull(view.getFieldConfig("description"), "a declared field is offered even without values");
            assertNull(view.getFieldConfig("recordOnly"), "the first record cannot add fields to the class");
            var showEmpty = find(panel, JCheckBox.class, value -> "Show empty fields".equals(value.getText()));
            assertNotNull(showEmpty);
            assertFalse(showEmpty.isSelected());

            var cards = members.cardList().getVirtualList();
            Viewable shownMember = cards.items().stream()
                    .filter(value -> member.getIdentifier().equals(value.getIdentifier()))
                    .findFirst().orElseThrow();
            var card = (Card) cards.ensureVisible(shownMember);
            assertNotNull(card);
            assertNotNull(find(card, TextBlock.class,
                    block -> block.hasMatchingRow(FieldPath.of("rank"), List.of("genus"))));
            assertNotNull(find(card, TextBlock.class,
                    block -> block.hasMatchingRow(FieldPath.of("commonName"), List.of("Fir"))));
            assertNull(find(card, CollectionHeader.class, header -> FieldPath.of("childTaxa")
                    .equals(header.getClientProperty(FieldProperties.FIELD_PATH_PROPERTY))),
                    "the empty child collection remains hidden");
            assertNull(find(card, CollectionHeader.class, header -> List.of(
                            FieldPath.of("parentTaxa"), FieldPath.of("taxonomicRanks"))
                    .contains(header.getClientProperty(FieldProperties.FIELD_PATH_PROPERTY))),
                    "both one-item fields show their values directly");
            assertNotNull(find(card, TextRow.class, row -> row.matchesRenderedText(List.of("Family"), false)));
            assertNotNull(find(card, TextRow.class, row -> row.represents(FieldPath.of("taxonomicRanks"))
                    && row.matchesRenderedText(List.of("genus"), false)));
            var sources = FieldPath.of(InstanceSources.FIELD);
            assertNull(find(card, CollectionHeader.class,
                    header -> sources.equals(header.getClientProperty(FieldProperties.FIELD_PATH_PROPERTY))));
            assertNotNull(find(card, TextRow.class,
                    row -> row.linkedUrls().contains("https://www.wikidata.org/wiki/Q2")));
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void taxonChildGroupsAndTreesHaveSeparateViewsAndLinkToTheirOwnCards(boolean saved)
            throws Exception {
        var folder = new File("../data/wikidata/trees");
        var modelFile = new File(folder, "trees.model.json");
        var model = new GeneratedProjectModelStore().load(modelFile);
        var panel = new QueryObjectResultPanel();
        if (saved) {
            var snapshot = new File(folder, "trees.snapshot.json");
            assumeTrue(snapshot.isFile(), "The local Trees snapshot is not checked in");
            var domain = DomainCatalog.open(snapshot, modelFile, DomainStorage.in(folder));
            SwingUtilities.invokeAndWait(() ->
                    ProjectInstancesPresentation.showSaved(panel, model, domain, List.of()));
        } else {
            var family = instance("Q2821616", "Taxon", "Abietoideae");
            var abies = instance("Q25350", "Taxon", "Abies");
            var pseudotsuga = instance("Q158771", "Taxon", "Pseudotsuga");
            var grandis = instance("Q147434", "Tree", "Abies grandis");
            family.put("childTaxa", List.of(abies, pseudotsuga));
            abies.put("childTaxa", List.of(grandis));
            grandis.put("parentTaxa", List.of(abies));
            var pipeline = new GenerationPipeline();
            var runtime = pipeline.buildRuntime(model);
            var values = pipeline.materialize(runtime, List.of(family, abies, pseudotsuga, grandis));
            SwingUtilities.invokeAndWait(() -> ProjectInstancesPresentation.show(panel, model,
                    new ObjectQueryResult(values, runtime.generatedClass(), runtime.source()),
                    List.of(), null));
        }

        SwingUtilities.invokeAndWait(() -> {
            panel.setSize(1200, 800);
            find(panel, MultiView.class, value -> true).visibleSections(Set.of("Taxon"));
            layout(panel);
            var group = find(panel, GroupView.class, value -> true);
            var host = find(group, GroupMembersView.class, value -> true);
            var tabs = find(group, JTabbedPane.class, value -> "objectview.group.tabs".equals(value.getName()));
            assertEquals("Child Taxa", tabs.getTitleAt(0));
            assertEquals("Tree members", tabs.getTitleAt(1));
            assertEquals("Group fields", tabs.getTitleAt(2));
            assertEquals(3, tabs.getTabCount());
            assertNull(find(group.getMainPanel(), javax.swing.JToggleButton.class,
                    button -> button.isVisible() && "Show group fields".equals(button.getText())));

            var family = find(panel, javax.swing.JTextField.class, f -> f.getColumns() == 16
                    && f.getBorder() instanceof TitledBorder border
                    && "Search".equals(border.getTitle()));
            assertNotNull(family);
            family.setText("Abietoideae");
            assertEquals("Q2821616", group.selectedGroup().getIdentifier());
            assertEquals("Abietoideae", memberHeading((JSplitPane) host.getComponent(0)));
            layout(panel);
            var childView = (SearchableView) tabs.getComponentAt(0);
            var childCards = childView.cardList().getVirtualList();
            var children = childCards.items().stream()
                    .map(Viewable::getIdentifier).collect(java.util.stream.Collectors.toSet());
            // The saved snapshot follows the current Trees build, so it may hold more genera.
            if (saved) assertTrue(children.containsAll(Set.of("Q25350", "Q158771")), children.toString());
            else assertEquals(Set.of("Q25350", "Q158771"), children);
            // An empty tab is still the group's searchable view, so the shared search keeps a navigator.
            assertEmptyTab(tabs, 1, "This group has no members.");
            var search = find(panel, MultiSearchBar.class, value -> true);
            var query = find(search, javax.swing.JTextField.class, f -> f.getColumns() == 30);
            query.setText("Abies");
            clickCaption(childCards, "Q25350", "Abies");
            assertEquals("Q25350", group.selectedGroup().getIdentifier());
            assertTrue(host.groups().isGroupDetailsExpanded(group.selectedGroup()));
            assertEquals("Group fields", tabs.getTitleAt(tabs.getSelectedIndex()));
            assertGroupCardInTab(tabs, "Q25350");
            assertNull(find(group.getMainPanel(), Card.class, value -> true));
            assertEquals(group.selectedGroup().getChildren().isEmpty() ? -1 : 0, tabs.indexOfTab("Child Taxa"));

            family.setText("Abietoideae");
            assertEquals("Group fields", tabs.getTitleAt(tabs.getSelectedIndex()));
            assertGroupCardInTab(tabs, "Q2821616");
            assertEquals("Abies", query.getText());
            family.setText("Abies");
            assertEquals("Group fields", tabs.getTitleAt(tabs.getSelectedIndex()));
            assertGroupCardInTab(tabs, "Q25350");

            int memberTab = tabs.indexOfTab("Tree members");
            tabs.setSelectedIndex(memberTab);
            layout(panel);

            var memberView = (SearchableView) tabs.getComponentAt(memberTab);
            var memberCards = memberView.cardList().getVirtualList();
            assertTrue(memberCards.items().stream().allMatch(item -> "Tree".equals(item.typeName())));
            assertEquals("Abies", memberView.searchText(), "The shared query follows the displayed member view");
            assertTrue(!panel.displayedObjectsByType().containsKey("Tree"));
            clickCaption(memberCards, "Q147434", "Abies grandis");
            assertTrue(panel.displayedObjectsByType().containsKey("Tree"),
                    "Following the member must reveal its main Tree section");

            family.setText("");
            family.setText("Abietoideae");
            tabs.setSelectedIndex(0);
            assertEquals("Abies", ((SearchableView) tabs.getComponentAt(0)).searchText());
        });
    }

    private static void assertGroupCardInTab(JTabbedPane tabs, String id) {
        var card = find((Container) tabs.getComponentAt(tabs.indexOfTab("Group fields")), Card.class, value -> true);
        assertNotNull(card);
        assertEquals(id, card.getViewable().getIdentifier());
    }

    private static void clickCaption(VirtualizedCardList cards, String id, String label) {
        var item = cards.items().stream().filter(value -> id.equals(value.getIdentifier()))
                .findFirst().orElseThrow();
        var card = (Card) cards.ensureVisible(item);
        assertNotNull(card);
        var caption = find(card, JLabel.class, value -> label.equals(value.getText())
                && "Click to open the instance".equals(value.getToolTipText()));
        assertNotNull(caption, "The displayed caption must be a link");
        caption.dispatchEvent(new MouseEvent(caption, MouseEvent.MOUSE_CLICKED,
                0, 0, 2, 2, 1, false, MouseEvent.BUTTON1));
    }

    @Test void leagueAndStadiumGroupingsShareOneTeamOutline() throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var model = new GeneratedProjectModelStore().load(storage.modelFileOf("sportsteams"));
        var stadiumClass = new GeneratedClassModel("Stadium");
        stadiumClass.addField("teams", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("SportTeam");
        stadiumClass.groupSpec(new GroupClassSpec("teams"));
        model.addClass(stadiumClass);
        var team = instance("Q1", "SportTeam", "A team");
        var league = instance("Q2", "League", "A league");
        var otherTeam = instance("Q3", "SportTeam", "Another team");
        var stadium = instance("Q4", "Stadium", "A stadium");
        league.put("teams", List.of(team, otherTeam));
        stadium.put("teams", List.of(team));
        var panel = new QueryObjectResultPanel();
        var domain = new SnapshotDomain(List.of(team, otherTeam, league, stadium));
        SwingUtilities.invokeAndWait(() -> ProjectInstancesPresentation.showSaved(panel, model, domain, List.of()));
        SwingUtilities.invokeAndWait(() -> {
            var outline = find(panel, GroupView.class,
                    view -> "All SportTeam".equals(view.getRootGroup().getDisplayName()));
            assertNotNull(outline);
            assertNull(find(panel, GroupView.class, view -> view != outline));
            assertEquals(List.of(team, otherTeam), List.copyOf(outline.getRootGroup().getMembers()));
            var branches = outline.getRootGroup().getChildren().stream().toList();
            assertEquals(List.of("League groups", "Stadium groups"),
                    branches.stream().map(Viewable::getDisplayName).toList());
            var host = find(outline, GroupMembersView.class, value -> true);
            assertNotNull(host);
            var groupTabs = find(host, JTabbedPane.class, value -> "objectview.group.tabs".equals(value.getName()));
            assertNotNull(groupTabs);
            assertEquals("Members", groupTabs.getTitleAt(groupTabs.getSelectedIndex()));
            var childGroups = assertInstanceOf(SearchableView.class,
                    groupTabs.getComponentAt(groupTabs.indexOfTab("Children")));
            assertEquals(branches, childGroups.cardList().getVirtualList().items());
            assertNull(find(host, javax.swing.JToggleButton.class, b -> "Show group fields".equals(b.getText())));
            groupTabs.setSelectedIndex(groupTabs.indexOfTab("Group fields"));
            var rootCard = find((Container) groupTabs.getSelectedComponent(), Card.class, value -> true);
            assertNotNull(rootCard);
            assertNull(find(rootCard, CollectionHeader.class, header -> Set.of(FieldPath.of("children"),
                    FieldPath.of("members")).contains(header.getClientProperty(FieldProperties.FIELD_PATH_PROPERTY))));
            assertNull(find(rootCard, TextRow.class, row -> row.represents(FieldPath.of("children"))));
            groupTabs.setSelectedIndex(groupTabs.indexOfTab("Children"));
            assertTrue(host.selectGroup(branches.getFirst().getChildren().iterator().next(), true));
            assertEquals(-1, groupTabs.indexOfTab("Children"));
            assertEquals("Members", groupTabs.getTitleAt(groupTabs.getSelectedIndex()));
            assertEquals(List.of(team, otherTeam), find(host, VirtualizedCardList.class, value -> true).items());
            assertTrue(host.selectGroup(branches.getLast().getChildren().iterator().next(), true));
            assertEquals(List.of(team), find(host, VirtualizedCardList.class, value -> true).items());
            assertTrue(host.selectGroup(outline.getRootGroup(), true));
            assertTrue(groupTabs.indexOfTab("Children") >= 0);
            for (var group : List.of(league, stadium)) {
                assertNotNull(find(panel, SearchableView.class, view ->
                        !SwingUtilities.isDescendingFrom(view, outline)
                                && view.cardList().getVirtualList().items().equals(List.of(group))));
            }
        });
    }

    @Test void groupsUseTwoSlotsAndTheirMembersAndDividerArrowsWork() throws Exception {
        var model = new GeneratedProjectModel();
        model.rootClass().className("Character");
        model.rootClass().baseClassName("CharacterGroupMember");
        model.addClass(new GeneratedClassModel("CharacterGroupMember"));
        var groupClass = new GeneratedClassModel("CharacterGroup");
        groupClass.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("CharacterGroupMember");
        groupClass.groupSpec(new GroupClassSpec("members"));
        model.addClass(groupClass);
        for (String type : List.of("Relic", "Event", "Location")) {
            model.addClass(new GeneratedClassModel(type));
        }
        var member = instance("Q1", "Character", "A character");
        var group = instance("Q2", "CharacterGroup", "A group");
        group.put("members", List.of(member));
        var secondMember = instance("Q6", "Character", "Another character");
        var secondGroup = instance("Q7", "CharacterGroup", "Another group");
        secondGroup.put("members", List.of(secondMember));
        var panel = new QueryObjectResultPanel();
        var domain = new SnapshotDomain(List.of(instance("Q3", "Relic", "A relic"),
                group, secondGroup, instance("Q4", "Event", "An event"), member, secondMember,
                instance("Q5", "Location", "A location")));
        SwingUtilities.invokeAndWait(() ->
                ProjectInstancesPresentation.showSaved(panel, model, domain, List.of()));

        SwingUtilities.invokeAndWait(() -> {
            panel.setSize(1100, 760);
            layout(panel);
            var tabs = find(panel, JTabbedPane.class, value -> "objectview.sections.tabs".equals(value.getName()));
            assertNotNull(tabs);
            assertEquals("Relic · CharacterGroup · Event", tabs.getTitleAt(0));
            assertEquals("Character · Location", tabs.getTitleAt(1));
            var groupView = find(panel, GroupView.class,
                    g -> g.getRootGroup().getDisplayName().contains("CharacterGroup"));
            var relic = find((Container) tabs.getComponentAt(0), javax.swing.JPanel.class,
                    p -> p.getBorder() instanceof javax.swing.border.TitledBorder b
                            && b.getTitle().startsWith("Relic"));
            assertNotNull(groupView);
            assertNotNull(relic);
            var initialCards = memberCards(groupView);
            assertNotNull(initialCards, "The initial group's members are shown without a click.");
            assertEquals(List.of(member, secondMember), initialCards.items());
            assertTrue(Math.abs(groupView.getWidth() - 2 * relic.getWidth()) < 30,
                    "The group section should be about twice the width of an ordinary class.");

            var multi = find(panel, MultiView.class, value -> true);
            multi.visibleSections(Set.of("Relic", "CharacterGroup", "Event", "Location"));
            layout(panel);
            var host = find(groupView, GroupMembersView.class, value -> true);
            var split = (JSplitPane) host.getComponent(0);
            assertNull(find(groupView, JButton.class, b -> "Show instances".equals(b.getText())),
                    "selection replaces the separate button");
            groupView.getTree().setSelectionRow(1);
            assertEquals(List.of(member), find(groupView, VirtualizedCardList.class, value -> true).items());
            assertEquals("Members of A group — CharacterGroupMember", memberHeading(split));
            groupView.getTree().setSelectionRow(2);
            assertEquals(List.of(secondMember),
                    find(groupView, VirtualizedCardList.class, value -> true).items());
            assertEquals("Members of Another group — CharacterGroupMember", memberHeading(split));
            assertTrue(!panel.displayedObjectsByType().containsKey("Character"),
                    "the group's own members can be inspected without reopening the member class");
            layout(panel);
            assertVisibleSplit(split);

            assertSame(groupView.getMainPanel(), split.getLeftComponent());
            assertTrue(split.isOneTouchExpandable());
            var divider = ((BasicSplitPaneUI) split.getUI()).getDivider();
            var arrows = Arrays.stream(divider.getComponents())
                    .filter(JButton.class::isInstance).map(JButton.class::cast).toList();
            assertEquals(2, arrows.size());
            arrows.get(0).doClick();
            layout(panel);
            assertTrue(split.getLeftComponent().getWidth() <= 2, "collapse the outline");
            arrows.get(1).doClick();
            layout(panel);
            assertVisibleSplit(split);
            arrows.get(1).doClick();
            layout(panel);
            assertTrue(split.getRightComponent().getWidth() <= 2, "collapse the member pane");
            arrows.get(0).doClick();
            layout(panel);
            assertVisibleSplit(split);
            multi.visibleSections(Set.of("Relic", "Event", "Character", "Location"));
            assertTrue(panel.activeRenderContext().focusTopLevel(group),
                    "a configured group instance has its ordinary details card in the outline");
            assertTrue(panel.displayedObjectsByType().containsKey("CharacterGroup"));
            assertTrue(host.groups().isGroupDetailsExpanded(groupView.selectedGroup()));
            assertEquals("A group", groupView.selectedGroup().getDisplayName());
            assertNotNull(find(groupView, SearchableView.class, view -> view.search() != null),
                    "members have their own search surface, including when the group moves");
            if (!GraphicsEnvironment.isHeadless()) {
                var wrapper = (DetachablePanel) SwingUtilities.getAncestorOfClass(
                        DetachablePanel.class, groupView);
                assertNotNull(wrapper);
                var selection = groupView.selectedGroup();
                var members = find(groupView, VirtualizedCardList.class, value -> true);
                var toWindow = find(wrapper, JButton.class,
                        button -> "detachable.toWindow".equals(button.getName()));
                assertNotNull(toWindow);
                try {
                    toWindow.doClick();
                    var window = SwingUtilities.getWindowAncestor(groupView);
                    assertNotNull(window);
                    assertTrue(wrapper.isDetached());
                    assertSame(window, SwingUtilities.getWindowAncestor(split));
                    assertSame(window, SwingUtilities.getWindowAncestor(members));
                    assertTrue(panel.activeRenderContext().focusTopLevel(group),
                            "links to the group still find the card in its window");
                    window.dispatchEvent(new WindowEvent(window, WindowEvent.WINDOW_CLOSING));
                    assertTrue(SwingUtilities.isDescendingFrom(groupView, wrapper));
                    assertSame(selection, groupView.selectedGroup());
                    assertSame(members, find(groupView, VirtualizedCardList.class, value -> true));
                } finally {
                    wrapper.backToPanel();
                }
            }
        });
    }

    @Test void savedNorseGroupsDisplayMembersWhenTheLocalSnapshotIsAvailable() throws Exception {
        var folder = new File("../data/wikidata/norsemythology");
        var snapshot = new File(folder, "norsemythology.snapshot.json");
        assumeTrue(snapshot.isFile(), "The local Norse snapshot is not checked in");
        var modelFile = new File(folder, "norsemythology.model.json");
        var domain = DomainCatalog.open(snapshot, modelFile, DomainStorage.in(folder));
        var model = new GeneratedProjectModelStore().load(modelFile);
        var panel = new QueryObjectResultPanel();
        SwingUtilities.invokeAndWait(() ->
                ProjectInstancesPresentation.showSaved(panel, model, domain, List.of()));

        SwingUtilities.invokeAndWait(() -> {
            panel.setSize(1100, 760);
            var tabs = find(panel, JTabbedPane.class, value -> "objectview.sections.tabs".equals(value.getName()));
            assertNotNull(tabs);
            var group = find(panel, GroupView.class,
                    g -> g.getRootGroup().getDisplayName().contains("NorseGroup"));
            assertNotNull(group);
            Component page = group;
            while (page.getParent() != tabs) page = page.getParent();
            tabs.setSelectedComponent(page);
            layout(panel);
            var cards = memberCards(group);
            assertNotNull(cards, "The NorseGroup tab starts with its root members visible.");
            assertEquals(group.getRootGroup().getMembers().size(), cards.items().size());
            assertTrue(!cards.items().isEmpty(), "Saved Norse groups contain members.");
        });
    }

    @Test void savedEgyptianGroupsShowMembershipSourcesInTheObjectViewCard() throws Exception {
        var folder = new File("../data/wikidata/egyptiangods");
        var snapshot = new File(folder, "egyptiangods.snapshot.json");
        assumeTrue(snapshot.isFile(), "The local Egyptian Gods snapshot is not checked in");
        var modelFile = new File(folder, "egyptiangods.model.json");
        var domain = DomainCatalog.open(snapshot, modelFile, DomainStorage.in(folder));
        var model = new GeneratedProjectModelStore().load(modelFile);
        var panel = new QueryObjectResultPanel();
        SwingUtilities.invokeAndWait(() ->
                ProjectInstancesPresentation.showSaved(panel, model, domain, List.of()));

        SwingUtilities.invokeAndWait(() -> {
            find(panel, MultiView.class, value -> true).visibleSections(Set.of("DeityGroup"));
            var groupView = find(panel, GroupView.class, view -> view.getRootGroup().getChildren().stream()
                    .anyMatch(group -> "Q233458".equals(group.getIdentifier())));
            assertNotNull(groupView);
            assertMembershipSource(panel, groupView, "Q233458", "Wikipedia", 9);
            assertMembershipSource(panel, groupView, "Q265177", "Wikidata", 8);
            var host = find(groupView, GroupMembersView.class, value -> true);
            for (String qid : List.of("Q137439966", "Q48803719")) {
                var group = groupView.getRootGroup().getChildren().stream()
                        .filter(value -> qid.equals(value.getIdentifier())).findFirst().orElseThrow();
                assertTrue(group.getMembers().isEmpty());
                assertTrue(host.groups().setGroupDetailsExpanded(group, true));
                var card = find(host, Card.class, value -> value.renderedInstance() == group);
                assertNotNull(card);
                assertNotNull(find(card, TextRow.class, row -> row.linkedUrls().contains(
                        "https://en.wikipedia.org/wiki/Category%3AGroups_of_Egyptian_deities")));
                var fields = FieldSet.of(group);
                assertTrue(!fields.has("@membership-evidence"));
                var summary = (String) fields.read("@member-sources");
                assertTrue(summary.contains("No members in the saved group."));
                assertTrue(summary.contains("saved infobox check found no “Members” row."));
                assertTrue(summary.contains("does not cover article text or tables."));
                assertTrue(summary.contains("no member links are recorded for the configured relation routes."));
                assertNotNull(find(card, TextBlock.class,
                        block -> block.hasMatchingRow(FieldPath.of("@member-sources"),
                                List.of("No members in the saved group."))));
            }
        });
    }

    private static void assertMembershipSource(QueryObjectResultPanel panel, GroupView view,
            String qid, String provider, int count) {
        var group = view.getRootGroup().getChildren().stream()
                .filter(value -> qid.equals(value.getIdentifier())).findFirst().orElseThrow();
        var host = find(view, GroupMembersView.class, value -> true);
        assertTrue(host.groups().setGroupDetailsExpanded(group, true));
        var fields = FieldSet.of(group);
        var key = fields.fields().stream().filter(field -> "Membership evidence".equals(field.label()))
                .findFirst().orElseThrow().name();
        var evidence = (List<?>) fields.read(key);
        assertSame(evidence, FieldSet.of(group).read(key), "disclosures survive a redraw");
        var source = evidence.stream().map(Viewable.class::cast)
                .filter(value -> value.getDisplayName().startsWith(provider)).findFirst().orElseThrow();
        var sourceLinks = linkedCaption(source).urls();
        assertEquals(1, sourceLinks.size());
        var memberDetails = (List<?>) FieldSet.of(source).read("members");
        assertEquals(count, memberDetails.size());
        assertEquals(count, group.getMembers().size());
        var memberCaptions = memberDetails.stream().map(Viewable.class::cast)
                .map(GroupInstancesPresentationTest::linkedCaption).toList();
        assertEquals(group.getMembers().stream().map(Viewable::getIdentifier)
                        .collect(java.util.stream.Collectors.toSet()),
                memberCaptions.stream().flatMap(value -> value.parts().stream())
                        .map(LinkedTextSequence.Part::reference).filter(java.util.Objects::nonNull)
                        .map(Viewable::getIdentifier).collect(java.util.stream.Collectors.toSet()));
        String url = sourceLinks.getFirst();
        String claim = null;
        if ("Wikipedia".equals(provider)) {
            assertTrue(url.matches("https://en\\.wikipedia\\.org/wiki/Special:PermanentLink/[1-9][0-9]*"), url);
            assertTrue(memberCaptions.stream().anyMatch(value -> value.text().contains("Nephthys")));
            assertTrue(memberCaptions.stream().noneMatch(value -> value.text().contains("Mut")));
            assertTrue(memberCaptions.stream().allMatch(value -> value.urls().isEmpty()));
        } else {
            assertEquals("https://www.wikidata.org/wiki/" + qid + "#P527", url);
            var savedGroup = (WikidataDynamicObject) group.getKeyRef();
            var recorded = savedGroup.wikidataRelationRouteMatches().stream()
                    .filter(match -> "listed-members".equals(match.routeId()) && match.status()
                            == domain.provenance.WikidataRelationRouteMatch.Status.RETAINED)
                    .flatMap(match -> match.statements().stream())
                    .map(domain.provenance.SourceIdentities::wikidataStatementPermalink)
                    .filter(link -> !link.isEmpty()).collect(java.util.stream.Collectors.toSet());
            assertEquals(recorded, memberCaptions.stream().flatMap(value -> value.urls().stream())
                    .collect(java.util.stream.Collectors.toSet()),
                    "old snapshots lack statement ids; newer ones must render exactly the saved claims");
            claim = recorded.stream().findFirst().orElse(null);
        }

        var card = find(host, Card.class, value -> value.renderedInstance() == group);
        assertNotNull(card, "Show group fields uses an ObjectView card");
        var context = panel.activeRenderContext();
        context.setCollectionExpanded(evidence, true);
        context.setExpanded(source, true);
        context.setCollectionExpanded(memberDetails, true);
        card.refresh();
        assertNotNull(find(card, TextRow.class, row -> row.linkedUrls().contains(url)),
                "the source is rendered as an actual link");
        if (claim != null) {
            String claimUrl = claim;
            assertNotNull(find(card, TextRow.class, row -> row.linkedUrls().contains(claimUrl)),
                    "each Wikidata claim is linked from its own member row");
        }
    }

    private static LinkedTextSequence linkedCaption(Viewable value) {
        var fields = FieldSet.of(value);
        return (LinkedTextSequence) fields.read(fields.displayField().name());
    }

    private static WikidataDynamicObject instance(String id, String type, String name) {
        var instance = new WikidataDynamicObject(id, name);
        instance.type(type);
        instance.directClasses(Set.of(type));
        return instance;
    }

    private static String memberHeading(JSplitPane split) {
        return ((TitledBorder) ((javax.swing.JComponent) split.getRightComponent()).getBorder()).getTitle();
    }

    private static void assertVisibleSplit(JSplitPane split) {
        assertTrue(split.getLeftComponent().getWidth() > 80, "The group outline needs room.");
        assertTrue(split.getRightComponent().getWidth() > 80, "The member pane needs room.");
    }

    private static void layout(Container root) {
        root.doLayout();
        for (Component child : root.getComponents()) if (child instanceof Container c) layout(c);
    }

    private static <T> T find(Container root, Class<T> type, Predicate<T> filter) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child) && filter.test(type.cast(child))) return type.cast(child);
            if (child instanceof Container c) {
                T found = find(c, type, filter);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void assertEmptyTab(JTabbedPane tabs, int index, String message) {
        var view = assertInstanceOf(SearchableView.class, tabs.getComponentAt(index));
        assertNotNull(find(view, javax.swing.JLabel.class, label -> message.equals(label.getText().strip())));
    }

    private static VirtualizedCardList memberCards(GroupView group) {
        var tabs = find(group, JTabbedPane.class, value -> "objectview.group.tabs".equals(value.getName()));
        return find((Container) tabs.getComponentAt(tabs.indexOfTab("Members")),
                VirtualizedCardList.class, value -> true);
    }

}
