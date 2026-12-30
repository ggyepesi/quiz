package domain.workbench.modelbuilder.ui;

import dataset.DomainStorage;
import domain.build.GenerationRun;
import domain.build.ProjectLoad;
import domain.config.GroupTemplate.ParentLinkReview;
import domain.config.GroupTemplate.SubgroupName;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.TemplateGroupSnapshot.InstanceRef;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;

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
import domain.workbench.ui.OrderedChoiceList;
import domain.config.GeneratedGroupRule;
import domain.config.GeneratedProjectModel;
import domain.config.GroupClassSpec;
import domain.config.GroupTemplate;
import domain.config.PopulationSelection;

import objectview.utils.swing.GridBagUtils;
import process.swing.Dialogs;
import wikidata.WikidataIds;

import javax.swing.JComboBox;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JLabel;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;
import javax.swing.JTextField;
import javax.swing.JTabbedPane;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutionException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Objects;
import java.util.List;
import java.util.function.Predicate;

/** Author the input mapping for the fixed Group structure. */
final class GroupTemplateEditor {
    private static final String ALL_RECORDS = "All group records";
    private static final String CHILD_LINKS = "Child links";
    private static final String PARENT_LINKS = "Parent links";
    private static final String RECORD_IS_CARD = "The group record is the card";

    private record ParentLinkField(String className, String field) { }

    private GroupTemplateEditor() { }

    static GroupTemplate edit(Component parent, GeneratedProjectModel project, GroupTemplate original,
            Collection<? extends Viewable> loadedCards) {
        if (original == null) {
            int kind = Dialogs.choose(parent, "Add group template", "Where should the groups come from?",
                    new String[] {"Loaded class", "Wikipedia list", "Saved text sets", "Saved reference values", "Cancel"}, 0);
            if (kind == 1) return editList(parent, project, null);
            if (kind == 2 || kind == 3) return editStoredValues(parent, project, null, kind == 3, loadedCards);
            if (kind != 0) return null;
        } else if (original.groupSource() != null) {
            return editList(parent, project, original);
        } else if (original.groupsSavedValues()) {
            return editStoredValues(parent, project, original, original.storedReferenceGroups() != null, loadedCards);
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
        var referenceSubgroups = new AtomicReference<>(original == null ? null : original.referenceSubgroups());
        var editSubgroups = new JButton("Subgroups from field…");
        editSubgroups.setEnabled(original != null);
        editSubgroups.addActionListener(event -> {
            try {
                var store = DomainStorage.inDefaultLocation();
                var saved = GroupedMapEditor.readGroups(store, project.name()).stream()
                        .filter(group -> original.id().equals(group.templateId()))
                        .map(TemplateGroupSnapshot::nodes).findFirst().orElse(List.of());
                var subgroupForm = new ReferenceSubgroupForm(project, original, saved, referenceSubgroups.get(), store);
                if (confirm(form, subgroupForm.panel, "Subgroups from field")) {
                    referenceSubgroups.set(subgroupForm.value());
                }
            } catch (IOException error) {
                Dialogs.showMessage(form, error.getMessage(), "Cannot read saved groups", JOptionPane.WARNING_MESSAGE);
            }
        });
        var parentReviews = new LinkedHashMap<ParentLinkField, List<ParentLinkReview>>();
        if (original != null && original.source(project) != null && !original.parentField().isBlank()) {
            parentReviews.put(new ParentLinkField(original.source(project).className(), original.parentField()),
                    original.parentLinksForReview());
        }
        var editParentReviews = new JButton("Parent links for review…");
        Runnable refreshParentReviews = () -> {
            boolean available = PARENT_LINKS.equals(selected(direction)) && children.getSelectedIndex() > 0;
            var key = new ParentLinkField(selected(source), selected(children));
            int count = available ? parentReviews.getOrDefault(key, List.of()).size() : 0;
            editParentReviews.setEnabled(available);
            editParentReviews.setText(count == 0 ? "Parent links for review…"
                    : "Parent links for review (" + count + ")…");
        };
        editParentReviews.addActionListener(event -> {
            var key = new ParentLinkField(selected(source), selected(children));
            var review = new ParentLinkReviewForm(project, project.findClass(key.className()), key.field(),
                    loadedCards, parentReviews.getOrDefault(key, List.of()));
            if (confirm(form, review, "Parent links for review")) {
                parentReviews.put(key, review.value());
                refreshParentReviews.run();
            }
        });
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
        GridBagUtils.wideRow(form, 10, editSubgroups);
        GridBagUtils.wideRow(form, 11, editParentReviews);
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
            description.insertItemAt(RECORD_IS_CARD, 1);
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
        children.addActionListener(event -> refreshParentReviews.run());
        if (original != null && original.source(project) != null) {
            source.setSelectedItem(original.source(project).className());
        }
        choices.run();
        if (original != null) {
            if (original.recordAsCard()) description.setSelectedItem(RECORD_IS_CARD);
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
        refreshParentReviews.run();
        String id = original == null ? DeclarationIds.create() : original.id();
        while (Dialogs.confirmResizable(parent, form, original == null ? "Add group template" : "Edit group template",
                new Dimension(570, 445), new Dimension(475, 375)) == JOptionPane.OK_OPTION) {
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
                    description.getSelectedIndex() <= 1 ? "" : selected(description),
                    selected(members), parents ? "" : relation,
                    includeDescendants.isSelected(), generated.values(),
                    type == null ? "" : type.declarationId(), type == null ? "" : type.className(),
                    parents ? relation : "", selectedPopulation == null ? "" : selectedPopulation.declarationId(),
                    selectedPopulation == null ? "" : selectedPopulation.name())
                    .withReferenceSubgroups(referenceSubgroups.get())
                    .withRecordAsCard(RECORD_IS_CARD.equals(selected(description)))
                    .withParentLinksForReview(parents && !relation.isBlank()
                            ? parentReviews.getOrDefault(new ParentLinkField(clazz.className(), relation), List.of())
                            : List.of());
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

    static final class ReferenceSubgroupForm {
        private record Parent(String id, String label) {
            @Override public String toString() { return label; }
        }

        final JPanel panel = form();
        private final JComboBox<Parent> parent;
        private final JComboBox<String> field;
        private final JTextField prefix;
        private List<SubgroupName> customNames;
        private boolean loadingNames;

        ReferenceSubgroupForm(GeneratedProjectModel project, GroupTemplate template,
                List<TemplateGroupSnapshot.Node> saved, GroupTemplate.ReferenceSubgroups original) {
            this(project, template, saved, original, DomainStorage.inDefaultLocation());
        }

        ReferenceSubgroupForm(GeneratedProjectModel project, GroupTemplate template,
                List<TemplateGroupSnapshot.Node> saved, GroupTemplate.ReferenceSubgroups original, DomainStorage storage) {
            var choices = new ArrayList<Parent>();
            choices.add(new Parent("", "No subgroups"));
            saved.stream().map(node -> new Parent(node.id(), node.label())).forEach(choices::add);
            if (original != null && choices.stream().noneMatch(value -> value.id().equals(original.parentGroupId()))) {
                choices.add(new Parent(original.parentGroupId(), "Unavailable parent group (" + original.parentGroupId() + ")"));
            }
            parent = new JComboBox<>(choices.toArray(Parent[]::new));
            field = new JComboBox<>(template.referenceSubgroupFields(project).stream()
                    .map(GeneratedFieldModel::name).toArray(String[]::new));
            prefix = new JTextField(original == null ? "" : original.namePrefix(), 24);
            customNames = original == null ? List.of() : original.customNames();
            if (original != null) {
                choices.stream().filter(value -> value.id().equals(original.parentGroupId()))
                        .findFirst().ifPresent(parent::setSelectedItem);
                field.setSelectedItem(original.membersField());
            }
            var editNames = new JButton("Edit subgroup names…");
            Runnable update = () -> {
                boolean enabled = parent.getSelectedIndex() > 0;
                field.setEnabled(enabled);
                prefix.setEnabled(enabled);
                editNames.setEnabled(enabled && field.getSelectedItem() != null && !loadingNames);
            };
            editNames.addActionListener(event -> editNames(project, template, storage, editNames, update));
            parent.addActionListener(event -> update.run());
            field.addActionListener(event -> update.run());
            update.run();
            var c = constraints();
            GridBagUtils.labeledRow(panel, c, 0, "Parent group", parent);
            GridBagUtils.labeledRow(panel, c, 1, "Members from", field);
            GridBagUtils.labeledRow(panel, c, 2, "Suggested name prefix", prefix);
            GridBagUtils.wideRow(panel, 3, editNames);
        }

        GroupTemplate.ReferenceSubgroups value() {
            if (parent.getSelectedIndex() <= 0) return null;
            return new GroupTemplate.ReferenceSubgroups(((Parent) parent.getSelectedItem()).id(),
                    selected(field), prefix.getText(), customNames);
        }

        private void editNames(GeneratedProjectModel project, GroupTemplate template, DomainStorage storage,
                JButton action, Runnable refresh) {
            var rule = value();
            if (rule == null || rule.membersField().isBlank()) return;
            var draft = project.copy();
            draft.putGroupTemplate(template.withReferenceSubgroups(rule));
            var snapshot = storage.snapshotFileOf(project.name());
            loadingNames = true;
            refresh.run();
            action.setText("Reading saved subgroups…");
            new SwingWorker<List<Viewable>, Void>() {
                @Override protected List<Viewable> doInBackground() throws Exception {
                    if (!snapshot.isFile()) return List.of();
                    var projection = ProjectLoad.project(draft, storage, snapshot);
                    var run = new GenerationRun(draft, 0, null, projection.objects(), null, List.of())
                            .withTemplateGroups(projection.templateGroups());
                    var domain = DomainCatalog.inspectRun(snapshot, draft, run, storage);
                    return ConfiguredGroups.referenceSubgroupOwners(domain, template.id());
                }

                @Override protected void done() {
                    loadingNames = false;
                    action.setText("Edit subgroup names…");
                    refresh.run();
                    if (!panel.isShowing() || !rule.equals(value())) return;
                    try {
                        var names = new SubgroupNamesForm(project, rule, get());
                        if (confirm(panel, names, "Edit subgroup names")) customNames = names.value();
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                    } catch (ExecutionException unavailable) {
                        Dialogs.showMessage(panel, unavailable.getCause().getMessage(), "Cannot read saved subgroups",
                                JOptionPane.WARNING_MESSAGE);
                    }
                }
            }.execute();
        }
    }

    static final class SubgroupNamesForm extends JPanel {
        private record Row(InstanceRef owner, String suggestedName, String customName) { }

        private final List<Row> rows;
        private final JTable table;

        SubgroupNamesForm(GeneratedProjectModel project, GroupTemplate.ReferenceSubgroups rule, List<Viewable> owners) {
            super(new java.awt.BorderLayout(6, 6));
            var byOwner = new LinkedHashMap<InstanceRef, Row>();
            for (var owner : owners) {
                var identity = InstanceRef.of(project, owner);
                String custom = rule.customNames().stream()
                        .filter(name -> name.isFor(identity.classId(), identity.id()))
                        .map(SubgroupName::name).findFirst().orElse("");
                byOwner.put(identity, new Row(identity, rule.suggestedName(owner.getDisplayName()), custom));
            }
            for (var name : rule.customNames()) {
                var identity = new InstanceRef(name.ownerClassId(), name.ownerId());
                byOwner.putIfAbsent(identity, new Row(identity, "Unavailable subgroup (" + identity.id() + ")", name.name()));
            }
            rows = byOwner.values().stream().sorted(Comparator.comparing(Row::suggestedName, String.CASE_INSENSITIVE_ORDER))
                    .toList();
            var data = rows.stream().map(row -> new Object[] {row.suggestedName(), row.customName()}).toArray(Object[][]::new);
            table = new JTable(new DefaultTableModel(data, new String[] {"Suggested name", "Custom name"}) {
                @Override public boolean isCellEditable(int row, int column) { return column == 1; }
            });
            table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
            var scroll = new JScrollPane(table);
            scroll.setPreferredSize(new Dimension(560, 225));
            add(new JLabel(rows.isEmpty() ? "There are no saved subgroups for this rule."
                    : "Leave a custom name blank to use the suggested name."), java.awt.BorderLayout.NORTH);
            add(scroll, java.awt.BorderLayout.CENTER);
        }

        List<SubgroupName> value() {
            if (table.isEditing()) table.getCellEditor().stopCellEditing();
            var names = new ArrayList<SubgroupName>();
            for (int i = 0; i < rows.size(); i++) {
                String name = Objects.toString(table.getValueAt(i, 1), "").strip();
                var owner = rows.get(i).owner();
                if (!name.isEmpty()) names.add(new SubgroupName(owner.classId(), owner.id(), name));
            }
            return List.copyOf(names);
        }
    }

    private static GroupTemplate editStoredValues(Component parent, GeneratedProjectModel project,
            GroupTemplate original, boolean references, Collection<? extends Viewable> loadedCards) {
        var editor = new StoredValueForm(project, original, references, loadedCards);
        String id = original == null ? DeclarationIds.create() : original.id();
        while (confirm(parent, editor.panel(), original == null ? "Add group template" : "Edit group template")) {
            var template = editor.template(project, id);
            var problems = template.problems(project);
            if (problems.isEmpty() && project.groupTemplates().stream()
                    .noneMatch(other -> !other.id().equals(id) && other.name().equals(template.name()))) {
                return template;
            }
            String message = problems.isEmpty() ? "A group template already has this name." : String.join("\n", problems);
            Dialogs.showMessage(parent, message, "Check group template", JOptionPane.WARNING_MESSAGE);
        }
        return null;
    }

    static final class StoredValueForm {
        private final JPanel panel = form();
        private final JTextField name;
        private final JTextField unmatched;
        private final JComboBox<String> classes;
        private final JComboBox<String> fields = new JComboBox<>();
        private final JCheckBox includeSubclasses = new JCheckBox("Include subclasses");
        private final Predicate<GeneratedFieldModel> allowedFields;
        private final ConfiguredConstructList<GroupTemplate.ReferenceValueGroup, String> groups;
        private Map<InstanceRef, String> cardLabels = Map.of();

        StoredValueForm(GeneratedProjectModel project, GroupTemplate original, boolean references,
                Collection<? extends Viewable> loadedCards) {
            name = new JTextField(original == null ? "" : original.name(), 28);
            unmatched = new JTextField(original == null ? "" : original.unmatchedGroupName(), 28);
            allowedFields = references ? field -> GroupTemplate.acceptsStoredReferenceGroupField(project, field)
                    : GroupTemplate::acceptsStoredTextSetField;
            classes = new JComboBox<>(project.declaredClasses().stream()
                    .filter(clazz -> clazz.standaloneInstances() && clazz.effectiveFields(project).stream()
                            .anyMatch(allowedFields))
                    .map(GeneratedClassModel::className).toArray(String[]::new));
            if (original != null && original.memberClass(project) != null) {
                classes.setSelectedItem(original.memberClass(project).className());
            }
            classes.addActionListener(event -> showFields(project));
            showFields(project);
            if (original != null) fields.setSelectedItem(original.savedValueField());
            var c = constraints();
            GridBagUtils.labeledRow(panel, c, 0, "Name", name);
            GridBagUtils.labeledRow(panel, c, 1, "Member class", classes);
            GridBagUtils.labeledRow(panel, c, 2, "Group by saved values of", fields);
            GridBagUtils.labeledRow(panel, c, 3,
                    references ? "Group for unmatched cards" : "Group for empty values", unmatched);
            groups = references ? referenceGroups(project, original, loadedCards) : null;
        }

        private ConfiguredConstructList<GroupTemplate.ReferenceValueGroup, String> referenceGroups(
                GeneratedProjectModel project, GroupTemplate original, Collection<? extends Viewable> loadedCards) {
            var list = new ConfiguredConstructList<GroupTemplate.ReferenceValueGroup, String>("Matching groups");
            list.kinds(List.of("Group of matching values"));
            list.describe(group -> group.description(ref -> referenceLabel(project, cardLabels, ref)));
            Runnable refreshCards = () -> {
                cardLabels = referenceCards(project, selectedReferenceClass(project), loadedCards);
                list.repaint();
            };
            refreshCards.run();
            fields.addActionListener(event -> refreshCards.run());
            list.factory(kind -> editReferenceValueGroup(panel, project, null,
                    selectedReferenceClass(project), cardLabels));
            var edit = new JButton("Edit selected group…");
            list.selectionChanged(group -> edit.setEnabled(group != null));
            edit.addActionListener(event -> {
                var changed = editReferenceValueGroup(panel, project, list.selected(),
                        selectedReferenceClass(project), cardLabels);
                if (changed != null) list.replaceSelected(changed);
            });
            list.show(original == null ? List.of() : original.storedReferenceGroups().groups());
            includeSubclasses.setName("group.includeSubclasses");
            includeSubclasses.setSelected(original != null && original.storedReferenceGroups().includeSubclasses());
            GridBagUtils.wideRow(panel, 4, includeSubclasses);
            GridBagUtils.wideRow(panel, 5, list);
            GridBagUtils.wideRow(panel, 6, edit);
            return list;
        }

        JPanel panel() {
            return panel;
        }

        private void showFields(GeneratedProjectModel project) {
            fields.removeAllItems();
            var member = project.findClass(selected(classes));
            if (member != null) member.effectiveFields(project).stream()
                    .filter(allowedFields)
                    .map(GeneratedFieldModel::name).forEach(fields::addItem);
        }

        private GeneratedClassModel selectedReferenceClass(GeneratedProjectModel project) {
            var member = project.findClass(selected(classes));
            var field = member == null ? null : member.effectiveFields(project).stream()
                    .filter(candidate -> candidate.name().equals(selected(fields))).findFirst().orElse(null);
            return GroupTemplate.referenceValueClass(project, field);
        }

        GroupTemplate template(GeneratedProjectModel project, String id) {
            var member = project.findClass(selected(classes));
            return groups == null ? GroupTemplate.fromStoredTextSets(id, name.getText(), member,
                    selected(fields), unmatched.getText())
                    : GroupTemplate.fromStoredReferences(id, name.getText(), member,
                            new GroupTemplate.StoredReferenceGroups(selected(fields), groups.values(),
                                    includeSubclasses.isSelected()),
                            unmatched.getText());
        }
    }

    static Map<InstanceRef, String> referenceCards(GeneratedProjectModel project, GeneratedClassModel target,
            Collection<? extends Viewable> loadedCards) {
        var labels = new LinkedHashMap<InstanceRef, String>();
        if (target == null) return labels;
        for (var card : loadedCards) {
            if (card.isPart() || card.getIdentifier().isBlank() || card.directClassNames().stream()
                    .noneMatch(type -> project.isSameOrSubclass(type, target.className()))) continue;
            var ref = InstanceRef.of(project, card);
            if (project.findClassById(ref.classId()) != null) {
                labels.putIfAbsent(ref, card.getDisplayName() + " · " + card.typeName() + " (" + ref.id() + ")");
            }
        }
        return labels;
    }

    static String referenceLabel(GeneratedProjectModel project, Map<InstanceRef, String> labels, InstanceRef ref) {
        var label = labels.get(ref);
        if (label != null) return label;
        var type = project.findClassById(ref.classId());
        return type == null ? ref.id() : type.className() + " · " + ref.id();
    }

    private static GroupTemplate.ReferenceValueGroup editReferenceValueGroup(Component parent,
            GeneratedProjectModel project, GroupTemplate.ReferenceValueGroup original,
            GeneratedClassModel target, Map<InstanceRef, String> cardLabels) {
        var editor = new ReferenceValueGroupForm(project, original, target, cardLabels);
        String id = original == null ? DeclarationIds.create() : original.id();
        while (confirm(parent, editor.panel, original == null ? "Add matching group" : "Edit matching group")) {
            var group = editor.value(id);
            if (group != null) return group;
            Dialogs.showMessage(parent, target == null ? "Enter a group name and at least one valid Wikidata item ID."
                            : "Enter a group name and choose at least one matching card.",
                    "Check matching group", JOptionPane.WARNING_MESSAGE);
        }
        return null;
    }

    static final class ReferenceValueGroupForm {
        final JPanel panel = form();
        private final JTextField name;
        private final JTextField qids;
        private final OrderedChoiceList<InstanceRef> cards;

        ReferenceValueGroupForm(GeneratedProjectModel project, GroupTemplate.ReferenceValueGroup original,
                GeneratedClassModel target, Map<InstanceRef, String> labels) {
            name = new JTextField(original == null ? "" : original.name(), 28);
            var c = constraints();
            GridBagUtils.labeledRow(panel, c, 0, "Group name", name);
            var values = original == null ? List.<InstanceRef>of() : original.values();
            if (target == null) {
                cards = null;
                qids = new JTextField(String.join(", ", values.stream().filter(value -> value.classId().isBlank())
                        .map(InstanceRef::id).toList()), 34);
                qids.setToolTipText("Enter Wikidata item IDs separated by commas. A card joins if any saved value matches.");
                GridBagUtils.labeledRow(panel, c, 1, "Matching Wikidata items", qids);
            } else {
                qids = null;
                cards = new OrderedChoiceList<>("Available " + target.className() + " cards", "Matching cards");
                cards.describe(ref -> referenceLabel(project, labels, ref));
                cards.show(values.stream().filter(value -> !value.classId().isBlank()).toList(),
                        labels.keySet().stream().sorted(Comparator.comparing(labels::get, String.CASE_INSENSITIVE_ORDER)).toList());
                GridBagUtils.wideRow(panel, 1, cards);
                if (labels.isEmpty()) GridBagUtils.wideRow(panel, 2,
                        new JLabel("Load instances to choose matching " + target.className() + " cards."));
            }
        }

        GroupTemplate.ReferenceValueGroup value(String id) {
            var values = cards == null ? Arrays.stream(qids.getText().split("[,\\s]+"))
                    .filter(value -> !value.isBlank()).map(value -> new InstanceRef("", value)).toList() : cards.chosen();
            if (name.getText().isBlank() || values.isEmpty()
                    || cards == null && values.stream().anyMatch(value -> !WikidataIds.isQid(value.id()))) return null;
            return new GroupTemplate.ReferenceValueGroup(id, name.getText(), values);
        }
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
