package domain.workbench.modelbuilder.ui;

import objectview.utils.swing.GridBagUtils;
import domain.config.ClassConfigurationProjection;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.ClassExtensionRules;
import process.swing.Dialogs;

import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The class settings shared by all production kinds.
 *
 * <p>Four kind editors each decided independently how many of these to show. A Statement
 * class had a name and no alias or base; an Aggregate class had none of the three, so it
 * could not be renamed at all — {@code RenameClass} is used by the Source, Statement and
 * Owned panels and by nothing else, which is why renaming an aggregate was not merely
 * hidden but absent. Nothing in the model or the validator restricts alias or a base by
 * kind. Which bases are legal is a model rule shared with validation, not a choice each
 * kind editor reconstructs.
 *
 * <p>These are class facts, not kind facts. Each panel keeps only what its kind adds.
 */
final class ClassHeaderEditor extends JPanel {

    private static final String NO_BASE = "(none)";

    private final JTextField className = new JTextField(18);
    private final JTextField alias = new JTextField(18);
    private final JComboBox<String> baseClass = new JComboBox<>();
    private final JCheckBox excludeFromQuiz = new JCheckBox("Hide as quiz input");
    private final JCheckBox groupMembersOnly = new JCheckBox("Show only in groups");
    private final Supplier<GeneratedProjectModel> project;
    private Consumer<Boolean> baseSelectionChanged = ignored -> { };
    private GeneratedClassModel clazz;
    private boolean editorEditable = true;

    /**
     * @param project the model that owns both the edited class and its possible bases
     */
    ClassHeaderEditor(Supplier<GeneratedProjectModel> project) {
        super(new GridBagLayout());
        this.project = project == null ? () -> null : project;
        buildUi();
    }

    private void buildUi() {
        setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 4, 3, 4);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;

        className.setToolTipText(
                "The name everything references. Use Rename class in the class tree to change it.");
        EditableComponents.keepReadOnly(className);
        GridBagUtils.labeledRow(this, c, 0, "Class name:", className);
        alias.setName("class.alias");
        alias.setToolTipText("<html>Display alias: what the UI shows for this class "
                + "instead of its name. Pure presentation — the class name stays the "
                + "identity everything references, so aliasing never breaks the "
                + "model.</html>");
        GridBagUtils.labeledRow(this, c, 1, "Alias:", alias);
        baseClass.setName("class.superclass");
        baseClass.setToolTipText("<html>Extend another class: this class inherits its "
                + "fields and adds its own.</html>");
        baseClass.addActionListener(event -> baseSelectionChanged.accept(hasSelectedBase()));
        GridBagUtils.labeledRow(this, c, 2, ClassConfigurationProjection.SUPERCLASS_LABEL + ":", baseClass);

        excludeFromQuiz.setName("class.excludeFromQuiz");
        excludeFromQuiz.setToolTipText("Hide this class in desktop QuizApp. Its instances, fields and groups stay available elsewhere.");
        GridBagUtils.labeledRow(this, c, 3, "QuizApp:", excludeFromQuiz);
        groupMembersOnly.setName("class.groupMembersOnly");
        groupMembersOnly.setToolTipText("Show these records in their groups. Hide the standalone class in the instances window, web app and QuizApp.");
        GridBagUtils.labeledRow(this, c, 4, "Instances:", groupMembersOnly);

    }

    void onBaseSelectionChanged(Consumer<Boolean> listener) {
        baseSelectionChanged = listener == null ? ignored -> { } : listener;
    }

    boolean hasSelectedBase() {
        return !selectedBase().isEmpty();
    }

    private String selectedBase() {
        Object selected = baseClass.getSelectedItem();
        return selected == null || NO_BASE.equals(selected) ? "" : selected.toString();
    }

    void show(GeneratedClassModel value) {
        clazz = value;
        className.setText(value == null ? "" : value.className());
        alias.setText(value == null ? "" : value.alias());

        var bases = new DefaultComboBoxModel<String>();
        bases.addElement(NO_BASE);
        String self = value == null ? "" : value.className();
        for (GeneratedClassModel candidate :
                ClassExtensionRules.candidates(project.get(), value)) {
            String name = candidate.className();
            if (!name.isBlank() && !name.equals(self)) bases.addElement(name);
        }
        String base = value == null ? "" : value.baseClassName();
        bases.setSelectedItem(base.isBlank() ? NO_BASE : base);
        baseClass.setModel(bases);
        baseSelectionChanged.accept(hasSelectedBase());

        boolean graph = value != null && value.classKind().identityFromClassifiedCandidate();
        excludeFromQuiz.setSelected(graph || value != null && value.excludeFromQuiz());
        groupMembersOnly.setSelected(value != null && value.groupMembersOnly());
        refreshQuizAvailability();
    }

    void editorEditable(boolean editable) {
        editorEditable = editable;
        refreshQuizAvailability();
    }

    void refreshQuizAvailability() {
        boolean editable = editorEditable && clazz != null && !clazz.isImported()
                && !clazz.classKind().identityFromClassifiedCandidate();
        excludeFromQuiz.setEnabled(editable);
        groupMembersOnly.setEnabled(editable);
    }

    /**
     * Writes the editable alias and base back. The class name is displayed here but
     * authored only by the tree's explicit Rename class action.
     */
    boolean applyEdits() {
        try {
            writeEdits(clazz);
            return true;
        } catch (IllegalArgumentException invalid) {
            Dialogs.showMessage(this, invalid.getMessage(), "Class settings", JOptionPane.WARNING_MESSAGE);
            return false;
        }
    }

    void writeEdits(GeneratedClassModel clazz) {
        if (clazz == null || clazz.isImported()) return;
        String selectedBase = selectedBase();
        boolean ordinaryClass = !clazz.classKind().identityFromClassifiedCandidate();
        clazz.alias(alias.getText());
        if (!selectedBase.equals(clazz.baseClassName())) {
            clazz.baseClassName(selectedBase);
            var projectModel = project.get();
            var declaration = projectModel == null ? null : projectModel.findClass(selectedBase);
            if (declaration != null) clazz.baseClassId(declaration.declarationId());
        }
        if (ordinaryClass) {
            clazz.excludeFromQuiz(excludeFromQuiz.isSelected());
            clazz.groupMembersOnly(groupMembersOnly.isSelected());
        }
    }
}
