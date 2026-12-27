package domain.workbench.ui;

import domain.datasource.wikipedia.WikipediaPairRecordTable;
import process.swing.Dialogs;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;

/** Shared editor for the rows of a table-source parameter. */
final class TableSourceListInput<T> extends JPanel {
    private final JButton edit = new JButton();
    private final Runnable changed;
    private final String name;
    private final String explanation;
    private final String[] columns;
    private final java.util.function.Function<T, Object[]> toCells;
    private final java.util.function.Function<List<String>, T> fromCells;
    private final java.util.function.Function<List<T>, String> encode;
    private List<T> values;

    static TableSourceListInput<WikipediaPairRecordTable> recordTables(String stored, Runnable changed) {
        return new TableSourceListInput<>("record tables",
                "All data rows are read. Rows with unresolved endpoints are available under Build project.",
                new String[] {"Article", "Revision", "Section", "Table", "First item", "First endpoint column",
                        "Second item", "Second endpoint column", "Record identity column"},
                WikipediaPairRecordTable.read(stored),
                value -> new Object[] {value.article(), value.revision(), value.section(), value.table(),
                        value.firstItem(), value.firstColumn(), value.secondItem(), value.secondColumn(),
                        value.identityColumn()},
                row -> new WikipediaPairRecordTable(row.get(0), row.get(1), row.get(2), row.get(3), row.get(4),
                        row.get(5), row.get(6), row.get(7), row.get(8)),
                WikipediaPairRecordTable::write, changed);
    }

    private TableSourceListInput(String name, String explanation, String[] columns, List<T> values,
            java.util.function.Function<T, Object[]> toCells, java.util.function.Function<List<String>, T> fromCells,
            java.util.function.Function<List<T>, String> encode, Runnable changed) {
        super(new FlowLayout(FlowLayout.LEADING, 0, 0));
        this.name = name;
        this.explanation = explanation;
        this.columns = columns;
        this.values = values;
        this.toCells = toCells;
        this.fromCells = fromCells;
        this.encode = encode;
        this.changed = changed;
        edit.addActionListener(event -> edit());
        add(edit);
        refreshLabel();
    }

    String value() { return encode.apply(values); }

    private void refreshLabel() {
        edit.setText(values.isEmpty() ? "Add " + name + "…" : "Edit " + name + " (" + values.size() + ")…");
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        edit.setEnabled(enabled);
    }

    private void edit() {
        var model = new DefaultTableModel(columns, 0);
        values.forEach(entry -> model.addRow(toCells.apply(entry)));
        var table = new JTable(model);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setPreferredScrollableViewportSize(new Dimension(950, 150));
        for (int i = 0; i < columns.length; i++) {
            int width = Math.max(100, i * 2 >= columns.length ? 150 : 120);
            for (int row = 0; row < model.getRowCount(); row++) {
                width = Math.max(width, Math.min(290, table.getFontMetrics(table.getFont())
                        .stringWidth(cell(model, row, i)) + 25));
            }
            table.getColumnModel().getColumn(i).setPreferredWidth(width);
        }
        var dialog = Dialogs.reviewDialog(this, "Edit " + name);
        var add = new JButton("Add row");
        add.addActionListener(event -> {
            int row = model.getRowCount();
            model.addRow(new Object[columns.length]);
            table.changeSelection(row, 0, false, false);
        });
        var remove = new JButton("Remove row");
        remove.setEnabled(false);
        table.getSelectionModel().addListSelectionListener(event -> remove.setEnabled(table.getSelectedRow() >= 0));
        remove.addActionListener(event -> {
            if (table.isEditing()) table.getCellEditor().cancelCellEditing();
            int row = table.getSelectedRow();
            if (row >= 0) model.removeRow(row);
        });
        var cancel = new JButton("Cancel");
        cancel.addActionListener(event -> dialog.dispose());
        var apply = new JButton("Use " + name);
        apply.addActionListener(event -> apply(dialog, table, model));

        var buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        buttons.add(add);
        buttons.add(remove);
        buttons.add(cancel);
        buttons.add(apply);
        var panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(javax.swing.BorderFactory.createEmptyBorder(10, 10, 10, 10));
        panel.add(new JLabel(explanation), BorderLayout.NORTH);
        panel.add(new JScrollPane(table), BorderLayout.CENTER);
        panel.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(panel);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void apply(JDialog dialog, JTable table, DefaultTableModel model) {
        if (table.isEditing() && !table.getCellEditor().stopCellEditing()) return;
        try {
            var rows = new ArrayList<T>();
            for (int row = 0; row < model.getRowCount(); row++) {
                var cells = new ArrayList<String>();
                for (int col = 0; col < model.getColumnCount(); col++) cells.add(cell(model, row, col));
                rows.add(fromCells.apply(cells));
            }
            encode.apply(rows);
            values = List.copyOf(rows);
            refreshLabel();
            changed.run();
            dialog.dispose();
        } catch (IllegalArgumentException invalid) {
            Dialogs.showMessage(dialog, invalid.getMessage(), "Edit " + name, javax.swing.JOptionPane.WARNING_MESSAGE);
        }
    }

    private static String cell(DefaultTableModel model, int row, int column) {
        return java.util.Objects.toString(model.getValueAt(row, column), "");
    }
}
