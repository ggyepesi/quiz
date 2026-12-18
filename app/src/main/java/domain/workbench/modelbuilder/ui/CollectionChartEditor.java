package domain.workbench.modelbuilder.ui;

import domain.config.CollectionChart;
import domain.config.GeneratedFieldModel;
import objectview.render.FieldLabels;
import objectview.utils.swing.GridBagUtils;

import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.List;
import java.util.function.Predicate;

/** Edits presentation of a typed collection, using the same options checked by the model. */
final class CollectionChartEditor extends JPanel {
    private final JCheckBox shown = new JCheckBox("Show comparison chart");
    private final JComboBox<String> label = fieldBox("collectionChart.label");
    private final JComboBox<String> left = fieldBox("collectionChart.left");
    private final JComboBox<String> right = fieldBox("collectionChart.right");
    private final JTextField unit = new JTextField(10);
    private final JPanel fields = new JPanel(new GridBagLayout());

    CollectionChartEditor() {
        super(new GridBagLayout());
        setBorder(BorderFactory.createTitledBorder("Collection chart"));
        shown.setName("collectionChart.shown");
        unit.setName("collectionChart.unit");
        unit.setToolTipText("Unit shown on both axes. Both fields should use this unit.");
        var layout = new GridBagConstraints();
        layout.insets = new Insets(3, 4, 3, 4);
        layout.fill = GridBagConstraints.HORIZONTAL;
        GridBagUtils.wideRow(this, 0, shown);
        GridBagUtils.wideRow(this, 1, fields);
        GridBagUtils.labeledRow(fields, layout, 0, "Label field:", label);
        GridBagUtils.labeledRow(fields, layout, 1, "Left value:", left);
        GridBagUtils.labeledRow(fields, layout, 2, "Right value:", right);
        GridBagUtils.labeledRow(fields, layout, 3, "Unit:", unit);
        shown.addItemListener(ignored -> fields.setVisible(shown.isSelected()));
        fields.setVisible(false);
        setVisible(false);
    }

    void availableFields(List<GeneratedFieldModel> candidates) {
        choices(label, candidates, CollectionChart::labelCandidate);
        choices(left, candidates, CollectionChart::numberCandidate);
        choices(right, candidates, CollectionChart::numberCandidate);
    }

    void edit(CollectionChart chart) {
        shown.setSelected(chart != null);
        label.getModel().setSelectedItem(chart == null ? "" : chart.labelField());
        left.getModel().setSelectedItem(chart == null ? "" : chart.leftField());
        right.getModel().setSelectedItem(chart == null ? "" : chart.rightField());
        unit.setText(chart == null ? "" : chart.unit());
    }

    CollectionChart value() {
        return isVisible() && shown.isSelected()
                ? new CollectionChart(selected(label), selected(left), selected(right), unit.getText()) : null;
    }

    private static String selected(JComboBox<String> box) {
        return box.getSelectedItem() instanceof String value ? value : "";
    }

    private static void choices(JComboBox<String> box, List<GeneratedFieldModel> candidates,
                                Predicate<GeneratedFieldModel> allowed) {
        String selection = selected(box);
        var model = new DefaultComboBoxModel<String>();
        model.addElement("");
        candidates.stream().filter(allowed).map(GeneratedFieldModel::name).forEach(model::addElement);
        model.setSelectedItem(selection);
        box.setModel(model);
    }

    private static JComboBox<String> fieldBox(String name) {
        var combo = new JComboBox<String>();
        combo.setName(name);
        var renderer = new DefaultListCellRenderer();
        combo.setRenderer((list, value, index, selected, focused) ->
                renderer.getListCellRendererComponent(list,
                        value == null ? "" : FieldLabels.humanize(value), index, selected, focused));
        return combo;
    }
}
