package domain.transform.pipeline.ui;

import domain.DomainField;
import domain.curation.ScopeFilter;
import domain.transform.FilterCondition;
import domain.transform.ui.TransformController;
import domain.transform.ui.WorkbenchPurpose;
import objectview.Viewable;

import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import java.awt.BorderLayout;
import java.awt.Component;
import java.util.Collection;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

public final class ViewStepsPanel extends JPanel {

    public interface Listener {
        void viewStepsChanged();
    }

    private final Listener listener;
    private final TransformFieldPicker fields;
    private final FilterGroupEditor filter;
    private final JComboBox<String> selectionCombo = new JComboBox<>();
    private final JComboBox<String> secondSelectionCombo = new JComboBox<>();

    public ViewStepsPanel(
            TransformController controller,
            Listener listener,
            BiConsumer<String, FilterCondition> filterGroupCreator,
            Supplier<? extends Collection<? extends Viewable>> workingSet,
            BiConsumer<DomainField, ScopeFilter> onSelectionChanged,
            Runnable onNewField) {
        this(controller, listener, filterGroupCreator, workingSet,
                onSelectionChanged, onNewField, WorkbenchPurpose.TRANSFORM);
    }

    public ViewStepsPanel(
            TransformController controller,
            Listener listener,
            BiConsumer<String, FilterCondition> filterGroupCreator,
            Supplier<? extends Collection<? extends Viewable>> workingSet,
            BiConsumer<DomainField, ScopeFilter> onSelectionChanged,
            Runnable onNewField,
            WorkbenchPurpose purpose) {
        this.listener = listener;
        boolean transformActions = purpose == null || purpose.showsTransformActions();
        this.fields = new TransformFieldPicker(controller, workingSet == null ? List::of : workingSet);
        this.filter = transformActions
                ? new FilterGroupEditor(controller, filterGroupCreator) : null;

        setLayout(new BorderLayout(6, 6));
        selectionCombo.addItem("All");
        secondSelectionCombo.addItem("None");
        controller.domain().selectionNames().forEach(selectionCombo::addItem);
        controller.domain().selectionNames().forEach(secondSelectionCombo::addItem);
        selectionCombo.setToolTipText(
                "Restrict the selected class to a named semantic selection");
        selectionCombo.addActionListener(e -> fireChanged());
        secondSelectionCombo.addActionListener(e -> fireChanged());
        DefaultListCellRenderer selectionRenderer = new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                if (value != null) setText(selectionDisplayName(value.toString()));
                return this;
            }
        };
        selectionCombo.setRenderer(selectionRenderer);
        secondSelectionCombo.setRenderer(selectionRenderer);
        add(memberRow(onNewField), BorderLayout.NORTH);
        var fieldBlock = fields.fieldBlock(onSelectionChanged);
        if (filter != null) {
            JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, fieldBlock, filter);
            split.setResizeWeight(0.45);
            add(split, BorderLayout.CENTER);
        } else {
            add(fieldBlock, BorderLayout.CENTER);
        }
        fields.onChange(() -> {
            if (filter != null) filter.edit(fields.currentField());
        }, this::fireChanged);
    }

    /** Refresh after TransformApp creates a new semantic subclass. */
    public void refreshTypes(String selectedType) {
        fields.refreshTypes(selectedType);
    }

    /** Rebuild fields when the selected group's explicit type specification changes. */
    public void refreshSchema() {
        fields.refreshSchema();
    }

    private JPanel memberRow(Runnable onNewField) {
        JPanel p = fields.classRow();
        if (selectionCombo.getItemCount() > 1) {
            p.add(new JLabel("Selection:"));
            p.add(selectionCombo);
            p.add(new JLabel("∩"));
            p.add(secondSelectionCombo);
        }
        if (filter != null) {
            // "New field…" sits with the class it declares a field on.
            JButton newField = new JButton("New field…");
            newField.setName("transform.newField");
            newField.addActionListener(e -> { if (onNewField != null) onNewField.run(); });
            p.add(newField);
        }
        return p;
    }

    public String selectedSelection() {
        Object selected = selectionCombo.getSelectedItem();
        return selected == null || "All".equals(selected) ? null : selected.toString();
    }

    public String secondSelectedSelection() {
        Object selected = secondSelectionCombo.getSelectedItem();
        return selected == null || "None".equals(selected) ? null : selected.toString();
    }

    public static String selectionDisplayName(String key) {
        if (key == null) return "";
        int suffix = key.lastIndexOf(" [");
        return suffix < 0 ? key : key.substring(0, suffix);
    }

    /** Rebuild the field tree from the current schema — e.g. after a field is declared. */
    public void refreshFields() {
        fields.refreshFields();
    }

    /** Recompute coverage after a group switch or in-place curation and refresh the labels
     *  without changing either the selected field or the explicit value scope. */
    public void refreshWorkingSet() {
        fields.refreshWorkingSet();
    }

    public DomainField selectedDomainField() {
        return fields.currentField();
    }

    /** Select a newly-declared field and an explicit initial value scope in the one main
     *  selection surface. The caller may then open Curate to configure an action. */
    public void selectField(String path, ScopeFilter filter) {
        fields.selectField(path, filter);
    }

    private void fireChanged() {
        if (listener != null) {
            listener.viewStepsChanged();
        }
    }
}
