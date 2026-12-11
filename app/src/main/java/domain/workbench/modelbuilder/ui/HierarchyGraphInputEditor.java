package domain.workbench.modelbuilder.ui;

import domain.config.ClassConfigurationProjection;
import domain.config.FieldConfigurationProjection;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.HierarchyGraphInputs;
import domain.config.ImportedGraphInputs;
import domain.config.RuleDirection;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration.MatchExpansion;
import domain.workbench.ui.OrderedChoiceList;
import process.swing.Dialogs;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.text.ParseException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/** The local boundaries for a hierarchy read from declared field sources. */
final class HierarchyGraphInputEditor extends JPanel {
    private enum LimitKind {
        FIELD("Field value"), ITEMS("Specific nodes");

        private final String label;
        LimitKind(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    private record FieldChoice(GeneratedClassModel declaringClass, GeneratedFieldModel field,
            String candidateName) {
        @Override public String toString() { return candidateName + " → " + field.name(); }
    }

    private final ImportedGraphInputs input;
    private final HierarchyGraphInputs scope;
    private final JComboBox<GeneratedClassModel> parentClass = new JComboBox<>();
    private final OrderedChoiceList<String> parentFields = new OrderedChoiceList<>(false);
    private final OrderedChoiceList<String> entries = new OrderedChoiceList<>(true);
    private final JCheckBox populateAncestors = new JCheckBox("Load selected ancestors as instances of this class");
    private final JTextField limits = new JTextField();
    private final JComboBox<LimitKind> kind = new JComboBox<>(LimitKind.values());
    private final JComboBox<FieldChoice> fields = new JComboBox<>();
    private final JSpinner depth;
    private final JCheckBox unlimited = new JCheckBox("Unlimited");

    HierarchyGraphInputEditor(GeneratedProjectModel project, ImportedGraphInputs input) {
        this(project, project.resolveClass(input.startClassId(), input.start().qidSourceClass()),
                input.hierarchy(), input);
    }

    HierarchyGraphInputEditor(GeneratedProjectModel project, GeneratedClassModel candidate,
            HierarchyGraphInputs scope) {
        this(project, candidate, scope, null);
    }

    private HierarchyGraphInputEditor(GeneratedProjectModel project, GeneratedClassModel candidate,
            HierarchyGraphInputs scope, ImportedGraphInputs input) {
        this.input = input;
        this.scope = scope;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        var parent = scope == null ? null : project.findClassById(scope.parentClassId());
        if (input == null) {
            addPopulationRelationships(project, candidate, parent);
        } else {
            addImportedRelationships(project, candidate, parent);
        }

        for (var field : candidate.effectiveFields(project)) {
            if (!HierarchyGraphInputs.isRelationshipField(field)) continue;
            var owner = project.declaringClass(field);
            var choice = new FieldChoice(owner == null ? candidate : owner, field, candidate.className());
            fields.addItem(choice);
            if (scope != null && field.name().equals(scope.limitField())) fields.setSelectedItem(choice);
        }
        kind.setName("hierarchy.limitKind");
        kind.setSelectedItem(scope == null || scope.limitField().isEmpty() ? LimitKind.ITEMS : LimitKind.FIELD);
        fields.setName("hierarchy.limitField");
        var description = WikidataIdLines.text();
        var ancestorLimits = new JLabel("Leave the list empty to use the ancestor QIDs as the limits.");
        Runnable showField = () -> {
            boolean byField = kind.getSelectedItem() == LimitKind.FIELD;
            var selected = (FieldChoice) fields.getSelectedItem();
            fields.setVisible(byField);
            description.setVisible(byField && selected != null);
            ancestorLimits.setVisible(!byField && input == null);
            if (byField && selected != null) {
                String source = selected.declaringClass().className();
                description.setPlainText((source.equals(candidate.className()) ? "" : "Inherited from " + source + " · ")
                        + "Wikidata " + property(selected.field()));
            }
        };
        kind.addActionListener(event -> showField.run());
        fields.addActionListener(event -> showField.run());
        showField.run();
        limits.setText(scope == null ? "" : qids(scope.limits()));
        var limitList = WikidataIdLines.qidList(limits);
        limitList.setName("hierarchy.limitNodes");
        add(section("Limit nodes", row(new JLabel("Identify by"), kind), fields, description, ancestorLimits, limitList));

        int initialDepth = scope == null ? 0 : scope.depth();
        depth = new JSpinner(new SpinnerNumberModel(Math.max(0, initialDepth), 0, Integer.MAX_VALUE, 1));
        depth.setName("hierarchy.depth");
        unlimited.setName("hierarchy.unlimited");
        unlimited.setSelected(initialDepth == MatchExpansion.UNLIMITED);
        depth.setEnabled(!unlimited.isSelected());
        var summary = new JLabel();
        Runnable describeDepth = () -> {
            int steps = (Integer) depth.getValue();
            summary.setText(unlimited.isSelected() ? "Keep candidates at or below a limit node."
                    : steps == 0 ? "Keep candidates at a limit node."
                    : "Keep candidates at a limit node or within " + steps
                            + (steps == 1 ? " link" : " links") + " below one.");
        };
        depth.addChangeListener(event -> describeDepth.run());
        unlimited.addItemListener(event -> {
            depth.setEnabled(!unlimited.isSelected());
            describeDepth.run();
        });
        describeDepth.run();
        add(section("Depth beyond each limit node", row(depth, unlimited), summary));
    }

    private void addImportedRelationships(GeneratedProjectModel project, GeneratedClassModel candidate,
            GeneratedClassModel parent) {
        var relation = parent.effectiveFields(project).stream()
                .filter(field -> field.name().equals(scope.parentField())).findFirst().orElseThrow();

        String parentPath = (parent.isImported() ? parent.importedFrom() + " → " : "")
                + parent.className() + " → " + relation.name();
        String relationship = relation.mapping().direction() == RuleDirection.ROOT_TO_ITEM
                ? "Follow Wikidata " + property(relation) + " to reach each parent."
                : "Find parents whose Wikidata " + property(relation) + " points to the node.";
        add(section("Hierarchy relationship", linked(relationship),
                new JLabel(parentPath), button("Open field configuration",
                        () -> inspectField(project, relation, parentPath))));
        var membership = candidate.membership();
        String population = membership == null || membership.qids().isEmpty() ? ""
                : " · " + membership.relationPid() + " → " + String.join(", ", membership.qids())
                        + (membership.includeDescendants() ? " including indirect matches" : "");
        add(section("Candidate population", linked(candidate.className() + " population rule" + population),
                linked("Ancestor QIDs from the population: " + String.join(", ", candidate.populationAncestorQids())),
                button("Open population rule", () -> inspectPopulation(project, candidate))));
    }

    private void addPopulationRelationships(GeneratedProjectModel project,
            GeneratedClassModel candidate, GeneratedClassModel parent) {
        parentClass.setName("hierarchy.parentClass");
        parentClass.addItem(null);
        project.declaredClasses().stream().filter(clazz -> !relationshipFields(project, clazz).isEmpty())
                .forEach(parentClass::addItem);
        parentClass.setSelectedItem(parent);
        parentClass.addActionListener(event -> {
            var selected = (GeneratedClassModel) parentClass.getSelectedItem();
            showParentFields(project, selected, List.of());
        });
        parentFields.setName("hierarchy.parentFields");
        showParentFields(project, parent, scope == null ? List.of() : scope.parentFields());
        populateAncestors.setName("hierarchy.populateAncestors");
        populateAncestors.setSelected(scope != null && scope.populateAncestors());
        add(section("Hierarchy relationships", row(new JLabel("Fields of class"), parentClass),
                parentFields, populateAncestors));

        entries.setName("hierarchy.entryFields");
        entries.describe(name -> relationshipLabel(project, candidate, name));
        entries.show(scope == null ? List.of() : scope.entryFields(), relationshipFields(project, candidate));
        add(section("Entry fields in fallback order",
                new JLabel("Leave empty when candidates are themselves nodes of the hierarchy."), entries));
    }

    private void showParentFields(GeneratedProjectModel project, GeneratedClassModel parent, List<String> selected) {
        parentFields.describe(name -> relationshipLabel(project, parent, name));
        parentFields.show(selected, relationshipFields(project, parent));
    }

    private static List<String> relationshipFields(GeneratedProjectModel project, GeneratedClassModel owner) {
        return owner == null ? List.of() : owner.effectiveFields(project).stream()
                .filter(HierarchyGraphInputs::isRelationshipField).map(GeneratedFieldModel::name).toList();
    }

    private static String relationshipLabel(GeneratedProjectModel project, GeneratedClassModel owner, String name) {
        return owner == null ? name : owner.effectiveFields(project).stream()
                .filter(field -> name.equals(field.name())).findFirst()
                .map(field -> name + " · " + property(field)).orElse(name);
    }

    void onRelationshipChange(Runnable change) {
        parentFields.onChange(change);
        entries.onChange(change);
    }

    JComponent inScrollPane() {
        var scroll = new JScrollPane(this);
        scroll.setBorder(null);
        scroll.setPreferredSize(new Dimension(560, Math.min(570, getPreferredSize().height + 14)));
        return scroll;
    }

    ImportedGraphInputs readInputs() {
        return input.withHierarchy(readScope());
    }

    HierarchyGraphInputs readScope() {
        if (!unlimited.isSelected()) {
            try {
                depth.commitEdit();
            } catch (ParseException error) {
                throw new IllegalArgumentException("Enter a non-negative depth or choose Unlimited.", error);
            }
        }
        var choice = (FieldChoice) fields.getSelectedItem();
        boolean byField = kind.getSelectedItem() == LimitKind.FIELD;
        if (byField && choice == null) throw new IllegalArgumentException("Choose a field for the limit values.");
        var parent = (GeneratedClassModel) parentClass.getSelectedItem();
        String ownerId = input != null ? scope.parentClassId() : parent == null ? "" : parent.declarationId();
        var relationships = input != null ? scope.parentFields() : parentFields.chosen();
        if (ownerId.isEmpty() || relationships.isEmpty()) {
            throw new IllegalArgumentException("Choose a class and at least one hierarchy relationship.");
        }
        return new HierarchyGraphInputs(ownerId, relationships.getFirst(),
                byField ? choice.field().name() : "", items(limits),
                unlimited.isSelected() ? MatchExpansion.UNLIMITED : (Integer) depth.getValue(),
                relationships.stream().skip(1).toList(), input == null ? entries.chosen() : scope.entryFields(),
                input == null && populateAncestors.isSelected());
    }

    private void inspectField(GeneratedProjectModel project, GeneratedFieldModel field, String title) {
        var panel = new FieldSourcePanel();
        Runnable restore = panel.inspectSavedField(project, field, () -> {});
        try {
            panel.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY);
            inspect(title, panel);
        } finally {
            restore.run();
        }
    }

    private void inspectPopulation(GeneratedProjectModel project, GeneratedClassModel candidate) {
        var panel = new ClassSourcePanel();
        panel.setProjectModel(project);
        panel.edit(candidate);
        panel.configurationEditor().tree().selectDetail(ClassConfigurationProjection.PRODUCTION);
        EditableComponents.setEditable(panel, false);
        inspect(candidate.className() + " population", panel);
    }

    private void inspect(String title, JPanel content) {
        var panel = new JPanel(new BorderLayout());
        panel.add(content);
        panel.setPreferredSize(new Dimension(740, 490));
        Dialogs.showRaisedMessage(this, panel, title, JOptionPane.PLAIN_MESSAGE);
    }

    private static String property(GeneratedFieldModel field) {
        var mapping = field.mapping();
        return mapping.propertyLabel().isBlank() ? mapping.propertyPid()
                : mapping.propertyLabel() + " (" + mapping.propertyPid() + ")";
    }

    private static JComponent linked(String text) {
        var view = WikidataIdLines.text();
        view.setPlainText(text);
        return view;
    }

    private static JPanel section(String title, JComponent... components) {
        var panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createTitledBorder(title));
        for (var component : components) {
            component.setAlignmentX(LEFT_ALIGNMENT);
            panel.add(component);
        }
        return panel;
    }

    private static JPanel row(JComponent... components) {
        var row = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        for (var component : components) row.add(component);
        return row;
    }

    private static JPanel button(String caption, Runnable action) {
        var button = new JButton(caption);
        button.addActionListener(event -> action.run());
        return row(button);
    }

    private static String qids(List<EntityRef> values) {
        return values.stream().map(EntityRef::id).collect(Collectors.joining(", "));
    }

    private static List<EntityRef> items(JTextField text) {
        return Arrays.stream(text.getText().split("[,\\s]+")).filter(value -> !value.isBlank())
                .map(EntityRef::wikidata).toList();
    }
}
