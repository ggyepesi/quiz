package domain.workbench.execution.ui;

import domain.build.StandardExternalSourceFamilies;
import domain.compile.transform.ReferentFieldLoad;
import domain.config.GeneratedProjectModel;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceEffect;
import domain.datasource.api.SourceExecutionPlan;
import objectview.render.FieldLabels;

import javax.swing.ButtonGroup;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Selects which prepared field recipes this Enrich run can execute. */
final class EnrichScopePanel extends JPanel {
    private record Row(SourceExecutionPlan.Field key, String owner, String field, String sources) { }

    private final SourceExecutionPlan sources;
    private final List<Row> rows;
    private final Set<SourceExecutionPlan.Field> selected = new LinkedHashSet<>();
    private final JRadioButton whole = new JRadioButton("Whole domain", true);
    private final JRadioButton fields = new JRadioButton("Selected fields");
    private final JLabel summary = new JLabel();
    private final JTable table;
    private Runnable onChange = () -> { };
    private volatile SourceExecutionPlan selection;

    EnrichScopePanel(GeneratedProjectModel model, SourceExecutionPlan sources) {
        super(new BorderLayout(8, 8));
        this.sources = sources;
        rows = rows(model, sources);
        table = new JTable(new FieldTable());
        table.setAutoCreateRowSorter(true);
        table.setFillsViewportHeight(true);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        table.getColumnModel().getColumn(0).setMaxWidth(65);
        table.getColumnModel().getColumn(3).setPreferredWidth(340);
        table.getAccessibleContext().setAccessibleName("Fields to enrich");
        var choices = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var group = new ButtonGroup();
        group.add(whole);
        group.add(fields);
        choices.add(whole);
        choices.add(fields);
        fields.setEnabled(!rows.isEmpty());
        whole.addActionListener(event -> updateSelection());
        fields.addActionListener(event -> updateSelection());
        add(choices, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(summary, BorderLayout.SOUTH);
        updateSelection();
    }

    private static List<Row> rows(GeneratedProjectModel model, SourceExecutionPlan sources) {
        var families = StandardExternalSourceFamilies.create().families();
        var declared = sources.steps(BindingScope.FIELD_VALUE).stream()
                .filter(step -> step.target().slot().suppliesFieldValues())
                .filter(step -> step.effect().at(SourceEffect.Stage.ENRICH).isPresent())
                .map(step -> new SourceExecutionPlan.Field(step.target().className(), step.target().fieldPath()))
                .distinct().toList();
        var result = new ArrayList<Row>();
        for (var field : declared) {
            var plan = sources.fieldValues(List.of(field));
            if (!ReferentFieldLoad.hasSelectedClaims(model, plan)
                    && families.stream().noneMatch(family -> family.configured(plan))) continue;
            var clazz = model.findClass(field.className());
            if (clazz == null) continue;
            String reads = plan.steps().stream().map(step -> step.effect().reads())
                    .filter(text -> !text.isBlank()).distinct().collect(Collectors.joining(", "));
            result.add(new Row(field, clazz.displayClassName(), FieldLabels.humanize(field.path()), reads));
        }
        result.sort(Comparator.comparing(Row::owner).thenComparing(Row::field));
        return List.copyOf(result);
    }

    void onChange(Runnable listener) { onChange = listener; }
    SourceExecutionPlan selection() { return selection; }
    boolean executable() { return selection == null || !selection.steps().isEmpty(); }

    private void updateSelection() {
        table.setEnabled(fields.isSelected());
        selection = whole.isSelected() ? null : sources.fieldValues(selected);
        summary.setText(whole.isSelected() ? "Fill available values across the domain."
                : selected.isEmpty() ? "Check the fields to enrich."
                : "Fields selected for this run: " + selected.size());
        onChange.run();
    }

    private final class FieldTable extends AbstractTableModel {
        private final List<String> columns = List.of("Use", "Class", "Field", "Reads");
        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return columns.size(); }
        @Override public String getColumnName(int column) { return columns.get(column); }
        @Override public Class<?> getColumnClass(int column) { return column == 0 ? Boolean.class : String.class; }
        @Override public boolean isCellEditable(int row, int column) { return column == 0 && fields.isSelected(); }
        @Override public Object getValueAt(int row, int column) {
            var item = rows.get(row);
            return switch (column) {
                case 0 -> selected.contains(item.key());
                case 1 -> item.owner();
                case 2 -> item.field();
                case 3 -> item.sources();
                default -> throw new IndexOutOfBoundsException(column);
            };
        }
        @Override public void setValueAt(Object value, int row, int column) {
            if (Boolean.TRUE.equals(value)) selected.add(rows.get(row).key());
            else selected.remove(rows.get(row).key());
            fireTableCellUpdated(row, column);
            updateSelection();
        }
    }
}
