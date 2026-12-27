package domain.workbench.ui;

import objectview.utils.swing.GridBagUtils;
import domain.config.FieldCardinality;
import domain.config.FieldDefinition;
import domain.config.FieldRenderMode;
import domain.datasource.schema.FieldType;

import javax.swing.*;
import java.awt.*;
import java.util.Collection;

/** Shared editor for the source-independent part of a field definition. */
public final class FieldDefinitionPanel extends JPanel {

    /** The placeholder shown when no class is chosen. It is a prompt, never a class
     *  name: read back as one it became the field's target, and the model then held a
     *  reference to a class called "(none)". */
    public static final String NO_CLASS = "(none)";

    private final JTextField name = new JTextField(16);
    private final JComboBox<FieldType> type = new JComboBox<>(FieldType.values());
    private final JComboBox<String> targetType = new JComboBox<>();
    private final JComboBox<FieldCardinality> cardinality =
            new JComboBox<>(new FieldCardinality[]{
                    FieldCardinality.SINGLE,
                    FieldCardinality.COLLECTION
            });
    private final JComboBox<FieldRenderMode> renderMode = new JComboBox<>();
    private boolean statementQualifier;
    private boolean updatingRenderModes;
    private FieldRenderMode preferredRenderMode = FieldRenderMode.AUTO;
    private final JCheckBox hiddenByDefault = new JCheckBox("Hide by default");
    // "An entity, unclassed": the values keep their QID and label, and no class is
    // named for them. Without it, the only way to hold item-valued answers (P734's
    // family-name item) was to invent an empty class per property.
    private final JCheckBox unclassedEntity = new JCheckBox("no class (keep label)");

    public FieldDefinitionPanel() {
        super(new GridBagLayout());
        setBorder(BorderFactory.createTitledBorder("Field definition"));
        targetType.setEditable(true);
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 4, 3, 4);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        int row = 0;
        GridBagUtils.labeledRow(this, c, row++, "Field name:", name);
        GridBagUtils.labeledRow(this, c, row++, "Holds:", type);
        GridBagUtils.labeledRow(this, c, row++, "Of class:", targetType);
        GridBagUtils.labeledRow(this, c, row++, "", unclassedEntity);
        GridBagUtils.labeledRow(this, c, row++, "Count:", cardinality);
        GridBagUtils.labeledRow(this, c, row++, "Display:", renderMode);
        GridBagUtils.labeledRow(this, c, row, "", hiddenByDefault);

        type.setToolTipText("The scalar/media kind, or Entity for a domain reference.");
        targetType.setToolTipText("Logical target class when Holds = Entity.");
        cardinality.setToolTipText("Whether each instance holds one value or a list. "
                + "Choose explicitly; sampling only inspects the domain.datasource.");
        renderMode.setToolTipText("Choose how the field appears on a card.");
        hiddenByDefault.setToolTipText("Start with this field unticked in View Config.");
        unclassedEntity.setToolTipText("The values are entities — identity and label "
                + "kept — but this model names no class for them.");
        type.addActionListener(e -> refreshEnabled());
        unclassedEntity.addActionListener(e -> refreshEnabled());
        cardinality.addActionListener(e -> refreshRenderModes());
        renderMode.addActionListener(e -> {
            if (!updatingRenderModes && renderMode.getSelectedItem() instanceof FieldRenderMode selected) {
                preferredRenderMode = selected;
            }
        });
        refreshEnabled();
    }

    public void availableTargetTypes(Collection<String> types) {
        Object selected = targetType.getEditor().getItem();
        targetType.removeAllItems();
        if (types != null) {
            for (String value : types) {
                if (value != null && !value.isBlank()) targetType.addItem(value);
            }
        }
        if (selected != null) targetType.setSelectedItem(selected);
    }

    public void edit(FieldDefinition definition) {
        FieldDefinition value = definition == null
                ? new FieldDefinition("", FieldType.AUTO, "",
                        FieldCardinality.SINGLE, FieldRenderMode.AUTO)
                : definition;
        name.setText(value.name());
        type.setSelectedItem(value.type());
        targetType.setSelectedItem(value.entityClassName());
        setCardinalities(value.cardinality() == FieldCardinality.MAP, value.cardinality());
        cardinality.setEnabled(value.cardinality() != FieldCardinality.MAP);
        preferredRenderMode = value.renderMode();
        hiddenByDefault.setSelected(value.hiddenByDefault());
        unclassedEntity.setSelected(value.unclassedEntity());
        refreshEnabled();
    }

    /** A datasource that fills typed maps can offer the same map shape as relationship fields. */
    public void offerDatasourceMap(boolean offered) {
        var selected = (FieldCardinality) cardinality.getSelectedItem();
        boolean includeMap = offered || selected == FieldCardinality.MAP;
        if (includeMap != (cardinality.getItemCount() > 2)) {
            setCardinalities(includeMap, selected);
        }
    }

    private void setCardinalities(boolean includeMap, FieldCardinality selected) {
        var model = new javax.swing.DefaultComboBoxModel<>(new FieldCardinality[] {
                FieldCardinality.SINGLE, FieldCardinality.COLLECTION
        });
        if (includeMap) model.addElement(FieldCardinality.MAP);
        model.setSelectedItem(selected);
        cardinality.setModel(model);
    }

    /** The source editor supplies the qualifier role. Shape comes from this field's draft. */
    public void statementQualifier(boolean qualifier) {
        statementQualifier = qualifier;
        refreshRenderModes();
    }

    private void refreshRenderModes() {
        if (updatingRenderModes) return;
        FieldDefinition definition = definition();
        boolean withSources = FieldRenderMode.supportsTextSources(definition)
                || statementQualifier && definition.isUnclassedEntityList();
        updatingRenderModes = true;
        try {
            if (renderMode.getItemCount() == 0) {
                for (FieldRenderMode mode : FieldRenderMode.values()) {
                    if (mode != FieldRenderMode.WITH_SOURCES) renderMode.addItem(mode);
                }
            }
            boolean offered = renderMode.getItemAt(renderMode.getItemCount() - 1) == FieldRenderMode.WITH_SOURCES;
            if (withSources && !offered) renderMode.addItem(FieldRenderMode.WITH_SOURCES);
            if (!withSources && offered) renderMode.removeItem(FieldRenderMode.WITH_SOURCES);
            // Editing a qualifier property can temporarily invalidate it before the
            // replacement has been entered. Keep the draft choice for when it is valid.
            FieldRenderMode selected = withSources || preferredRenderMode != FieldRenderMode.WITH_SOURCES
                    ? preferredRenderMode : FieldRenderMode.AUTO;
            if (renderMode.getSelectedItem() != selected) renderMode.setSelectedItem(selected);
        } finally {
            updatingRenderModes = false;
        }
    }

    public FieldDefinition definition() {
        FieldType selectedType = (FieldType) type.getSelectedItem();
        Object target = targetType.getEditor().getItem();
        // Only an ENTITY field has a referenced class. The target combo may be shared
        // (with a "(none)" sentinel) or hold a stale value, so blank it otherwise —
        // never leak the sentinel into a scalar field's entityClassName.
        String chosen = target == null ? "" : target.toString().trim();
        if (NO_CLASS.equals(chosen)) {
            chosen = "";
        }
        String entityClass = selectedType == FieldType.ENTITY ? chosen : "";
        boolean unclassed = selectedType == FieldType.ENTITY
                && unclassedEntity.isSelected();
        return new FieldDefinition(name.getText(), selectedType,
                unclassed ? "" : entityClass,
                (FieldCardinality) cardinality.getSelectedItem(),
                (FieldRenderMode) renderMode.getSelectedItem(),
                unclassed, hiddenByDefault.isSelected());
    }

    public String validationError() {
        FieldDefinition value = definition();
        if (value.name().isBlank()) return "Field name is required.";
        if (domain.config.GeneratedClassModel
                .isReservedFieldName(value.name())) {
            return "'" + value.name().trim()
                    + "' already exists as a built-in identity/display field.";
        }
        if (value.type() == FieldType.AUTO) return "Choose what the field holds.";
        if (value.type() == FieldType.ENTITY && value.entityClassName().isBlank()
                && !value.unclassedEntity()) {
            return "Choose the referenced class, or tick 'no class (keep label)'.";
        }
        return null;
    }

    // A host panel lays these out inside its own form rather than nesting this one, so the
    // widgets are reachable. They were package-private when the only host lived next door.
    public JTextField nameField() { return name; }
    public JComboBox<FieldType> typeBox() { return type; }
    public JComboBox<String> targetTypeBox() { return targetType; }
    public JComboBox<FieldCardinality> cardinalityBox() { return cardinality; }
    public JComboBox<FieldRenderMode> renderModeBox() { return renderMode; }
    public JCheckBox hiddenByDefaultBox() { return hiddenByDefault; }

    private void refreshEnabled() {
        boolean entity = type.getSelectedItem() == FieldType.ENTITY;
        unclassedEntity.setEnabled(entity);
        targetType.setEnabled(entity && !unclassedEntity.isSelected());
        refreshRenderModes();
    }
}
