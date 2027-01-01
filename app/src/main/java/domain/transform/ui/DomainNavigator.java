package domain.transform.ui;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.config.GeneratedProjectModel;
import domain.workbench.ui.ProjectCreation;
import domain.workbench.ui.ProjectManagement;
import domain.workbench.ui.ProjectPicker;
import objectview.utils.swing.SwingWindowActivation;
import process.swing.Dialogs;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Opens catalog entries off the Swing thread and brings already-open workbenches forward. */
public final class DomainNavigator {

    private DomainNavigator() {}

    public static void show(Supplier<List<DomainEntry>> entries, DomainWriter writer) {
        show(entries, "Domains", "Open in Transform Workbench",
                (domain, name) -> TransformWorkbenchPanel.openFrame(domain, name, writer));
    }

    public static void show(Supplier<List<DomainEntry>> entries, String title, String openLabel,
            BiFunction<DomainModel, String, JFrame> opener) {
        SwingWindowActivation.rememberApplicationWindows();
        SwingUtilities.invokeLater(() -> showDomains(entries, title, openLabel, opener));
    }

    /**
     * The same saved domain and model pickers as ModelBuilder. Closing the picker asks every
     * open project to close. {@code exit} runs after all project close handlers finish.
     */
    public static void showProjects(DomainStorage storage, Supplier<List<DomainEntry>> entries,
            String title, BiFunction<DomainModel, String, ProjectWindow> opener,
            Function<GeneratedProjectModel, DomainModel> startProject, Runnable exit) {
        SwingWindowActivation.rememberApplicationWindows();
        SwingUtilities.invokeLater(() -> {
            var picker = new ProjectPicker();
            var create = new JButton("New project…");
            var manage = new JButton("Manage projects…");
            Consumer<Boolean> setActionsEnabled = enabled -> {
                picker.setEditingEnabled(enabled);
                create.setEnabled(enabled);
                manage.setEnabled(enabled);
            };
            var opening = new ProjectOpening<>(opener);
            Runnable refresh = () -> picker.showSavedProjects(storage, null, false);
            picker.onOpen(name -> {
                var entry = savedProject(entries.get(), name);
                if (entry == null) {
                    opening.status.setText("Could not find the saved project “" + name + "”.");
                    refresh.run();
                    return;
                }
                opening.open(entry, picker, storage.isModelKind(name) ? "Open model" : "Open domain",
                        setActionsEnabled, refresh);
            });

            var frame = frame(title, opening, refresh);
            var content = new JPanel(new BorderLayout());
            content.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            content.add(picker, BorderLayout.NORTH);
            frame.add(content, BorderLayout.CENTER);
            var bottom = statusBar(opening.status);
            create.addActionListener(event -> {
                if (opening.loading || opening.closing) return;
                var draft = ProjectCreation.choose(frame);
                if (draft == null) return;
                String key = DomainStorage.key(draft.name());
                if (storage.modelBackedNames().stream().anyMatch(name -> DomainStorage.key(name).equals(key))
                        || storage.modelFile(draft.name()).isFile()) {
                    Dialogs.showMessage(frame, "A saved project already uses this name.",
                            "New project", JOptionPane.WARNING_MESSAGE);
                    return;
                }
                var existing = opening.openProject(draft.name());
                if (existing != null) {
                    existing.toFront();
                    return;
                }
                try {
                    opening.remember(draft.name(), opener.apply(startProject.apply(draft), draft.name()));
                } catch (RuntimeException failure) {
                    Dialogs.showMessage(frame, failure.getMessage(), "New project", JOptionPane.ERROR_MESSAGE);
                }
            });
            manage.addActionListener(event -> {
                if (opening.loading || opening.closing) return;
                ProjectManagement.show(frame, storage, (project, finished) -> {
                    var existing = opening.openProject(project);
                    if (existing == null) finished.accept(true);
                    else existing.requestClose(closed ->
                            SwingUtilities.invokeLater(() -> finished.accept(closed)));
                }, refresh);
            });
            var projectActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
            projectActions.add(manage);
            projectActions.add(create);
            bottom.add(projectActions, BorderLayout.EAST);
            frame.add(bottom, BorderLayout.SOUTH);
            frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            frame.addWindowListener(new WindowAdapter() {
                @Override public void windowClosing(WindowEvent event) {
                    if (opening.loading) {
                        opening.status.setText("Wait for “" + opening.loadingName + "” to open before closing.");
                        return;
                    }
                    if (opening.closing) return;
                    opening.closing = true;
                    setActionsEnabled.accept(false);
                    closeProjects(List.copyOf(opening.openFrames.values()).iterator(), closed -> {
                        if (closed) {
                            frame.dispose();
                            // Disposal queues WINDOW_CLOSED, where each project releases its resources.
                            SwingUtilities.invokeLater(exit);
                        } else {
                            opening.closing = false;
                            setActionsEnabled.accept(true);
                        }
                    });
                }
            });
            refresh.run();
            reveal(frame, 560, 145);
        });
    }

    /** The catalog entry a picker name opens, or null when that project is no longer saved. */
    public static DomainEntry savedProject(List<DomainEntry> entries, String name) {
        return entries.stream().filter(candidate -> candidate.name().equals(name)).findFirst().orElse(null);
    }

    private static void closeProjects(Iterator<ProjectWindow> projects, Consumer<Boolean> finished) {
        if (!projects.hasNext()) {
            finished.accept(true);
            return;
        }
        projects.next().requestClose(closed -> {
            if (closed) closeProjects(projects, finished);
            else finished.accept(false);
        });
    }

    /** A project window confirms its own close, including any asynchronous save. */
    public static final class ProjectWindow extends JFrame {
        private final Consumer<Consumer<Boolean>> confirmClose;
        private boolean closing;

        public ProjectWindow(String title, Consumer<Consumer<Boolean>> confirmClose) {
            super(title);
            this.confirmClose = confirmClose;
            setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
            addWindowListener(new WindowAdapter() {
                @Override public void windowClosing(WindowEvent event) {
                    requestClose(closed -> { });
                }
            });
        }

        private void requestClose(Consumer<Boolean> finished) {
            if (!isDisplayable() || closing) {
                finished.accept(!isDisplayable());
                return;
            }
            closing = true;
            setExtendedState(getExtendedState() & ~Frame.ICONIFIED);
            toFront();
            confirmClose.accept(confirmed -> {
                closing = false;
                if (confirmed) dispose();
                finished.accept(confirmed);
            });
        }
    }

    private static void showDomains(Supplier<List<DomainEntry>> entries, String title,
            String openLabel, BiFunction<DomainModel, String, JFrame> opener) {
        var model = new DefaultListModel<DomainEntry>();
        var list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        var opening = new ProjectOpening<>(opener);
        var open = new JButton(openLabel == null || openLabel.isBlank() ? "Open" : openLabel);
        Runnable showCount = () -> opening.status.setText(model.size() + " domain(s)");
        Runnable refresh = () -> {
            var selected = list.getSelectedValue();
            model.clear();
            entries.get().forEach(model::addElement);
            showCount.run();
            if (model.isEmpty()) return;
            int restored = 0;
            for (int i = 0; i < model.size(); i++) {
                if (selected != null && selected.name().equals(model.get(i).name())) {
                    restored = i;
                    break;
                }
            }
            list.setSelectedIndex(restored);
        };
        Runnable openSelected = () -> opening.open(list.getSelectedValue(), list, "Load domain",
                open::setEnabled, () -> { });
        open.addActionListener(event -> openSelected.run());
        list.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2) openSelected.run();
            }
        });
        var bottom = statusBar(opening.status);
        bottom.add(open, BorderLayout.EAST);
        var frame = frame(title, opening, refresh);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.add(new JScrollPane(list), BorderLayout.CENTER);
        frame.add(bottom, BorderLayout.SOUTH);
        opening.opened = showCount;
        refresh.run();
        reveal(frame, 560, 480);
    }

    private static JPanel statusBar(JLabel status) {
        var bottom = new JPanel(new BorderLayout(8, 4));
        bottom.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        bottom.add(status, BorderLayout.CENTER);
        return bottom;
    }

    private static JFrame frame(String title, ProjectOpening<?> opening, Runnable refresh) {
        var frame = new JFrame(title == null || title.isBlank() ? "Domains" : title);
        frame.setLayout(new BorderLayout());
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowActivated(WindowEvent event) {
                if (!opening.loading && !opening.closing) refresh.run();
            }
        });
        return frame;
    }

    private static void reveal(JFrame frame, int width, int height) {
        frame.setSize(width, height);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    private static final class ProjectOpening<F extends JFrame> {
        private final BiFunction<DomainModel, String, F> opener;
        private final Map<String, F> openFrames = new LinkedHashMap<>();
        private final JLabel status = new JLabel(" ");
        private boolean loading;
        private String loadingName = "";
        private boolean closing;
        private Runnable opened = () -> status.setText(" ");

        private ProjectOpening(BiFunction<DomainModel, String, F> opener) {
            this.opener = opener;
        }

        private void remember(String name, F frame) {
            openFrames.put(name, frame);
            frame.addWindowListener(new WindowAdapter() {
                @Override public void windowClosed(WindowEvent event) {
                    openFrames.remove(name, frame);
                }
            });
        }

        private void open(DomainEntry entry, Component owner, String verb,
                Consumer<Boolean> enable, Runnable clearSelection) {
            if (entry == null || loading || closing) return;
            var existing = openProject(entry.name());
            if (existing != null) {
                clearSelection.run();
                existing.setExtendedState(Frame.NORMAL);
                existing.toFront();
                existing.requestFocus();
                return;
            }
            if (!Dialogs.confirmPersistence(owner, verb, entry.loadDescription())) {
                clearSelection.run();
                return;
            }
            loading = true;
            loadingName = entry.name();
            enable.accept(false);
            status.setText("Loading “" + entry.name() + "”…");
            new SwingWorker<DomainModel, Void>() {
                @Override protected DomainModel doInBackground() throws Exception {
                    return entry.opener().open();
                }

                @Override protected void done() {
                    try {
                        var frame = opener.apply(get(), entry.name());
                        remember(entry.name(), frame);
                        opened.run();
                    } catch (Exception failure) {
                        var cause = failure.getCause() == null ? failure : failure.getCause();
                        status.setText("Could not open “" + entry.name() + "”.");
                        Dialogs.showMessage(owner, cause.getMessage(), "Load failed", JOptionPane.ERROR_MESSAGE);
                    } finally {
                        loading = false;
                        clearSelection.run();
                        enable.accept(true);
                    }
                }
            }.execute();
        }

        private F openProject(String name) {
            String key = DomainStorage.key(name);
            return openFrames.entrySet().stream()
                    .filter(entry -> DomainStorage.key(entry.getKey()).equals(key))
                    .map(Map.Entry::getValue).filter(JFrame::isDisplayable)
                    .findFirst().orElse(null);
        }
    }
}
