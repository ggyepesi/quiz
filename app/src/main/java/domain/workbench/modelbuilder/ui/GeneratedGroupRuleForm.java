package domain.workbench.modelbuilder.ui;

import domain.config.EntityBound;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedGroupRule;
import domain.config.GeneratedProjectModel;
import objectview.utils.swing.GridBagUtils;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Edits the one generated group selected in the class editor's list. Every edit writes the
 * rule back to that list at once; the class editor applies the list with its other settings.
 */
final class GeneratedGroupRuleForm extends JPanel {
    /** How a group's members are chosen; also what the list's Add command creates. */
    enum Members {
        ALL("All members of a class"),
        STATEMENT("Members with a Wikidata statement"),
        SELECTED("Selected members");
        private final String label;
        Members(String label) { this.label = label; }
        @Override public String toString() { return label; }

        static Members of(EntityBound matching) {
            if (matching == null) return ALL;
            return matching.kind() == EntityBound.Kind.RELATION ? STATEMENT : SELECTED;
        }
    }

    private final JTextField name = new JTextField(24);
    private final JTextField existingQid = new JTextField(16);
    private final JComboBox<String> memberClass = new JComboBox<>();
    private final JComboBox<Members> members = new JComboBox<>(Members.values());
    private final JTextField property = new JTextField(10);
    private final JTextField values = new JTextField(24);
    private final JCheckBox descendants = new JCheckBox("Include subclasses of the matching values");
    private final Supplier<GeneratedProjectModel> project;
    /** A rule whose statement or selection is not filled in yet stores no matching kind;
     *  the choice made for it is kept here for as long as the editor is open. */
    private final Map<String, Members> unfinished = new HashMap<>();
    private Consumer<GeneratedGroupRule> changed = ignored -> { };
    private GeneratedGroupRule shown;
    private boolean updating;

    GeneratedGroupRuleForm(Supplier<GeneratedProjectModel> project) {
        super(new GridBagLayout());
        this.project = project;
        setBorder(BorderFactory.createTitledBorder("Selected generated group"));
        name.setName("generatedGroup.name");
        existingQid.setName("generatedGroup.existingQid");
        existingQid.setToolTipText("Optional: a Wikidata item already loaded as this group. "
                + "Build fills its members instead of creating a new group.");
        memberClass.setName("generatedGroup.memberClass");
        members.setName("generatedGroup.members");
        property.setName("generatedGroup.property");
        values.setName("generatedGroup.values");
        descendants.setName("generatedGroup.descendants");
        var c = new GridBagConstraints();
        c.insets = new Insets(2, 4, 2, 4);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        GridBagUtils.labeledRow(this, c, 0, "Group name:", name);
        GridBagUtils.labeledRow(this, c, 1, "Reuse group item:", existingQid);
        GridBagUtils.labeledRow(this, c, 2, "Member class:", memberClass);
        GridBagUtils.labeledRow(this, c, 3, "Members:", members);
        GridBagUtils.labeledRow(this, c, 4, "Property:", property);
        GridBagUtils.labeledRow(this, c, 5, "Items:", values);
        GridBagUtils.labeledRow(this, c, 6, "", descendants);
        for (var text : List.of(name, existingQid, property, values)) {
            text.getDocument().addDocumentListener(new DocumentListener() {
                @Override public void insertUpdate(DocumentEvent e) { write(); }
                @Override public void removeUpdate(DocumentEvent e) { write(); }
                @Override public void changedUpdate(DocumentEvent e) { write(); }
            });
        }
        memberClass.addActionListener(event -> write());
        members.addActionListener(event -> {
            if (shown != null && !updating) unfinished.put(shown.id(), (Members) members.getSelectedItem());
            showModeRows();
            write();
        });
        descendants.addItemListener(event -> write());
        show(null);
    }

    void onChange(Consumer<GeneratedGroupRule> listener) {
        changed = listener == null ? ignored -> { } : listener;
    }

    /** A new rule of the chosen kind; it is incomplete until its name and members are filled in. */
    GeneratedGroupRule create(Members kind) {
        var rule = new GeneratedGroupRule("", "", new GeneratedGroupRule.MemberPopulation("",
                kind == Members.ALL ? null : EntityBound.unbounded()));
        unfinished.put(rule.id(), kind);
        return rule;
    }

    void show(GeneratedGroupRule rule) {
        updating = true;
        try {
            shown = rule;
            memberClass.removeAllItems();
            memberClass.addItem(null);
            var model = project.get();
            if (model != null) {
                model.classes().stream().map(GeneratedClassModel::className).forEach(memberClass::addItem);
            }
            var population = rule == null ? null : rule.population();
            var match = population == null ? null : population.matching();
            name.setText(rule == null ? "" : rule.name());
            existingQid.setText(rule == null ? "" : rule.existingQid());
            memberClass.setSelectedItem(population == null || population.className().isBlank()
                    ? null : population.className());
            Members mode = match != null && match.kind() == EntityBound.Kind.UNBOUNDED && rule != null
                    ? unfinished.getOrDefault(rule.id(), Members.SELECTED) : Members.of(match);
            members.setSelectedItem(mode);
            property.setText(match == null ? "" : match.relationPid());
            values.setText(match == null ? "" : String.join(", ", match.qids()));
            descendants.setSelected(match != null && match.includeDescendants());
            showModeRows();
        } finally {
            updating = false;
        }
        setVisible(rule != null);
    }

    void setEditable(boolean editable) {
        for (var component : List.of(name, existingQid, memberClass, members, property, values, descendants)) {
            component.setEnabled(editable);
        }
    }

    private void showModeRows() {
        var mode = (Members) members.getSelectedItem();
        property.setEnabled(mode == Members.STATEMENT);
        descendants.setEnabled(mode == Members.STATEMENT);
        values.setEnabled(mode != Members.ALL);
    }

    private void write() {
        if (updating || shown == null) return;
        var ids = Arrays.stream(values.getText().strip().split("[,\\s]+"))
                .filter(value -> !value.isBlank()).distinct().toList();
        String pid = property.getText().strip();
        EntityBound matching = switch ((Members) members.getSelectedItem()) {
            case ALL -> null;
            case STATEMENT -> wikidata.WikidataIds.isPid(pid)
                    ? EntityBound.relation(pid, ids, descendants.isSelected()) : EntityBound.unbounded();
            case SELECTED -> EntityBound.explicit(ids);
        };
        String chosen = (String) memberClass.getSelectedItem();
        shown = new GeneratedGroupRule(shown.id(), name.getText(), existingQid.getText(),
                new GeneratedGroupRule.MemberPopulation(chosen == null ? "" : chosen, matching));
        changed.accept(shown);
    }
}
