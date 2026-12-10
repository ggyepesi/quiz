package domain.transform.ui;

import domain.DomainField;
import domain.DomainModel;
import domain.transform.app.ConfiguredGroups;
import domain.workbench.ui.SourceChoicePicker;
import process.swing.Dialogs;
import domain.transform.EditableGroup;
import objectview.Viewable;
import objectview.group.ViewableGroup;
import objectview.render.GroupTreeView;

import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.UIManager;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** The local group-editing commands used by both workbenches. */
public final class GroupEditingActions {
    private final Component owner;
    private final TransformController controller;
    private final Supplier<ViewableGroup<?>> selection;
    private final Supplier<DomainField> field;
    private final BooleanSupplier mayEdit;
    private final Consumer<ViewableGroup<?>> changed;
    private final List<JButton> buttons = new ArrayList<>();

    public GroupEditingActions(Component owner, TransformController controller,
            Supplier<ViewableGroup<?>> selection, Supplier<DomainField> field,
            BooleanSupplier mayEdit, Consumer<ViewableGroup<?>> changed) {
        this.owner = owner;
        this.controller = controller;
        this.selection = selection;
        this.field = field;
        this.mayEdit = mayEdit;
        this.changed = changed;
    }

    public void addCreationControls(GroupTreeView tree, String type, ViewableGroup<?> root) {
        add(tree, "Add facet group", () -> addFacetGroup(type, root));
        add(tree, "Add relation closure group…", () -> addRelationClosureGroup(type, root));
        add(tree, "Add type-spec group", () -> addTypeSpecGroup(type, root));
        add(tree, "Add manual group", () -> addManualGroup(root));
    }

    public void addRemoveControl(GroupTreeView tree, String type, ViewableGroup<?> root) {
        add(tree, "Remove", () -> removeSelectedGroup(type, root));
    }

    public void enabled(boolean enabled) {
        buttons.forEach(button -> button.setEnabled(enabled));
    }

    private void add(GroupTreeView tree, String name, Runnable action) {
        buttons.add(tree.addControl(name, () -> {
            if (mayEdit.getAsBoolean()) action.run();
        }));
    }

    /** Member curation is the same command wherever the open project shows a configured group. */
    public static final class MembershipActions {
        private final Component owner;
        private final DomainModel domain;
        private final BooleanSupplier mayEdit;
        private final Runnable changed;
        private final JButton add;
        private final JButton remove;
        private ViewableGroup<?> selected;

        public MembershipActions(Component owner, DomainModel domain,
                BiFunction<String, Runnable, JButton> addControl, BooleanSupplier mayEdit, Runnable changed) {
            this.owner = owner;
            this.domain = domain;
            this.mayEdit = mayEdit;
            this.changed = changed;
            add = addControl.apply("Add member…", () -> choose(true));
            remove = addControl.apply("Remove member…", () -> choose(false));
            selectionChanged(null);
        }

        public void selectionChanged(ViewableGroup<?> group) {
            selected = group;
            var target = ConfiguredGroups.membershipTarget(domain, group);
            add.setEnabled(target != null);
            remove.setEnabled(target != null && !target.directMembers().isEmpty());
        }

        private void choose(boolean adding) {
            if (!mayEdit.getAsBoolean()) return;
            var target = ConfiguredGroups.membershipTarget(domain, selected);
            if (target == null) return;
            var choices = adding ? domain.instancesOf(target.memberClass()).stream()
                    .filter(member -> !target.directMembers().contains(member)).toList() : target.directMembers();
            String action = adding ? "Add member to" : "Remove member from";
            String title = action + " “" + target.group().getDisplayName() + "”";
            if (choices.isEmpty()) {
                Dialogs.showMessage(owner, "There are no eligible loaded instances.", title,
                        JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            var entries = choices.stream().sorted(Comparator.comparing(Viewable::getDisplayName,
                    String.CASE_INSENSITIVE_ORDER)).map(member ->
                            new SourceChoicePicker.Choice<>(member, member.getDisplayName(),
                                    member.getIdentifier(), "")).toList();
            SourceChoicePicker.choose(owner, title, "Search", entries, "", null, null, member -> {
                if (!mayEdit.getAsBoolean()) return;
                try {
                    ConfiguredGroups.editMembership(domain, target.group(), member, adding);
                    changed.run();
                    selectionChanged(selected);
                } catch (IOException | IllegalArgumentException failure) {
                    Dialogs.showMessage(owner, failure.getMessage(), title, JOptionPane.ERROR_MESSAGE);
                }
            });
        }
    }

    private EditableGroup editableSelection(ViewableGroup<?> root) {
        if (selection.get() instanceof EditableGroup editable) return editable;
        if (root instanceof EditableGroup editable) return editable;
        process.swing.Dialogs.showMessage(owner, "Select an editable group or the class root.",
                "Group editing", JOptionPane.INFORMATION_MESSAGE);
        return null;
    }

    private void addFacetGroup(String type, ViewableGroup<?> root) {
        var parent = editableSelection(root);
        if (parent == null) return;
        DomainField field = this.field.get();
        if (field == null) {
            JOptionPane.showMessageDialog(owner, "Select a field first.");
            return;
        }
        // Grouping by VALUE produces no group at all for a member whose field is
        // empty, so the records an EXPECTED field reports as missing stay invisible.
        // Present/missing is how that count becomes a set you can select (#96).
        Object[] choices = facetGroupingChoices(
                controller.isRecursiveReference(field));
        int choice = JOptionPane.showOptionDialog(owner,
                "How should '" + field.path() + "' group its members?",
                "Facet group", JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, choices, choices[0]);
        if (choice < 0) return;
        if (choice == 2) {
            addNearestAncestorGroup(type, parent, field);
            return;
        }
        domain.transform.FacetGroup.Bucketing bucketing = choice == 1
                ? domain.transform.FacetGroup.Bucketing.PRESENCE
                : domain.transform.FacetGroup.Bucketing.VALUE;
        String suggested = (bucketing
                == domain.transform.FacetGroup.Bucketing.PRESENCE ? "Has " : "By ")
                + field.path();
        String name = JOptionPane.showInputDialog(owner,
                "Name the new facet group:", suggested);
        if (name == null || name.isBlank()) return;
        changed.accept(controller.addFacetGroup(type, parent, name.trim(),
                field, bucketing));
    }

    static Object[] facetGroupingChoices() {
        return new Object[] {"One group per value", "Present / missing"};
    }

    static Object[] facetGroupingChoices(boolean recursiveReference) {
        return recursiveReference
                ? new Object[] {"One group per value", "Present / missing",
                        "Nearest selected ancestor"}
                : facetGroupingChoices();
    }

    private void addNearestAncestorGroup(
            String type, EditableGroup parent, DomainField field) {
        AncestorAnchorChooser chooser = new AncestorAnchorChooser(
                controller.ancestorCandidates(parent, field));
        int ok = JOptionPane.showConfirmDialog(owner, chooser,
                "Choose ancestor groups through " + field.displayPath(),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (ok != JOptionPane.OK_OPTION) return;
        List<Viewable> anchors = chooser.selectedAnchors();
        if (anchors.isEmpty()) {
            JOptionPane.showMessageDialog(owner,
                    "Add at least one ancestor group.");
            return;
        }
        String name = JOptionPane.showInputDialog(owner,
                "Name the new ancestor group:", "By nearest ancestor");
        if (name == null || name.isBlank()) return;
        changed.accept(controller.addNearestAncestorGroup(type, parent, name.trim(), field, anchors));
    }

    private void addManualGroup(ViewableGroup<?> root) {
        var parent = editableSelection(root);
        if (parent == null) return;
        String name = JOptionPane.showInputDialog(owner,
                "Name the new manual group:", "New group");
        if (name == null || name.isBlank()) return;
        changed.accept(controller.addManualGroup(parent, name.trim()));
    }

    private void addRelationClosureGroup(String type, ViewableGroup<?> root) {
        domain.transform.EditableGroup parent = editableSelection(root);
        if (parent == null || type == null) return;
        List<TransformController.RelationClosureOption> options =
                controller.relationClosureOptions(type);
        if (options.isEmpty()) {
            JOptionPane.showMessageDialog(owner,
                    "No loaded relation class connects " + type
                            + " to a loaded population selection.",
                    "Relation closure group", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        TransformController.RelationClosureOption option =
                (TransformController.RelationClosureOption) JOptionPane.showInputDialog(
                        owner, "Relation and population boundary:",
                        "Relation closure group", JOptionPane.PLAIN_MESSAGE,
                        null, options.toArray(), options.getFirst());
        if (option == null) return;
        List<Viewable> candidates = controller.relationClosureSeeds(option);
        if (candidates.isEmpty()) {
            JOptionPane.showMessageDialog(owner,
                    "No seed entities occur in " + option.bridgeType() + "."
                            + option.entityField() + ".",
                    "Relation closure group", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        List<Viewable> seeds = chooseRelationClosureSeeds(option, candidates);
        if (seeds.isEmpty()) return;
        String suggested = seeds.size() == 1
                ? seeds.getFirst().getDisplayName() : "Relation closure";
        String name = JOptionPane.showInputDialog(owner,
                "Group name:", suggested);
        if (name == null || name.isBlank()) return;
        domain.transform.RelationClosureGroup created = controller.addRelationClosureGroup(
                type, parent, name.trim(), option, seeds);
        if (created != null) {
            changed.accept(created);
            if (!created.problem().isBlank()) {
                JOptionPane.showMessageDialog(owner, created.problem(),
                        "Relation closure group", JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    private List<Viewable> chooseRelationClosureSeeds(
            TransformController.RelationClosureOption option,
            List<Viewable> candidates) {
        java.util.concurrent.atomic.AtomicReference<List<Viewable>> selected =
                new java.util.concurrent.atomic.AtomicReference<>(List.of());
        var bridge = controller.fieldSchema(option.bridgeType());
        var field = bridge == null ? null : bridge.field(option.entityField());
        String type = field == null ? null : field.targetType();
        boolean declared = type != null && controller.fieldSchema(type) != null
                && candidates.stream().allMatch(value -> controller.isInstanceOf(value, type));
        var view = objectview.view.SearchableView.builder(candidates)
                .sample(declared ? controller.configSample(type) : candidates.getFirst())
                .fieldTypes(declared ? controller.fieldTypes(type) : null)
                .subtypeConfigs(declared ? controller.subtypeConfigs(type) : List.of())
                .fieldSchemas(value -> controller.renderedFieldSchema(
                        value, value.typeName()))
                .typeSchemas(controller::fieldSchema)
                .selectionSetListener(values -> selected.set(values.stream()
                        .filter(Viewable.class::isInstance)
                        .map(Viewable.class::cast).toList()))
                .collapsible(true)
                .build();
        // SearchableView divides this height between the search/hit navigator and the
        // cards. Give both a useful initial workspace; the owning dialog remains freely
        // resizable for larger result sets.
        view.setPreferredSize(new Dimension(860, 620));
        JPanel panel = new JPanel(new BorderLayout(4, 4));
        panel.add(new JLabel("Select the starting " + option.entityField()
                + " instance or instances:"), BorderLayout.NORTH);
        panel.add(view, BorderLayout.CENTER);
        int answer;
        try {
            answer = process.swing.Dialogs.confirmResizable(owner, panel,
                    "Select relation-closure seed", relationClosureSeedDialogSize(),
                    relationClosureSeedDialogMinimumSize());
        } finally {
            view.dispose();
        }
        if (answer != JOptionPane.OK_OPTION) return List.of();
        if (selected.get().isEmpty()) {
            JOptionPane.showMessageDialog(owner,
                    "Select at least one starting instance.");
            return List.of();
        }
        return selected.get();
    }

    static Dimension relationClosureSeedDialogSize() {
        return new Dimension(920, 760);
    }

    static Dimension relationClosureSeedDialogMinimumSize() {
        return new Dimension(720, 560);
    }

    private void addTypeSpecGroup(String type, ViewableGroup<?> root) {
        domain.transform.EditableGroup parent = editableSelection(root);
        if (parent == null || type == null) return;

        JTextField name = new JTextField("Typed " + type, 22);
        // A group is authored inside one class root, exactly like USStates is bound to
        // USState. Show that class explicitly; choosing another would make the field rows
        // below belong to a different schema.
        JComboBox<String> instanceClass = new JComboBox<>(new String[]{type});
        instanceClass.setSelectedItem(type);
        // Base schema, not the selected group's refined projection: this dialog lists
        // the reference fields to CONSTRAIN, so it must see the plain class, not a
        // TypeSpecDomainView rewrite that may be active for the same type.
        java.util.List<DomainField> references = controller.domain().fields(type).stream()
                .filter(DomainField::reference).toList();
        javax.swing.table.DefaultTableModel model = new javax.swing.table.DefaultTableModel(
                new Object[]{"Instance / reference field", "Allowed class(es)"}, 0) {
            @Override public boolean isCellEditable(int row, int column) { return column == 1; }
        };
        references.forEach(field -> model.addRow(new Object[]{field.field(), ""}));
        JTable rules = new JTable(model);
        rules.setFillsViewportHeight(true);
        rules.getColumnModel().getColumn(0).setPreferredWidth(220);
        rules.getColumnModel().getColumn(1).setPreferredWidth(260);
        JComboBox<String> classPicker = new JComboBox<>(
                controller.admissionClasses().toArray(String[]::new));
        // One class can be picked directly; unions remain expressible as
        // "Film | MusicalWork" in the same editor. The choices come from the domain's
        // explicit modeled/stamped classes, never from sampling the field's values.
        classPicker.setEditable(true);
        classPicker.setSelectedItem("");
        rules.getColumnModel().getColumn(1).setCellEditor(
                new DefaultCellEditor(classPicker));
        rules.getColumnModel().getColumn(1).setCellRenderer(
                new javax.swing.table.DefaultTableCellRenderer() {
                    @Override public Component getTableCellRendererComponent(
                            JTable table, Object value, boolean selected, boolean focus,
                            int row, int column) {
                        super.getTableCellRendererComponent(
                                table, value, selected, focus, row, column);
                        if (value == null || value.toString().isBlank()) {
                            setText("Choose class(es)…");
                            if (!selected) setForeground(UIManager.getColor("Label.disabledForeground"));
                        }
                        return this;
                    }
                });

        JPanel form = new JPanel(new BorderLayout(6, 6));
        JPanel heading = new JPanel(new GridLayout(0, 2, 6, 6));
        heading.add(new JLabel("Group name:"));
        heading.add(name);
        heading.add(new JLabel("Instance class:"));
        heading.add(instanceClass);
        form.add(heading, BorderLayout.NORTH);
        form.add(new JScrollPane(rules), BorderLayout.CENTER);
        JLabel help = new JLabel("Enter one or more modeled classes separated by |. "
                + "All filled rows must match; alternatives within a row use OR, and every "
                + "value of a multi-valued field must match. Available: "
                + String.join(", ", controller.admissionClasses()));
        JButton preview = new JButton("Preview count");
        JLabel previewResult = new JLabel(" ");
        preview.addActionListener(event -> {
            stopTableEditing(rules);
            domain.transform.TypeSpec candidate = typeSpecFrom(
                    (String) instanceClass.getSelectedItem(), model);
            previewResult.setText(admittedCount(candidate, parent) + " of "
                    + parent.getMembers().size() + " parent instances will be admitted");
        });
        JPanel footer = new JPanel(new BorderLayout(6, 4));
        footer.add(help, BorderLayout.NORTH);
        JPanel previewRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        previewRow.add(preview);
        previewRow.add(previewResult);
        footer.add(previewRow, BorderLayout.SOUTH);
        form.add(footer, BorderLayout.SOUTH);
        form.setPreferredSize(new Dimension(700, Math.min(430, 150 + references.size() * 24)));

        int answer = JOptionPane.showConfirmDialog(owner, form, "Add type-spec group",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (answer != JOptionPane.OK_OPTION || name.getText().isBlank()
                || instanceClass.getSelectedItem() == null) return;

        stopTableEditing(rules);
        domain.transform.TypeSpec spec = typeSpecFrom(
                (String) instanceClass.getSelectedItem(), model);
        // A rule that admits nothing is offered, not refused: it may be right ahead of the
        // data (kinds not stamped yet, referents not loaded), and the group fills itself in
        // when the scope is re-derived. Only the author can tell that from a typo, so show
        // the count and let them decide.
        if (admittedCount(spec, parent) == 0 && JOptionPane.showConfirmDialog(owner,
                "This type specification admits 0 of " + parent.getMembers().size()
                        + " instances in " + parent.name() + ".\nCreate the group anyway?"
                        + "\n\nThe rule is kept and re-applied whenever the data changes.",
                "Nothing admitted yet", JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
            return;
        }
        // No second opinion on what a valid class is: the controller validates the spec
        // and its message is shown below. A stricter copy here would reject rules the
        // rule engine accepts.
        try {
            domain.transform.TypeSpecGroup created = controller.addTypeSpecGroup(
                    parent, name.getText().trim(), spec);
            changed.accept(created);
        } catch (IllegalArgumentException error) {
            JOptionPane.showMessageDialog(owner, error.getMessage(),
                    "Cannot create group", JOptionPane.ERROR_MESSAGE);
        }
    }

    /** The preview count: how many of the parent's members the rule admits right now. */
    private long admittedCount(
            domain.transform.TypeSpec spec, domain.transform.EditableGroup parent) {
        return parent.getMembers().stream()
                .filter(member -> spec.matches(member, controller.domain())).count();
    }

    private static void stopTableEditing(JTable table) {
        if (table != null && table.isEditing() && table.getCellEditor() != null) {
            table.getCellEditor().stopCellEditing();
        }
    }

    private static domain.transform.TypeSpec typeSpecFrom(
            String instanceClass, javax.swing.table.TableModel model) {
        java.util.Map<String, java.util.Set<String>> fieldTypes = new java.util.LinkedHashMap<>();
        for (int row = 0; row < model.getRowCount(); row++) {
            java.util.Set<String> accepted = parseTypeNames(model.getValueAt(row, 1));
            if (!accepted.isEmpty()) fieldTypes.put(
                    String.valueOf(model.getValueAt(row, 0)), accepted);
        }
        return new domain.transform.TypeSpec(instanceClass, fieldTypes);
    }

    private static java.util.Set<String> parseTypeNames(Object value) {
        java.util.LinkedHashSet<String> result = new java.util.LinkedHashSet<>();
        if (value != null) for (String part : String.valueOf(value).split("[|,]")) {
            if (!part.isBlank()) result.add(part.trim());
        }
        return result;
    }

    private void removeSelectedGroup(
            String type, objectview.group.ViewableGroup<?> root) {
        if (selection.get() instanceof domain.transform.ConfiguredGroup) {
            JOptionPane.showMessageDialog(owner, "\"" + selection.get().getDisplayName()
                    + "\" comes from the model's group class. Change or remove it in"
                    + " the project configuration.");
            return;
        }
        domain.transform.EditableGroup selected = editableSelection(root);
        if (selected == null || selected == root) {
            JOptionPane.showMessageDialog(owner, "The root group cannot be removed.");
            return;
        }
        int answer = JOptionPane.showConfirmDialog(owner,
                "Remove group \"" + selected.getDisplayName()
                        + "\" and all its nested groups?\n\n"
                        + "The instances themselves will not be deleted.",
                "Remove group", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE);
        var parent = selected.getParent();
        if (answer == JOptionPane.OK_OPTION && controller.removeGroup(type, selected)) {
            changed.accept(parent);
        }
    }

}
