package domain.workbench.ui;

import dataset.DomainStorage;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.DomainNavigator;
import domain.transform.ui.DomainNavigator.ProjectWindow;
import domain.transform.ui.ProjectBacking;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.BoxLayout;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One project is open even though Domain and Model are two ways to open it.
 *
 * <p>The old independent combo boxes retained two selections.  After Historical
 * Positions was open and History was selected, the tree said History while the project
 * header could still show Periodic Table.  They also shared one crowded row with three
 * buttons, leaving the Model selector rendered as an ellipsis.  These tests reproduce
 * that transition and require one usable row per selector.
 */
class ProjectPickerTest {

    private static final List<String> DOMAINS =
            List.of("Periodic Table", "History");
    private static final List<String> MODELS =
            List.of("Historical Positions", "Astronomy");

    @Test
    void switchingFromAModelToHistoryLeavesOnlyHistorySelected() {
        ProjectPicker picker = new ProjectPicker();
        picker.showProjects(
                DOMAINS, MODELS, "Historical Positions", true);

        assertNull(picker.domainSelector().getSelectedItem());
        assertEquals("Historical Positions",
                picker.modelSelector().getSelectedItem());

        picker.showProjects(DOMAINS, MODELS, "History", false);

        assertEquals("History", picker.domainSelector().getSelectedItem());
        assertNull(picker.modelSelector().getSelectedItem(),
                "an inactive picker is an open action, not a second open project");
    }

    @Test
    void theUserSelectionEventCannotRestoreTheFirstDomainAfterTheSwitch()
            throws Exception {
        ProjectPicker picker = new ProjectPicker();
        picker.showProjects(
                DOMAINS, MODELS, "Historical Positions", true);
        picker.onOpen(name -> picker.showProjects(DOMAINS, MODELS, name, false));

        picker.domainSelector().setSelectedItem("History");
        drainSwingEvents();

        assertEquals("History", picker.domainSelector().getSelectedItem());
        assertNull(picker.modelSelector().getSelectedItem());
    }

    @Test
    void eitherPickerOpensItsExplicitSelection() throws Exception {
        ProjectPicker picker = new ProjectPicker();
        List<String> opened = new ArrayList<>();
        picker.onOpen(opened::add);
        picker.showProjects(DOMAINS, MODELS, "History", false);

        picker.modelSelector().setSelectedItem("Historical Positions");
        assertTrue(opened.isEmpty(),
                "the popup gesture must finish before its combo model is rebuilt");
        drainSwingEvents();

        assertEquals(List.of("Historical Positions"), opened);
    }

    @Test
    void closingTheProjectPickerStopsOnStayAndExitsAfterProjectCleanup(@TempDir Path root)
            throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var store = new GeneratedProjectModelStore();
        for (String name : List.of("First", "Second")) {
            var model = new GeneratedProjectModel();
            model.name(name);
            model.rootClass(new GeneratedClassModel("Position"));
            store.save(model, storage.modelFile(name));
        }

        record CloseRequest(String name, Consumer<Boolean> finish) { }
        List<CloseRequest> requests = new ArrayList<>();
        var opened = new LinkedBlockingQueue<ProjectWindow>();
        String title = "Project picker close test";
        List<String> cleanedProjects = new ArrayList<>();
        List<List<String>> cleanupAtExit = new ArrayList<>();
        DomainNavigator.showProjects(storage, () -> DomainCatalog.runBacked(storage), title,
                (domain, name) -> {
                    var project = new ProjectWindow(name, finish ->
                            requests.add(new CloseRequest(name, finish)));
                    project.addWindowListener(new WindowAdapter() {
                        @Override public void windowClosed(WindowEvent event) {
                            cleanedProjects.add(name);
                        }
                    });
                    project.setSize(300, 150);
                    project.setVisible(true);
                    opened.add(project);
                    return project;
                }, model -> DomainCatalog.newWorkingProject(model, storage),
                () -> cleanupAtExit.add(List.copyOf(cleanedProjects)));
        drainSwingEvents();
        var frame = Arrays.stream(Window.getWindows()).filter(JFrame.class::isInstance)
                .map(JFrame.class::cast).filter(window -> title.equals(window.getTitle()))
                .findFirst().orElseThrow();
        var picker = component(frame, ProjectPicker.class);
        assertNotNull(picker);
        List<ProjectWindow> projects = new ArrayList<>();
        try {
            for (String name : List.of("First", "Second")) {
                SwingUtilities.invokeAndWait(() -> {
                    picker.domainSelector().setSelectedItem(name);
                    SwingUtilities.invokeLater(() -> {
                        var dialog = Arrays.stream(frame.getOwnedWindows()).filter(JDialog.class::isInstance)
                                .map(JDialog.class::cast).filter(Window::isShowing)
                                .filter(window -> "Open domain".equals(window.getTitle()))
                                .findFirst().orElseThrow();
                        component(dialog, JOptionPane.class).setValue("Open domain");
                    });
                });
                var project = opened.poll(10, TimeUnit.SECONDS);
                assertNotNull(project, "the picker opens " + name);
                projects.add(project);
            }
            SwingUtilities.invokeAndWait(() -> {
                var close = new WindowEvent(frame, WindowEvent.WINDOW_CLOSING);
                assertEquals(JFrame.DO_NOTHING_ON_CLOSE, frame.getDefaultCloseOperation());
                frame.dispatchEvent(close);
                assertEquals(List.of("First"), requests.stream().map(CloseRequest::name).toList());
                assertFalse(picker.domainSelector().isEnabled());
                frame.dispatchEvent(close);
                assertEquals(1, requests.size(), "a second close cannot start another review");
                requests.getFirst().finish().accept(false);
                assertTrue(frame.isDisplayable());
                assertTrue(projects.stream().allMatch(Window::isDisplayable));
                assertTrue(picker.domainSelector().isEnabled());
                assertTrue(cleanupAtExit.isEmpty(), "Stay keeps the application running");
                assertTrue(cleanedProjects.isEmpty(), "Stay keeps both projects open");

                frame.dispatchEvent(close);
                requests.getLast().finish().accept(true);
                assertEquals(List.of("First", "First", "Second"),
                        requests.stream().map(CloseRequest::name).toList());
                assertFalse(projects.getFirst().isDisplayable());
                assertTrue(projects.getLast().isDisplayable());
                assertTrue(frame.isDisplayable(), "the picker stays open while a project saves");
                assertTrue(cleanupAtExit.isEmpty());
                requests.getLast().finish().accept(true);
                assertFalse(projects.getLast().isDisplayable());
                assertFalse(frame.isDisplayable());
            });
            SwingUtilities.invokeAndWait(() -> assertEquals(List.of(List.of("First", "Second")),
                    cleanupAtExit, "the application exits once, after both close handlers finish"));
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                Arrays.stream(frame.getOwnedWindows()).forEach(Window::dispose);
                projects.forEach(Window::dispose);
                opened.forEach(Window::dispose);
                frame.dispose();
            });
        }
    }

    private static <T extends Component> T component(Container parent, Class<T> type) {
        for (Component child : parent.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof Container container) {
                var found = component(container, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test
    void theSavedPickersOpenBothKindsBeforeTheirFirstBuild(@TempDir Path root) throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var store = new GeneratedProjectModelStore();
        for (var kind : GeneratedProjectModel.ProjectKind.values()) {
            var project = new GeneratedProjectModel();
            project.name(kind == GeneratedProjectModel.ProjectKind.MODEL ? "Astronomy" : "Constellations");
            project.projectKind(kind);
            var clazz = new GeneratedClassModel("Star");
            clazz.seedQids().add("Q525");
            project.rootClass(clazz);
            store.save(project, storage.modelFile(project.name()));
            assertFalse(storage.snapshotFile(project.name()).exists());
        }

        List<String> picked = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            var picker = new ProjectPicker();
            picker.onOpen(picked::add);
            picker.showSavedProjects(storage, null, false);
            assertNull(picker.modelSelector().getSelectedItem());
            assertNull(picker.domainSelector().getSelectedItem());
            assertEquals(1, picker.modelSelector().getItemCount());
            assertEquals("Astronomy", picker.modelSelector().getItemAt(0));
            assertEquals(1, picker.domainSelector().getItemCount());
            assertEquals("Constellations", picker.domainSelector().getItemAt(0));
            picker.modelSelector().setSelectedIndex(0);
            picker.domainSelector().setSelectedIndex(0);
        });
        drainSwingEvents();
        assertEquals(List.of("Astronomy", "Constellations"), picked);

        var catalog = DomainCatalog.runBacked(storage);
        for (String name : picked) {
            // The lookup UnifiedWorkbenchApp's picker uses to open the chosen name.
            var entry = DomainNavigator.savedProject(catalog, name);
            assertTrue(entry != null, name);
            var backing = entry.opener().open().capability(ProjectBacking.class);
            assertEquals(name, backing.projectName());
            assertEquals("Astronomy".equals(name), backing.projectModel().isModel());
        }
    }

    @Test
    void eachSelectorGetsTheWidthOfItsOwnRow() {
        ProjectPicker picker = new ProjectPicker();
        picker.showProjects(DOMAINS, MODELS, "History", false);
        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.add(picker);
        header.setSize(420, 64);
        header.doLayout();
        picker.doLayout();

        assertEquals(420, picker.getWidth(),
                "the picker should fill the ModelBuilder header");
        for (java.awt.Component component : picker.getComponents()) {
            JPanel row = (JPanel) component;
            row.doLayout();
            JComboBox<?> selector = null;
            for (java.awt.Component child : row.getComponents()) {
                if (child instanceof JComboBox<?> combo) selector = combo;
            }
            assertTrue(selector != null && selector.getWidth() >= 300,
                    "the selector should use its row instead of sharing it with the other "
                            + "selector and the project-action buttons");
        }
    }

    private static void drainSwingEvents() throws Exception {
        SwingUtilities.invokeAndWait(() -> { });
    }
}
