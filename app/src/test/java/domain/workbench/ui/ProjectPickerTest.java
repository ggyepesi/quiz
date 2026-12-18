package domain.workbench.ui;

import dataset.DomainStorage;
import domain.build.ProjectSave;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.curation.ManualCuration;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.DomainEntry;
import domain.transform.ui.DomainNavigator;
import domain.transform.ui.DomainNavigator.ProjectWindow;
import domain.transform.ui.ProjectBacking;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.BoxLayout;
import javax.swing.JButton;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;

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
    void bothProjectListsAreAlphabeticalRegardlessOfSourceOrderOrCapitalization() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ProjectPicker picker = new ProjectPicker();
            picker.showProjects(List.of("World History", "egyptian Gods", "Countries"),
                    List.of("Taxonomy", "discovery", "Astronomy"), "egyptian Gods", false);

            var domains = picker.domainSelector();
            assertEquals(List.of("Countries", "egyptian Gods", "World History"),
                    List.of(domains.getItemAt(0), domains.getItemAt(1), domains.getItemAt(2)));
            assertEquals("egyptian Gods", domains.getSelectedItem());
            var models = picker.modelSelector();
            assertEquals(List.of("Astronomy", "discovery", "Taxonomy"),
                    List.of(models.getItemAt(0), models.getItemAt(1), models.getItemAt(2)));
            assertNull(models.getSelectedItem());
        });
    }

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
    void loadingDisablesAllProjectActionsUntilTheProjectOpens(@TempDir Path root) throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("History");
        model.rootClass(new GeneratedClassModel("Position"));
        new GeneratedProjectModelStore().save(model, storage.modelFile(model.name()));
        var saved = DomainCatalog.runBacked(storage).getFirst();
        var beganLoad = new CountDownLatch(1);
        var finishLoad = new CountDownLatch(1);
        var entry = new DomainEntry(saved.name(), saved.source(), saved.loadDescription(), () -> {
            beganLoad.countDown();
            if (!finishLoad.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Load timed out");
            return saved.opener().open();
        });
        var opened = new AtomicReference<ProjectWindow>();
        String title = "Project picker load test";
        DomainNavigator.showProjects(storage, () -> List.of(entry), title, (domain, name) -> {
            var window = new ProjectWindow(name, finish -> finish.accept(true));
            opened.set(window);
            return window;
        }, draft -> DomainCatalog.newWorkingProject(draft, storage), () -> { });
        var frame = awaitWindow(JFrame.class, window -> title.equals(window.getTitle()));
        var picker = component(frame, ProjectPicker.class);
        var manage = button(frame, "Manage projects…");
        var create = button(frame, "New project…");
        try {
            SwingUtilities.invokeAndWait(() -> picker.domainSelector().setSelectedItem(entry.name()));
            var confirmation = awaitWindow(JDialog.class, window -> "Open domain".equals(window.getTitle()));
            SwingUtilities.invokeAndWait(() -> component(confirmation, JOptionPane.class).setValue("Open domain"));
            assertTrue(beganLoad.await(10, TimeUnit.SECONDS), "the loader started");
            SwingUtilities.invokeAndWait(() -> {
                assertFalse(picker.domainSelector().isEnabled());
                assertFalse(picker.modelSelector().isEnabled());
                assertFalse(manage.isEnabled());
                assertFalse(create.isEnabled());
                manage.doClick(0);
                create.doClick(0);
            });

            finishLoad.countDown();
            await(() -> opened.get() != null && manage.isEnabled() && create.isEnabled()
                    && picker.domainSelector().isEnabled() && picker.modelSelector().isEnabled(),
                    "project actions were not restored after loading");
            SwingUtilities.invokeAndWait(() -> assertFalse(Arrays.stream(frame.getOwnedWindows())
                    .anyMatch(Window::isShowing), "clicks during loading must not open another dialog"));
        } finally {
            finishLoad.countDown();
            SwingUtilities.invokeAndWait(() -> {
                Arrays.stream(frame.getOwnedWindows()).forEach(Window::dispose);
                if (opened.get() != null) opened.get().dispose();
                frame.dispose();
            });
        }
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

    @Test
    void managesSavedProjectsFromThePickerAndRequiresExplicitDeletion(@TempDir Path root) throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var project = new GeneratedProjectModel();
        project.name("Original");
        project.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        var type = new GeneratedClassModel("Position");
        type.seedQids().add("Q1");
        type.addField("description", FieldType.TEXT, FieldCardinality.SINGLE);
        project.rootClass(type);
        var position = new WikidataDynamicObject("Q1", "Position");
        position.type("Position");
        position.put("description", "Acquired");
        var savedRun = new ProjectSave.Run(List.of(position), List.of(), null, project);
        ProjectSave.plan(new ProjectSave.Input(project, savedRun, null, List.of()), storage).write();
        var curation = ManualCuration.forSnapshot(storage.snapshotFile(project.name()));
        curation.put("Q1", "description", "Reviewed position");
        curation.save();
        var sidecar = curation.file().toPath();
        var originalCuration = Files.readString(sidecar);

        String title = "Manage projects picker test";
        DomainNavigator.showProjects(storage, () -> DomainCatalog.runBacked(storage), title,
                (domain, name) -> { throw new AssertionError("Manage should not open a project window"); },
                model -> DomainCatalog.newWorkingProject(model, storage), () -> { });
        var launcher = awaitWindow(JFrame.class, window -> title.equals(window.getTitle()));
        try {
            SwingUtilities.invokeLater(() -> button(launcher, "Manage projects…").doClick(0));
            var management = awaitWindow(JDialog.class, window -> "Manage projects".equals(window.getTitle()));
            SwingUtilities.invokeAndWait(() -> component(management, ProjectPicker.class)
                    .modelSelector().setSelectedItem("Original"));
            drainSwingEvents();
            SwingUtilities.invokeLater(() -> button(management, "Rename…").doClick(0));
            var rename = awaitWindow(JDialog.class, window -> "Rename model".equals(window.getTitle()));
            SwingUtilities.invokeAndWait(() -> {
                var pane = component(rename, JOptionPane.class);
                pane.setInputValue("Renamed");
                pane.setValue(JOptionPane.OK_OPTION);
            });
            await(() -> button(management, "Delete…").isEnabled()
                    && "Renamed".equals(component(management, ProjectPicker.class)
                            .modelSelector().getSelectedItem()), "rename did not update the picker");
            assertFalse(Files.exists(sidecar));
            assertEquals(originalCuration,
                    Files.readString(storage.directory("Renamed").toPath().resolve("renamed.curation.json")));
            var reopened = DomainCatalog.runBacked(storage).getFirst().opener().open();
            assertEquals("Renamed", reopened.capability(ProjectBacking.class).projectName());
            assertEquals("Reviewed position", objectview.field.FieldSet.of(
                    reopened.instancesOf("Position").getFirst()).read("description"));

            for (String choice : List.of("Cancel", "Delete model")) {
                SwingUtilities.invokeLater(() -> button(management, "Delete…").doClick(0));
                var confirmation = awaitWindow(JDialog.class, window -> "Delete model".equals(window.getTitle()));
                SwingUtilities.invokeAndWait(() -> {
                    var pane = component(confirmation, JOptionPane.class);
                    assertEquals("Cancel", pane.getInitialValue());
                    var details = component(confirmation, javax.swing.JTextArea.class).getText();
                    assertTrue(details.contains(storage.directory("Renamed").getPath()));
                    assertTrue(details.contains("renamed.model.json"));
                    assertTrue(details.contains("renamed.snapshot.json"));
                    assertTrue(details.contains("renamed.curation.json"));
                    pane.setValue(choice);
                });
                if ("Cancel".equals(choice)) {
                    await(() -> button(management, "Delete…").isEnabled(), "delete cancellation did not return");
                    assertTrue(storage.modelFile("Renamed").isFile());
                }
            }
            await(() -> component(launcher, ProjectPicker.class).modelSelector().getItemCount() == 0,
                    "the deleted project still appears in the launcher");
            assertFalse(storage.directory("Renamed").exists());
        } finally {
            SwingUtilities.invokeAndWait(launcher::dispose);
        }
    }

    private static JButton button(Container root, String text) {
        for (Component child : root.getComponents()) {
            if (child instanceof JButton candidate && text.equals(candidate.getText())) return candidate;
            if (child instanceof Container container) {
                var found = button(container, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static <T extends Window> T awaitWindow(Class<T> type, Predicate<T> match) throws Exception {
        var found = new AtomicReference<T>();
        await(() -> {
            found.set(Arrays.stream(Window.getWindows()).filter(type::isInstance)
                    .map(type::cast).filter(Window::isShowing).filter(match).findFirst().orElse(null));
            return found.get() != null;
        }, "window did not open");
        return found.get();
    }

    private static void await(java.util.function.BooleanSupplier condition, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        var ready = new java.util.concurrent.atomic.AtomicBoolean();
        do {
            SwingUtilities.invokeAndWait(() -> ready.set(condition.getAsBoolean()));
            if (ready.get()) return;
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        throw new AssertionError(message);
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
