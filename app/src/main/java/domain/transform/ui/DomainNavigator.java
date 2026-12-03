package domain.transform.ui;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.config.GeneratedProjectModel;
import domain.workbench.ui.ProjectCreation;
import domain.workbench.ui.ProjectPicker;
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
import java.awt.Frame;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.HashMap;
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
        SwingUtilities.invokeLater(() -> showDomains(entries, title, openLabel, opener));
    }

    /** The same saved domain and model pickers as ModelBuilder. */
    public static void showProjects(DomainStorage storage, Supplier<List<DomainEntry>> entries,
            String title, BiFunction<DomainModel, String, JFrame> opener,
            Function<GeneratedProjectModel, DomainModel> startProject) {
        SwingUtilities.invokeLater(() -> {
            var picker = new ProjectPicker();
            var opening = new ProjectOpening(opener);
            Runnable refresh = () -> picker.showSavedProjects(storage, null, false);
            picker.onOpen(name -> {
                var entry = savedProject(entries.get(), name);
                if (entry == null) {
                    opening.status.setText("Could not find the saved project “" + name + "”.");
                    refresh.run();
                    return;
                }
                opening.open(entry, picker, storage.isModelKind(name) ? "Open model" : "Open domain",
                        picker::setEditingEnabled, refresh);
            });

            var frame = frame(title, opening, refresh);
            var content = new JPanel(new BorderLayout());
            content.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            content.add(picker, BorderLayout.NORTH);
            frame.add(content, BorderLayout.CENTER);
            var bottom = statusBar(opening.status);
            var create = new JButton("New project…");
            create.addActionListener(event -> {
                if (opening.loading) return;
                var draft = ProjectCreation.choose(frame);
                if (draft == null) return;
                String key = DomainStorage.key(draft.name());
                if (storage.modelBackedNames().stream().anyMatch(name -> DomainStorage.key(name).equals(key))
                        || storage.modelFile(draft.name()).isFile()) {
                    Dialogs.showMessage(frame, "A saved project already uses this name.",
                            "New project", JOptionPane.WARNING_MESSAGE);
                    return;
                }
                var existing = opening.openFrames.entrySet().stream()
                        .filter(entry -> DomainStorage.key(entry.getKey()).equals(key))
                        .map(Map.Entry::getValue).filter(JFrame::isDisplayable)
                        .findFirst().orElse(null);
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
            bottom.add(create, BorderLayout.EAST);
            frame.add(bottom, BorderLayout.SOUTH);
            refresh.run();
            reveal(frame, 560, 145);
        });
    }

    /** The catalog entry a picker name opens, or null when that project is no longer saved. */
    public static DomainEntry savedProject(List<DomainEntry> entries, String name) {
        return entries.stream().filter(candidate -> candidate.name().equals(name)).findFirst().orElse(null);
    }

    private static void showDomains(Supplier<List<DomainEntry>> entries, String title,
            String openLabel, BiFunction<DomainModel, String, JFrame> opener) {
        var model = new DefaultListModel<DomainEntry>();
        var list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        var opening = new ProjectOpening(opener);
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

    private static JFrame frame(String title, ProjectOpening opening, Runnable refresh) {
        var frame = new JFrame(title == null || title.isBlank() ? "Domains" : title);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setLayout(new BorderLayout());
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowActivated(WindowEvent event) {
                if (!opening.loading) refresh.run();
            }
        });
        return frame;
    }

    private static void reveal(JFrame frame, int width, int height) {
        frame.setSize(width, height);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    private static final class ProjectOpening {
        private final BiFunction<DomainModel, String, JFrame> opener;
        private final Map<String, JFrame> openFrames = new HashMap<>();
        private final JLabel status = new JLabel(" ");
        private boolean loading;
        private Runnable opened = () -> status.setText(" ");

        private ProjectOpening(BiFunction<DomainModel, String, JFrame> opener) {
            this.opener = opener;
        }

        private void remember(String name, JFrame frame) {
            openFrames.put(name, frame);
            frame.addWindowListener(new WindowAdapter() {
                @Override public void windowClosed(WindowEvent event) {
                    openFrames.remove(name, frame);
                }
            });
        }

        private void open(DomainEntry entry, Component owner, String verb,
                Consumer<Boolean> enable, Runnable clearSelection) {
            if (entry == null || loading) return;
            var existing = openFrames.get(entry.name());
            if (existing != null && existing.isDisplayable()) {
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
    }
}
