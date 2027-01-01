package domain.workbench.ui;

import dataset.DomainStorage;
import domain.config.GeneratedProjectModel.ProjectKind;
import domain.persistence.ProjectSaveGuard;
import process.swing.Dialogs;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Project-level operations over the same store and save lock in both workbenches. */
public final class ProjectManagement {
    private ProjectManagement() { }

    public static String saveAction(ProjectKind kind) {
        return "Save " + kind.toString().toLowerCase(Locale.ROOT);
    }

    public static String askNewName(Component owner, String kind, String oldName) {
        Object proposed = JOptionPane.showInputDialog(Dialogs.owner(owner), "New name for “" + oldName + "”",
                "Rename " + kind, JOptionPane.QUESTION_MESSAGE, null, null, oldName);
        if (!(proposed instanceof String name) || name.isBlank() || name.trim().equals(oldName)) return null;
        return name.trim();
    }

    public static DomainStorage.Rename rename(ProjectSaveGuard guard, String oldName, String newName)
            throws Exception {
        guard.requireDestination(guard.storage(), oldName);
        return ProjectSaveGuard.exclusive(guard.storage(), () -> {
            guard.check();
            return guard.storage().rename(oldName, newName);
        });
    }

    public static boolean confirmDelete(Component owner, DomainStorage storage, String name,
            String kind, List<Path> paths) {
        Path folder = storage.directory(name).toPath().toAbsolutePath().normalize();
        var text = new StringBuilder("Delete " + kind + " “" + name + "”?\n\n"
                + "This removes its registry entry and the project folder at\n" + folder + "\n");
        for (Path path : paths) {
            if (!path.equals(folder)) text.append('\n').append(folder.relativize(path));
        }
        text.append("\n\nThis cannot be undone.");
        var files = new JScrollPane(Dialogs.wrapped(text.toString()));
        return Dialogs.choose(owner, "Delete " + kind, files,
                new String[] {"Delete " + kind, "Cancel"}, 1) == 0;
    }

    public static void delete(ProjectSaveGuard guard, String name, List<Path> confirmedPaths) throws Exception {
        guard.requireDestination(guard.storage(), name);
        guard.write(() -> {
            guard.storage().delete(name, confirmedPaths);
            return null;
        });
    }

    public static void show(Component owner, DomainStorage storage,
            BiConsumer<String, Consumer<Boolean>> closeProject, Runnable refreshProjects) {
        var dialog = Dialogs.reviewDialog(owner, "Manage projects");
        var panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(javax.swing.BorderFactory.createEmptyBorder(8, 8, 8, 8));
        var picker = new ProjectPicker("Select");
        panel.add(picker, BorderLayout.NORTH);
        var actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        var rename = new JButton("Rename…");
        var delete = new JButton("Delete…");
        var done = new JButton("Close");
        actions.add(rename);
        actions.add(delete);
        actions.add(done);
        panel.add(actions, BorderLayout.SOUTH);
        var status = new JLabel("Select a saved project.");
        panel.add(status, BorderLayout.CENTER);

        class Selection {
            String name;
            boolean working;

            void show(String name) {
                this.name = name;
                picker.showSavedProjects(storage, name, name != null && storage.isModelKind(name));
                working(false);
            }

            void working(boolean active) {
                working = active;
                picker.setEditingEnabled(!active);
                done.setEnabled(!active);
                rename.setEnabled(!active && name != null);
                delete.setEnabled(!active && name != null);
            }

            void edit(boolean removing) {
                if (working || name == null) return;
                String project = name;
                String kind = storage.isModelKind(project) ? "model" : "domain";
                String newName = removing ? null : askNewName(dialog, kind, project);
                if (!removing && newName == null) return;
                working(true);
                closeProject.accept(project, closed -> {
                    if (!closed) {
                        status.setText("“" + project + "” is still open.");
                        working(false);
                        return;
                    }
                    status.setText("Reading the saved files for “" + project + "”…");
                    background(() -> {
                        if (!storage.modelFile(project).isFile()) {
                            throw new IOException("The saved definition for “" + project + "” is missing.");
                        }
                        return new SavedProject(ProjectSaveGuard.capture(storage, project), storage.projectPaths(project));
                    }, saved -> {
                        if (removing && !confirmDelete(dialog, storage, project, kind, saved.paths())) {
                            status.setText("“" + project + "” was kept.");
                            working(false);
                            return;
                        }
                        status.setText((removing ? "Deleting " : "Renaming ") + "“" + project + "”…");
                        background(() -> {
                            if (removing) {
                                ProjectManagement.delete(saved.guard(), project, saved.paths());
                                return "Deleted “" + project + "”.";
                            }
                            return switch (ProjectManagement.rename(saved.guard(), project, newName)) {
                                case DomainStorage.Rename.Done result ->
                                        "Renamed “" + project + "” to “" + result.name() + "”.";
                                case DomainStorage.Rename.FolderTaken taken ->
                                        throw new IOException("A file or folder already exists at " + taken.existing());
                                case DomainStorage.Rename.Failed failed -> throw failed.cause();
                            };
                        }, message -> {
                            status.setText(message);
                            show(removing ? null : newName);
                            refreshProjects.run();
                        });
                    });
                });
            }

            <T> void background(ProjectSaveGuard.Write<T> operation, Consumer<T> success) {
                new SwingWorker<T, Void>() {
                    @Override protected T doInBackground() throws Exception { return operation.run(); }

                    @Override protected void done() {
                        try {
                            success.accept(get());
                        } catch (Exception failure) {
                            var cause = failure.getCause() == null ? failure : failure.getCause();
                            status.setText("Could not update “" + name + "”.");
                            working(false);
                            Dialogs.showMessage(dialog, cause.getMessage(), "Manage projects",
                                    JOptionPane.ERROR_MESSAGE);
                        }
                    }
                }.execute();
            }
        }
        var selection = new Selection();
        picker.onOpen(selection::show);
        rename.addActionListener(event -> selection.edit(false));
        delete.addActionListener(event -> selection.edit(true));
        done.addActionListener(event -> dialog.dispose());
        dialog.setDefaultCloseOperation(javax.swing.JDialog.DO_NOTHING_ON_CLOSE);
        dialog.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                if (!selection.working) dialog.dispose();
            }
        });
        selection.show(null);
        dialog.add(panel);
        dialog.pack();
        dialog.setSize(Math.max(590, dialog.getWidth()), dialog.getHeight());
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    private record SavedProject(ProjectSaveGuard guard, List<Path> paths) { }
}
