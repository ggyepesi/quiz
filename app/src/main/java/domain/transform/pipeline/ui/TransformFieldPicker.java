package domain.transform.pipeline.ui;

import domain.DomainField;
import domain.DomainSchemas;
import domain.curation.ScopeFilter;
import domain.transform.ui.FieldCoverageColumns;
import domain.transform.ui.TransformController;
import objectview.Viewable;
import objectview.field.FieldKind;
import objectview.field.FieldPath;
import objectview.utils.swing.WrapLayout;
import objectview.viewconfig.FieldRow;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.ViewConfigEditor;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/** The class and single-field selection shared by field actions and filter creation. */
final class TransformFieldPicker {
    private final TransformController controller;
    private final JComboBox<String> memberTypeCombo = new JComboBox<>();
    private final ViewConfigEditor fieldPicker;
    private final FieldCoverageColumns coverageColumns;
    private final Supplier<? extends Collection<? extends Viewable>> workingSet;
    private final JToggleButton all = new JToggleButton("All");
    private final JToggleButton missing = new JToggleButton("Missing");
    private final JToggleButton present = new JToggleButton("Present");
    private ScopeFilter scope = ScopeFilter.ALL;
    private BiConsumer<DomainField, ScopeFilter> scopeChanged = (field, mode) -> { };
    private boolean refreshingTypes;
    private Runnable fieldChanged = () -> {};
    private boolean refreshingFields;

    TransformFieldPicker(TransformController controller,
            Supplier<? extends Collection<? extends Viewable>> workingSet) {
        this.controller = controller;
        this.workingSet = workingSet;
        coverageColumns = new FieldCoverageColumns(
                controller.domain(), controller::selectedType, workingSet);
        fieldPicker = new ViewConfigEditor(new ViewConfig(), (Viewable) null, coverageColumns);
        controller.types().forEach(memberTypeCombo::addItem);
        memberTypeCombo.setName("view.class");
        if (controller.selectedType() != null) memberTypeCombo.setSelectedItem(controller.selectedType());
        controller.selectType((String) memberTypeCombo.getSelectedItem());
        var choices = new ButtonGroup();
        for (var button : List.of(all, missing, present)) choices.add(button);
        all.setSelected(true);
        all.addActionListener(event -> selectScope(ScopeFilter.ALL));
        missing.addActionListener(event -> selectScope(ScopeFilter.MISSING));
        present.addActionListener(event -> selectScope(ScopeFilter.PRESENT));
    }

    void onChange(Runnable fieldChanged, Runnable classChanged) {
        this.fieldChanged = fieldChanged;
        fieldPicker.setChangeListener(() -> { if (!refreshingFields) notifyFieldChanged(); });
        memberTypeCombo.addActionListener(e -> {
            if (refreshingTypes) return;
            String chosen = (String) memberTypeCombo.getSelectedItem();
            // Reselecting the current class must not reset its groups.
            if (Objects.equals(chosen, controller.selectedType())) return;
            controller.selectType(chosen);
            refreshFields();
            classChanged.run();
        });
        refreshFields();
    }

    JPanel classRow() {
        JPanel row = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 4));
        JLabel label = new JLabel("Class:");
        label.setLabelFor(memberTypeCombo);
        row.add(label);
        row.add(memberTypeCombo);
        return row;
    }

    JPanel fieldBlock(BiConsumer<DomainField, ScopeFilter> scopeChanged) {
        if (scopeChanged != null) this.scopeChanged = scopeChanged;
        JPanel panel = new JPanel(new BorderLayout(4, 4));
        panel.setBorder(BorderFactory.createTitledBorder(
                "Field — pick one (a reference's nested fields are indented below it)"));
        panel.add(fieldPicker, BorderLayout.CENTER);
        var choices = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 3));
        choices.add(new JLabel("Show:"));
        for (var button : List.of(all, missing, present)) choices.add(button);
        panel.add(choices, BorderLayout.SOUTH);
        return panel;
    }

    void classSelectionEnabled(boolean enabled) { memberTypeCombo.setEnabled(enabled); }

    void selectField(String path, ScopeFilter mode) {
        scope = ScopeFilter.ALL;
        all.setSelected(true);
        fieldPicker.setSelectedPath(FieldPath.parse(path));
        selectScope(mode);
    }

    private FieldCoverageColumns.Coverage coverage() {
        FieldRow row = fieldPicker.selectedRow();
        return row == null ? null : coverageColumns.coverage(row.path());
    }

    void refreshWorkingSet() {
        coverageColumns.invalidate();
        fieldPicker.repaint();
        updateScopeLabels();
    }

    private void updateScopeLabels() {
        var members = workingSet.get();
        all.setText("All " + (members == null ? 0 : members.size()));
        var coverage = coverage();
        missing.setText("Missing " + (coverage == null ? "—" : coverage.missing()));
        present.setText("Present " + (coverage == null ? "—" : coverage.present()));
        missing.setEnabled(coverage != null && coverage.eligible() > 0);
        present.setEnabled(coverage != null && coverage.eligible() > 0);
    }

    private void selectScope(ScopeFilter mode) {
        var field = currentField();
        scope = mode == null || field == null ? ScopeFilter.ALL : mode;
        all.setSelected(scope == ScopeFilter.ALL);
        missing.setSelected(scope == ScopeFilter.MISSING);
        present.setSelected(scope == ScopeFilter.PRESENT);
        updateScopeLabels();
        scopeChanged.accept(field, scope);
    }

    private void notifyFieldChanged() {
        fieldChanged.run();
        selectScope(scope);
    }

    /** Refresh after TransformApp creates a new semantic subclass. */
    void refreshTypes(String selectedType) {
        refreshingTypes = true;
        try {
            memberTypeCombo.removeAllItems();
            for (String type : controller.types()) memberTypeCombo.addItem(type);
            if (selectedType != null) memberTypeCombo.setSelectedItem(selectedType);
        } finally {
            refreshingTypes = false;
        }
        controller.selectType((String) memberTypeCombo.getSelectedItem());
        refreshFields();
    }

    void refreshFields() {
        refreshFields(true);
    }

    /** A schema change can replace rows while the host is showing a group. */
    void refreshSchema() {
        refreshFields(false);
    }

    private void refreshFields(boolean notifyScope) {
        refreshingFields = true;
        try {
            String type = controller.selectedType();
            if (type == null) {
                fieldPicker.setConfigRows(new ViewConfig(), null, null, Set.of());
            } else {
                Viewable sample = controller.configSample(type);
                fieldPicker.setConfigRows(
                        sample == null ? new ViewConfig() : ViewConfig.of(sampleClass(sample)),
                        sample,
                        DomainSchemas.fieldTypes(controller::operationFieldSchema, type),
                        DomainSchemas.structuralFields(controller.operationFieldSchema(type)));
                // Subclass-aware, like the coverage picker: show a subtype's OWN fields
                // (e.g. USState.admissionDate) under its heading, so Filter can target them.
                fieldPicker.setClassBranches(
                        DomainSchemas.classBranches(controller.domain(), type));
            }
        } finally {
            refreshingFields = false;
        }
        if (notifyScope) notifyFieldChanged();
        else {
            fieldChanged.run();
            updateScopeLabels();
        }
    }

    private static Class<? extends Viewable> sampleClass(Viewable q) {
        return q.getClass();
    }

    /** The selected field as a {@link DomainField}. Prefer the domain's authoritative
     *  shape: a dynamic snapshot row has no reflected {@link java.lang.reflect.Field}, so reconstructing
     *  it from the row alone misclassifies e.g. {@code Collection<MediaValue>} as one
     *  MEDIA value and loses the collection-size operators. */
    DomainField currentField() {
        return domainFieldForRow(
                controller, controller.selectedType(), fieldPicker.selectedRow());
    }

    static DomainField domainFieldForRow(
            TransformController controller, String type, FieldRow row) {
        if (row == null) {
            return null;
        }

        // ObjectView keeps subtype branches under a stable synthetic config key. Resolve
        // that presentation path once at the application boundary: domain operations must
        // receive the real owning class and its plain field path, never @subtype:... .
        FieldCoverageColumns.Scoped scoped = FieldCoverageColumns.scoped(type, row.path());
        String ownerType = scoped == null ? type : scoped.type();
        FieldPath fieldPath = scoped == null ? row.path() : scoped.path();

        if (controller != null && ownerType != null) {
            for (DomainField field : controller.fields(ownerType)) {
                if (field.fieldPath().equals(fieldPath)) {
                    return field;
                }
            }
        }

        // Fallback for a UI-contributed row not present in the DomainModel.
        boolean reference = row.nested() != null;
        java.lang.reflect.Field leaf = row.field();
        boolean collection = leaf != null
                && (java.util.Collection.class.isAssignableFrom(leaf.getType())
                        || java.util.Map.class.isAssignableFrom(leaf.getType()))
                || isContainerTypeLabel(row.typeLabel());
        FieldKind kind = collection ? FieldKind.COLLECTION
                : reference ? FieldKind.REFERENCE
                : leaf != null ? FieldKind.ofClass(leaf.getType())
                : FieldKind.ofTypeLabel(row.typeLabel());
        return new DomainField(ownerType, fieldPath, reference, collection, kind);
    }

    private static boolean isContainerTypeLabel(String label) {
        if (label == null) {
            return false;
        }
        String normalized = label.trim();
        return normalized.equals("Collection")
                || normalized.startsWith("Collection<")
                || normalized.equals("List")
                || normalized.startsWith("List<")
                || normalized.equals("Set")
                || normalized.startsWith("Set<")
                || normalized.equals("Map")
                || normalized.startsWith("Map<");
    }
}
