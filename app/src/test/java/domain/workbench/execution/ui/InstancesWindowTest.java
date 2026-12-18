package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.GenerationRun;
import domain.build.GraphDiscoveryResultStore;
import domain.build.GraphResults;
import domain.compile.codegen.GeneratedViewableRuntime;
import domain.config.ClassKind;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import domain.transform.DynamicViewable;
import domain.workbench.execution.GenerationRunState;
import objectview.Viewable;
import objectview.demo.MultiView;
import objectview.field.FieldRole;
import objectview.render.Card;
import objectview.render.ReferenceRow;
import objectview.search.MultiSearchBar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.MouseEvent;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstancesWindowTest {
    @TempDir Path directory;

    @Test void sourceFieldsControlIsBesideTheDisplayOptionsAndFollowsDetachedViews() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new JFrame("Workbench");
            var instances = new InstancesWindow(workbench, model(), new GenerationRunState(),
                    null, () -> { }, ignored -> { }, () -> directory.resolve("countries.model.json").toFile(),
                    ignored -> { });
            try {
                var country = new DynamicViewable("Q142", "France");
                country.type("Country");
                instances.view().acceptSavedRoots(Map.of("Country", List.of(country)), Map.of());
                instances.reveal();
                var dock = instances.window();
                dock.validate();
                var docked = checkDisplayRow(dock);
                var context = instances.view().activeRenderContext();

                var card = descendants(dock, Card.class)
                        .filter(value -> value.getViewable() == country).findFirst().orElseThrow();
                var title = descendants(card, JLabel.class)
                        .filter(label -> "France".equals(label.getText())).findFirst().orElseThrow();
                title.dispatchEvent(new MouseEvent(title, MouseEvent.MOUSE_RELEASED,
                        System.currentTimeMillis(), 0, 5, 5, 1, true, MouseEvent.BUTTON3));
                var menu = Arrays.stream(MenuSelectionManager.defaultManager().getSelectedPath())
                        .filter(JPopupMenu.class::isInstance).map(JPopupMenu.class::cast)
                        .findFirst().orElseThrow();
                descendants(menu, JMenuItem.class).filter(item -> "To window".equals(item.getText()))
                        .findFirst().orElseThrow().doClick(0);
                var cardWindow = SwingUtilities.getWindowAncestor(card);
                var detachedCard = checkbox(cardWindow, "Show source fields");
                assertSame(button(cardWindow, "Back to panel").getParent(), detachedCard.getParent());
                detachedCard.doClick(0);
                assertFalse(docked.isSelected());
                assertFalse(context.showsFieldRole(FieldRole.PROVENANCE));
                button(cardWindow, "Back to panel").doClick(0);

                detachVisibleSection(dock);
                var sectionWindow = Arrays.stream(workbench.getOwnedWindows()).filter(Window::isShowing)
                        .findFirst().orElseThrow();
                var detachedSection = checkDisplayRow(sectionWindow);
                assertNull(((JPanel) detachedSection.getParent()).getBorder());
                assertFalse(detachedSection.isSelected());
                detachedSection.doClick(0);
                assertTrue(docked.isSelected());
                assertTrue(context.showsFieldRole(FieldRole.PROVENANCE));
                button(sectionWindow, "Back to panel").doClick(0);
                assertTrue(docked.isShowing());
            } finally {
                instances.close();
                workbench.dispose();
            }
        });
    }

    @Test void linksFromDetachedCountriesRevealDockedAndDetachedRegionsAndBackRestoresScroll() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new JFrame("Workbench");
            var model = model();
            var instances = new InstancesWindow(workbench, model, new GenerationRunState(),
                    null, () -> { }, ignored -> { }, () -> directory.resolve("countries.model.json").toFile(),
                    ignored -> { });
            try {
                var country = new DynamicViewable("Q142", "France");
                country.type("Country");
                var region = new DynamicViewable("Q13917", "Île-de-France");
                region.type("Region");
                country.put("regions", List.of(region));
                List<Viewable> countries = new ArrayList<>(List.of(country));
                IntStream.rangeClosed(1, 45).forEach(i -> {
                    var item = new DynamicViewable("Q" + i, "Country " + i);
                    item.type("Country");
                    countries.add(item);
                });
                var roots = new LinkedHashMap<String, List<Viewable>>();
                roots.put("Country", countries);
                roots.put("Region", List.of(region));
                instances.view().acceptSavedRoots(roots, Map.of());
                var multi = descendants(instances.view(), MultiView.class).findFirst().orElseThrow();
                multi.sectionsPerTab(1);
                instances.reveal();
                var dock = instances.window();
                dock.validate();
                detachVisibleSection(dock);
                var countryWindow = Arrays.stream(workbench.getOwnedWindows()).filter(Window::isShowing)
                        .findFirst().orElseThrow();
                var link = descendants(countryWindow, ReferenceRow.class).findFirst().orElseThrow();
                var countryViewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, link);
                var readingPosition = new Point(0, 20);
                countryViewport.setViewPosition(readingPosition);
                var context = instances.view().activeRenderContext();

                dock.setVisible(false);
                clickLink(link);
                assertTrue(dock.isShowing(), "navigating raises the existing dock window");
                assertTrue(descendants(dock, Card.class).anyMatch(card -> card.isShowing() && card.getViewable() == region));
                countryViewport.setViewPosition(new Point());
                assertTrue(context.back());
                assertEquals(readingPosition, countryViewport.getViewPosition());

                detachVisibleSection(dock);
                var regionWindow = Arrays.stream(workbench.getOwnedWindows())
                        .filter(window -> window != countryWindow && window.isShowing()).findFirst().orElseThrow();
                regionWindow.setVisible(false);
                clickLink(link);
                assertTrue(regionWindow.isShowing(), "the existing Region window comes forward");
                assertTrue(descendants(regionWindow, Card.class).anyMatch(card -> card.isShowing() && card.getViewable() == region));
                countryViewport.setViewPosition(new Point());
                assertTrue(context.back());
                assertEquals(readingPosition, countryViewport.getViewPosition());
                assertSame(countryWindow, SwingUtilities.getWindowAncestor(link));
            } finally {
                instances.close();
                workbench.dispose();
            }
        });
    }

    @Test void aRunRefreshesTheAlreadyOpenWindowAndKeepsTheExistingToolbar() throws Exception {
        var model = model();
        var state = new GenerationRunState();
        var storage = DomainStorage.in(directory.toFile());
        var graphs = new GraphResults(model, storage);
        var window = instances(model, state, storage, graphs, ignored -> { });

        try {
            SwingUtilities.invokeAndWait(window::show);
            JFrame frame = window.window();
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("Generated instances", frame.getTitle());
                assertEquals(List.of("Name collisions", "Graph frontier",
                        "Create population selection…"), toolbar(frame).stream().map(JButton::getText).toList());
                assertFalse(button(frame, "Name collisions").isEnabled());
                assertFalse(button(frame, "Create population selection…").isEnabled());

                state.accept(run(model, List.of(position("Q1"), position("Q2"))), true);
                window.refreshRun();
                state.refreshNameCollisions();
                window.nameCollisionsChanged();
            });
            SwingUtilities.invokeAndWait(() -> {
                assertSame(frame, window.window());
                assertEquals("Generated instances — Position 2  (2 distinct)", frame.getTitle());
                assertTrue(button(frame, "Create population selection…").isEnabled());
                assertTrue(button(frame, "Name collisions (1)").isEnabled());
                assertFalse(button(frame, "Graph frontier").isEnabled());
                button(frame, "Name collisions (1)").doClick(0);
                var collision = Arrays.stream(Window.getWindows())
                        .filter(w -> w instanceof JFrame f && "Name collisions".equals(f.getTitle()))
                        .filter(Window::isVisible).findFirst().orElseThrow();
                frame.dispatchEvent(new WindowEvent(frame, WindowEvent.WINDOW_CLOSING));
                assertFalse(frame.isVisible(), "closing hides the instances frame");
                window.show();
                assertSame(frame, window.window(), "Show instances reuses the same frame");
                window.close();
                assertFalse(frame.isDisplayable());
                assertFalse(collision.isDisplayable(), "a project switch closes collision inspection too");
            });
        } finally {
            SwingUtilities.invokeAndWait(window::close);
        }
    }

    @Test void eachGraphKeepsItsOriginalDecisionTabsAndDelegatesApplyToTheHost() throws Exception {
        var model = model();
        var graph = new GeneratedClassModel("PositionGraph");
        graph.classKind(ClassKind.GRAPH);
        model.addClass(graph);
        var first = position("Q1");
        var second = position("Q2");
        var third = new WikidataDynamicObject("Q3", "Rejected candidate");
        third.type("Position");
        var accepted = annotation(first, "Accepted");
        var review = annotation(second, "Review");
        var rejected = annotation(third, "Rejected");
        var annotations = List.of(accepted, review, rejected);
        var state = new GenerationRunState();
        state.accept(run(model, List.of(first, second, third)), true);
        var storage = DomainStorage.in(directory.toFile());
        var graphs = new GraphResults(model, storage);
        graphs.keep(graph, new GraphDiscoveryResultStore.Artifact(model.name(), graph.className(),
                "Position", annotations, List.of(first, second, third),
                new SnapshotDomain(annotations, GraphDiscoveryResultStore.fieldGraph(
                        graph.className(), "Position", annotations))));
        var applied = new AtomicReference<GraphDiscoveryResultStore.Artifact>();
        var window = instances(model, state, storage, graphs, applied::set);

        try {
            SwingUtilities.invokeAndWait(window::show);
            SwingUtilities.invokeAndWait(() -> {
                var frame = window.window();
                assertEquals("Generated instances — Position 3  (3 distinct)"
                        + " · graph annotations: PositionGraph 3", frame.getTitle());
                var tabs = descendants(frame, JTabbedPane.class)
                        .filter(t -> "objectview.sections.tabs".equals(t.getName()))
                        .findFirst().orElseThrow();
                assertEquals(List.of("Position", "PositionGraph"), titles(tabs));
                var bars = descendants(frame, MultiSearchBar.class).toList();
                assertEquals(1, bars.size(), "Graph results share the instances search bar");
                var bar = bars.getFirst();
                var navigators = (JTabbedPane) bar.selectedNavigator().getParent();
                assertEquals(List.of("Position", "PositionGraph"), titles(navigators));
                navigators.setSelectedIndex(1);
                assertEquals(1, tabs.getSelectedIndex());
                var partitions = descendants(tabs.getSelectedComponent(), JTabbedPane.class)
                        .filter(t -> t.getTabCount() > 0 && t.getTitleAt(0).startsWith("All ("))
                        .findFirst().orElseThrow();
                assertEquals(List.of("All (3)", "Accepted (1)", "Review (1)", "Rejected (1)"),
                        titles(partitions));
                descendants(bar, JTextField.class).findFirst().orElseThrow().setText("Rejected candidate");
                partitions.setSelectedIndex(3);
                assertEquals("PositionGraph", bar.selectedNavigator().sectionTypeName());
                assertEquals("Rejected candidate", bar.selectedNavigator().searchText());
                assertTrue(bar.selectedNavigator().hasSearchHits());
                assertNotNull(tabs.getIconAt(1));
                assertNotNull(navigators.getIconAt(1));
                partitions.setSelectedIndex(2);
                assertEquals("Rejected candidate", bar.selectedNavigator().searchText());
                assertFalse(bar.selectedNavigator().hasSearchHits());
                var viewer = descendants(frame, QueryObjectResultPanel.class).findFirst().orElseThrow();
                viewer.activeRenderContext().select(second);
                button(frame, "Reject selection").doClick(0);
                assertEquals("Rejected", review.get(GraphDiscoveryResultStore.MANUAL_DECISION));
                assertNull(accepted.get(GraphDiscoveryResultStore.MANUAL_DECISION));
                assertEquals("Review (1)", partitions.getTitleAt(partitions.getSelectedIndex()));
                assertTrue(state.hasUnsavedInstances());
                assertNull(applied.get(), "recording a manual decision does not apply the graph");
                button(frame, "Apply accepted instances").doClick(0);
                assertSame(graphs.of(graph), applied.get());
            });
        } finally {
            SwingUtilities.invokeAndWait(window::close);
        }
    }

    @Test void hidingGraphTabsSurvivesReopeningOnlyThatProject() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var model = model();
        model.name("Positions " + UUID.randomUUID());
        var graph = model.getOrCreateClass("PositionGraph");
        graph.classKind(ClassKind.GRAPH);
        var candidate = position("Q1");
        var annotations = List.of(annotation(candidate, "Accepted"));
        var state = new GenerationRunState();
        state.accept(run(model, List.of(candidate)), true);
        var graphs = new GraphResults(model, storage);
        graphs.keep(graph, new GraphDiscoveryResultStore.Artifact(model.name(), graph.className(),
                "Position", annotations, List.of(candidate), new SnapshotDomain(annotations,
                        GraphDiscoveryResultStore.fieldGraph(graph.className(), "Position", annotations))));
        var other = model.copy();
        other.name(model.name() + " copy");
        try {
            var first = instances(model, state, storage, graphs, ignored -> { });
            SwingUtilities.invokeAndWait(first::refreshRun);
            SwingUtilities.invokeAndWait(() -> {
                var view = first.view();
                assertEquals(Set.of("Position", "PositionGraph"), view.displayedObjectsByType().keySet());
                descendants(view, MultiView.class).findFirst().orElseThrow().visibleSections(Set.of("Position"));
                assertEquals(Set.of("Position"), view.displayedObjectsByType().keySet());
                first.close();
            });

            var reopened = instances(model, state, storage, graphs, ignored -> { });
            var separate = instances(other, state, storage, graphs, ignored -> { });
            SwingUtilities.invokeAndWait(() -> {
                reopened.refreshRun();
                separate.refreshRun();
            });
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(Set.of("Position"), reopened.view().displayedObjectsByType().keySet());
                assertEquals(Set.of("Position", "PositionGraph"),
                        separate.view().displayedObjectsByType().keySet());
                assertEquals(Set.of("Q1"), graphs.of(graph).acceptedIdentities());
                reopened.close();
                separate.close();
            });
        } finally {
            InstancesWindow.classVisibilityPreferences(storage.modelFile(model.name())).removeNode();
            InstancesWindow.classVisibilityPreferences(storage.modelFile(other.name())).removeNode();
        }
    }

    private static InstancesWindow instances(GeneratedProjectModel model, GenerationRunState state,
            DomainStorage storage, GraphResults graphs,
            java.util.function.Consumer<GraphDiscoveryResultStore.Artifact> apply) {
        return new InstancesWindow(null, model, state, graphs, () -> { }, apply,
                () -> storage.modelFile(model.name()), ignored -> { });
    }

    private static GeneratedProjectModel model() {
        var model = new GeneratedProjectModel();
        model.name("Positions");
        model.rootClass().className("Position");
        model.rootClass().classKind(ClassKind.SOURCE);
        return model;
    }

    private static GenerationRun run(GeneratedProjectModel model, List<WikidataDynamicObject> instances) {
        var runtime = new GeneratedViewableRuntime(model.rootClass(), "Position", "", null, null);
        // The downloaded carriers and the materialized instances are separate.
        List<Viewable> mapped = instances.stream().<Viewable>map(value -> {
            var instance = new DynamicViewable(value.getIdentifier(), value.getDisplayName());
            instance.type(value.typeName());
            return instance;
        }).toList();
        return new GenerationRun(model, 0, null, instances, runtime, mapped);
    }

    private static WikidataDynamicObject position(String id) {
        var position = new WikidataDynamicObject(id, "Shared name");
        position.type("Position");
        return position;
    }

    private static WikidataDynamicObject annotation(WikidataDynamicObject candidate, String decision) {
        var annotation = new WikidataDynamicObject(candidate.qid(), candidate.getDisplayName());
        annotation.type("PositionGraph");
        annotation.put(GraphDiscoveryResultStore.ANNOTATED_INSTANCE, candidate);
        annotation.put(GraphDiscoveryResultStore.GRAPH_DECISION, decision);
        return annotation;
    }

    private static List<JButton> toolbar(JFrame frame) {
        JPanel content = (JPanel) frame.getContentPane();
        Component toolbar = ((BorderLayout) content.getLayout())
                .getLayoutComponent(BorderLayout.NORTH);
        return descendants(toolbar, JButton.class).toList();
    }

    private static JButton button(Component root, String label) {
        return descendants(root, JButton.class)
                .filter(button -> label.equals(button.getText()) && button.isShowing())
                .findFirst().orElseThrow(() -> new AssertionError("No visible " + label + " button"));
    }

    private static JCheckBox checkDisplayRow(Component root) {
        var sourceFields = checkbox(root, "Show source fields");
        var captions = checkbox(root, "Top-level captions only");
        assertSame(checkbox(root, "Show empty fields").getParent(), sourceFields.getParent());
        assertSame(captions.getParent(), sourceFields.getParent());
        assertTrue(sourceFields.getX() > captions.getX());
        assertEquals(captions.getY(), sourceFields.getY());
        return sourceFields;
    }

    private static JCheckBox checkbox(Component root, String label) {
        return descendants(root, JCheckBox.class)
                .filter(box -> label.equals(box.getText()) && box.isShowing())
                .findFirst().orElseThrow(() -> new AssertionError("No visible " + label + " checkbox"));
    }

    private static void detachVisibleSection(Window dock) {
        descendants(dock, JButton.class)
                .filter(button -> "detachable.toWindow".equals(button.getName()) && button.isShowing())
                .findFirst().orElseThrow().doClick(0);
    }

    private static void clickLink(ReferenceRow link) {
        Point point = new Point(75, 12);
        link.beginSelection(point);
        link.endSelection(point);
    }

    private static List<String> titles(JTabbedPane tabs) {
        return IntStream.range(0, tabs.getTabCount()).mapToObj(tabs::getTitleAt).toList();
    }

    private static <T> Stream<T> descendants(Component root, Class<T> type) {
        return Stream.concat(type.isInstance(root) ? Stream.of(type.cast(root)) : Stream.empty(),
                root instanceof Container container ? Arrays.stream(container.getComponents())
                        .flatMap(child -> descendants(child, type)) : Stream.empty());
    }
}
