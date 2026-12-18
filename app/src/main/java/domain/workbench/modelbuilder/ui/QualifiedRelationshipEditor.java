package domain.workbench.modelbuilder.ui;

import domain.config.FieldCardinality;
import domain.config.FieldDefinition;
import domain.config.FieldRenderMode;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.StatementClassSource;
import domain.config.StatementRelationships;
import domain.datasource.schema.FieldType;
import domain.workbench.ui.FieldDefinitionPanel;
import domain.workbench.ui.OrderedChoiceList;
import objectview.utils.swing.GridBagUtils;
import process.swing.Dialogs;
import wikidata.WikidataIds;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.List;

/** Authors a statement and its two inverse fields in the Add field dialog. */
final class QualifiedRelationshipEditor extends JPanel {
    private final JComboBox<String> subject = new JComboBox<>();
    private final JComboBox<String> object = new JComboBox<>();
    private final JTextField subjectField = new JTextField(18);
    private final JTextField objectField = new JTextField(18);
    private final JTextField statementName = new JTextField(18);
    private final JTextField property = new JTextField(8);
    private final JCheckBox maps = new JCheckBox("Use maps for both fields");
    private final JTextField propertyLabel = new JTextField(18);
    private final OrderedChoiceList<StatementClassSource.PropertyRole> roles =
            StatementPropertyRoles.edit(List.of());
    private final OrderedChoiceList<StatementRelationships.Qualifier> qualifiers = new OrderedChoiceList<>(false);
    private final List<String> types;

    QualifiedRelationshipEditor(GeneratedProjectModel project, GeneratedClassModel selected) {
        super(new BorderLayout(8, 8));
        types = project.classes().stream().map(GeneratedClassModel::className).toList();
        var local = project.declaredClasses().stream().filter(type -> !type.isImported())
                .map(GeneratedClassModel::className).sorted(String.CASE_INSENSITIVE_ORDER).toList();
        object.addItem("");
        for (String type : local) {
            subject.addItem(type);
            object.addItem(type);
        }
        subject.setSelectedItem(selected.className());

        var relationship = new JPanel(new GridBagLayout());
        var row = row();
        GridBagUtils.labeledRow(relationship, row, 0, "Subject class", subject);
        GridBagUtils.labeledRow(relationship, row, 1, "Field on subject class", subjectField);
        GridBagUtils.labeledRow(relationship, row, 2, "Object class", object);
        GridBagUtils.labeledRow(relationship, row, 3, "Field on object class", objectField);
        GridBagUtils.labeledRow(relationship, row, 4, "Relationship class name", statementName);
        GridBagUtils.labeledRow(relationship, row, 5, "Wikidata property", WikidataIdLines.pid(property));
        GridBagUtils.labeledRow(relationship, row, 6, "Property name", propertyLabel);
        GridBagUtils.wideRow(relationship, 7, maps);
        add(relationship, BorderLayout.NORTH);

        roles.title("Property roles");
        qualifiers.title("Statement qualifiers");
        qualifiers.describe(qualifier -> qualifier.definition().name() + " (" + qualifier.property() + ")"
                + (qualifier.separatesRecords() ? " · separates records" : ""));
        qualifiers.chooseUsing("Add qualifier…", this::addQualifier);
        var details = new JPanel(new java.awt.GridLayout(1, 2, 8, 0));
        details.add(roles);
        details.add(qualifiers);
        add(details, BorderLayout.CENTER);
        var identity = new JLabel("A record is identified by its two instances and any qualifiers marked Separates records.");
        maps.addActionListener(event -> identity.setText(maps.isSelected()
                ? "Each map uses the opposite instance as its key and shares its qualifier details."
                : "A record is identified by its two instances and any qualifiers marked Separates records."));
        add(identity, BorderLayout.SOUTH);
    }

    StatementRelationships.Definition definition() {
        return new StatementRelationships.Definition(statementName.getText(),
                new StatementRelationships.Endpoint((String) subject.getSelectedItem(), subjectField.getText()),
                new StatementRelationships.Endpoint((String) object.getSelectedItem(), objectField.getText()),
                property.getText().trim(), propertyLabel.getText(), roles.chosen(), qualifiers.chosen(), maps.isSelected());
    }

    private void addQualifier() {
        var definition = new FieldDefinitionPanel();
        definition.availableTargetTypes(types);
        definition.edit(new FieldDefinition("", FieldType.STRING, "", FieldCardinality.SINGLE, FieldRenderMode.AUTO));
        definition.statementQualifier(true);
        var qualifier = new JTextField(8);
        var separates = new JCheckBox("Separates records");
        separates.setEnabled(!maps.isSelected());
        definition.cardinalityBox().addActionListener(event -> {
            boolean single = definition.cardinalityBox().getSelectedItem() == FieldCardinality.SINGLE;
            separates.setEnabled(single && !maps.isSelected());
            if (!single) separates.setSelected(false);
        });

        var form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        GridBagUtils.wideRow(form, 0, definition);
        GridBagUtils.labeledRow(form, row(), 1, "Statement qualifier", WikidataIdLines.pid(qualifier));
        GridBagUtils.wideRow(form, 2, separates);
        while (Dialogs.confirmResizable(this, form, "Add qualifier", null, null) == JOptionPane.OK_OPTION) {
            String error = definition.validationError();
            if (error == null && !WikidataIds.isPid(qualifier.getText().trim())) {
                error = "Enter a Wikidata qualifier property.";
            }
            if (error == null) {
                qualifiers.append(new StatementRelationships.Qualifier(
                        definition.definition(), qualifier.getText().trim(), separates.isSelected()));
                return;
            }
            Dialogs.showMessage(this, error, "Add qualifier", JOptionPane.WARNING_MESSAGE);
        }
    }

    private static GridBagConstraints row() {
        var row = new GridBagConstraints();
        row.insets = new Insets(3, 4, 3, 4);
        row.anchor = GridBagConstraints.WEST;
        row.fill = GridBagConstraints.HORIZONTAL;
        return row;
    }
}
