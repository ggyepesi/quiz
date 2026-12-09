package domain.workbench.modelbuilder.ui;

import objectview.utils.swing.GridBagUtils;
import domain.config.ClassConfigurationProjection;
import domain.config.FieldCardinality;
import domain.config.FieldRenderMode;
import domain.config.FieldSourceType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedGroupRule;
import domain.config.GeneratedProjectModel;
import domain.config.ClassExtensionRules;
import domain.config.GroupClassSpec;
import domain.datasource.schema.FieldType;
import process.swing.Dialogs;

import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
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
    private static final String CHOOSE_MEMBERS_FIELD = "(choose a field)";
    private static final String CREATE_MEMBERS_FIELD = "Create a members field…";

    private final JTextField className = new JTextField(18);
    private final JTextField alias = new JTextField(18);
    private final JComboBox<String> baseClass = new JComboBox<>();
    private final JCheckBox groupClass = new JCheckBox("Group");
    private final JLabel groupMembersLabel = new JLabel("Group members field:");
    private final JComboBox<String> groupMembersField = new JComboBox<>();
    private final JLabel groupChildrenLabel = new JLabel("Child groups field:");
    private final JComboBox<String> groupChildrenField = new JComboBox<>();
    private final JPanel newMembersField = new JPanel(new GridBagLayout());
    private final JTextField newMembersName = new JTextField(18);
    private final JComboBox<String> newMembersClass = new JComboBox<>();
    private final JCheckBox directGroupInstances = new JCheckBox("Only this class forms groups");
    private final JCheckBox childGroupMembers = new JCheckBox("Groups include their child groups’ members");
    private final JCheckBox memberBranches = new JCheckBox("Show members with children as branches");
    private final JCheckBox excludeFromQuiz = new JCheckBox("Hide as quiz input");
    private final ConfiguredConstructList<GeneratedGroupRule, GeneratedGroupRuleForm.Members> generatedGroups =
            new ConfiguredConstructList<>("Generated groups");
    private final GeneratedGroupRuleForm generatedGroup;

    private final Supplier<GeneratedProjectModel> project;
    private Consumer<Boolean> baseSelectionChanged = ignored -> { };
    private GeneratedClassModel clazz;

    /**
     * @param project the model that owns both the edited class and its possible bases
     */
    ClassHeaderEditor(Supplier<GeneratedProjectModel> project) {
        super(new GridBagLayout());
        this.project = project == null ? () -> null : project;
        generatedGroup = new GeneratedGroupRuleForm(this.project);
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
        baseClass.setName("class.superclass");
        baseClass.setToolTipText("<html>Extend another class: this class inherits its "
                + "fields and adds its own.</html>");
        baseClass.addActionListener(event -> {
            baseSelectionChanged.accept(hasSelectedBase());
            String members = groupClass.isSelected() ? (String) groupMembersField.getSelectedItem() : null;
            showMemberFields(members, false);
            showChildGroupFields((String) groupChildrenField.getSelectedItem());
            refreshGroupScope();
        });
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
        groupChildrenField.setName("class.groupChildrenField");
        groupChildrenField.setToolTipText("Choose the collection of child groups when members are a different class.");
        groupChildrenField.addActionListener(event -> refreshGroupScope());
        GridBagUtils.labeledRow(this, c, 6, groupChildrenLabel, groupChildrenField);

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
        GridBagUtils.labeledRow(this, c, 7, "", directGroupInstances);

        childGroupMembers.setName("class.childGroupMembers");
        childGroupMembers.setToolTipText("When on, a group's members also include every member of its child "
                + "groups, at any depth. When off, a group has only the members it lists itself.");
        GridBagUtils.labeledRow(this, c, 8, "", childGroupMembers);

        memberBranches.setName("class.memberBranches");
        memberBranches.setToolTipText("Members with children also appear as branches of this outline.");
        GridBagUtils.labeledRow(this, c, 9, "", memberBranches);

        excludeFromQuiz.setName("class.excludeFromQuiz");
        excludeFromQuiz.setToolTipText("Hide this class in desktop QuizApp. Its instances, fields and groups stay available elsewhere.");
        GridBagUtils.labeledRow(this, c, 10, "QuizApp:", excludeFromQuiz);
        generatedGroups.setName("class.generatedGroups");
        generatedGroups.setToolTipText("Named groups of this class that Build creates or fills "
                + "from the chosen member population.");
        generatedGroups.kinds(List.of(GeneratedGroupRuleForm.Members.values()));
        generatedGroups.factory(generatedGroup::create);
        generatedGroups.describe(rule -> (rule.name().isBlank() ? "(unnamed)" : rule.name())
                + " · " + rule.population().description());
        generatedGroups.selectionChanged(generatedGroup::show);
        generatedGroup.onChange(generatedGroups::replaceSelected);
        GridBagUtils.wideRow(this, 11, generatedGroups);
        GridBagUtils.wideRow(this, 12, generatedGroup);
    }

    /** Adding, removing or reordering a generated group changes the class's configuration. */
    void onGeneratedGroupsChanged(Runnable listener) {
        generatedGroups.onChange(listener);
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

        var spec = value == null ? null : value.groupSpec();
        generatedGroup.resetDrafts();
        generatedGroups.show(spec == null ? List.of() : spec.generatedGroups());
        groupClass.setSelected(spec != null);
        showMemberFields(spec == null ? null : spec.membersField(), true);
        newMembersName.setText("members");
        newMembersClass.removeAllItems();
        newMembersClass.addItem("");
        var model = project.get();
        if (model != null) model.classes().stream().map(GeneratedClassModel::className)
                .filter(name -> !name.isBlank()).forEach(newMembersClass::addItem);
        directGroupInstances.setSelected(spec != null && spec.directInstancesOnly());
        showChildGroupFields(spec == null ? NO_BASE : spec.childGroupsField());
        childGroupMembers.setSelected(spec != null && spec.includeChildGroupMembers());
        memberBranches.setSelected(spec != null && spec.includeMemberBranches());
        refreshGroupScope();
        boolean graph = value != null && value.classKind().identityFromClassifiedCandidate();
        excludeFromQuiz.setSelected(graph || value != null && value.excludeFromQuiz());
        refreshQuizAvailability();
    }

    private void showMemberFields(String selected, boolean preserveMissingField) {
        var memberFields = fieldsWithSelectedBase(clazz).stream()
                .filter(GroupClassSpec::acceptsMembersField).map(GeneratedFieldModel::name).toList();
        var choices = new DefaultComboBoxModel<String>();
        choices.addElement(CHOOSE_MEMBERS_FIELD);
        memberFields.forEach(choices::addElement);
        choices.addElement(CREATE_MEMBERS_FIELD);
        if (selected == null) {
            selected = switch (memberFields.size()) {
                case 0 -> CREATE_MEMBERS_FIELD;
                case 1 -> memberFields.getFirst();
                default -> CHOOSE_MEMBERS_FIELD;
            };
        } else if (choices.getIndexOf(selected) < 0) {
            if (preserveMissingField) choices.addElement(selected);
            else selected = CHOOSE_MEMBERS_FIELD;
        }
        choices.setSelectedItem(selected);
        groupMembersField.setModel(choices);
        refreshGroupScope();
    }

    private List<GeneratedFieldModel> fieldsWithSelectedBase(GeneratedClassModel target) {
        if (target == null) return List.of();
        String base = selectedBase();
        if (base.equals(target.baseClassName())) return target.effectiveFields(project.get());
        var draft = target.copy();
        draft.baseClassName(base);
        return draft.effectiveFields(project.get());
    }

    private void showChildGroupFields(String selected) {
        var choices = new DefaultComboBoxModel<String>();
        choices.addElement(NO_BASE);
        if (clazz != null) {
            fieldsWithSelectedBase(clazz).stream()
                    .filter(field -> GroupClassSpec.acceptsChildGroupsField(field, clazz.className()))
                    .map(GeneratedFieldModel::name).forEach(choices::addElement);
        }
        if (selected != null && !selected.isBlank()) {
            if (choices.getIndexOf(selected) < 0) choices.addElement(selected);
            choices.setSelectedItem(selected);
        }
        groupChildrenField.setModel(choices);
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
        boolean editable = clazz != null && !clazz.isImported();
        generatedGroups.setVisible(group);
        generatedGroups.setEnabled(editable);
        generatedGroups.allowAdding(editable);
        generatedGroup.setEditable(editable);
        generatedGroup.setVisible(group && generatedGroups.selected() != null);
        directGroupInstances.setEnabled(clazz != null && !clazz.isImported());
        var field = fieldsWithSelectedBase(clazz).stream()
                .filter(candidate -> candidate.name().equals(members)).findFirst().orElse(null);
        String memberClass = creating ? (String) newMembersClass.getSelectedItem()
                : field == null ? null : field.entityClassName();
        boolean nests = clazz != null && GroupClassSpec.nestsChildGroups(clazz.className(), memberClass);
        boolean separateChildren = group && !nests && groupChildrenField.getItemCount() > 1;
        boolean childrenChosen = separateChildren && !NO_BASE.equals(groupChildrenField.getSelectedItem());
        groupChildrenLabel.setVisible(separateChildren);
        groupChildrenField.setVisible(separateChildren);
        groupChildrenField.setEnabled(editable);
        // A stored choice stays visible so it is never hidden while it still applies.
        childGroupMembers.setVisible(directGroupInstances.isVisible()
                && (nests || childrenChosen || childGroupMembers.isSelected()));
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
            if (creating && clazz != null && clazz.groupSpec() != null) {
                showMemberFields(clazz.groupSpec().membersField(), true);
            }
            return true;
        } catch (IllegalArgumentException invalid) {
            Dialogs.showMessage(this, invalid.getMessage(), "Class settings", JOptionPane.WARNING_MESSAGE);
            return false;
        }
    }

    void writeEdits(GeneratedClassModel clazz) {
        if (clazz == null || clazz.isImported()) return;
        String selectedBase = selectedBase();
        clazz.groupSpec(writeGroup(clazz));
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

    private GroupClassSpec writeGroup(GeneratedClassModel clazz) {
        if (!groupClass.isSelected()) return null;
        var rules = generatedGroups.values();
        generatedGroup.validateDrafts(rules);
        String members = (String) groupMembersField.getSelectedItem();
        if (members == null || CHOOSE_MEMBERS_FIELD.equals(members)) {
            throw new IllegalArgumentException("Choose a group members field or create one.");
        }
        if (CREATE_MEMBERS_FIELD.equals(members)) members = createMembersField(clazz);
        String children = groupChildrenField.isVisible() ? (String) groupChildrenField.getSelectedItem() : "";
        boolean hasChildrenField = children != null && !children.isBlank() && !NO_BASE.equals(children);
        return new GroupClassSpec(members, directGroupInstances.isSelected(),
                childGroupMembers.isVisible() && childGroupMembers.isSelected(),
                memberBranches.isVisible() && memberBranches.isSelected(), rules, hasChildrenField ? children : "");
    }

    private String createMembersField(GeneratedClassModel clazz) {
        String name = newMembersName.getText().trim();
        if (!SourceVersion.isIdentifier(name) || SourceVersion.isKeyword(name)
                || GeneratedClassModel.isReservedFieldName(name)) {
            throw new IllegalArgumentException("Enter a valid name for the group members field.");
        }
        var model = project.get();
        var memberClass = model == null ? null : model.findClass((String) newMembersClass.getSelectedItem());
        if (memberClass == null) throw new IllegalArgumentException("Choose a class for the group members.");
        if (fieldsWithSelectedBase(clazz).stream().anyMatch(field -> name.equals(field.name()))) {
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
