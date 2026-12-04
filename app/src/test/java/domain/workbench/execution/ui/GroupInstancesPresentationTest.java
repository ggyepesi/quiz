package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.GenerationPipeline;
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
import domain.transform.app.DomainCatalog;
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
import objectview.view.SearchableView;
import objectview.virtual.VirtualizedCardList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import process.swing.DetachablePanel;
import wikidata.explore.query.result.ObjectQueryResult;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.border.TitledBorder;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowEvent;
import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class GroupInstancesPresentationTest {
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
        taxon.groupSpec(new GroupClassSpec("childTaxa"));
        var tree = new GeneratedClassModel("Tree");
        tree.baseClassName("Taxon");
        tree.addField("commonName", FieldType.STRING, FieldCardinality.SINGLE);
        model.addClass(tree);

        var parent = instance("Q1", "Taxon", "Family");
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
            var group = find(panel, GroupView.class, value -> true);
            assertNotNull(group);
            var members = find(group, SearchableView.class, value -> true);
            assertNotNull(members);
            var view = members.configState().view();
            assertNotNull(view.getFieldConfig("description"), "a declared field is offered even without values");
            assertNull(view.getFieldConfig("recordOnly"), "the first record cannot add fields to the class");
            var showEmpty = find(panel, JCheckBox.class, value -> "Show empty fields".equals(value.getText()));
            assertNotNull(showEmpty);
            assertTrue(showEmpty.isSelected());
            showEmpty.doClick();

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
            for (String field : List.of("parentTaxa", "taxonomicRanks")) {
                var path = FieldPath.of(field);
                assertTrue(card.revealPath(path), field + " has one member and can open");
                card.refresh();
                assertNotNull(find(card, CollectionHeader.class, header -> header.isExpanded()
                        && path.equals(header.getClientProperty(FieldProperties.FIELD_PATH_PROPERTY))));
            }
            assertNotNull(find(card, TextRow.class, row -> row.matchesRenderedText(List.of("Family"), false)));
            assertNotNull(find(card, TextRow.class, row -> row.represents(FieldPath.of("taxonomicRanks"))
                    && row.matchesRenderedText(List.of("genus"), false)));
            var sources = FieldPath.of(InstanceSources.FIELD);
            assertNotNull(find(card, CollectionHeader.class,
                    header -> sources.equals(header.getClientProperty(FieldProperties.FIELD_PATH_PROPERTY))));
            assertTrue(card.revealPath(sources));
            card.refresh();
            assertNotNull(find(card, TextRow.class,
                    row -> row.linkedUrls().contains("https://www.wikidata.org/wiki/Q2")));
        });
    }

    @Test void groupsUseTwoSlotsAndTheirMembersAndDividerArrowsWork() throws Exception {
        var model = new GeneratedProjectModel();
        model.rootClass().className("Character");
        var groupClass = new GeneratedClassModel("CharacterGroup");
        groupClass.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Character");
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
            var initialCards = find(groupView, VirtualizedCardList.class, value -> true);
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
            assertEquals("Members of A group — Character", memberHeading(split));
            groupView.getTree().setSelectionRow(2);
            assertEquals(List.of(secondMember),
                    find(groupView, VirtualizedCardList.class, value -> true).items());
            assertEquals("Members of Another group — Character", memberHeading(split));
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
            var cards = find(group, VirtualizedCardList.class, value -> true);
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
}
