package domain.workbench.modelbuilder.ui;

import domain.config.AdditionalRelation;
import domain.config.ConfiguredLookup;
import domain.config.RelatedObjectLookup;
import domain.config.RuleDirection;
import objectview.utils.swing.GridBagUtils;
import process.swing.Dialogs;
import wikidata.QualifierCondition;

import javax.swing.JCheckBox;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.GridBagLayout;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Edits the settings owned by a named related-object method. */
final class RelatedObjectLookupEditor extends JPanel {
    private final String id;
    private final JTextField name = new JTextField(22);
    private final JTextField property = new JTextField();
    private final JComboBox<RuleDirection> direction = new JComboBox<>(RuleDirection.values());
    private final JTextField qualifier = new JTextField();
    private final JCheckBox qualifierAbsent = new JCheckBox("Qualifier must be absent");
    private final JTextField qualifierItems = new JTextField();
    private final WikidataIdListEditor qualifierValues = new WikidataIdListEditor(qualifierItems, WikidataIdListEditor.Kind.QID);
    private final JTextField additionalProperty = new JTextField();
    private final JComboBox<RuleDirection> additionalDirection = new JComboBox<>(RuleDirection.values());
    private final JTextField excludedProperty = new JTextField();
    private final JTextField limit = new JTextField(8);
    private final JCheckBox subclasses = new JCheckBox("Include subclasses of the selected types");
    private final JTextField excludedItems = new JTextField();
    private final WikidataIdListEditor excludedTypes = new WikidataIdListEditor(excludedItems, WikidataIdListEditor.Kind.QID);

    RelatedObjectLookupEditor(RelatedObjectLookup original) {
        super(new GridBagLayout());
        id = original == null ? ConfiguredLookup.ID_PREFIX + UUID.randomUUID() : original.id();
        name.setName("lookup.name");
        limit.setToolTipText("Leave blank for no limit.");
        direction.setSelectedItem(RuleDirection.ROOT_TO_ITEM);
        additionalDirection.setSelectedItem(RuleDirection.ITEM_TO_ROOT);
        int row = 0;
        GridBagUtils.labeledRow(this, row++, "Method name", name);
        GridBagUtils.labeledRow(this, row++, "Property", WikidataIdLines.pid(property));
        GridBagUtils.labeledRow(this, row++, "Direction", direction);
        GridBagUtils.labeledRow(this, row++, "Only statements where", WikidataIdLines.pid(qualifier));
        GridBagUtils.wideRow(this, row++, qualifierAbsent);
        GridBagUtils.labeledRow(this, row++, "Allowed qualifier values", qualifierValues);
        GridBagUtils.labeledRow(this, row++, "Additional relationship", WikidataIdLines.pid(additionalProperty));
        GridBagUtils.labeledRow(this, row++, "Additional direction", additionalDirection);
        GridBagUtils.labeledRow(this, row++, "Additional item without", WikidataIdLines.pid(excludedProperty));
        GridBagUtils.labeledRow(this, row++, "Limit per starting instance", limit);
        GridBagUtils.wideRow(this, row++, subclasses);
        GridBagUtils.labeledRow(this, row, "Exclude instances of", excludedTypes);

        if (original != null) {
            name.setText(original.displayName());
            property.setText(original.property());
            direction.setSelectedItem(original.direction());
            limit.setText(original.limit() == 0 ? "" : Integer.toString(original.limit()));
            subclasses.setSelected(original.includeSubclasses());
            excludedItems.setText(String.join(" ", original.excludedTypes()));
            var condition = original.condition();
            if (condition != null) {
                qualifier.setText(condition.qualifierPid());
                qualifierAbsent.setSelected(condition.absent());
                qualifierItems.setText(String.join(" ", condition.allowedQids()));
            }
            var additional = original.additionalRelation();
            if (additional != null) {
                additionalProperty.setText(additional.propertyPid());
                additionalDirection.setSelectedItem(additional.direction());
                excludedProperty.setText(additional.absentPropertyPid());
            }
        }
        qualifierAbsent.addActionListener(event -> qualifierValues.setEditorEditable(!qualifierAbsent.isSelected()));
        qualifierValues.setEditorEditable(!qualifierAbsent.isSelected());
    }

    RelatedObjectLookup value() {
        String entered = limit.getText().strip();
        int maximum;
        try {
            maximum = entered.isEmpty() ? 0 : Integer.parseInt(entered);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("The limit must be a whole number or blank.");
        }
        if (qualifier.getText().isBlank() && (qualifierAbsent.isSelected() || !qualifierValues.shownIds().isEmpty())) {
            throw new IllegalArgumentException("Choose the statement qualifier to filter.");
        }
        if (additionalProperty.getText().isBlank() && !excludedProperty.getText().isBlank()) {
            throw new IllegalArgumentException("Choose the additional relationship before filtering its items.");
        }
        var condition = qualifier.getText().isBlank() ? null
                : new QualifierCondition(qualifier.getText(), qualifierAbsent.isSelected() ? List.of() : qualifierValues.shownIds(),
                        qualifierAbsent.isSelected());
        var additional = additionalProperty.getText().isBlank() ? null
                : new AdditionalRelation(additionalProperty.getText(), (RuleDirection) additionalDirection.getSelectedItem(),
                        excludedProperty.getText());
        return new RelatedObjectLookup(id, name.getText(), property.getText(),
                (RuleDirection) direction.getSelectedItem(), condition, additional, maximum,
                subclasses.isSelected(), excludedTypes.shownIds());
    }

    static RelatedObjectLookup edit(Component owner, RelatedObjectLookup original) {
        var editor = new RelatedObjectLookupEditor(original);
        return edit(owner, "Related-object lookup", editor, editor::value);
    }

    static <T> T edit(Component owner, String title, JPanel editor, Supplier<T> read) {
        var result = new AtomicReference<T>();
        var dialog = Dialogs.reviewDialog(owner, title);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var accept = new JButton("Apply lookup");
        accept.addActionListener(event -> {
            try {
                result.set(read.get());
                dialog.dispose();
            } catch (IllegalArgumentException invalid) {
                Dialogs.showMessage(editor, invalid.getMessage(), title, JOptionPane.WARNING_MESSAGE);
            }
        });
        var cancel = new JButton("Cancel");
        cancel.addActionListener(event -> dialog.dispose());
        var buttons = new JPanel();
        buttons.add(accept);
        buttons.add(cancel);
        dialog.add(editor, BorderLayout.CENTER);
        dialog.add(buttons, BorderLayout.SOUTH);
        dialog.getRootPane().setDefaultButton(accept);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return result.get();
    }
}
