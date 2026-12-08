package domain.workbench.modelbuilder.ui;

import objectview.utils.swing.GridBagUtils;
import domain.config.ClassConfigurationProjection;
import domain.config.FieldCardinality;
import domain.config.FieldRenderMode;
import domain.config.FieldSourceType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.ClassExtensionRules;
import domain.config.GroupClassSpec;
import domain.datasource.schema.FieldType;
import process.swing.Dialogs;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.lang.model.SourceVersion;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.List;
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
    private static final String CREATE_MEMBERS_FIELD = "Create a members field…";

    private final JTextField className = new JTextField(18);
    private final JTextField alias = new JTextField(18);
    private final JComboBox<String> baseClass = new JComboBox<>();
    private final JCheckBox groupClass = new JCheckBox("Group");
    private final JLabel groupMembersLabel = new JLabel("Group members field:");
    private final JComboBox<String> groupMembersField = new JComboBox<>();
    private final JPanel newMembersField = new JPanel(new GridBagLayout());
    private final JTextField newMembersName = new JTextField(18);
    private final JComboBox<String> newMembersClass = new JComboBox<>();
    private final JCheckBox directGroupInstances = new JCheckBox("Only this class forms groups");
    private final JCheckBox childGroupMembers = new JCheckBox("Groups include their child groups’ members");
    private final JCheckBox memberBranches = new JCheckBox("Show members with children as branches");
    private final JCheckBox excludeFromQuiz = new JCheckBox("Hide as quiz input");

    private final Supplier<GeneratedProjectModel> project;
    private Consumer<Boolean> baseSelectionChanged = ignored -> { };
    private GeneratedClassModel clazz;

    /**
     * @param project the model that owns both the edited class and its possible bases
     */
    ClassHeaderEditor(Supplier<GeneratedProjectModel> project) {
        super(new GridBagLayout());
        this.project = project == null ? () -> null : project;
        buildUi();
        refreshGroupScope();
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
        baseClass.setToolTipText("<html>Extend another class: this class inherits its "
                + "fields and adds its own.</html>");
        baseClass.addActionListener(event -> baseSelectionChanged.accept(hasSelectedBase()));
        GridBagUtils.labeledRow(this, c, 2, ClassConfigurationProjection.SUPERCLASS_LABEL + ":", baseClass);

        groupClass.setName("class.group");
        groupClass.setToolTipText("Each instance of this class represents a group.");
        groupClass.addItemListener(event -> refreshGroupScope());
        GridBagUtils.labeledRow(this, c, 3, "", groupClass);

        groupMembersField.setName("class.groupMembersField");
        groupMembersField.setToolTipText("Use each instance of this class as a group, "
                + "taking its members from the selected collection field.");
        groupMembersField.addActionListener(event -> refreshGroupScope());
        GridBagUtils.labeledRow(this, c, 4, groupMembersLabel, groupMembersField);

        newMembersName.setName("class.newMembersFieldName");
        newMembersClass.setName("class.newMembersClass");
        newMembersClass.addActionListener(event -> refreshGroupScope());
        GridBagConstraints field = new GridBagConstraints();
        field.insets = c.insets;
        field.anchor = GridBagConstraints.WEST;
        field.fill = GridBagConstraints.HORIZONTAL;
        GridBagUtils.labeledRow(newMembersField, field, 0, "Field name:", newMembersName);
        GridBagUtils.labeledRow(newMembersField, field, 1, "Member class:", newMembersClass);
        var filledByHand = new JLabel("<html>You add this field's members by hand, until you configure "
                + "a datasource for the field.</html>");
        filledByHand.setName("class.newMembersFieldNote");
        GridBagUtils.labeledRow(newMembersField, field, 2, "", filledByHand);
        GridBagUtils.wideRow(this, 5, newMembersField);

        directGroupInstances.setName("class.directGroupInstances");
        directGroupInstances.setToolTipText("Use this class’s own instances as groups. Subclass instances can still be members.");
        directGroupInstances.addItemListener(event -> refreshGroupScope());
        GridBagUtils.labeledRow(this, c, 6, "", directGroupInstances);

        childGroupMembers.setName("class.childGroupMembers");
        childGroupMembers.setToolTipText("When on, a group's members also include every member of its child "
                + "groups, at any depth. When off, a group has only the members it lists itself.");
        GridBagUtils.labeledRow(this, c, 7, "", childGroupMembers);

        memberBranches.setName("class.memberBranches");
        memberBranches.setToolTipText("Members with children also appear as branches of this outline.");
        GridBagUtils.labeledRow(this, c, 8, "", memberBranches);

        excludeFromQuiz.setName("class.excludeFromQuiz");
        excludeFromQuiz.setToolTipText("Hide this class in desktop QuizApp. Its instances, fields and groups stay available elsewhere.");
        GridBagUtils.labeledRow(this, c, 9, "QuizApp:", excludeFromQuiz);
    }

    void onBaseSelectionChanged(Consumer<Boolean> listener) {
        baseSelectionChanged = listener == null ? ignored -> { } : listener;
    }

    boolean hasSelectedBase() {
        Object selected = baseClass.getSelectedItem();
        return selected != null && !NO_BASE.equals(selected);
    }

    void show(GeneratedClassModel value) {
        clazz = value;
        className.setText(value == null ? "" : value.className());
        alias.setText(value == null ? "" : value.alias());

        baseClass.removeAllItems();
        baseClass.addItem(NO_BASE);
        String self = value == null ? "" : value.className();
        for (GeneratedClassModel candidate :
                ClassExtensionRules.candidates(project.get(), value)) {
            String name = candidate.className();
            if (!name.isBlank() && !name.equals(self)) baseClass.addItem(name);
        }
        String base = value == null ? "" : value.baseClassName();
        baseClass.setSelectedItem(base.isBlank() ? NO_BASE : base);

        var spec = value == null ? null : value.groupSpec();
        groupClass.setSelected(spec != null);
        showMemberFields();
        newMembersName.setText("members");
        newMembersClass.removeAllItems();
        newMembersClass.addItem("");
        var model = project.get();
        if (model != null) model.classes().stream().map(GeneratedClassModel::className)
                .filter(name -> !name.isBlank()).forEach(newMembersClass::addItem);
        directGroupInstances.setSelected(spec != null && spec.directInstancesOnly());
        childGroupMembers.setSelected(spec != null && spec.includeChildGroupMembers());
        memberBranches.setSelected(spec != null && spec.includeMemberBranches());
        refreshGroupScope();
        boolean graph = value != null && value.classKind().identityFromClassifiedCandidate();
        excludeFromQuiz.setSelected(graph || value != null && value.excludeFromQuiz());
        refreshQuizAvailability();
    }

    private void showMemberFields() {
        var spec = clazz == null ? null : clazz.groupSpec();
        var memberFields = clazz == null ? List.<String>of() : clazz.effectiveFields(project.get()).stream()
                .filter(GroupClassSpec::acceptsMembersField).map(GeneratedFieldModel::name).toList();
        // An existing list of entities is the likelier members field than a new one.
        String configured = spec != null ? spec.membersField()
                : memberFields.isEmpty() ? CREATE_MEMBERS_FIELD : memberFields.getFirst();
        groupMembersField.removeAllItems();
        groupMembersField.addItem(CREATE_MEMBERS_FIELD);
        memberFields.forEach(groupMembersField::addItem);
        if (spec != null && !memberFields.contains(configured)) {
            groupMembersField.addItem(configured);
        }
        groupMembersField.setSelectedItem(configured);
    }

    void refreshQuizAvailability() {
        excludeFromQuiz.setEnabled(clazz != null && !clazz.isImported()
                && !clazz.classKind().identityFromClassifiedCandidate());
    }

    private void refreshGroupScope() {
        Object members = groupMembersField.getSelectedItem();
        boolean group = groupClass.isSelected();
        boolean creating = CREATE_MEMBERS_FIELD.equals(members);
        groupMembersLabel.setVisible(group);
        groupMembersField.setVisible(group);
        newMembersField.setVisible(group && creating);
        directGroupInstances.setVisible(group);
        directGroupInstances.setEnabled(clazz != null && !clazz.isImported());
        var field = clazz == null || members == null ? null : clazz.effectiveFields(project.get()).stream()
                .filter(candidate -> candidate.name().equals(members)).findFirst().orElse(null);
        String memberClass = creating ? (String) newMembersClass.getSelectedItem()
                : field == null ? null : field.entityClassName();
        boolean nests = clazz != null && GroupClassSpec.nestsChildGroups(clazz.className(), memberClass);
        // A stored choice stays visible so it is never hidden while it still applies.
        childGroupMembers.setVisible(directGroupInstances.isVisible()
                && (nests || childGroupMembers.isSelected()));
        childGroupMembers.setEnabled(clazz != null && !clazz.isImported());
        memberBranches.setVisible(group && nests && directGroupInstances.isSelected());
        memberBranches.setEnabled(clazz != null && !clazz.isImported());
    }

    /**
     * Writes the editable alias and base back. The class name is displayed here but
     * authored only by the tree's explicit Rename class action.
     */
    boolean applyEdits() {
        try {
            boolean creating = groupClass.isSelected() && CREATE_MEMBERS_FIELD.equals(groupMembersField.getSelectedItem());
            writeEdits(clazz);
            if (creating) showMemberFields();
            return true;
        } catch (IllegalArgumentException invalid) {
            Dialogs.showMessage(this, invalid.getMessage(), "Class settings", JOptionPane.WARNING_MESSAGE);
            return false;
        }
    }

    void writeEdits(GeneratedClassModel clazz) {
        if (clazz == null || clazz.isImported()) return;
        Object base = baseClass.getSelectedItem();
        String selectedBase = base == null || NO_BASE.equals(base) ? "" : base.toString();
        clazz.groupSpec(writeGroup(clazz, selectedBase));
        clazz.alias(alias.getText());
        if (!selectedBase.equals(clazz.baseClassName())) {
            clazz.baseClassName(selectedBase);
            var projectModel = project.get();
            var declaration = projectModel == null ? null : projectModel.findClass(selectedBase);
            if (declaration != null) clazz.baseClassId(declaration.declarationId());
        }
        if (!clazz.classKind().identityFromClassifiedCandidate()) {
            clazz.excludeFromQuiz(excludeFromQuiz.isSelected());
        }
    }

    private GroupClassSpec writeGroup(GeneratedClassModel clazz, String base) {
        if (!groupClass.isSelected()) return null;
        String members = (String) groupMembersField.getSelectedItem();
        if (CREATE_MEMBERS_FIELD.equals(members)) members = createMembersField(clazz, base);
        return new GroupClassSpec(members, directGroupInstances.isSelected(),
                childGroupMembers.isVisible() && childGroupMembers.isSelected(),
                memberBranches.isVisible() && memberBranches.isSelected());
    }

    private String createMembersField(GeneratedClassModel clazz, String base) {
        String name = newMembersName.getText().trim();
        if (!SourceVersion.isIdentifier(name) || SourceVersion.isKeyword(name)
                || GeneratedClassModel.isReservedFieldName(name)) {
            throw new IllegalArgumentException("Enter a valid name for the group members field.");
        }
        var model = project.get();
        var memberClass = model == null ? null : model.findClass((String) newMembersClass.getSelectedItem());
        if (memberClass == null) throw new IllegalArgumentException("Choose a class for the group members.");
        var proposed = clazz.copy();
        proposed.baseClassName(base);
        if (proposed.effectiveFields(model).stream().anyMatch(field -> name.equals(field.name()))) {
            throw new IllegalArgumentException("A field named “" + name + "” already exists. "
                    + "Choose it from Group members field or enter a new name.");
        }
        var field = clazz.addField(name, FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName(memberClass.className());
        field.entityDeclarationId(memberClass.declarationId());
        field.renderMode(FieldRenderMode.REFERENCE);
        field.mapping().sourceType(FieldSourceType.MANUAL);
        return name;
    }

}
