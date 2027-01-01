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
import domain.config.GroupTemplate;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.CurationStaging;
import domain.curation.ManualCuration;
import domain.datasource.schema.FieldType;
import domain.provenance.InstanceSources;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import domain.transform.app.ConfiguredGroups;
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
import objectview.render.ReferenceRow;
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
import quiz.web.ViewableJson;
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
import java.util.stream.Collectors;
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
            assertEquals(model.groupTemplates().getFirst().id(), speciesGroup.identityTypeName());

            var groupTabs = find(outline, JTabbedPane.class, tabs -> "objectview.group.tabs".equals(tabs.getName()));
            assertNotNull(groupTabs);
            assertTrue(context.focusTopLevel(genusGroup));
            var childView = (SearchableView) groupTabs.getComponentAt(0);
            assertEquals(List.of("Q173651"), childView.cardList().getVirtualList().items().stream()
                    .map(GroupInstancesPresentationTest::sourceIdentifier).toList());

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
        });
    }

    @Test void painterAndPaintingLinksOpenTheCardInMovementsAfterReopening(@TempDir File directory)
            throws Exception {
        var modelFile = new File("../data/wikidata/painting/painting.model.json");
        var model = new GeneratedProjectModelStore().load(modelFile);
        var renaissance = instance("Q4692", "Movement", "Renaissance");
        var highRenaissance = instance("Q1474884", "Movement", "High Renaissance");
        var painter = instance("Q128027", "Painter", "Giorgio Vasari");
        var secondPainter = instance("Q5598", "Painter", "Sandro Botticelli");
        var painting = instance("Q1473546", "Painting", "Doni Tondo");
        renaissance.put("painters", List.of(painter));
        highRenaissance.put("partOf", List.of(renaissance));
        painting.put("movements", List.of(highRenaissance));

        var pool = List.of(renaissance, highRenaissance, painter, secondPainter, painting);
        ModelInverts.apply(model, pool, null);
        var groups = ConfiguredGroups.snapshotTemplates(model, ProductCompiler.compile(model, pool));
        var storage = DomainStorage.in(directory);
        assertTrue(storage.directory("Painting").mkdirs());
        var snapshot = storage.snapshotFile("Painting");
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(pool, snapshot, model, List.of(),
                null, null, List.of(), groups);
        var citation = new domain.curation.ValueSource("Wikipedia (English)", "Renaissance painting",
                "group membership", "https://example.test/renaissance?oldid=123#Members");
        var memberEvidence = List.of(painter, secondPainter).stream().map(member -> new Correction(
                "Movement", renaissance.qid(), objectview.group.ViewableGroupFields.MEMBERS,
                member.qid(), "Wikipedia", Correction.REFERENCE_COLLECTION,
                CorrectionPolicy.ADD_TO_COLLECTION, citation, "Painter")).toList();
        CurationStaging.forCuration(ManualCuration.forSnapshot(snapshot)).applyBatch(
                memberEvidence, List.of(), List.of());
        var reopened = DomainCatalog.open(snapshot, modelFile, storage);
        var renaissanceCard = reopened.instancesOf("Movement").stream()
                .filter(card -> renaissance.qid().equals(card.getIdentifier())).findFirst().orElseThrow();
        var highRenaissanceCard = reopened.instancesOf("Movement").stream()
                .filter(card -> highRenaissance.qid().equals(card.getIdentifier())).findFirst().orElseThrow();
        var window = projectInstances(model, reopened, modelFile);
        SwingUtilities.invokeAndWait(() -> {
            var panel = window.view();
            var multi = find(panel, MultiView.class, view -> true);
            assertNotNull(multi);
            var outlineKey = QueryObjectResultPanel.groupSectionKey("Painter");
            var outline = find(panel, GroupView.class, view -> "Movements".equals(view.getRootGroup().getDisplayName()));
            assertNotNull(outline);
            var tabs = find(outline, JTabbedPane.class, value -> "objectview.group.tabs".equals(value.getName()));
            assertNotNull(tabs);

            multi.visibleSections(Set.of("Painter", "Movement"));
            assertEquals(Set.of("Painter"), multi.visibleSectionTitles(), "Movement has no flat panel.");
            panel.setSize(1200, 800);
            layout(panel);
            clickMovementField(panel, "Painter", painter.qid());
            assertTrue(multi.visibleSectionTitles().contains(outlineKey));
            assertSame(renaissanceCard, outline.selectedGroup().recordCard());
            assertEquals(List.of("Card", "children", "Painter members"),
                    java.util.stream.IntStream.range(0, tabs.getTabCount()).mapToObj(tabs::getTitleAt).toList());
            var movementCard = selectedMovementCard(tabs, renaissanceCard);
            assertSame(renaissanceCard, movementCard.renderedInstance());
            assertRecordCardMembershipEvidence(panel, movementCard, painter, secondPainter, citation.recordUrl());
            tabs.setSelectedIndex(tabs.indexOfTab("Painter members"));

            multi.visibleSections(Set.of("Painting"));
            layout(panel);
            clickMovementField(panel, "Painting", painting.qid());
            assertTrue(multi.visibleSectionTitles().contains(outlineKey));
            assertSame(highRenaissanceCard, outline.selectedGroup().recordCard());
            assertSame(renaissanceCard, outline.selectedGroup().getParent().recordCard());
            var selected = selectedMovementCard(tabs, highRenaissanceCard);
            assertNotNull(find(selected, ReferenceRow.class, row -> row.represents(FieldPath.of("partOf"))));
            assertFalse(FieldSet.of(highRenaissanceCard).has("@membership-evidence"));
        });
    }

    private static void assertRecordCardMembershipEvidence(QueryObjectResultPanel panel, Card card,
            Viewable first, Viewable second, String citationUrl) {
        var record = card.renderedInstance();
        var fields = FieldSet.of(record);
        var evidenceField = fields.fields().stream().filter(field -> "Membership evidence".equals(field.label()))
                .findFirst().orElseThrow();
        assertNull(fields.readStored(evidenceField.name()), "Evidence is a projection of curation.");
        var evidence = (List<?>) fields.read(evidenceField.name());
        assertEquals(1, evidence.size(), "The painters sharing a citation appear under one source.");
        var source = (Viewable) evidence.getFirst();
        var details = (List<?>) FieldSet.of(source).read("members");
        assertEquals(List.of(first.getDisplayName(), second.getDisplayName()), details.stream().map(Viewable.class::cast)
                .map(GroupInstancesPresentationTest::linkedCaption)
                .map(caption -> {
                    assertEquals(List.of(citationUrl), caption.urls());
                    return caption.parts().getFirst().text();
                }).toList());

        var context = panel.activeRenderContext();
        context.setCollectionExpanded(evidence, true);
        context.setExpanded(source, true);
        context.setCollectionExpanded(details, true);
        card.refresh();
        for (var member : List.of(first, second)) {
            assertNotNull(find(card, TextRow.class, row -> row.linkedUrls().contains(citationUrl)
                    && row.matchesRenderedText(List.of(member.getDisplayName()), false)),
                    "Each painter's row on the Movement card opens its citation.");
        }

        var web = ViewableJson.of(record);
        var webEvidence = web.fields().stream().filter(field -> evidenceField.name().equals(field.name()))
                .findFirst().orElseThrow();
        assertEquals("Membership evidence", webEvidence.heading());
        assertTrue(ViewableJson.json(record).contains(citationUrl));
    }

    private static void clickMovementField(QueryObjectResultPanel panel, String type, String id) {
        var cards = find(panel, VirtualizedCardList.class, list -> list.items().stream()
                .anyMatch(card -> type.equals(card.typeName()) && id.equals(card.getIdentifier())));
        assertNotNull(cards);
        var instance = cards.items().stream().filter(card -> id.equals(card.getIdentifier())).findFirst().orElseThrow();
        var card = (Card) cards.ensureVisible(instance);
        var link = find(card, ReferenceRow.class, row -> row.represents(FieldPath.of("movements")));
        assertNotNull(link, "The movements field must expose a card link from " + type);
        link.setSize(320, 30);
        var point = new java.awt.Point(200, 12);
        link.beginSelection(point);
        link.endSelection(point);
    }

    private static Card selectedMovementCard(JTabbedPane tabs, Viewable record) {
        assertEquals("Card", tabs.getTitleAt(tabs.getSelectedIndex()));
        var view = assertInstanceOf(SearchableView.class, tabs.getSelectedComponent());
        return assertInstanceOf(Card.class, view.instanceComponent(record));
    }

    @Test void separateMammalCardsAndTaxonGroupsKeepTheirLinksAfterReload(@TempDir File directory)
            throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Mammals");
        var mammal = model.rootClass();
        mammal.className("Mammal");
        mammal.addField("parentTaxa", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Taxon");
        var taxon = new GeneratedClassModel("Taxon");
        taxon.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Mammal");
        taxon.addField("childTaxa", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Taxon");
        model.addClass(taxon);
        model.putGroupTemplate(new GroupTemplate("Taxon groups", taxon, "", "members", "childTaxa"));

        var genusGroup = instance("Q12061410", "Taxon", "Lycaon");
        var speciesGroup = instance("Q173651", "Taxon", "African wild dog");
        var speciesCard = instance("Q173651", "Mammal", "African wild dog");
        var subspeciesCard = instance("Q20907543", "Mammal", "Cape wild dog");
        genusGroup.put("childTaxa", List.of(speciesGroup));
        genusGroup.put("members", List.of(speciesCard));
        speciesCard.put("parentTaxa", List.of(genusGroup));
        speciesGroup.put("members", List.of(subspeciesCard));
        subspeciesCard.put("parentTaxa", List.of(speciesGroup));

        var modelFile = new File(directory, "mammals.model.json");
        var snapshot = new File(directory, "mammals.snapshot.json");
        new GeneratedProjectModelStore().save(model, modelFile);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(
                List.of(genusGroup, speciesGroup, speciesCard, subspeciesCard), snapshot, model);
        var domain = DomainCatalog.open(snapshot, modelFile, DomainStorage.in(directory));
        var panel = new QueryObjectResultPanel();
        SwingUtilities.invokeAndWait(() -> {
            ProjectInstancesPresentation.showSaved(panel, model, domain, List.of());
            find(panel, MultiView.class, view -> true)
                    .visibleSections(Set.of(QueryObjectResultPanel.groupSectionKey("Mammal")));
            var outline = find(panel, GroupView.class, view -> true);
            assertNotNull(outline);
            var genus = outline.getRootGroup().getChildren().iterator().next();
            var species = genus.getChildren().iterator().next();
            var mammalCard = genus.getMembers().iterator().next();
            // The group has its own identity; the Taxon record that describes it shares the card's QID.
            assertEquals(mammalCard.getIdentifier(), species.getKeyRef().getIdentifier());
            assertEquals("Taxon", species.getKeyRef().identityTypeName());
            assertEquals("Mammal", mammalCard.identityTypeName());
            var context = panel.activeRenderContext();
            assertTrue(context.focusTopLevel(species));
            assertSame(species, outline.selectedGroup());
            var tabs = find(outline, JTabbedPane.class, value -> "objectview.group.tabs".equals(value.getName()));
            assertNotNull(tabs);
            int memberTab = tabs.indexOfTab("Mammal members");
            assertTrue(memberTab >= 0);
            var members = assertInstanceOf(SearchableView.class, tabs.getComponentAt(memberTab));
            assertEquals(List.of("Cape wild dog"), members.cardList().getVirtualList().items().stream()
                    .map(Viewable::getDisplayName).toList());
            assertTrue(context.focusTopLevel(mammalCard));
            assertEquals(List.of("African wild dog", "Cape wild dog"), panel.displayedObjectsByType()
                    .get("Mammal").stream().map(Viewable::getDisplayName).toList());
        });
    }

    @Test void fixedGroupTemplatesKeepDescriptionsAndMembershipLinksSeparateAfterReload(@TempDir File directory)
            throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Taxonomy example");
        var mammal = model.rootClass();
        mammal.className("Mammal");
        mammal.baseClassName("Taxon");
        var taxon = new GeneratedClassModel("Taxon");
        taxon.addField("rank", FieldType.STRING, FieldCardinality.SINGLE);
        model.addClass(taxon);
        var entry = new GeneratedClassModel("TaxonomyEntry");
        entry.addField("subject", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Taxon");
        entry.addField("taxonMembers", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Mammal");
        entry.addField("lowerTaxa", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("TaxonomyEntry");
        model.addClass(entry);
        var template = new GroupTemplate("TaxonGroup", entry, "subject", "taxonMembers", "lowerTaxa");
        model.putGroupTemplate(template);
        mammal.fields().add(domain.config.GeneratedFieldModel.groupMembership("memberOf", template));

        var genus = instance("Q12061410", "Taxon", "Lycaon");
        var species = instance("Q173651", "Mammal", "African wild dog");
        species.put("rank", "species");
        var subspecies = instance("Q20907543", "Mammal", "Cape wild dog");
        var genusEntry = instance("Q12061410", "TaxonomyEntry", "Lycaon");
        var speciesEntry = instance("Q173651", "TaxonomyEntry", "African wild dog");
        genusEntry.put("subject", genus);
        genusEntry.put("taxonMembers", List.of(species));
        genusEntry.put("lowerTaxa", List.of(speciesEntry));
        speciesEntry.put("subject", species);
        speciesEntry.put("taxonMembers", List.of(subspecies));

        var modelFile = new File(directory, "taxonomy-example.model.json");
        var snapshot = new File(directory, "taxonomy-example.snapshot.json");
        var store = new GeneratedProjectModelStore();
        store.save(model, modelFile);
        var records = List.of(genus, species, subspecies, genusEntry, speciesEntry);
        var pipeline = new GenerationPipeline();
        try (var runtime = pipeline.buildRuntime(model)) {
            var generated = pipeline.materialize(runtime, records);
            var generatedPanel = new QueryObjectResultPanel();
            SwingUtilities.invokeAndWait(() -> ProjectInstancesPresentation.show(generatedPanel, model,
                    new ObjectQueryResult(generated, runtime.generatedClass(), runtime.source()), List.of(), null));
            var generatedCape = generated.stream().filter(value -> "Mammal".equals(value.typeName())
                    && "Q20907543".equals(value.getIdentifier())).findFirst().orElseThrow();
            var links = assertInstanceOf(List.class, FieldSet.of(generatedCape).read("memberOf"));
            assertEquals(1, links.size());
            assertEquals(template.id(), assertInstanceOf(Viewable.class, links.getFirst()).identityTypeName());
        }
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(records, snapshot, model);
        var reopened = store.load(modelFile);
        assertEquals(template, reopened.findGroupTemplate(template.id()));
        assertNull(reopened.findClass("TaxonGroup"));
        var domain = DomainCatalog.open(snapshot, modelFile, DomainStorage.in(directory));
        var capeWildDog = domain.instancesOf("Mammal").stream()
                .filter(value -> "Q20907543".equals(value.getIdentifier())).findFirst().orElseThrow();
        assertNull(FieldSet.of(capeWildDog).field("taxonMembers"));
        assertNull(FieldSet.of(capeWildDog).field("lowerTaxa"));
        assertTrue(reopened.findClass("Mammal").fields().stream()
                .anyMatch(field -> field.name().equals("memberOf") && field.unclassedEntity()));
        assertFalse(domain.fieldSchema("Mammal").field("memberOf").terminalReferenceCollection());
        var membership = assertInstanceOf(List.class, FieldSet.of(capeWildDog).read("memberOf"));
        assertEquals(1, membership.size());
        var target = assertInstanceOf(objectview.group.ViewableGroup.class, membership.getFirst());
        assertEquals("African wild dog", target.getDisplayName());
        assertEquals(template.id(), target.identityTypeName());
        assertEquals("species", FieldSet.of((Viewable) FieldSet.of(target).read("description")).read("rank"));

        var panel = new QueryObjectResultPanel();
        SwingUtilities.invokeAndWait(() -> {
            ProjectInstancesPresentation.showSaved(panel, reopened, domain, List.of());
            var view = find(panel, MultiView.class, value -> true);
            view.visibleSections(Set.of("Mammal"));
            panel.setSize(1200, 800);
            layout(panel);
            var cards = find(panel, VirtualizedCardList.class, list -> list.items().contains(capeWildDog));
            assertNotNull(cards);
            var capeCard = cards.ensureVisible(capeWildDog);
            assertNotNull(capeCard);
            var link = find((Container) capeCard, ReferenceRow.class, row -> row.represents(FieldPath.of("memberOf")));
            assertNotNull(link);
            link.setSize(320, 30);
            var point = new java.awt.Point(200, 12);
            link.beginSelection(point);
            link.endSelection(point);
            var outline = find(panel, GroupView.class, value -> true);
            assertNotNull(outline);
            assertEquals(target.getIdentifier(), outline.selectedGroup().getIdentifier());
            assertEquals(List.of(capeWildDog), List.copyOf(outline.selectedGroup().getMembers()));
            assertNotNull(descriptionLink(outline, "African wild dog"));
            assertNull(find(outline, Card.class, card -> "Q173651".equals(card.getViewable().getIdentifier())));
            assertTrue(panel.activeRenderContext().back(), "Back returns to the member card");
        });
    }

    @Test void showInstancesRemembersTheFocusedTaxonOnlyForItsProject(@TempDir File directory)
            throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var model = new GeneratedProjectModelStore().load(storage.modelFileOf("Mammals"));
        var ancestor = instance("Q25306", "Taxon", "Carnivora");
        var felidae = instance("Q25265", "Taxon", "Felidae");
        var panthera = instance("Q127960", "Taxon", "Panthera");
        var lion = instance("Q140", "Mammal", "Lion");
        felidae.put("parentTaxa", List.of(ancestor));
        panthera.put("parentTaxa", List.of(felidae));
        lion.put("parentTaxa", List.of(panthera));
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

    @Test void theGroupHeadingOpensTheOrdinaryTaxonCardWithItsDeclaredFields(@TempDir File directory)
            throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var modelFile = storage.modelFileOf("Mammals");
        var model = new GeneratedProjectModelStore().load(modelFile);
        var taxon = instance("Q25306", "Taxon", "Carnivora");
        var species = instance("Q140", "Mammal", "Lion");
        species.put("parentTaxa", List.of(taxon));
        taxon.put("childTaxa", List.of(species));
        var snapshot = new File(directory, "mammals.snapshot.json");
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(taxon, species), snapshot, model);
        var domain = DomainCatalog.open(snapshot, modelFile, storage);
        var panel = new QueryObjectResultPanel();
        SwingUtilities.invokeAndWait(() ->
                ProjectInstancesPresentation.showSaved(panel, model, domain, List.of()));

        SwingUtilities.invokeAndWait(() -> {
            panel.setSize(1200, 800);
            find(panel, MultiView.class, view -> true).visibleSections(Set.of(QueryObjectResultPanel.groupSectionKey("Mammal")));
            layout(panel);
            var group = find(panel, GroupView.class,
                    view -> view.getRootGroup().getDisplayName().equals("Taxon groups"));
            assertNotNull(group);
            group.getTree().setSelectionRow(0);
            var selected = group.selectedGroup();
            assertEquals("Q25306", sourceIdentifier(selected));
            var fields = FieldSet.of(selected.description());
            assertTrue(fields.has("taxonomicRanks"), "the imported class declares the rank collection");
            assertNull(fields.read("taxonomicRanks"));
            var tabs = find(group, JTabbedPane.class,
                    view -> "objectview.group.tabs".equals(view.getName()));
            assertEquals(-1, tabs.indexOfTab("Group fields"));
            assertFalse(panel.displayedObjectsByType().containsKey("Taxon"));
            var link = descriptionLink(group, "Carnivora");
            assertNotNull(link);
            link.setSize(300, 30);
            var point = new java.awt.Point(35, 10);
            link.beginSelection(point);
            link.endSelection(point);
            assertTrue(panel.displayedObjectsByType().containsKey("Taxon"));
            var taxonCards = find(panel, VirtualizedCardList.class, cards -> cards.items().contains(selected.description()));
            assertNotNull(taxonCards);
            var taxonCard = (Card) taxonCards.ensureVisible(selected.description());
            var rank = FieldPath.of("taxonomicRanks");
            Predicate<CollectionHeader> rankHeader = header ->
                    rank.equals(header.getClientProperty(FieldProperties.FIELD_PATH_PROPERTY));

            var showEmpty = find(panel, JCheckBox.class,
                    value -> "Show empty fields".equals(value.getText()));
            assertFalse(showEmpty.isSelected());
            assertNull(find(taxonCard, CollectionHeader.class, rankHeader));
            showEmpty.doClick();
            var header = find((Container) taxonCards.ensureVisible(selected.description()), CollectionHeader.class, rankHeader);
            assertNotNull(header);
            assertEquals("0 items", header.getToolTipText());
            showEmpty.doClick();
            assertNull(find((Container) taxonCards.ensureVisible(selected.description()), CollectionHeader.class, rankHeader));
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPopulatedBaseCreatesNoOutlineWhenCardsAreClassifiedIntoSubclasses(boolean reopened) throws Exception {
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
                assertNull(find(panel, GroupView.class, view -> true));
                assertEquals(Set.of("UNMember", "OtherCountry", "Territory"),
                        panel.displayedObjectsByType().keySet());
                assertTrue(panel.displayedObjectsByType().values().stream().allMatch(cards -> cards.size() == 1));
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
        model.addClass(taxonGroup);
        model.putGroupTemplate(new GroupTemplate("TaxonGroup groups", taxonGroup, "", "childTaxa", ""));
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
                    value -> value.getRootGroup().getDisplayName().equals("TaxonGroup groups"));
            assertNotNull(group);
            var family = group.getRootGroup().getChildren().iterator().next();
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
            // The outline is keyed by the template's declared member class, Tree.
            find(panel, MultiView.class, value -> true).visibleSections(Set.of(QueryObjectResultPanel.groupSectionKey("Tree")));
            layout(panel);
            var group = find(panel, GroupView.class, value -> true);
            var host = find(group, GroupMembersView.class, value -> true);
            var tabs = find(group, JTabbedPane.class, value -> "objectview.group.tabs".equals(value.getName()));
            assertEquals("childTaxa", tabs.getTitleAt(0));
            assertEquals("Tree members", tabs.getTitleAt(1));
            assertEquals(2, tabs.getTabCount());
            assertNull(find(group.getMainPanel(), javax.swing.JToggleButton.class,
                    button -> button.isVisible() && "Show group fields".equals(button.getText())));

            var family = find(panel, javax.swing.JTextField.class, f -> f.getColumns() == 16
                    && f.getBorder() instanceof TitledBorder border
                    && "Search".equals(border.getTitle()));
            assertNotNull(family);
            family.setText("Abietoideae");
            assertEquals("Q2821616", sourceIdentifier(group.selectedGroup()));
            assertNotNull(descriptionLink(group, "Abietoideae"));
            layout(panel);
            var childView = (SearchableView) tabs.getComponentAt(0);
            var childCards = childView.cardList().getVirtualList();
            var children = childCards.items().stream()
                    .map(GroupInstancesPresentationTest::sourceIdentifier).collect(java.util.stream.Collectors.toSet());
            // The saved snapshot follows the current Trees build, so it may hold more genera.
            if (saved) assertTrue(children.containsAll(Set.of("Q25350", "Q158771")), children.toString());
            else assertEquals(Set.of("Q25350", "Q158771"), children);
            // An empty tab is still the group's searchable view, so the shared search keeps a navigator.
            assertEmptyTab(tabs, 1, "This group has no members.");
            var search = find(panel, MultiSearchBar.class, value -> true);
            var query = find(search, javax.swing.JTextField.class, f -> f.getColumns() == 30);
            query.setText("Abies");
            clickCaption(childCards, "Q25350", "Abies");
            assertEquals("Q25350", sourceIdentifier(group.selectedGroup()));
            assertNotNull(descriptionLink(group, "Abies"));
            assertNull(find(group.getMainPanel(), Card.class, value -> true));
            assertEquals(group.selectedGroup().getChildren().isEmpty() ? -1 : 0, tabs.indexOfTab("childTaxa"));

            family.setText("Abietoideae");
            assertNotNull(descriptionLink(group, "Abietoideae"));
            assertEquals("Abies", query.getText());
            family.setText("Abies");
            assertNotNull(descriptionLink(group, "Abies"));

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

    private static ReferenceRow descriptionLink(Container group, String caption) {
        return find(group, ReferenceRow.class, row -> "objectview.group.description".equals(row.getName())
                && row.matchesRenderedText(List.of(caption), false));
    }

    private static String sourceIdentifier(Viewable value) {
        if (value instanceof objectview.group.ViewableGroup<?> group) {
            var source = ConfiguredGroups.sourceRecord(group);
            if (source != null) return source.getIdentifier();
        }
        return value.getIdentifier();
    }

    private static void clickCaption(VirtualizedCardList cards, String id, String label) {
        var item = cards.items().stream().filter(value -> id.equals(sourceIdentifier(value)))
                .findFirst().orElseThrow();
        var card = (Card) cards.ensureVisible(item);
        assertNotNull(card);
        var caption = find(card, JLabel.class, value -> label.equals(value.getText())
                && "Click to open the instance".equals(value.getToolTipText()));
        assertNotNull(caption, "The displayed caption must be a link");
        caption.dispatchEvent(new MouseEvent(caption, MouseEvent.MOUSE_CLICKED,
                0, 0, 2, 2, 1, false, MouseEvent.BUTTON1));
    }

    @Test void savedCountriesKeepAllCountryCardsBesideTheirRosterGroups() throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var snapshot = storage.snapshotFile("Countries");
        assumeTrue(snapshot.isFile(), "The local Countries snapshot is not checked in");
        var modelFile = storage.modelFile("Countries");
        var domain = DomainCatalog.open(snapshot, modelFile, storage);
        var model = new GeneratedProjectModelStore().load(modelFile);
        var panel = new QueryObjectResultPanel();

        SwingUtilities.invokeAndWait(() -> {
            ProjectInstancesPresentation.showSaved(panel, model, domain, List.of());
            find(panel, MultiView.class, view -> true)
                    .visibleSections(Set.of("Country", QueryObjectResultPanel.groupSectionKey("Country")));
            var outline = find(panel, GroupView.class, view -> true);
            assertNotNull(outline);
            assertFalse(outline.getTree().isRootVisible());
            // Countries has several group templates, so each template is a named root row
            // and the roster groups sit under "By political status".
            var roots = outline.getRootGroup().getChildren().stream().map(Viewable::getDisplayName).toList();
            assertEquals(roots.size(), outline.getTree().getRowCount(), roots.toString());
            var roster = outline.getRootGroup().getChildren().stream()
                    .filter(group -> "By political status".equals(group.getDisplayName())).findFirst().orElseThrow();
            var rosterNames = roster.getChildren().stream().map(Viewable::getDisplayName).collect(Collectors.toSet());
            assertTrue(rosterNames.containsAll(Set.of("UN members", "Other countries", "Territories and special areas")),
                    rosterNames.toString());
            var countries = find(panel, SearchableView.class, view -> !SwingUtilities.isDescendingFrom(view, outline));
            assertNotNull(countries);
            var all = countries.cardList().getVirtualList().items();
            assertEquals(domain.instancesOf("Country").size(), all.size());

            var un = roster.getChildren().stream()
                    .filter(group -> "UN members".equals(group.getDisplayName())).findFirst().orElseThrow();
            assertTrue(find(outline, GroupMembersView.class, view -> true).selectGroup(un, true));
            assertEquals(193, memberCards(outline).items().size());
            assertEquals(all, countries.cardList().getVirtualList().items());
        });
    }

    @Test void countryTypeLinksToTheMostSpecificSavedPoliticalGroupWithoutBuild() throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var snapshot = storage.snapshotFile("Countries");
        assumeTrue(snapshot.isFile(), "The local Countries snapshot is not checked in");
        var domain = DomainCatalog.open(snapshot, storage.modelFile("Countries"), storage);
        var countries = domain.instancesOf("Country").stream()
                .collect(Collectors.toMap(Viewable::getIdentifier, country -> country));
        var puertoRico = countries.get("Q1183");
        var usa = countries.get("Q30");
        var hungary = countries.get("Q28");
        var westernSahara = countries.get("Q6250");
        var subgroup = countryType(puertoRico);
        assertEquals("Territories of the United States", subgroup.getDisplayName());
        assertSame(usa, ConfiguredGroups.sourceRecord(subgroup));
        assertTrue(ConfiguredGroups.referenceSubgroupOwners(domain, subgroup.identityTypeName()).contains(usa));
        assertEquals("Territories of United Kingdom", countryType(countries.get("Q25305")).getDisplayName());
        assertEquals("Territories and special areas", subgroup.getParent().getDisplayName());
        assertTrue(subgroup.getParent().getChildren().stream().anyMatch(group -> group == subgroup));
        assertEquals(61, subgroup.getParent().getMembers().size());
        var usTerritories = assertInstanceOf(List.class, usa.fields().read("territories"));
        assertTrue(usTerritories.contains(puertoRico));
        assertTrue(usTerritories.containsAll(subgroup.getMembers()));
        assertEquals("UN members", countryType(hungary).getDisplayName());
        assertEquals("Territories and special areas", countryType(westernSahara).getDisplayName());
        var model = new GeneratedProjectModelStore().load(storage.modelFile("Countries"));
        SwingUtilities.invokeAndWait(() -> {
            var panel = new QueryObjectResultPanel();
            ProjectInstancesPresentation.showSaved(panel, model, domain, List.of());
            find(panel, MultiView.class, value -> true).visibleSections(Set.of("Country"));
            panel.setSize(1200, 800);
            layout(panel);
            var cards = find(panel, VirtualizedCardList.class, list -> list.items().contains(puertoRico));
            assertNotNull(cards);
            var card = (Container) cards.ensureVisible(puertoRico);
            assertNotNull(card);
            var link = find(card, ReferenceRow.class, row -> row.represents(FieldPath.of("countryType")));
            assertNotNull(link);
            link.setSize(320, 30);
            var point = new java.awt.Point(200, 12);
            link.beginSelection(point);
            link.endSelection(point);
            var outline = find(panel, GroupView.class, view -> true);
            assertNotNull(outline);
            assertEquals(subgroup.getIdentifier(), outline.selectedGroup().getIdentifier());
        });
    }

    private static objectview.group.ViewableGroup<?> countryType(Viewable country) {
        var groups = assertInstanceOf(List.class, country.fields().read("countryType"));
        assertEquals(1, groups.size());
        return assertInstanceOf(objectview.group.ViewableGroup.class, groups.getFirst());
    }

    @Test void savedLanguagesKeepLanguageAndFamilyCardsBesideTheFamilyOutline() throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var snapshot = storage.snapshotFile("Languages");
        assumeTrue(snapshot.isFile(), "The local Languages snapshot is not checked in");
        var modelFile = storage.modelFile("Languages");
        var domain = DomainCatalog.open(snapshot, modelFile, storage);
        var model = new GeneratedProjectModelStore().load(modelFile);
        var panel = new QueryObjectResultPanel();

        SwingUtilities.invokeAndWait(() -> {
            ProjectInstancesPresentation.showSaved(panel, model, domain, List.of());
            var outline = find(panel, GroupView.class, view -> true);
            assertNotNull(outline);
            assertFalse(outline.getTree().isRootVisible());
            // Two templates share the Language outline, so each keeps its named node.
            var templates = outline.getRootGroup().getChildren();
            var roots = templates.stream().filter(group -> "LanguageFamily groups".equals(group.getDisplayName()))
                    .findFirst().orElseThrow().getChildren();
            assertTrue(roots.stream().anyMatch(group -> "Q25268".equals(sourceIdentifier(group))),
                    "Afroasiatic is a top-level family");
            assertTrue(templates.stream().filter(group -> "Regional language groups".equals(group.getDisplayName()))
                    .findFirst().orElseThrow().getChildren().stream()
                    .anyMatch(group -> "Q1772864".equals(sourceIdentifier(group))),
                    "Pamir is a regional group beside the families");
            var indoEuropean = roots.stream().filter(group -> "Q19860".equals(sourceIdentifier(group)))
                    .findFirst().orElseThrow();
            assertFalse(indoEuropean.getChildren().isEmpty());

            var languages = find(panel, SearchableView.class, view ->
                    !SwingUtilities.isDescendingFrom(view, outline)
                            && view.cardList().getVirtualList().items().stream()
                            .anyMatch(card -> "Q1860".equals(card.getIdentifier())));
            var families = find(panel, SearchableView.class, view ->
                    !SwingUtilities.isDescendingFrom(view, outline)
                            && view.cardList().getVirtualList().items().stream()
                            .anyMatch(card -> "Q19860".equals(card.getIdentifier())));
            assertNotNull(languages, "English has a card in the Language panel");
            assertNotNull(families, "Indo-European has a card in the LanguageFamily panel");
            assertEquals(domain.instancesOf("Language").size(), languages.cardList().getVirtualList().items().size());
            assertEquals(domain.instancesOf("LanguageFamily").size(), families.cardList().getVirtualList().items().size());
            assertTrue(find(outline, GroupMembersView.class, view -> true).selectGroup(indoEuropean, true));
            assertSame(indoEuropean, outline.selectedGroup());
            assertTrue(panel.displayedObjectsByType().keySet().containsAll(Set.of("Language", "LanguageFamily")));
        });
    }

    @Test void leagueAndStadiumGroupingsShareOneTeamOutline() throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var model = new GeneratedProjectModelStore().load(storage.modelFileOf("sportsteams"));
        var stadiumClass = new GeneratedClassModel("Stadium");
        stadiumClass.addField("teams", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("SportTeam");
        model.addClass(stadiumClass);
        model.putGroupTemplate(new GroupTemplate("Stadium groups", stadiumClass, "", "teams", ""));
        var team = instance("Q1", "SportTeam", "A team");
        var league = instance("Q2", "League", "A league");
        var otherTeam = instance("Q3", "SportTeam", "Another team");
        var stadium = instance("Q4", "Stadium", "A stadium");
        league.put("teams", List.of(team, otherTeam));
        stadium.put("teams", List.of(team));
        var panel = new QueryObjectResultPanel();
        var domain = ProductCompiler.compile(model, List.of(team, otherTeam, league, stadium));
        SwingUtilities.invokeAndWait(() -> ProjectInstancesPresentation.showSaved(panel, model, domain, List.of()));
        SwingUtilities.invokeAndWait(() -> {
            var outline = find(panel, GroupView.class,
                    view -> "SportTeam groups".equals(view.getRootGroup().getDisplayName()));
            assertNotNull(outline);
            assertNull(find(panel, GroupView.class, view -> view != outline));
            var branches = outline.getRootGroup().getChildren().stream()
                    .sorted(java.util.Comparator.comparing(Viewable::getDisplayName)).toList();
            // Two templates share the outline, so each keeps its named branch.
            assertEquals(List.of("League groups", "Stadium groups"),
                    branches.stream().map(Viewable::getDisplayName).toList());
            assertEquals(List.of(List.of("A league"), List.of("A stadium")), branches.stream()
                    .map(branch -> branch.getChildren().stream().map(Viewable::getDisplayName).toList()).toList());
            assertFalse(outline.getTree().isRootVisible());
            assertEquals(2, outline.getTree().getRowCount());
            assertNotNull(find(panel, SearchableView.class, view ->
                    !SwingUtilities.isDescendingFrom(view, outline)
                            && view.cardList().getVirtualList().items().equals(List.of(team, otherTeam))));
            var host = find(outline, GroupMembersView.class, value -> true);
            assertNotNull(host);
            var groupTabs = find(host, JTabbedPane.class, value -> "objectview.group.tabs".equals(value.getName()));
            assertNotNull(groupTabs);
            assertEquals("Members", groupTabs.getTitleAt(groupTabs.getSelectedIndex()));
            assertNull(find(host, javax.swing.JToggleButton.class, b -> "Show group fields".equals(b.getText())));
            assertEquals(-1, groupTabs.indexOfTab("Group fields"));
            var leaves = branches.stream().map(branch -> branch.getChildren().iterator().next()).toList();
            assertTrue(host.selectGroup(leaves.getFirst(), true));
            assertEquals(-1, groupTabs.indexOfTab("Children"));
            assertEquals("Members", groupTabs.getTitleAt(groupTabs.getSelectedIndex()));
            assertEquals(List.of(team, otherTeam), find(host, VirtualizedCardList.class, value -> true).items());
            assertTrue(host.selectGroup(leaves.getLast(), true));
            assertEquals(List.of(team), find(host, VirtualizedCardList.class, value -> true).items());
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
        model.addClass(groupClass);
        model.putGroupTemplate(new GroupTemplate("CharacterGroup groups", groupClass, "", "members", ""));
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
        var domain = ProductCompiler.compile(model, List.of(instance("Q3", "Relic", "A relic"),
                group, secondGroup, instance("Q4", "Event", "An event"), member, secondMember,
                instance("Q5", "Location", "A location")));
        SwingUtilities.invokeAndWait(() ->
                ProjectInstancesPresentation.showSaved(panel, model, domain, List.of()));

        SwingUtilities.invokeAndWait(() -> {
            panel.setSize(1100, 760);
            layout(panel);
            var tabs = find(panel, JTabbedPane.class, value -> "objectview.sections.tabs".equals(value.getName()));
            assertNotNull(tabs);
            assertEquals("Relic · CharacterGroup · Event · Character", tabs.getTitleAt(0));
            assertEquals("Location · CharacterGroup groups", tabs.getTitleAt(1));
            tabs.setSelectedIndex(1);
            layout(panel);
            var groupView = find(panel, GroupView.class,
                    g -> g.getRootGroup().getDisplayName().contains("CharacterGroup"));
            var relic = find((Container) tabs.getComponentAt(1), javax.swing.JPanel.class,
                    p -> p.getBorder() instanceof javax.swing.border.TitledBorder b
                            && b.getTitle().startsWith("Location"));
            assertNotNull(groupView);
            assertNotNull(relic);
            var initialCards = memberCards(groupView);
            assertNotNull(initialCards, "The initial group's members are shown without a click.");
            assertEquals(List.of(member), initialCards.items());
            assertTrue(Math.abs(groupView.getWidth() - 2 * relic.getWidth()) < 30,
                    "The group section should be about twice the width of an ordinary class.");

            var multi = find(panel, MultiView.class, value -> true);
            String outlineKey = QueryObjectResultPanel.groupSectionKey("CharacterGroupMember");
            multi.visibleSections(Set.of("Relic", "CharacterGroup", "Event", "Location", outlineKey));
            var groupPage = SwingUtilities.getAncestorOfClass(JTabbedPane.class, groupView);
            if (groupPage instanceof JTabbedPane pages) {
                Component page = groupView;
                while (page.getParent() != pages) page = page.getParent();
                pages.setSelectedComponent(page);
            }
            layout(panel);
            var host = find(groupView, GroupMembersView.class, value -> true);
            var split = (JSplitPane) host.getComponent(0);
            assertNull(find(groupView, JButton.class, b -> "Show instances".equals(b.getText())),
                    "selection replaces the separate button");
            groupView.getTree().setSelectionRow(0);
            assertEquals(List.of(member), find(groupView, VirtualizedCardList.class, value -> true).items());
            // A described group's heading links to its description card.
            assertNotNull(descriptionLink(groupView, "A group"));
            groupView.getTree().setSelectionRow(1);
            assertEquals(List.of(secondMember),
                    find(groupView, VirtualizedCardList.class, value -> true).items());
            assertNotNull(descriptionLink(groupView, "Another group"));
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
            multi.visibleSections(Set.of("Relic", "Event", "Character", "Location", outlineKey));
            assertTrue(panel.activeRenderContext().focusTopLevel(group),
                    "a configured group instance has its own class card");
            assertTrue(panel.displayedObjectsByType().containsKey("CharacterGroup"));
            var groupNode = groupView.getRootGroup().getChildren().iterator().next();
            assertTrue(host.selectGroup(groupNode, true));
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
                    assertTrue(panel.activeRenderContext().focusTopLevel(groupNode),
                            "links to an outline node still select it in its window");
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
                    g -> g.getRootGroup().getChildren().stream().anyMatch(node ->
                            node.getKeyRef() != null && "NorseGroup".equals(node.getKeyRef().typeName())));
            assertNotNull(group);
            Component page = group;
            while (page.getParent() != tabs) page = page.getParent();
            tabs.setSelectedComponent(page);
            layout(panel);
            assertNotNull(group.selectedGroup(), "the outline opens on an actual group");
            var populated = group.getRootGroup().getChildren().stream()
                    .filter(node -> !node.getMembers().isEmpty()).findFirst().orElseThrow();
            assertTrue(find(group, GroupMembersView.class, view -> true).selectGroup(populated, true));
            var cards = memberCards(group);
            assertNotNull(cards, "Choosing a populated group shows its members immediately.");
            assertEquals(populated.getMembers().size(), cards.items().size());
        });
    }

    @Test void savedClassPanelsShowEveryDirectClassOfTheSameInstance() throws Exception {
        var model = new GeneratedProjectModel();
        model.rootClass().className("EgyptianDeity");
        model.addClass(new GeneratedClassModel("DeityGroup"));
        model.addClass(new GeneratedClassModel("AssessorOfMaat"));
        var group = instance("Q9133532", "EgyptianDeity", "Assessors of Maat");
        group.directClasses(Set.of("EgyptianDeity", "DeityGroup"));
        var assessor = instance("reviewed:row", "AssessorOfMaat", "Far-Strider");
        var domain = ProductCompiler.compile(model, List.of(group, assessor));
        var panel = new QueryObjectResultPanel();
        SwingUtilities.invokeAndWait(() -> {
            ProjectInstancesPresentation.showSaved(panel, model, domain, List.of());

            var sections = panel.displayedObjectsByType();
            assertEquals(List.of(group), sections.get("EgyptianDeity"));
            assertEquals(List.of(group), sections.get("DeityGroup"));
            assertSame(group, sections.get("DeityGroup").getFirst());
            assertEquals(List.of(assessor), sections.get("AssessorOfMaat"));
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
            var sections = panel.displayedObjectsByType();
            assertFalse(sections.containsKey("EgyptianDeityGroup"));
            assertTrue(sections.get("EgyptianDeity").stream()
                    .anyMatch(record -> "Q9133532".equals(record.getIdentifier())));
            assertFalse(sections.containsKey("MaatAssessorRecord"));
            assertFalse(domain.servedTypes().contains("MaatAssessorRecord"));
            assertFalse(domain.quizInputTypes().contains("MaatAssessorRecord"));
            find(panel, MultiView.class, value -> true).visibleSections(Set.of(QueryObjectResultPanel.groupSectionKey("DeityGroupMember")));
            var groupView = find(panel, GroupView.class, view -> view.getRootGroup().getChildren().stream()
                    .anyMatch(group -> "Q233458".equals(sourceIdentifier(group))));
            assertNotNull(groupView);
            assertEquals("Groups of Egyptian deities", groupView.getRootGroup().getDisplayName());
            assertMembershipSource(panel, groupView, "Q233458", "Wikipedia", 9);
            assertMembershipSource(panel, groupView, "Q265177", "Wikidata", 8);
            var assessors = groupView.getRootGroup().getChildren().stream()
                    .filter(group -> "Q9133532".equals(sourceIdentifier(group))).findFirst().orElseThrow();
            var host = find(groupView, GroupMembersView.class, value -> true);
            assertTrue(host.selectGroup(assessors, true));
            var assessorCards = memberCards(groupView);
            assertNotNull(assessorCards);
            assertEquals(42, assessorCards.items().size());
            assertEquals(38, assessorCards.items().stream()
                    .filter(card -> "MaatAssessorRecord".equals(card.typeName())).count());
            for (String qid : List.of("Q137439966", "Q48803719")) {
                var group = groupView.getRootGroup().getChildren().stream()
                        .filter(value -> qid.equals(sourceIdentifier(value))).findFirst().orElseThrow();
                assertTrue(group.getMembers().isEmpty());
                assertTrue(host.selectGroup(group, true));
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
                .filter(value -> qid.equals(sourceIdentifier(value))).findFirst().orElseThrow();
        var host = find(view, GroupMembersView.class, value -> true);
        assertTrue(host.selectGroup(group, true));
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

        var tabs = find(host, JTabbedPane.class, value -> "objectview.group.tabs".equals(value.getName()));
        var members = (Container) tabs.getComponentAt(tabs.indexOfTab("Members"));
        var card = find(members, Card.class, value -> value.renderedInstance() == group);
        assertNotNull(card, "Members shows the group's evidence using an ObjectView card");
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
