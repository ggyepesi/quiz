package domain.workbench.modelbuilder.ui;

import domain.config.EntityBound;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedGroupRule;
import domain.config.GeneratedProjectModel;
import objectview.utils.swing.GridBagUtils;
import wikidata.WikidataIds;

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

    private record MemberDraft(Members mode, String property, String items, boolean descendants) {
        static MemberDraft from(EntityBound matching) {
            return new MemberDraft(Members.of(matching), matching == null ? "" : matching.relationPid(),
                    matching == null ? "" : String.join(", ", matching.qids()),
                    matching != null && matching.includeDescendants());
        }

        private List<String> ids() {
            return Arrays.stream(items.strip().split("[,\\s]+"))
                    .filter(value -> !value.isBlank()).distinct().toList();
        }

        String problem() {
            if (mode == Members.ALL) return "";
            if (mode == Members.STATEMENT && !WikidataIds.isPid(property.strip())) {
                return "Enter a valid Wikidata property ID, such as P31.";
            }
            var ids = ids();
            if (ids.isEmpty()) return "Enter at least one Wikidata item ID, such as Q42.";
            var invalid = ids.stream().filter(id -> !WikidataIds.isQid(id)).toList();
            return invalid.isEmpty() ? "" : "Invalid Wikidata item IDs: " + String.join(", ", invalid);
        }

        EntityBound matching() {
            if (!problem().isEmpty()) return EntityBound.unbounded();
            return switch (mode) {
                case ALL -> null;
                case STATEMENT -> EntityBound.relation(property.strip(), ids(), descendants);
                case SELECTED -> EntityBound.explicit(ids());
            };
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
    private final Map<String, MemberDraft> drafts = new HashMap<>();
    private Consumer<GeneratedGroupRule> changed = ignored -> { };
    private GeneratedGroupRule shown;
    private boolean updating;
    private boolean editable = true;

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
        drafts.put(rule.id(), new MemberDraft(kind, "", "", false));
        return rule;
    }

    void resetDrafts() { drafts.clear(); }

    void validateDrafts(List<GeneratedGroupRule> rules) {
        for (var rule : rules) {
            var draft = drafts.get(rule.id());
            if (draft == null) continue;
            String problem = draft.problem();
            if (!problem.isEmpty()) {
                throw new IllegalArgumentException((rule.name().isBlank() ? "Generated group" : rule.name())
                        + " — " + problem);
            }
        }
    }

    void show(GeneratedGroupRule rule) {
        updating = true;
        try {
            shown = rule;
            memberClass.removeAllItems();
            memberClass.addItem(null);
            var model = project.get();
            if (model != null) {
                model.declaredClasses().stream().map(GeneratedClassModel::className).forEach(memberClass::addItem);
            }
            var population = rule == null ? null : rule.population();
            var match = population == null ? null : population.matching();
            name.setText(rule == null ? "" : rule.name());
            existingQid.setText(rule == null ? "" : rule.existingQid());
            memberClass.setSelectedItem(population == null || population.className().isBlank()
                    ? null : population.className());
            var draft = rule == null ? MemberDraft.from(null)
                    : drafts.getOrDefault(rule.id(), MemberDraft.from(match));
            members.setSelectedItem(draft.mode());
            property.setText(draft.property());
            values.setText(draft.items());
            descendants.setSelected(draft.descendants());
            showModeRows();
        } finally {
            updating = false;
        }
        setVisible(rule != null);
    }

    void setEditable(boolean editable) {
        this.editable = editable;
        for (var component : List.of(name, existingQid, memberClass, members)) {
            component.setEnabled(editable);
        }
        showModeRows();
    }

    private void showModeRows() {
        var mode = (Members) members.getSelectedItem();
        property.setEnabled(editable && mode == Members.STATEMENT);
        descendants.setEnabled(editable && mode == Members.STATEMENT);
        values.setEnabled(editable && mode != Members.ALL);
    }

    private void write() {
        if (updating || shown == null || !editable) return;
        var draft = new MemberDraft((Members) members.getSelectedItem(), property.getText(),
                values.getText(), descendants.isSelected());
        drafts.put(shown.id(), draft);
        String chosen = (String) memberClass.getSelectedItem();
        shown = new GeneratedGroupRule(shown.id(), name.getText(), existingQid.getText(),
                new GeneratedGroupRule.MemberPopulation(chosen == null ? "" : chosen, draft.matching()));
        changed.accept(shown);
    }
}
