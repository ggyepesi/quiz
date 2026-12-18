package domain.workbench.modelbuilder.ui;

import domain.config.StatementClassSource;
import domain.workbench.ui.OrderedChoiceList;
import objectview.utils.swing.GridBagUtils;
import process.swing.Dialogs;
import wikidata.LabelledId;
import wikidata.QualifierCondition;
import wikidata.WikidataIds;

import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.List;

final class StatementPropertyRoles {
    private StatementPropertyRoles() { }

    static OrderedChoiceList<StatementClassSource.PropertyRole> edit(
            List<StatementClassSource.PropertyRole> propertyRoles) {
        var choices = new OrderedChoiceList<StatementClassSource.PropertyRole>(false);
        choices.describe(role -> LabelledId.display(role.propertyLabel(), role.propertyPid())
                + " — " + role.role() + (role.condition() == null ? "" : " (" + role.condition().display() + ")"));
        choices.show(propertyRoles, List.of());
        choices.chooseUsing("Add property role…", () -> {
            var property = new JTextField(12);
            var label = new JTextField(22);
            var role = new JTextField(22);
            var qualifier = new JTextField(12);
            var values = new JTextField(22);
            var editor = new JPanel(new GridBagLayout());
            var layout = new GridBagConstraints();
            layout.insets = new Insets(3, 5, 3, 5);
            GridBagUtils.labeledRow(editor, layout, 0, "Wikidata property ID", property);
            GridBagUtils.labeledRow(editor, layout, 1, "Property name", label);
            GridBagUtils.labeledRow(editor, layout, 2, "Role", role);
            GridBagUtils.labeledRow(editor, layout, 3, "Qualifier ID (optional)", qualifier);
            GridBagUtils.labeledRow(editor, layout, 4, "Qualifier item IDs", values);
            while (Dialogs.confirmResizable(choices, editor, "Add property role", null, null)
                    == JOptionPane.OK_OPTION) {
                var ids = java.util.Arrays.stream(values.getText().split("[,\\s]+"))
                        .filter(value -> !value.isBlank()).toList();
                var condition = QualifierCondition.of(qualifier.getText(), ids);
                var entry = new StatementClassSource.PropertyRole(property.getText(), label.getText(),
                        role.getText(), condition);
                if (WikidataIds.isPid(entry.propertyPid()) && !entry.role().isBlank()
                        && (condition == null || condition.complete())
                        && choices.chosen().stream().noneMatch(entry::sameMatch)) {
                    choices.append(entry);
                    return;
                }
                Dialogs.showMessage(choices, "Enter a property and a role. A qualifier needs a property and at least"
                                + " one item. Each property and qualifier condition can have one role.",
                        "Add property role", JOptionPane.WARNING_MESSAGE);
            }
        });
        return choices;
    }
}
