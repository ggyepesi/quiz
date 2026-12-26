package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.GenerationRun;
import domain.build.ProjectSave;
import domain.config.ClassKind;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.FieldRenderMode;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.schema.FieldType;
import domain.config.DomainReference;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.field.FieldSet;
import objectview.field.ViewableContractFieldSet;
import objectview.render.Card;
import objectview.render.GroupView;
import objectview.render.ReferenceRow;
import objectview.render.RenderContext;
import objectview.render.RenderingMode;
import objectview.search.SearchPanel;
import objectview.view.SearchableView;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Linked tabs follow the current saved files and reveal the same cards as the owner view. */
class LinkedDomainTabsTest {
    @TempDir Path root;

    private static void click(ReferenceRow row) {
        row.setSize(row.getPreferredSize());
        var point = new Point(Math.max(1, row.getWidth() - 3), row.getHeight() / 2);
        row.beginSelection(point);
        row.endSelection(point);
    }

    @Test void anAcceptedCountryReferenceUsesItsSavedCardNameBeforeAndAfterSaving() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        save(storage, project("Countries", "Country"), instance("Q837", "Nepal", "Country"));
        var geography = project("Geography", "Peak");
        reference(geography.rootClass(), "countries", "Countries:Country");
        var model = effective(storage, geography);
        var peak = instance("Q513", "Mount Everest", "Peak");
        var address = new DomainReference("Countries", "Country");
        var link = WikidataDynamicObject.domainReference("Q837", "Q837", address);
        peak.put("countries", List.of(link));
        var accepted = new GenerationRun(model, 1, null, List.of(peak), null, List.of());
        var snapshot = storage.snapshotFile("Geography");
        var acceptedView = DomainCatalog.inspectRun(snapshot, model, accepted, storage);
        assertFalse(snapshot.exists());

        var tabs = onEdt(() -> new LinkedDomainTabs(new QueryObjectResultPanel()));
        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> assertCountryLink(tabs, acceptedView.instancesOf("Peak").getFirst()));
        assertEquals("Q837", link.getDisplayName(), "presenting the link does not change the accepted data");

        save(storage, model, peak);
        var reopened = DomainCatalog.openProject(snapshot, storage.modelFile("Geography"), storage);
        SwingUtilities.invokeAndWait(() -> assertCountryLink(tabs, reopened.instancesOf("Peak").getFirst()));
    }

    private static void assertCountryLink(LinkedDomainTabs tabs, Viewable peak) {
        var context = new RenderContext();
        context.setReferenceOpener(tabs);
        context.setValueLinker(wikidata.ui.WikidataLinks.valueLinker());
        var countries = ViewConfig.leaf();
        countries.addField(ViewableContractFieldSet.DISPLAY_KEY, ViewConfig.leaf());
        var view = ViewConfig.leaf();
        view.addField("countries", countries);
        var card = new Card(peak, view, context, false);
        var row = find(card, ReferenceRow.class);
        assertNotNull(row);
        assertTrue(row.matchesRenderedText(List.of("Nepal"), true));
        assertEquals("", row.url(), "the Wikidata ID linker does not replace the card destination");
        var pane = find(tabs.component(), JTabbedPane.class);
        pane.setSelectedIndex(0);
        click(row);
        var countryPanel = panel(tabs, "Countries");
        assertSame(countryPanel, pane.getSelectedComponent());
        assertEquals("Q837", countryPanel.displayedObjectsByType().get("Country").getFirst().getIdentifier());
    }

    @Test void linkedCountriesUseAcceptedDesertRelationshipsBeforeSave() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var countries = project("Countries", "Country");
        var geographySection = new GeneratedClassModel("CountryGeography");
        geographySection.classKind(ClassKind.OWNED);
        countries.addClass(geographySection);
        var section = countries.rootClass().addField("geography", FieldType.ENTITY, FieldCardinality.SINGLE);
        section.entityClassName(geographySection.className());
        section.mapping().productionKind(FieldProductionKind.OWNED_COMPONENT);
        var deserts = geographySection.addField("deserts", FieldType.ENTITY, FieldCardinality.COLLECTION);
        deserts.entityClassName("Geography:Desert");
        deserts.renderMode(FieldRenderMode.REFERENCE);
        deserts.mapping().productionKind(FieldProductionKind.INVERT);
        deserts.mapping().inverseField("countries");
        effective(storage, countries);

        var geography = project("Geography", "Desert");
        reference(geography.rootClass(), "countries", "Countries:Country");
        var countryAddress = new DomainReference("Countries", "Country");
        var chile = WikidataDynamicObject.domainReference("Q298", "Chile", countryAddress);
        var peru = WikidataDynamicObject.domainReference("Q419", "Peru", countryAddress);
        var savedDesert = instance("Q47141", "Atacama Desert", "Desert");
        savedDesert.put("countries", List.of(peru));
        save(storage, geography, savedDesert);
        save(storage, countries, instance("Q298", "Chile", "Country"), instance("Q419", "Peru", "Country"));
        var model = effective(storage, geography);
        var geographySnapshot = storage.snapshotFile("Geography").toPath();
        var countriesSnapshot = storage.snapshotFile("Countries").toPath();
        byte[] savedGeography = Files.readAllBytes(geographySnapshot);
        byte[] savedCountries = Files.readAllBytes(countriesSnapshot);

        var main = new QueryObjectResultPanel();
        var tabs = onEdt(() -> new LinkedDomainTabs(main));
        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> assertDesertBacklink(tabs, "Q419", "Q298"));

        var newDesert = instance("Q47141", "Atacama Desert", "Desert");
        newDesert.put("countries", List.of(chile));
        var accepted = new GenerationRun(model, 1, null, List.of(newDesert), null, List.of());
        var acceptedView = DomainCatalog.inspectRun(geographySnapshot.toFile(), model, accepted, storage);
        SwingUtilities.invokeAndWait(() -> {
            ProjectInstancesPresentation.showSaved(main, model, acceptedView, List.of());
            tabs.use(model, storage, accepted);
            assertTrue(tabs.open(chile, null, () -> { throw new AssertionError("Chile is saved"); }));
        });
        awaitLinkedDomains(tabs);
        SwingUtilities.invokeAndWait(() -> {
            assertSame(panel(tabs, "Countries"), find(tabs.component(), JTabbedPane.class).getSelectedComponent());
            var backlink = assertDesertBacklink(tabs, "Q298", "Q419");
            assertTrue(tabs.open(backlink, null, () -> { throw new AssertionError("Atacama is open"); }));
            assertSame(main, find(tabs.component(), JTabbedPane.class).getSelectedComponent());
        });
        assertArrayEquals(savedGeography, Files.readAllBytes(geographySnapshot));
        assertArrayEquals(savedCountries, Files.readAllBytes(countriesSnapshot));

        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> assertDesertBacklink(tabs, "Q419", "Q298"));
        save(storage, model, newDesert);
        SwingUtilities.invokeAndWait(tabs::invalidateSavedRelationships);
        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> assertDesertBacklink(tabs, "Q298", "Q419"));
        assertArrayEquals(savedCountries, Files.readAllBytes(countriesSnapshot));
    }

    private static Viewable assertDesertBacklink(LinkedDomainTabs tabs, String withLink, String withoutLink) {
        var cards = panel(tabs, "Countries").displayedObjectsByType().get("Country");
        var owner = cards.stream().filter(card -> withLink.equals(card.getIdentifier())).findFirst().orElseThrow();
        var other = cards.stream().filter(card -> withoutLink.equals(card.getIdentifier())).findFirst().orElseThrow();
        var section = (Viewable) FieldSet.of(owner).read("geography");
        var links = (List<?>) FieldSet.of(section).read("deserts");
        assertEquals(1, links.size());
        var link = (Viewable) links.getFirst();
        assertEquals("Q47141", link.getIdentifier());
        assertEquals(new DomainReference("Geography", "Desert"), DomainReference.targetOf(link).orElseThrow());
        assertNull(FieldSet.of(other).read("geography"));
        return link;
    }

    @Test void savingNewRelationshipsRefreshesTheAlreadyOpenLinkedTab() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var countries = project("Countries", "Country");
        var deserts = countries.rootClass().addField("deserts", FieldType.ENTITY, FieldCardinality.COLLECTION);
        deserts.entityClassName("Geography:Desert");
        deserts.renderMode(FieldRenderMode.REFERENCE);
        deserts.mapping().productionKind(FieldProductionKind.INVERT);
        deserts.mapping().inverseField("countries");
        var geography = project("Geography", "Desert");
        reference(geography.rootClass(), "countries", "Countries:Country");
        var country = new DomainReference("Countries", "Country");
        var desert = instance("Q47141", "Atacama Desert", "Desert");
        desert.put("countries", List.of(WikidataDynamicObject.domainReference("Q419", "Peru", country)));
        save(storage, geography, desert);
        save(storage, countries, instance("Q298", "Chile", "Country"), instance("Q419", "Peru", "Country"));
        var model = effective(storage, geography);
        var countriesSnapshot = storage.snapshotFile("Countries").toPath();
        byte[] savedCountries = Files.readAllBytes(countriesSnapshot);

        var tabs = onEdt(() -> new LinkedDomainTabs(new QueryObjectResultPanel()));
        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> {
            find(tabs.component(), JTabbedPane.class).setSelectedComponent(panel(tabs, "Countries"));
            assertEquals("Q47141", savedDeserts(tabs, "Q419").getFirst().getIdentifier());
            assertTrue(savedDeserts(tabs, "Q298").isEmpty());
        });

        desert.put("countries", List.of(WikidataDynamicObject.domainReference("Q298", "Chile", country)));
        save(storage, model, desert);
        SwingUtilities.invokeAndWait(tabs::invalidateSavedRelationships);
        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> {
            assertSame(panel(tabs, "Countries"), find(tabs.component(), JTabbedPane.class).getSelectedComponent());
            var links = savedDeserts(tabs, "Q298");
            assertEquals(1, links.size());
            assertEquals("Q47141", links.getFirst().getIdentifier());
            assertEquals(new DomainReference("Geography", "Desert"), DomainReference.targetOf(links.getFirst()).orElseThrow());
            assertTrue(savedDeserts(tabs, "Q419").isEmpty());
        });
        assertArrayEquals(savedCountries, Files.readAllBytes(countriesSnapshot));
    }

    private static List<Viewable> savedDeserts(LinkedDomainTabs tabs, String owner) {
        var card = panel(tabs, "Countries").displayedObjectsByType().get("Country").stream()
                .filter(object -> owner.equals(object.getIdentifier())).findFirst().orElseThrow();
        var value = FieldSet.of(card).read("deserts");
        return value instanceof List<?> list ? list.stream().map(Viewable.class::cast).toList() : List.of();
    }

    @Test void restoringAMissingTargetModelMakesTheLinkWorkInTheSameWindow() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var countries = project("Countries", "Country");
        reference(countries.rootClass(), "language", "Languages:Language");
        save(storage, project("Languages", "Language"), instance("Q1860", "English", "Language"));
        var targetModel = storage.modelFile("Languages").toPath();
        var backup = Files.move(targetModel, root.resolve("unavailable.model.json"));
        var model = effective(storage, countries);
        assertNull(model.findClass("Languages:Language"));
        var link = WikidataDynamicObject.domainReference("Q1860", "English", new DomainReference("Languages", "Language"));
        var tabs = onEdt(() -> new LinkedDomainTabs(new QueryObjectResultPanel()));

        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> assertFalse(tabs.available(link)));

        Files.move(backup, targetModel);
        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> {
            assertTrue(tabs.available(link));
            var languages = panel(tabs, "Languages");
            var pane = find(tabs.component(), JTabbedPane.class);
            assertTrue(tabs.open(link, null, () -> { throw new AssertionError("the target is saved"); }));
            assertSame(languages, pane.getSelectedComponent());
            assertEquals("English", languages.displayedObjectsByType().get("Language").getFirst().getDisplayName());
        });
    }

    @Test void aMissingLanguageCardOpensTheGroupWithTheSameDescriptionIdentity() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var countries = project("Countries", "Country");
        reference(countries.rootClass(), "language", "Languages:Language");
        var languages = project("Languages", "Language");
        var family = new GeneratedClassModel("LanguageFamily");
        reference(family, "members", "Language");
        languages.addClass(family);
        languages.putGroupTemplate(new domain.config.GroupTemplate("Language families", family, "", "members", ""));
        var english = instance("Q1860", "English", "Language");
        var first = instance("Q10", "First family", "LanguageFamily");
        first.put("members", List.of(english));
        var target = instance("Q11", "Target family", "LanguageFamily");
        target.put("members", List.of(english));
        save(storage, languages, english, first, target);

        var model = effective(storage, countries);
        var tabs = onEdt(() -> new LinkedDomainTabs(new QueryObjectResultPanel()));
        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> {
            var link = WikidataDynamicObject.domainReference(
                    "Q11", "Target family", new DomainReference("Languages", "Language"));
            assertTrue(tabs.available(link));
            assertTrue(tabs.open(link, null, () -> { throw new AssertionError("the group is saved"); }));
            var group = find(panel(tabs, "Languages"), GroupView.class).selectedGroup();
            assertEquals("Q11", group.description().getIdentifier());
            assertEquals(List.of("English"), group.getMembers().stream().map(Viewable::getDisplayName).toList());
            var unknown = WikidataDynamicObject.domainReference(
                    "Q12", "Unknown", new DomainReference("Languages", "Language"));
            assertFalse(tabs.available(unknown));
        });
    }

    @Test void restoringAndRemovingASnapshotUpdatesTheSameWindowAndKeepsUnchangedTabs() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var countries = project("Countries", "Country");
        reference(countries.rootClass(), "language", "Languages:Language");
        var languages = project("Languages", "Language");
        new GeneratedProjectModelStore().save(languages, storage.modelFile("Languages"));
        var model = effective(storage, countries);
        var link = WikidataDynamicObject.domainReference("Q1860", "English", new DomainReference("Languages", "Language"));
        var main = new QueryObjectResultPanel();
        var tabs = onEdt(() -> new LinkedDomainTabs(main));

        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> assertFalse(tabs.available(link)));

        save(storage, languages, instance("Q1860", "English", "Language"));
        refresh(tabs, model, storage);
        var originalPanel = onEdt(() -> {
            assertTrue(tabs.available(link));
            return panel(tabs, "Languages");
        });

        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> assertSame(originalPanel, panel(tabs, "Languages")));

        save(storage, languages, instance("Q1860", "Modern English", "Language"));
        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> {
            var updated = panel(tabs, "Languages");
            assertNotSame(originalPanel, updated);
            assertEquals("Modern English", updated.displayedObjectsByType().get("Language")
                    .getFirst().getDisplayName());
        });

        Files.move(storage.snapshotFile("Languages").toPath(), root.resolve("unpublished.json"));
        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> {
            assertFalse(tabs.available(link));
            assertNull(find(tabs.component(), JTabbedPane.class), "the linked snapshot was removed");
        });
    }

    @Test void oneUnreadableSnapshotLeavesTheHealthyGroupsAndTheirLinksAvailable() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var countries = project("Countries", "Country");
        reference(countries.rootClass(), "broken", "Broken:Language");
        reference(countries.rootClass(), "healthy", "Languages:Language");
        var broken = project("Broken", "Language");
        save(storage, broken, instance("Q1", "Unavailable language", "Language"));
        Path brokenSnapshot = storage.snapshotFile("Broken").toPath();
        byte[] intact = Files.readAllBytes(brokenSnapshot);
        Files.writeString(brokenSnapshot, "invalid snapshot");

        var languages = project("Languages", "Language");
        var family = new GeneratedClassModel("LanguageFamily");
        reference(family, "members", "Language");
        languages.putGroupTemplate(new domain.config.GroupTemplate(family.className() + " groups", family, "", "members", ""));
        languages.addClass(family);
        var english = instance("Q1860", "English", "Language");
        var familyInstance = instance("Q2", "Family", "LanguageFamily");
        familyInstance.put("members", List.of(english));
        save(storage, languages, english, familyInstance);

        var model = effective(storage, countries);
        var tabs = onEdt(() -> new LinkedDomainTabs(new QueryObjectResultPanel()));
        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> {
            assertTrue(status(tabs.component()).getText().contains("Could not load Broken instances"));
            assertNotNull(find(panel(tabs, "Languages"), GroupView.class), "linked groups use the ordinary view");
            assertTrue(tabs.available(WikidataDynamicObject.typedReference(
                    "Q1860", "English", "Languages:Language")));
            assertTrue(tabs.available(WikidataDynamicObject.typedReference(
                    "Q1", "Unknown language", "Broken:Language")), "failed reads leave availability unknown");
        });

        Files.write(brokenSnapshot, intact);
        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("", status(tabs.component()).getText());
            assertNotNull(panel(tabs, "Broken"));
        });
    }

    @Test void aLinkToABaseClassRevealsItsHiddenConcreteCardInTheMainTab() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var countries = project("Countries", "Country");
        countries.addClass(new GeneratedClassModel("Place"));
        countries.rootClass().baseClassName("Place");
        countries.addClass(new GeneratedClassModel("Region"));
        reference(countries.rootClass(), "language", "Languages:Language");
        save(storage, project("Languages", "Language"), instance("Q1860", "English", "Language"));
        save(storage, countries, instance("Q30", "United States", "Country"),
                instance("Q46", "Europe", "Region"));
        var model = effective(storage, countries);
        var domain = DomainCatalog.open(storage.snapshotFile("Countries"), storage.modelFile("Countries"), storage);
        var main = new QueryObjectResultPanel();
        var tabs = onEdt(() -> {
            var linked = new LinkedDomainTabs(main);
            main.hiddenClassSections(Set.of("Country"));
            ProjectInstancesPresentation.showSaved(main, model, domain, List.of());
            return linked;
        });

        refresh(tabs, model, storage);
        SwingUtilities.invokeAndWait(() -> {
            var pane = find(tabs.component(), JTabbedPane.class);
            pane.setSelectedComponent(panel(tabs, "Languages"));
            assertFalse(main.displayedObjectsByType().containsKey("Country"));
            var link = WikidataDynamicObject.domainReference("Q30", "United States", new DomainReference("Countries", "Place"));
            assertTrue(tabs.available(link));
            assertTrue(tabs.open(link, null, () -> { throw new AssertionError("card is present"); }));
            assertSame(main, pane.getSelectedComponent());
            assertEquals("United States", main.displayedObjectsByType().get("Country").getFirst().getDisplayName());
        });
    }

    @Test void completionRefreshesATableRowAlreadyPaintedWhileLoading() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var available = new AtomicBoolean(true);
            var view = new Country();
            var context = new RenderContext();
            context.setReferenceOpener(new RenderContext.ReferenceOpener() {
                @Override public boolean available(Viewable target) { return available.get(); }

                @Override public boolean open(Viewable target, Component source, Runnable unavailable) {
                    return true;
                }
            });
            var browser = SearchableView.builder(List.of(view)).sample(view)
                    .mode(RenderingMode.TABLE).renderContext(context)
                    .configState(new SearchPanel.ConfigState(null, null, ViewConfig.of(Country.class)))
                    .build();
            var table = browser.table();
            var row = table.row(view);
            assertNotNull(find(row, ReferenceRow.class));

            available.set(false);
            LinkedDomainTabs.refreshRenderedInstances(row);
            assertNull(find(table.row(view), ReferenceRow.class));
        });
    }

    public static final class Country extends ViewableAdapter {
        private final Viewable language =
                WikidataDynamicObject.domainReference("Q1860", "English", new DomainReference("Languages", "Language"));

        @Override public String getIdentifier() { return "Q30"; }
        @Override public String getDisplayName() { return "United States"; }
    }

    private static void reference(GeneratedClassModel owner, String field, String target) {
        owner.addField(field, FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName(target);
    }

    private static GeneratedProjectModel project(String name, String className) {
        var project = new GeneratedProjectModel();
        project.name(name);
        project.rootClass().className(className);
        return project;
    }

    private static WikidataDynamicObject instance(String id, String label, String type) {
        var object = new WikidataDynamicObject(id, label);
        object.type(type);
        return object;
    }

    private static void save(DomainStorage storage, GeneratedProjectModel model,
                             WikidataDynamicObject... roots) throws Exception {
        var run = new ProjectSave.Run(new ArrayList<>(List.of(roots)), List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, run, null, List.of()), storage).write();
    }

    private static GeneratedProjectModel effective(DomainStorage storage, GeneratedProjectModel model)
            throws Exception {
        var store = new GeneratedProjectModelStore();
        store.save(model, storage.modelFile(model.name()));
        return store.load(storage.modelFile(model.name()));
    }

    private static void refresh(LinkedDomainTabs tabs, GeneratedProjectModel project, DomainStorage storage)
            throws Exception {
        SwingUtilities.invokeAndWait(() -> tabs.use(project, storage));
        awaitLinkedDomains(tabs);
    }

    private static void awaitLinkedDomains(LinkedDomainTabs tabs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (onEdt(() -> status(tabs.component()).getText().startsWith("Loading"))) {
            assertTrue(System.nanoTime() < deadline, "linked domains finish loading");
            Thread.sleep(25);
        }
    }

    private static QueryObjectResultPanel panel(LinkedDomainTabs tabs, String name) {
        var pane = find(tabs.component(), JTabbedPane.class);
        assertNotNull(pane);
        int index = pane.indexOfTab(name);
        assertTrue(index >= 0, "linked tab exists for " + name);
        return (QueryObjectResultPanel) pane.getComponentAt(index);
    }

    private static JLabel status(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JLabel label && "linked.domains.status".equals(label.getName())) {
                return label;
            }
        }
        throw new AssertionError("No linked-domain status");
    }

    private static <T> T onEdt(java.util.function.Supplier<T> action) throws Exception {
        var result = new AtomicReference<T>();
        SwingUtilities.invokeAndWait(() -> result.set(action.get()));
        return result.get();
    }

    private static <T extends Component> T find(Component root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                var value = find(child, type);
                if (value != null) return value;
            }
        }
        return null;
    }
}
