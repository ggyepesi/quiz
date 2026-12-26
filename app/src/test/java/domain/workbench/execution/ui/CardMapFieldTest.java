package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.build.DomainSave;
import domain.config.DatasourceModelFixture;
import domain.config.DatasourceResultViews;
import domain.config.DomainReference;
import domain.config.FieldCardinality;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.OpenMapBinding;
import domain.config.OnDemandFields;
import domain.config.FieldProductionKind;
import domain.datasource.Datasources;
import domain.datasource.MapPictures;
import domain.datasource.MapViews;
import domain.datasource.SettlementMapPoints;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRecipe;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthDatasourceProvider;
import domain.datasource.naturalearth.NaturalEarthMapFixture;
import domain.datasource.regionmap.RegionMapCatalogue;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.field.DisclosureValue;
import objectview.field.FieldSet;
import objectview.media.ImagePane;
import objectview.render.Card;
import objectview.render.LinkRow;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JComponent;
import javax.swing.JTabbedPane;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CardMapFieldTest {
    @TempDir Path temp;

    @Test void equalMapDrawingsShareTheirImageAcrossCardsButDifferentLabelsAndPointsStaySeparate() throws Exception {
        var outline = List.of("M10 10H100V100H10Z");
        var result = new MapViewOperation.Result("0 0 120 120", null, outline, null,
                List.of(20.0, 40.0), null, List.of(), null, null);
        var sameDrawing = result.withInstanceFields(Map.of("source", "https://example.test/other-layer"),
                List.of(new MapViewOperation.Label("Nearby place", 50, 50)));
        var otherPoint = new MapViewOperation.Result("0 0 120 120", null, outline, null,
                List.of(40.0, 40.0), null, List.of(), null, null);

        var unlabelled = MapPictures.cardImage(result, false);
        assertSame(unlabelled, MapPictures.cardImage(sameDrawing, false));
        assertNotSame(unlabelled, MapPictures.cardImage(sameDrawing, true));
        assertNotSame(unlabelled, MapPictures.cardImage(otherPoint, false));
    }

    @Test void namedMapUsesTheSelectedFieldAfterSavingAndReopening() throws Exception {
        var storage = DomainStorage.in(temp.toFile());
        DatasourceModelFixture.copyTo(storage);
        var project = new GeneratedProjectModel();
        project.name("Map fixture");
        new GeneratedProjectModelStore().addSystemDatasourceClasses(project, storage);
        var type = project.getOrCreateClass("Country");
        project.rootClass(type);
        type.addField("savedCode", FieldType.STRING, FieldCardinality.SINGLE);
        var resultView = new ViewConfig().fieldTabs(List.of(
                new ViewConfig.Tab("Map", List.of("map")),
                new ViewConfig.Tab("Details", List.of("isoCode", "name", "latitude", "longitude", "bounds", "source"))));
        var savedView = DatasourceResultViews.write(project.findDatasourceClass("NaturalEarth"), resultView);
        assertTrue(savedView.path("fields").has("map"));
        assertTrue(savedView.findValues("allFields").isEmpty());
        assertTrue(savedView.findValues("addListener").isEmpty());
        String generationSignature = DomainSave.signature(project);
        assertFalse(generationSignature.isBlank());
        var openMap = type.addField("openMap", FieldType.MAP_VIEW, FieldCardinality.SINGLE);
        openMap.mapping().productionKind(FieldProductionKind.ON_DEMAND);
        openMap.sourceBindings().add(OnDemandFields.bind(project, type, openMap, new SourceRecipe(
                NaturalEarthDatasourceProvider.ID, NaturalEarthDatasourceProvider.COUNTRY,
                Map.of(NaturalEarthDatasourceProvider.CODE_FIELD, "savedCode")), Datasources.standard()));
        openMap.resultView(savedView);
        assertEquals(generationSignature, DomainSave.signature(project));
        var country = new WikidataDynamicObject("Q28", "Country with a configured map");
        country.type("Country");
        country.put("savedCode", "HU");
        var cache = NaturalEarthData.in(storage).cacheFile();
        Files.createDirectories(cache.getParent());
        Files.writeString(cache, """
                {"type":"FeatureCollection","features":[
                  {"type":"Feature","properties":{"ISO_A2":"HU","SUBUNIT":"Hungary","CONTINENT":"Europe","NAME":"Hungary","LABEL_X":19,"LABEL_Y":47},
                   "geometry":{"type":"Polygon","coordinates":[[[16,45],[22,45],[22,48],[16,48],[16,45]]]}}]}
                """);
        var modelFile = storage.modelFile(project.name());
        var snapshot = storage.snapshotFile(project.name());
        Files.createDirectories(modelFile.toPath().getParent());
        var store = new GeneratedProjectModelStore();
        store.save(project, modelFile);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(country), snapshot, project, List.of());
        var reopened = store.load(modelFile);
        var reopenedCountry = reopened.findClass("Country");
        assertEquals(savedView, OnDemandFields.declared(reopened, reopenedCountry).getFirst().resultView());
        checkCard(storage, reopened, DomainCatalog.open(snapshot, modelFile, storage), "savedCode");
    }

    @Test void theSavedHungaryCardStartsWithTheMapFoldedAndShowsEachExtentInline() throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var modelFile = storage.modelFile("Countries");
        var snapshot = storage.snapshotFile("Countries");
        assumeTrue(snapshot.isFile() && Files.isRegularFile(NaturalEarthData.in(storage).cacheFile()),
                "This check needs the local Countries snapshot and Natural Earth cache.");
        var model = new GeneratedProjectModelStore().load(modelFile);
        checkCard(storage, model, DomainCatalog.open(snapshot, modelFile, storage), "isoCode");
    }

    @Test void settlementAndRiverCardsUseSavedLinksAndKeepBothMapSourcesInDetails() throws Exception {
        var storage = DomainStorage.in(temp.toFile());
        var repo = DomainStorage.in(new File("../data/wikidata"));
        DatasourceModelFixture.copyTo(storage);
        for (String name : List.of("Countries", "Geography")) {
            var file = storage.modelFile(name).toPath();
            Files.createDirectories(file.getParent());
            Files.copy(repo.modelFile(name).toPath(), file);
        }
        var earth = NaturalEarthData.in(storage);
        Files.createDirectories(earth.cacheFile().getParent());
        NaturalEarthMapFixture.writeRelief(earth.cacheFile().getParent().getParent());
        Files.writeString(earth.cacheFile(), """
                {"type":"FeatureCollection","features":[
                 {"type":"Feature","properties":{"SUBUNIT":"Hungary","ISO_A2":"HU"},
                  "geometry":{"type":"Polygon","coordinates":[[[16,45],[23,45],[23,49],[16,49],[16,45]]]}}]}
                """);
        var hungary = object("Q28", "Hungary", "Country");
        hungary.put("isoCode", "HU");
        var budapest = object("Q1781", "Budapest", "Settlement");
        var aasiaat = object("Q211218", "Aasiaat", "Settlement");
        var anigobwi = object("Q125562036", "Anigobwi", "Settlement");
        var countries = new GeneratedProjectModelStore().load(storage.modelFile("Countries"));
        var snapshots = new WikidataDynamicObjectJsonStore();
        snapshots.saveWithFieldGraph(List.of(hungary, budapest, aasiaat, anigobwi),
                storage.snapshotFile("Countries"), countries, List.of());

        var danube = object("Q1653", "Danube", "River");
        var como = object("Q15523", "Lake Como", "BodyOfWater");
        danube.put("countries", List.of(countriesLink(hungary)));
        danube.put("nearbySettlements", List.of(countriesLink(budapest)));
        var geography = new GeneratedProjectModelStore().load(storage.modelFile("Geography"));
        var snapshot = storage.snapshotFile("Geography");
        snapshots.saveWithFieldGraph(List.of(danube, como), snapshot, geography, List.of());
        var domain = DomainCatalog.open(snapshot, storage.modelFile("Geography"), storage);
        var viewer = new QueryObjectResultPanel();
        var tabs = new LinkedDomainTabs[1];
        SwingUtilities.invokeAndWait(() -> {
            tabs[0] = new LinkedDomainTabs(viewer);
            tabs[0].use(geography, storage);
            ProjectInstancesPresentation.showSaved(viewer, geography, domain, List.of());
        });
        var linked = awaitCountriesTab(tabs[0].component());
        var points = SettlementMapPoints.bundled();
        var settlementLayers = countries.datasourceMethod("natural-earth", "settlement").geometryLayers();
        for (var city : List.of(budapest, aasiaat, anigobwi)) {
            var saved = linked.displayedObjectsByType().get("Settlement").stream()
                    .filter(card -> card.getIdentifier().equals(city.getIdentifier())).findFirst().orElseThrow();
            var map = expandMap(linked, saved);
            var plain = awaitMapImage(map, "Map");
            var geometry = points.match(settlementLayers, city.getIdentifier());
            var point = geometry.geometry();
            if (city == budapest) {
                assertBudapestAppearance(map, plain, point, geometry.layer().sourceUrl());
            } else {
                assertMapDetails(map, Set.of(point.sourceUrl(), NaturalEarthData.URL),
                        Map.of("latitude", point.latitude(), "longitude", point.longitude()));
            }
        }

        var map = expandMap(viewer, domain.memberRoots().stream()
                .filter(card -> "Q1653".equals(card.getIdentifier())).findFirst().orElseThrow());
        var shown = awaitMapImage(map, "Map");
        var services = MapViews.services(earth, points, new RegionMapCatalogue.Loader(storage));
        var riverMethod = OpenMapBinding.resolve(geography, OpenMapBinding.calls(geography, geography.findClass("River")).getFirst().binding(),
                Datasources.standard());
        var expected = riverMethod.open("Q1653", List.of(
                mapLink(countries, hungary, "HU"), mapLink(countries, budapest, "Q1781")), services);
        assertEquals(2, expected.context().size());
        assertMapDetails(map, Set.of(expected.source().url(), NaturalEarthData.URL), Map.of());
        assertArrayEquals(pixels(MapPictures.cardPng(expected, false)), pixels(shown.pngBytes()));

        var lake = expandMap(viewer, domain.memberRoots().stream()
                .filter(card -> como.getIdentifier().equals(card.getIdentifier())).findFirst().orElseThrow());
        awaitMapImage(lake, "Map");
        SwingUtilities.invokeAndWait(() -> assertEquals("Global lakes and reservoirs", layerChoices(lake).getSelectedItem().toString()));
        pickLayer(lake, "Regional lakes — Europe");
        String regionSource = "https://github.com/nvkelso/natural-earth-vector/blob/v5.1.2/geojson/ne_10m_lakes_europe.geojson";
        awaitText(lake, "source", "Regional lakes — Europe|" + regionSource);
        pickLayer(lake, "Marine areas");
        awaitText(lake, "map.status", "No map in this layer for Lake Como.");
        SwingUtilities.invokeAndWait(() -> assertEquals("Regional lakes — Europe", layerChoices(lake).getSelectedItem().toString()));
        assertMapDetails(lake, Set.of(regionSource, NaturalEarthData.URL), Map.of());
    }

    @Test void nileSelectsTheDrawnLayerAndZoomReusesIt() throws Exception {
        var storage = DomainStorage.in(temp.toFile());
        var repo = DomainStorage.in(new File("../data/wikidata"));
        var geography = new GeneratedProjectModelStore().load(repo.modelFile("Geography"));
        var binding = OpenMapBinding.calls(geography, geography.findClass("River")).getFirst().binding();
        var declaration = OpenMapBinding.declaration(geography, binding);
        var method = OpenMapBinding.resolve(geography, binding, Datasources.standard());
        var earth = NaturalEarthData.in(storage);
        Files.createDirectories(earth.cacheFile().getParent());
        NaturalEarthMapFixture.writeRelief(earth.cacheFile().getParent().getParent());
        Files.writeString(earth.cacheFile(), """
                {"type":"FeatureCollection","features":[
                 {"type":"Feature","properties":{"SUBUNIT":"Egypt","ISO_A2":"EG"},
                  "geometry":{"type":"Polygon","coordinates":[[[25,22],[36,22],[36,32],[25,32],[25,22]]]}}]}
                """);
        var services = MapViews.services(earth, SettlementMapPoints.bundled(), new RegionMapCatalogue.Loader(storage));
        var request = new OpenMapFields.Request("Nile", method, "Q3392", declaration.owner(), null,
                MapViewOperation.Appearance.DEFAULT, "", declaration.geometryLayers());
        var opens = new AtomicInteger();
        var panel = new AtomicReference<CardMapView>();
        SwingUtilities.invokeAndWait(() -> panel.set(new CardMapView(request, () -> {
            opens.incrementAndGet();
            return services;
        }, List.of(), false, () -> {})));

        var fit = awaitMapImage(panel.get(), "Map");
        String globalRivers = "Global rivers and lake centerlines";
        SwingUtilities.invokeAndWait(() -> {
            var layers = layerChoices(panel.get());
            assertEquals(globalRivers, layers.getSelectedItem().toString());
            assertEquals(List.of(globalRivers, "Regional rivers — Australia", "Regional rivers — Europe",
                    "Regional rivers — North America"),
                    IntStream.range(0, layers.getItemCount()).mapToObj(index -> layers.getItemAt(index).toString()).toList());
        });
        clickZoom(panel.get(), "Zoom in");
        var closer = awaitMapImage(panel.get(), "Map");
        assertFalse(Arrays.equals(pixels(fit.pngBytes()), pixels(closer.pngBytes())));
        clickZoom(panel.get(), "Zoom out");
        var restored = awaitMapImage(panel.get(), "Map");
        assertArrayEquals(pixels(fit.pngBytes()), pixels(restored.pngBytes()));
        assertEquals(1, opens.get(), "Changing zoom reuses the loaded geometry and background");
        pickLayer(panel.get(), "Regional rivers — Europe");
        awaitText(panel.get(), "map.status", "No map in this layer for Nile.");
        SwingUtilities.invokeAndWait(() -> assertEquals(globalRivers, layerChoices(panel.get()).getSelectedItem().toString()));
        assertSame(restored, awaitMapImage(panel.get(), "Map"));
        if (!GraphicsEnvironment.isHeadless()) verifyNileFullSizeMap(panel.get(), opens);
    }

    private static void verifyNileFullSizeMap(CardMapView inline, AtomicInteger opens) throws Exception {
        SwingUtilities.invokeAndWait(() -> backgroundChoices(inline).setSelectedIndex(1));
        var shaded = awaitMapImage(inline, "Map");
        clickZoom(inline, "Zoom in");
        var zoomedInline = awaitMapImage(inline, "Map");
        int opensBeforeDoubleClick = opens.get();
        var window = new AtomicReference<JDialog>();
        var fullSize = new AtomicReference<CardMapView>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                window.set(openFullSizeWindow(zoomedInline));
                assertFalse(window.get().isModal());
                var panel = fullSizeMap(window.get());
                fullSize.set(panel);
                assertEquals("Shaded relief", backgroundChoices(panel).getSelectedItem().toString());
                assertEquals("Global rivers and lake centerlines", layerChoices(panel).getSelectedItem().toString());
                assertEquals("125%", zoomButton(panel, "Reset zoom").getText());
                var image = components(panel).filter(ImagePane.class::isInstance)
                        .map(ImagePane.class::cast).findFirst().orElseThrow();
                assertSame(zoomedInline.getCachedImage(), image.getCachedImage());
                verifyFullImageSize(image);
            });
            dragMap(awaitMapImage(fullSize.get(), "Map"), 90, 60);
            var panned = awaitMapImage(fullSize.get(), "Map");
            assertFalse(Arrays.equals(pixels(zoomedInline.pngBytes()), pixels(panned.pngBytes())),
                    "Dragging changes the area shown at the same zoom");
            SwingUtilities.invokeAndWait(() -> assertEquals("125%", zoomButton(fullSize.get(), "Reset zoom").getText()));
            clickZoom(fullSize.get(), "Reset zoom");
            var zoomedOut = awaitMapImage(fullSize.get(), "Map");
            assertArrayEquals(pixels(shaded.pngBytes()), pixels(zoomedOut.pngBytes()));
            clickZoom(fullSize.get(), "Zoom in");
            var centered = awaitMapImage(fullSize.get(), "Map");
            assertArrayEquals(pixels(zoomedInline.pngBytes()), pixels(centered.pngBytes()));
            assertSame(zoomedInline, awaitMapImage(inline, "Map"));
            assertEquals(opensBeforeDoubleClick, opens.get(), "Opening, panning and resetting reuse the loaded layers");
        } finally {
            if (window.get() != null) SwingUtilities.invokeAndWait(window.get()::dispose);
        }
    }

    private static void dragMap(ImagePane image, int dx, int dy) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            int x = image.getWidth() / 2, y = image.getHeight() / 2;
            image.dispatchEvent(new MouseEvent(image, MouseEvent.MOUSE_PRESSED, 1, MouseEvent.BUTTON1_DOWN_MASK,
                    x, y, 1, false, MouseEvent.BUTTON1));
            image.dispatchEvent(new MouseEvent(image, MouseEvent.MOUSE_DRAGGED, 2, MouseEvent.BUTTON1_DOWN_MASK,
                    x + dx, y + dy, 0, false, MouseEvent.NOBUTTON));
            image.dispatchEvent(new MouseEvent(image, MouseEvent.MOUSE_RELEASED, 3, 0,
                    x + dx, y + dy, 1, false, MouseEvent.BUTTON1));
        });
    }

    private static void clickZoom(CardMapView map, String label) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var button = zoomButton(map, label);
            assertTrue(button.isEnabled());
            button.doClick(0);
        });
    }

    private static JButton zoomButton(CardMapView map, String label) {
        return components(map).filter(JButton.class::isInstance).map(JButton.class::cast)
                .filter(item -> label.equals(item.getAccessibleContext().getAccessibleName()))
                .findFirst().orElseThrow();
    }

    private static JComboBox<?> backgroundChoices(CardMapView map) {
        return components(map).filter(JComboBox.class::isInstance).map(JComboBox.class::cast)
                .filter(choice -> "map.background".equals(choice.getName())).findFirst().orElseThrow();
    }

    private static JComboBox<?> layerChoices(CardMapView map) {
        return components(map).filter(JComboBox.class::isInstance).map(JComboBox.class::cast)
                .filter(choice -> "map.layers".equals(choice.getName())).findFirst().orElseThrow();
    }

    private static void pickLayer(CardMapView map, String label) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var choices = layerChoices(map);
            int index = IntStream.range(0, choices.getItemCount())
                    .filter(i -> label.equals(choices.getItemAt(i).toString())).findFirst().orElseThrow();
            var drawn = choices.getSelectedItem();
            choices.setSelectedIndex(index);
            assertSame(drawn, choices.getSelectedItem(), "The displayed layer stays selected while the map loads");
        });
    }

    private static void awaitText(CardMapView map, String field, String expected) throws Exception {
        var seen = new AtomicReference<Object>();
        for (int attempt = 0; attempt < 160; attempt++) {
            SwingUtilities.invokeAndWait(() -> seen.set("map.status".equals(field)
                    ? components(map).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                            .filter(label -> field.equals(label.getName())).findFirst().orElseThrow().getText()
                    : components(map).filter(Card.class::isInstance).map(Card.class::cast).findFirst()
                            .map(card -> FieldSet.of(card.getViewable()).read(field)).orElse(null)));
            if (expected.equals(seen.get())) return;
            Thread.sleep(25);
        }
        assertEquals(expected, seen.get());
    }

    private static void assertBudapestAppearance(CardMapView pointMap, ImagePane plain, SettlementMapPoints.Point point, String sourceUrl)
            throws Exception {
        var backgrounds = new AtomicReference<JComboBox<?>>();
        SwingUtilities.invokeAndWait(() -> {
            var layers = layerChoices(pointMap);
            assertEquals(List.of("Natural Earth populated places", "Wikidata coordinate (P625)", "Reviewed settlement points"),
                    IntStream.range(0, layers.getItemCount()).mapToObj(index -> layers.getItemAt(index).toString()).toList());
            var places = components(pointMap).filter(JCheckBox.class::isInstance)
                    .map(JCheckBox.class::cast).filter(box -> "Place names".equals(box.getText()))
                    .findFirst().orElseThrow();
            backgrounds.set(backgroundChoices(pointMap));
            var backgroundPair = backgrounds.get().getParent();
            var layerPair = layers.getParent();
            assertDropdownPair(backgroundPair, "Backgrounds", backgrounds.get());
            assertDropdownPair(layerPair, "Layers", layers);
            var toolbar = backgroundPair.getParent();
            assertSame(toolbar, layerPair.getParent());
            assertEquals(toolbar.getComponentZOrder(backgroundPair) + 1, toolbar.getComponentZOrder(layerPair));
            places.doClick(0);
        });
        var named = awaitMapImage(pointMap, "Map");
        assertNotSame(plain, named);
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("Shaded relief", backgrounds.get().getItemAt(1).toString());
            backgrounds.get().setSelectedIndex(1);
        });
        var relief = awaitMapImage(pointMap, "Map");
        assertNotSame(named, relief);
        assertMapDetails(pointMap, Set.of(sourceUrl, NaturalEarthData.URL,
                "https://www.naturalearthdata.com/downloads/10m-raster-data/10m-shaded-relief/"),
                Map.of("latitude", point.latitude(), "longitude", point.longitude()));
    }

    private static void assertDropdownPair(Container pair, String title, JComboBox<?> dropdown) {
        var label = assertInstanceOf(JLabel.class, pair.getComponent(0));
        assertEquals(title, label.getText());
        assertSame(dropdown, label.getLabelFor());
        assertSame(dropdown, pair.getComponent(1));
    }

    private static QueryObjectResultPanel awaitCountriesTab(JComponent root) throws Exception {
        var linked = new AtomicReference<QueryObjectResultPanel>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (linked.get() == null && System.nanoTime() < deadline) {
            SwingUtilities.invokeAndWait(() -> components(root).filter(JTabbedPane.class::isInstance)
                    .map(JTabbedPane.class::cast).filter(tabs -> tabs.indexOfTab("Countries") >= 0)
                    .findFirst().ifPresent(tabs -> linked.set(
                            (QueryObjectResultPanel) tabs.getComponentAt(tabs.indexOfTab("Countries")))));
            if (linked.get() == null) Thread.sleep(25);
        }
        assertNotNull(linked.get(), "The saved Countries cards loaded as a linked domain");
        return linked.get();
    }

    private static CardMapView expandMap(QueryObjectResultPanel viewer, Viewable saved) throws Exception {
        var result = new AtomicReference<CardMapView>();
        SwingUtilities.invokeAndWait(() -> {
            var config = ViewConfig.leaf();
            config.addField("openMap", ViewConfig.leaf());
            var card = new Card(saved, config, viewer.activeRenderContext(), false);
            assertTrue(components(card).noneMatch(CardMapView.class::isInstance));
            mapDisclosure(card).doClick(0);
            result.set(components(card).filter(CardMapView.class::isInstance)
                    .map(CardMapView.class::cast).findFirst().orElseThrow());
        });
        return result.get();
    }

    private static void assertMapDetails(CardMapView map, Set<String> sources, Map<String, Double> coordinates)
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var resultCard = components(map).filter(Card.class::isInstance).map(Card.class::cast)
                    .findFirst().orElseThrow();
            var details = FieldSet.of(resultCard.getViewable());
            coordinates.forEach((name, value) -> assertEquals(value, details.read(name)));
            var tabs = components(resultCard).filter(JTabbedPane.class::isInstance).map(JTabbedPane.class::cast)
                    .findFirst().orElseThrow();
            assertEquals("Map", tabs.getTitleAt(tabs.getSelectedIndex()));
            assertEquals(2, tabs.getTabCount());
            assertEquals("Details", tabs.getTitleAt(1));
            tabs.setSelectedIndex(1);
            assertEquals(sources, components(tabs.getSelectedComponent()).filter(LinkRow.class::isInstance)
                    .map(LinkRow.class::cast).map(LinkRow::url).collect(java.util.stream.Collectors.toSet()));
        });
    }

    private static MapViewOperation.LinkedCard mapLink(GeneratedProjectModel countries, Viewable card, String argument) {
        var binding = OpenMapBinding.calls(countries, countries.findClass(card.typeName())).getFirst().binding();
        var method = OpenMapBinding.resolve(countries, binding, Datasources.standard());
        return new MapViewOperation.LinkedCard(
                new MapViewOperation.RecordLink("Countries", card.typeName(), card.getIdentifier()),
                card.getDisplayName(), method, argument);
    }

    private static WikidataDynamicObject object(String id, String label, String type) {
        var object = new WikidataDynamicObject(id, label);
        object.type(type);
        return object;
    }

    private static Viewable countriesLink(Viewable card) {
        return WikidataDynamicObject.domainReference(card.getIdentifier(), card.getDisplayName(),
                new DomainReference("Countries", card.typeName()));
    }

    private static int[] pixels(byte[] png) throws Exception {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }

    private static void checkCard(DomainStorage storage, GeneratedProjectModel model,
            DomainModel domain, String argumentField) throws Exception {
        var call = OpenMapBinding.calls(model, model.findClass("Country")).getFirst();
        var binding = call.binding();
        assertEquals("openMap", binding.target().fieldPath());
        assertEquals(argumentField, binding.recipe().parameter(NaturalEarthDatasourceProvider.CODE_FIELD));
        assertNotNull(call.resultView());
        var hungary = domain.memberRoots().stream().filter(card -> "Q28".equals(card.getIdentifier()))
                .filter(card -> domain.directClasses(card).contains("Country")).findFirst().orElseThrow();
        assertNull(FieldSet.of(hungary).read("openMap"));
        assertNull(domain.fieldSchema("Country").field("openMap"), "On-demand values are outside the stored schema");

        var card = new Card[1];
        var map = new CardMapView[1];
        SwingUtilities.invokeAndWait(() -> {
            var viewer = new QueryObjectResultPanel(null);
            var tabs = new LinkedDomainTabs(viewer);
            tabs.use(model, storage);
            ProjectInstancesPresentation.showSaved(viewer, model, domain, List.of());
            var context = viewer.activeRenderContext();
            var schema = context.typeSchema("Country");
            assertEquals("Map view", schema.field("openMap").typeLabel());
            var fields = FieldSet.of(hungary, schema);
            assertEquals("HU", String.valueOf(fields.read(argumentField)));
            assertNull(fields.readStored("openMap"));
            var first = (DisclosureValue) fields.read("openMap");
            var second = (DisclosureValue) fields.read("openMap");
            assertNotSame(first, second);
            assertSame(first.disclosureKey(), second.disclosureKey());
            var noIso = new WikidataDynamicObject("Q28", "Country without a code");
            noIso.type("Country");
            assertNull(FieldSet.of(noIso, schema).read("openMap"));

            var config = new ViewConfig();
            config.setAllFields(false);
            config.addField("openMap", ViewConfig.leaf());
            card[0] = new Card(hungary, config, context, false);
            assertTrue(components(card[0]).noneMatch(CardMapView.class::isInstance));
            var button = mapDisclosure(card[0]);
            assertEquals("Expand openMap", button.getAccessibleContext().getAccessibleName());
            button.doClick(0);
            assertTrue(context.isExpanded(second.disclosureKey(), false));
            map[0] = components(card[0]).filter(CardMapView.class::isInstance)
                    .map(CardMapView.class::cast).findFirst().orElseThrow();
            assertTrue(map[0].isVisible());
            assertEquals("Collapse openMap", mapDisclosure(card[0]).getAccessibleContext().getAccessibleName());
        });

        var initial = awaitMapImage(map[0], "Country");
        SwingUtilities.invokeAndWait(() -> {
            var resultCard = components(map[0]).filter(Card.class::isInstance)
                    .map(Card.class::cast).findFirst().orElseThrow();
            var details = FieldSet.of(resultCard.getViewable());
            assertEquals("Hungary", details.read("name"));
            assertEquals("HU", details.read("isoCode"));
            assertNotNull(details.read("latitude"));
            assertNotNull(details.read("longitude"));
            assertNotNull(details.read("bounds"));
            var tabs = components(resultCard).filter(JTabbedPane.class::isInstance)
                    .map(JTabbedPane.class::cast).findFirst().orElseThrow();
            assertEquals(List.of("Map", "Details"), IntStream.range(0, tabs.getTabCount())
                    .mapToObj(tabs::getTitleAt).toList());
            assertEquals("Map", tabs.getTitleAt(tabs.getSelectedIndex()));
            tabs.setSelectedIndex(1);
            assertTrue(components(tabs.getSelectedComponent()).filter(LinkRow.class::isInstance)
                    .map(LinkRow.class::cast).anyMatch(link -> NaturalEarthData.URL.equals(link.url())));
            tabs.setSelectedIndex(0);
            assertTrue(components(tabs.getSelectedComponent()).anyMatch(pane -> pane == initial));
            var names = components(tabs.getSelectedComponent()).filter(JCheckBox.class::isInstance)
                    .map(JCheckBox.class::cast).filter(check -> "Show names".equals(check.getText()))
                    .findFirst().orElseThrow();
            assertTrue(names.isVisible());
            names.doClick(0);
        });
        var labelled = awaitMapImage(map[0], "Country");
        assertFalse(Arrays.equals(initial.pngBytes(), labelled.pngBytes()),
                "Showing the datasource's names changes the map image");
        for (String extent : List.of("Continent", "World", "Country")) {
            SwingUtilities.invokeAndWait(() -> {
                var choice = components(map[0]).filter(JToggleButton.class::isInstance).map(JToggleButton.class::cast)
                        .filter(button -> extent.equals(button.getText())).findFirst().orElseThrow();
                choice.doClick(0);
                assertTrue(choice.isSelected());
            });
            var image = awaitMapImage(map[0], extent);
            assertEquals(880, image.getCachedImage().getFullImageWidth());
            assertEquals(520, image.getCachedImage().getFullImageHeight());
            if ("World".equals(extent) && !GraphicsEnvironment.isHeadless()) {
                verifyFullSizeWindow(image);
            }
        }
        SwingUtilities.invokeAndWait(() -> {
            mapDisclosure(card[0]).doClick(0);
            assertTrue(components(card[0]).noneMatch(CardMapView.class::isInstance));
            mapDisclosure(card[0]).doClick(0);
            assertTrue(components(card[0]).anyMatch(component -> component == map[0]),
                    "Reopening an existing field reuses its loaded map");
        });
    }

    private static JButton mapDisclosure(Card card) {
        return components(card).filter(JButton.class::isInstance).map(JButton.class::cast)
                .filter(button -> "openMap.disclosure".equals(button.getName())).findFirst().orElseThrow();
    }

    private static ImagePane awaitMapImage(CardMapView map, String extent) throws Exception {
        var drawn = new AtomicReference<ImagePane>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (drawn.get() == null && System.nanoTime() < deadline) {
            SwingUtilities.invokeAndWait(() -> {
                boolean opening = components(map).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                        .anyMatch(label -> "map.status".equals(label.getName())
                                && "Opening map…".equals(label.getText()));
                if (!opening) {
                    drawn.set(components(map).filter(ImagePane.class::isInstance).map(ImagePane.class::cast)
                            .filter(image -> image.getTitle().endsWith(" — " + extent)).findFirst().orElse(null));
                }
            });
            if (drawn.get() == null) Thread.sleep(25);
        }
        assertNotNull(drawn.get(), "The selected extent drew the cached Natural Earth map");
        return drawn.get();
    }

    private static void verifyFullSizeWindow(ImagePane image) throws Exception {
        var window = new AtomicReference<JDialog>();
        var map = new AtomicReference<CardMapView>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                window.set(openFullSizeWindow(image));
                var panel = fullSizeMap(window.get());
                map.set(panel);
                var full = components(panel).filter(ImagePane.class::isInstance).map(ImagePane.class::cast)
                        .findFirst().orElseThrow();
                verifyFullImageSize(full);
                assertTrue(image.getPreferredSize().width < full.getPreferredSize().width);
                assertSame(image.getCachedImage(), full.getCachedImage());
                assertTrue(components(panel).filter(JToggleButton.class::isInstance).map(JToggleButton.class::cast)
                        .anyMatch(button -> "World".equals(button.getText()) && button.isSelected()));
            });
            clickZoom(map.get(), "Zoom in");
            var zoomed = awaitMapImage(map.get(), "World");
            SwingUtilities.invokeAndWait(() -> assertEquals("125%", zoomButton(map.get(), "Reset zoom").getText()));
            dragMap(zoomed, 60, 45);
            awaitMapImage(map.get(), "World");
            clickZoom(map.get(), "Reset zoom");
            var reset = awaitMapImage(map.get(), "World");
            SwingUtilities.invokeAndWait(() -> {
                verifyFullImageSize(reset);
                assertEquals("100%", zoomButton(map.get(), "Reset zoom").getText());
            });
            assertArrayEquals(pixels(image.pngBytes()), pixels(reset.pngBytes()));
            SwingUtilities.invokeAndWait(() -> {
                var continent = components(map.get()).filter(JToggleButton.class::isInstance).map(JToggleButton.class::cast)
                        .filter(button -> "Continent".equals(button.getText())).findFirst().orElseThrow();
                continent.doClick(0);
            });
            var continent = awaitMapImage(map.get(), "Continent");
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(continent.getTitle(), window.get().getTitle());
                assertEquals("100%", zoomButton(map.get(), "Reset zoom").getText());
            });
        } finally {
            if (window.get() != null) SwingUtilities.invokeAndWait(window.get()::dispose);
        }
    }

    private static JDialog openFullSizeWindow(ImagePane image) {
        image.dispatchEvent(new MouseEvent(image, MouseEvent.MOUSE_CLICKED, 1, 0,
                10, 10, 2, false, MouseEvent.BUTTON1));
        return Stream.of(Window.getWindows()).filter(Window::isShowing)
                .filter(JDialog.class::isInstance).map(JDialog.class::cast)
                .filter(window -> image.getTitle().equals(window.getTitle())).findFirst().orElseThrow();
    }

    private static CardMapView fullSizeMap(JDialog window) {
        return components(window).filter(CardMapView.class::isInstance).map(CardMapView.class::cast)
                .findFirst().orElseThrow();
    }

    private static void verifyFullImageSize(ImagePane image) {
        assertEquals(880, image.getPreferredSize().width);
        assertEquals(520, image.getPreferredSize().height);
        assertEquals(image.getPreferredSize(), image.getMinimumSize(), "The full-size window should scroll before shrinking the map");
        assertEquals(image.getPreferredSize(), image.getSize(), "The laid-out drawing should be full size");
    }

    private static Stream<Component> components(Component component) {
        return component instanceof Container container
                ? Stream.concat(Stream.of(component), Stream.of(container.getComponents()).flatMap(CardMapFieldTest::components))
                : Stream.of(component);
    }
}
