package domain.workbench.modelbuilder.ui;

import domain.config.DeclarationIds;
import domain.config.ClassKind;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.FieldSourceBindings;
import domain.datasource.Datasources;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceRecipe;
import domain.workbench.ui.DatasourceOperationForm;
import domain.config.GeneratedGroupRule;
import domain.config.GeneratedProjectModel;
import domain.config.GroupClassSpec;
import domain.config.GroupTemplate;
import domain.config.PopulationSelection;

import objectview.utils.swing.GridBagUtils;
import process.swing.Dialogs;

import javax.swing.JComboBox;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.JTabbedPane;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.Map;
import java.util.Objects;
import java.util.List;
import java.util.function.Predicate;

/** Author the input mapping for the fixed Group structure. */
final class GroupTemplateEditor {
    private static final String ALL_RECORDS = "All group records";
    private static final String CHILD_LINKS = "Child links";
    private static final String PARENT_LINKS = "Parent links";

    private GroupTemplateEditor() { }

    static GroupTemplate edit(Component parent, GeneratedProjectModel project, GroupTemplate original) {
        if (original == null) {
            int kind = Dialogs.choose(parent, "Add group template", "Where should the groups come from?",
                    new String[] {"Loaded class", "Wikipedia list", "Cancel"}, 0);
            if (kind == 1) return editList(parent, project, null);
            if (kind != 0) return null;
        } else if (original.groupSource() != null) {
            return editList(parent, project, original);
        }
        if (original != null && original.acquisition() != null) {
            return editAcquired(parent, project, original);
        }
        var name = new JTextField(original == null ? "" : original.name(), 24);
        var source = new JComboBox<>(project.declaredClasses().stream().filter(clazz -> clazz.classKind() != ClassKind.GRAPH)
                .map(GeneratedClassModel::className).toArray(String[]::new));
        var description = new JComboBox<String>();
        var population = new JComboBox<String>();
        var members = new JComboBox<String>();
        var memberClass = new JComboBox<String>();
        var direction = new JComboBox<>(new String[] {CHILD_LINKS, PARENT_LINKS});
        var children = new JComboBox<String>();
        var includeDescendants = new JCheckBox("Include child groups’ members", original != null && original.includeChildGroupMembers());
        var generatedGroups = generatedGroups(project, original == null ? List.of() : original.generatedGroups());
        var generated = generatedGroups.list();
        var generatedForm = generatedGroups.form();
        var generatedRules = generatedGroups.panel();
        var form = form();
        var editRules = new JButton("Generated groups…");
        editRules.addActionListener(event -> {
            var before = generated.values();
            if (Dialogs.confirmResizable(form, generatedRules, "Generated groups",
                    new Dimension(650, 540), new Dimension(500, 400)) != JOptionPane.OK_OPTION) {
                generatedForm.resetDrafts();
                generated.show(before);
            }
        });
        var c = constraints();
        GridBagUtils.labeledRow(form, c, 0, "Name", name);
        GridBagUtils.labeledRow(form, c, 1, "Group records", source);
        GridBagUtils.labeledRow(form, c, 2, "Description from", description);
        GridBagUtils.labeledRow(form, c, 3, "Group population", population);
        GridBagUtils.labeledRow(form, c, 4, "Members from", members);
        GridBagUtils.labeledRow(form, c, 5, "Member class", memberClass);
        GridBagUtils.labeledRow(form, c, 6, "Children supplied by", direction);
        GridBagUtils.labeledRow(form, c, 7, "Relation field", children);
        GridBagUtils.wideRow(form, 8, includeDescendants);
        GridBagUtils.wideRow(form, 9, editRules);
        Runnable memberClasses = () -> {
            var clazz = project.findClass(selected(source));
            var field = memberField(project, clazz, selected(members));
            String previous = selected(memberClass);
            memberClass.removeAllItems();
            if (field == null) return;
            project.declaredClasses().stream().map(GeneratedClassModel::className)
                    .filter(type -> project.isSameOrSubclass(type, field.entityClassName()))
                    .forEach(memberClass::addItem);
            memberClass.setSelectedItem(project.isSameOrSubclass(previous, field.entityClassName())
                    ? previous : field.entityClassName());
        };
        Runnable relationFields = () -> {
            var clazz = project.findClass(selected(source));
            if (clazz == null) return;
            boolean parents = PARENT_LINKS.equals(selected(direction));
            refill(children, project, clazz, "None", field -> parents
                    ? GroupTemplate.acceptsParentField(field, clazz.className())
                    : GroupClassSpec.acceptsChildGroupsField(field, clazz.className()));
        };
        Runnable choices = () -> {
            var clazz = project.findClass(selected(source));
            if (clazz == null) return;
            refill(description, project, clazz, "Use the group record", GroupTemplate::acceptsDescriptionField);
            population.removeAllItems();
            population.addItem(ALL_RECORDS);
            project.selections().stream().filter(PopulationSelection.class::isInstance)
                    .map(PopulationSelection.class::cast)
                    .filter(selection -> project.isSameOrSubclass(selection.className(), clazz.className()))
                    .map(PopulationSelection::name).forEach(population::addItem);
            refill(members, project, clazz, "", GroupClassSpec::acceptsMembersField);
            memberClasses.run();
            relationFields.run();
        };
        source.addActionListener(event -> choices.run());
        members.addActionListener(event -> memberClasses.run());
        direction.addActionListener(event -> relationFields.run());
        if (original != null && original.source(project) != null) {
            source.setSelectedItem(original.source(project).className());
        }
        choices.run();
        if (original != null) {
            if (!original.descriptionField().isBlank()) description.setSelectedItem(original.descriptionField());
            members.setSelectedItem(original.membersField());
            if (original.memberClass(project) != null) memberClass.setSelectedItem(original.memberClass(project).className());
            if (original.population(project) != null) population.setSelectedItem(original.population(project).name());
            if (!original.parentField().isBlank()) {
                direction.setSelectedItem(PARENT_LINKS);
                children.setSelectedItem(original.parentField());
            } else if (!original.childrenField().isBlank()) {
                children.setSelectedItem(original.childrenField());
            }
        }
        String id = original == null ? DeclarationIds.create() : original.id();
        while (Dialogs.confirmResizable(parent, form, original == null ? "Add group template" : "Edit group template",
                new Dimension(570, 405), new Dimension(475, 350)) == JOptionPane.OK_OPTION) {
            var clazz = project.findClass(selected(source));
            try {
                generatedForm.validateDrafts(generated.values());
            } catch (IllegalArgumentException incomplete) {
                Dialogs.showMessage(parent, incomplete.getMessage(), "Check generated groups", JOptionPane.WARNING_MESSAGE);
                continue;
            }
            var type = project.findClass(selected(memberClass));
            boolean parents = PARENT_LINKS.equals(selected(direction));
            String relation = children.getSelectedIndex() <= 0 ? "" : selected(children);
            var selectedPopulation = population.getSelectedIndex() > 0
                    && project.findSelection(selected(population)) instanceof PopulationSelection selection ? selection : null;
            var template = new GroupTemplate(id, name.getText(), clazz == null ? "" : clazz.declarationId(),
                    description.getSelectedIndex() == 0 ? "" : selected(description),
                    selected(members), parents ? "" : relation,
                    includeDescendants.isSelected(), generated.values(),
                    type == null ? "" : type.declarationId(), type == null ? "" : type.className(),
                    parents ? relation : "", selectedPopulation == null ? "" : selectedPopulation.declarationId(),
                    selectedPopulation == null ? "" : selectedPopulation.name());
            var problems = template.problems(project);
            if (problems.isEmpty() && project.groupTemplates().stream()
                    .noneMatch(other -> !other.id().equals(id) && other.name().equals(template.name()))) {
                return template;
            }
            var message = problems.isEmpty() ? "A group template already has this name." : String.join("\n", problems);
            Dialogs.showMessage(parent, message, "Check group template", JOptionPane.WARNING_MESSAGE);
        }
        return null;
    }

    private static GroupTemplate editList(Component parent, GeneratedProjectModel project, GroupTemplate original) {
        var name = new JTextField(original == null ? "" : original.name(), 28);
        var unmatched = new JTextField(original == null ? "" : original.unmatchedGroupName(), 28);
        unmatched.setToolTipText("Optional. Shows the member-class instances that no group from this source holds.");
        var classes = new JComboBox<String>();
        classes.addItem("");
        project.declaredClasses().stream().filter(clazz -> clazz.standaloneInstances())
                .map(GeneratedClassModel::className).forEach(classes::addItem);
        var source = new DatasourceOperationForm(Datasources.standard(), BindingScope.GROUP_POPULATION, null);
        if (original != null) {
            source.show(original.groupSource());
            var member = original.memberClass(project);
            if (member != null) classes.setSelectedItem(member.className());
        } else if (!source.choices().isEmpty()) {
            var choice = source.choices().getFirst();
            source.show(new SourceRecipe(choice.provider().id(), choice.operation().id(), Map.of()));
        }
        var inheritance = new JComboBox<String>();
        inheritance.setToolTipText("A member without a group can join the groups of the member linked by this field.");
        Runnable showInheritanceFields = () -> {
            var selectedField = inheritance.getSelectedItem();
            inheritance.removeAllItems();
            inheritance.addItem("");
            GroupTemplate.membershipInheritanceFields(project, project.findClass(selected(classes)))
                    .forEach(inheritance::addItem);
            inheritance.setSelectedItem(selectedField == null ? "" : selectedField);
        };
        classes.addActionListener(event -> showInheritanceFields.run());
        showInheritanceFields.run();
        if (original != null) inheritance.setSelectedItem(original.inheritMembershipFrom());
        var panel = form();
        var c = constraints();
        GridBagUtils.labeledRow(panel, c, 0, "Name", name);
        GridBagUtils.labeledRow(panel, c, 1, "Member class", classes);
        GridBagUtils.labeledRow(panel, c, 2, "Unmatched members group", unmatched);
        GridBagUtils.labeledRow(panel, c, 3, "Inherit membership from", inheritance);
        GridBagUtils.wideRow(panel, 4, source);
        String id = original == null ? DeclarationIds.create() : original.id();
        while (Dialogs.confirmResizable(parent, panel, original == null ? "Add group template" : "Edit group template",
                new Dimension(720, 425), new Dimension(525, 350)) == JOptionPane.OK_OPTION) {
            var template = GroupTemplate.fromDatasource(id, name.getText(), project.findClass(selected(classes)),
                    source.recipe(), unmatched.getText(), selected(inheritance));
            var problems = template.problems(project);
            if (problems.isEmpty()) return template;
            Dialogs.showMessage(parent, String.join("\n", problems), "Check group template", JOptionPane.WARNING_MESSAGE);
        }
        return null;
    }

    private static GroupTemplate editAcquired(Component parent, GeneratedProjectModel project, GroupTemplate original) {
        var originalSources = original.acquisition();
        var draft = project.copy();
        var groupRecord = original.source(draft);
        var members = groupRecord.fields().getFirst();
        var sources = new FieldSourcePanel();
        sources.setProjectModel(draft);
        sources.showLocalFieldEditor();
        sources.targetClassCandidates(() -> project.declaredClasses().stream()
                .filter(clazz -> clazz.classKind() != ClassKind.GRAPH)
                .map(GeneratedClassModel::className).toList());
        sources.edit(members);
        sources.fixGroupMembersShape();

        var population = new DatasourceOperationForm(Datasources.standard(), BindingScope.CLASS_POPULATION, null);
        population.show(originalSources.population());
        var name = new JTextField(original.name(), 24);
        var group = form();
        GridBagUtils.labeledRow(group, constraints(), 0, "Name", name);
        GridBagUtils.labeledRow(group, constraints(), 1, "Groups from", population);
        var tabs = new JTabbedPane();
        tabs.addTab("Group", group);
        tabs.addTab("Members", sources);
        while (Dialogs.confirmResizable(parent, tabs, "Edit group template",
                new Dimension(850, 600), new Dimension(550, 385)) == JOptionPane.OK_OPTION) {
            if (!sources.applyUnappliedEdits()) continue;
            if (FieldSourceBindings.binding(members, SourceBindingSlot.FALLBACK_FIELD_VALUE) != null) {
                Dialogs.showMessage(parent, "Group members support one primary value source and review evidence.",
                        "Check group template", JOptionPane.WARNING_MESSAGE);
                continue;
            }
            var member = project.findClass(members.entityClassName());
            var primary = FieldSourceBindings.binding(members, SourceBindingSlot.PRIMARY_FIELD_VALUE);
            var evidence = FieldSourceBindings.bindings(members, SourceBindingSlot.CANDIDATE_EVIDENCE);
            var acquisition = new GroupTemplate.Acquisition(originalSources.recordName(), population.recipe(),
                    primary == null ? null : primary.recipe(), evidence.stream().map(SourceBinding::recipe).toList(),
                    members.corroboratedMembership());
            var template = new GroupTemplate(original.id(), name.getText(), original.sourceClassId(),
                    "", "", "", original.includeChildGroupMembers(), original.generatedGroups(),
                    member == null ? "" : member.declarationId(), member == null ? "" : member.className(),
                    "", original.populationSelectionId(), original.populationSelectionName(), acquisition);
            var candidate = project.copy();
            candidate.putGroupTemplate(template);
            var problems = template.problems(candidate);
            if (problems.isEmpty() && project.groupTemplates().stream()
                    .noneMatch(other -> !other.id().equals(template.id()) && other.name().equals(template.name()))) {
                return template;
            }
            Dialogs.showMessage(parent, problems.isEmpty() ? "A group template already has this name."
                    : String.join("\n", problems), "Check group template", JOptionPane.WARNING_MESSAGE);
        }
        return null;
    }

    /** A template's generated groups: their list, and the selected group's settings beside it. */
    record GeneratedGroups(ConfiguredConstructList<GeneratedGroupRule, GeneratedGroupRuleForm.Members> list,
                           GeneratedGroupRuleForm form, JPanel panel) { }

    static GeneratedGroups generatedGroups(GeneratedProjectModel project, List<GeneratedGroupRule> rules) {
        var list = new ConfiguredConstructList<GeneratedGroupRule, GeneratedGroupRuleForm.Members>("Generated groups");
        var form = new GeneratedGroupRuleForm(() -> project);
        list.kinds(List.of(GeneratedGroupRuleForm.Members.values()));
        list.factory(form::create);
        list.describe(GeneratedGroupRule::displayName);
        list.selectionChanged(form::show);
        form.onChange(list::replaceSelected);
        list.show(rules);
        var panel = form();
        GridBagUtils.wideRow(panel, 0, list);
        GridBagUtils.wideRow(panel, 1, form);
        return new GeneratedGroups(list, form, panel);
    }

    static JPanel form() { return new JPanel(new GridBagLayout()); }

    static GridBagConstraints constraints() {
        var c = new GridBagConstraints();
        c.insets = new Insets(3, 5, 3, 5);
        c.fill = GridBagConstraints.HORIZONTAL;
        return c;
    }

    static boolean confirm(Component parent, JPanel form, String title) {
        return Dialogs.confirmResizable(parent, form, title,
                new Dimension(490, 260), new Dimension(400, 190)) == JOptionPane.OK_OPTION;
    }

    private static String selected(JComboBox<String> box) {
        return Objects.toString(box.getSelectedItem(), "");
    }

    private static GeneratedFieldModel memberField(GeneratedProjectModel project, GeneratedClassModel type, String name) {
        return type == null ? null : type.effectiveFields(project).stream()
                .filter(field -> name.equals(field.name())).findFirst().orElse(null);
    }

    private static void refill(JComboBox<String> box, GeneratedProjectModel project,
                               GeneratedClassModel clazz, String first, Predicate<GeneratedFieldModel> accepts) {
        box.removeAllItems();
        box.addItem(first);
        clazz.effectiveFields(project).stream().filter(accepts)
                .map(GeneratedFieldModel::name).forEach(box::addItem);
    }
}
