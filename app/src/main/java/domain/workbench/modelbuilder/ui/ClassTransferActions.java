package domain.workbench.modelbuilder.ui;

import dataset.DomainStorage;
import domain.config.ClassImportPlan;
import domain.config.DatasourceClass;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelImportResolver;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import java.io.File;

/** Imports or copies declarations through the shared class transfer plan. */
public final class ClassTransferActions {
    // Deliberately shared by every open window, like the system clipboard: copying a class in
    // one project's window and pasting it in another is the point of Copy class.
    private static final ClassClipboard classClipboard = new ClassClipboard();
    private final SingleRootClassModelPanel classModelPanel;
    private final GeneratedProjectModel projectModel;
    private final DomainStorage storage;
    private final Runnable prepare;

    public ClassTransferActions(SingleRootClassModelPanel classModelPanel, DomainStorage storage,
            Runnable prepare) {
        this.classModelPanel = classModelPanel;
        this.projectModel = classModelPanel.projectModel();
        this.storage = storage;
        this.prepare = prepare;
        classModelPanel.onCopyClass(this::copyClassConfiguration);
        classModelPanel.onPasteClass(this::pasteClassConfiguration);
        classModelPanel.pasteAvailable(() -> classClipboard.canPasteInto(projectModel));
        classModelPanel.onImportClass(this::importClassConfiguration);
    }

    /**
     * Copy takes the class in front of the reader. There is nothing to choose: the source
     * is where they are, which is what makes paste — not copy — the operation that asks.
     */
    private void copyClassConfiguration() {
        prepare.run();
        GeneratedClassModel selected = classModelPanel.selectedClassOrRoot();
        if (selected == null) return;
        if (selected.isImported()) {
            JOptionPane.showMessageDialog(classModelPanel,
                    selected.className() + " is imported from " + selected.importedFrom()
                            + ".\n\nCopy it from that model, so the copy is of the class "
                            + "as its owner defines it.",
                    "Copy class", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        classClipboard.copy(projectModel, selected.className());
        classModelPanel.refresh();
        JOptionPane.showMessageDialog(classModelPanel,
                selected.className() + " copied from " + projectModel.name()
                        + ".\n\nOpen the domain or model to put it in, then Paste class.",
                "Copy class", JOptionPane.INFORMATION_MESSAGE);
    }

    /** Paste puts the copied class where the reader now is. */
    private void pasteClassConfiguration() {
        if (!classClipboard.canPasteInto(projectModel)) {
            JOptionPane.showMessageDialog(classModelPanel,
                    classClipboard.refusalFor(projectModel),
                    "Paste class", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        prepare.run();
        bringIn(classClipboard.snapshot(), classClipboard.className(),
                classClipboard.sourceName(), ClassImportPlan.Ownership.COPY);
    }

    private void importClassConfiguration() {
        try {
            prepare.run();
            java.util.List<String> sources =
                    storage.importSourcesFor(projectModel.name());
            if (sources.isEmpty()) {
                JOptionPane.showMessageDialog(classModelPanel,
                        "No saved model is available to import from.\n\n"
                                + "An imported class stays owned by the model it comes "
                                + "from. Create a model and put the classes there first "
                                + "— copy and paste them in from a domain.",
                        "Import class", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            java.util.LinkedHashMap<String, String> labelled =
                    new java.util.LinkedHashMap<>();
            for (String name : sources) labelled.put(name + "  (model)", name);
            Object[] sourceChoices = labelled.keySet().toArray();
            String chosen = (String) JOptionPane.showInputDialog(
                    classModelPanel, "Import a class from:", "Import class",
                    JOptionPane.PLAIN_MESSAGE, null, sourceChoices, sourceChoices[0]);
            if (chosen == null) return;
            String domain = labelled.get(chosen);
            if (domain == null) return;

            File sourceFile = storage.modelFileOf(domain);
            GeneratedProjectModel source = new GeneratedProjectModelStore().load(sourceFile);
            var classNames = new java.util.ArrayList<>(source.declaredClasses().stream()
                    .map(GeneratedClassModel::className).toList());
            source.datasourceClasses().stream().filter(declaration -> !declaration.isImported())
                    .map(DatasourceClass::name).forEach(classNames::add);
            if (classNames.isEmpty()) {
                JOptionPane.showMessageDialog(classModelPanel, domain + " has no classes to import.");
                return;
            }
            String className = (String) JOptionPane.showInputDialog(
                    classModelPanel, "Class:", "Import from " + domain,
                    JOptionPane.PLAIN_MESSAGE, null, classNames.toArray(),
                    classNames.getFirst());
            if (className == null) return;
            var datasource = source.findDatasourceClass(className);
            if (datasource != null && !datasource.isImported()) {
                if (JOptionPane.showConfirmDialog(classModelPanel,
                        "Import datasource class " + className + " from " + domain
                                + "? Its methods stay owned by " + domain + ".",
                        "Import datasource class", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
                ModelImportResolver.importDatasourceClass(projectModel, datasource, domain);
                classModelPanel.configurationTransferred(projectModel.findDatasourceClass(className));
                return;
            }
            bringIn(source, className, domain, ClassImportPlan.Ownership.IMPORT);
        } catch (Exception failure) {
            JOptionPane.showMessageDialog(classModelPanel,
                    failure.getMessage() == null ? failure.toString() : failure.getMessage(),
                    "Could not import class", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * Brings one class from {@code source} into this project — the half paste and import
     * share. What differs is where the source came from and whether the result is this
     * project's own, and both are settled before this is called.
     */
    private void bringIn(GeneratedProjectModel source, String className,
            String domain, ClassImportPlan.Ownership ownership) {
        boolean importing = ownership == ClassImportPlan.Ownership.IMPORT;
        try {
            ClassImportPlan plan = ClassImportPlan.of(source, projectModel, className);
            DefaultListModel<String> dependencyModel = new DefaultListModel<>();
            plan.dependencyClassNames().forEach(dependencyModel::addElement);
            JList<String> dependencies = new JList<>(dependencyModel);
            dependencies.setVisibleRowCount(Math.min(8,
                    Math.max(2, dependencyModel.getSize())));
            dependencies.setSelectionMode(
                    ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
            if (!dependencyModel.isEmpty()) {
                dependencies.setSelectionInterval(0, dependencyModel.size() - 1);
                dependencies.setEnabled(!importing);
            }

            JTextArea preview = new JTextArea(8, 52);
            preview.setEditable(false);
            preview.setLineWrap(true);
            preview.setWrapStyleWord(true);
            preview.setText((importing ? "Import " : "Paste ") + className + " from "
                    + domain + " into " + projectModel.name() + ".\n\n"
                    + (importing
                            ? "The class stays owned by " + domain
                                    + ". It is shown and used here, and edited there.\n\n"
                            : "The copy belongs to " + projectModel.name()
                                    + " and is edited here like any other class.\n\n")
                    + "Class configuration: identity, display name, inheritance, "
                    + "fields and source bindings.\n"
                    + "Supporting declarations: " + plan.selections().size()
                    + " selection(s), " + plan.kindRules().size()
                    + " entity-kind rule(s).\n"
                    + "\nGenerated instances, observed vocabulary values, counts "
                    + "and curation are not copied.");

            JPanel choices = new JPanel();
            choices.setLayout(new BoxLayout(choices, BoxLayout.Y_AXIS));
            // First, and outside the preview. Inside it the warning sat below a screenful
            // of description in a scrolling area, so the one question that loses work was
            // the one thing a reader had to go looking for.
            JLabel warning = new JLabel();
            warning.setForeground(new java.awt.Color(150, 40, 40));
            warning.setBorder(BorderFactory.createEmptyBorder(2, 2, 8, 2));
            warning.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
            choices.add(warning);
            Runnable updateConflicts = () -> {
                java.util.Set<String> conflicts = plan.conflicts(ownership,
                        new java.util.LinkedHashSet<>(dependencies.getSelectedValuesList()));
                warning.setVisible(!conflicts.isEmpty());
                warning.setText("<html><b>"
                        + (importing
                                ? "Already here, so this import is refused: "
                                : "Already here and REPLACED, losing what is here now: ")
                        + String.join(", ", conflicts)
                        + "</b><br>"
                        + (importing
                                ? "Rename or remove them first."
                                : "Cancel and rename it first if you want to keep both.")
                        + "</html>");
            };
            updateConflicts.run();
            dependencies.addListSelectionListener(event -> {
                if (!event.getValueIsAdjusting()) updateConflicts.run();
            });
            JScrollPane previewScroll = new JScrollPane(preview);
            previewScroll.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
            choices.add(previewScroll);
            if (!dependencyModel.isEmpty()) {
                choices.add(Box.createVerticalStrut(8));
                choices.add(new JLabel(importing
                        ? "Required dependent classes:"
                        : "Dependent classes (selected = copy):"));
                choices.add(new JScrollPane(dependencies));
            }
            // Replace or cancel, asked once. A second control offering to keep the
            // existing declaration asked the same question a different way, and the
            // answer it added is better reached by renaming what is here first.
            int accepted = JOptionPane.showConfirmDialog(classModelPanel, choices,
                    importing ? "Import class" : "Paste class",
                    JOptionPane.OK_CANCEL_OPTION,
                    !warning.isVisible()
                            ? JOptionPane.PLAIN_MESSAGE : JOptionPane.WARNING_MESSAGE);
            if (accepted != JOptionPane.OK_OPTION) return;

            java.util.LinkedHashSet<String> selected =
                    new java.util.LinkedHashSet<>(dependencies.getSelectedValuesList());
            selected.add(className);
            java.util.List<GeneratedClassModel> imported =
                    plan.apply(selected, ownership);
            classModelPanel.configurationTransferred(projectModel.findClass(className));
            JOptionPane.showMessageDialog(classModelPanel,
                    imported.isEmpty()
                            ? "The selected target declarations were reused."
                            : (importing ? "Imported " : "Pasted ") + imported.size()
                                    + " class configuration(s): "
                                    + imported.stream().map(GeneratedClassModel::className)
                                            .collect(java.util.stream.Collectors.joining(", ")),
                    importing ? "Import class" : "Paste class",
                    JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception failure) {
            JOptionPane.showMessageDialog(classModelPanel,
                    failure.getMessage() == null ? failure.toString() : failure.getMessage(),
                    importing ? "Could not import class" : "Could not paste class",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

}
