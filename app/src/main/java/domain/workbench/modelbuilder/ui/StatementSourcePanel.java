package domain.workbench.modelbuilder.ui;

import domain.datasource.schema.FieldType;

import objectview.utils.swing.GridBagUtils;
import domain.datasource.graph.GraphExpansionPattern;
import domain.datasource.graph.GraphExpansionPolicy;
import domain.config.StatementIdentity;
import domain.config.EntityBound;
import domain.build.WikidataGraphDiscoveryState;
import domain.config.CanonicalSpec;
import domain.config.ClassConfigurationProjection;
import domain.config.ClassKind;
import domain.config.FieldSourceMapping;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.StatementClassSource;
import domain.config.StatementDisplayDefaults;
import domain.config.StatementFieldSemantics;
import domain.compile.rule.RuleNode;
import domain.compile.transform.ModelStatementReifications;
import domain.compile.transform.ModelStatementReifications.Reification;
import domain.compile.transform.QualifierLoadConfig;
import domain.compile.transform.ReifyConstruct;
import process.swing.Dialogs;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Configures a STATEMENT class (derived/natural-key identity): its instances are
 * the statements of a property on each member of a SOURCE class — e.g.
 * Nomination = the P1411 statements of OscarNominations.
 *
 * <p>This is intentionally separate from {@link ClassSourcePanel}, which
 * configures qid-identity source classes. Qualifier-to-field mappings remain in
 * {@link FieldSourcePanel}; this panel owns the statement source and the
 * class-level canonical identity.</p>
 */
public class StatementSourcePanel extends JPanel {
    private final ClassConfigurationEditor configuration =
            new ClassConfigurationEditor(ClassKind.STATEMENT);

    private GeneratedClassModel clazz;
    private GeneratedProjectModel projectModel;

    private Consumer<Void> afterChange = ignored -> {};

    private static final String ANY = "Anything";
    private static final String THESE_ENTITIES = "These entities";
    private static final String INSTANCES_OF = "Instances of";
    private static final String A_VOCABULARY = "A vocabulary";

    /** The "no declaration — infer it" choice, shown instead of a blank row. */
    private static final String INFER_PRIMARY_LIST = "(infer)";

    private final ClassHeaderEditor header =
            new ClassHeaderEditor(() -> projectModel);
    // Subject, property and object in one component, because that is one construct.
    // The subject's POPULATION was the one leg with a control outside the box the box
    // was named after: naming the class whose members are the subjects is a way of
    // bounding the subject end, not a separate question asked beside it.
    private final TripleEditor triple = new TripleEditor();
    private final JButton editPropertyRoles = new JButton("Property roles…");
    private String propertyRoleField = "";
    private List<StatementClassSource.PropertyRole> propertyRoles = List.of();
    private static final String NO_VALUE_DOMAIN = "(none)";
    private final JComboBox<String> valueDomainBox = new JComboBox<>();
    // One control per end, so the alternatives cannot be configured together. They used
    // to be separate rows that looked combinable while the loader silently kept one.
    private final JComboBox<GraphExpansionPolicy> graphExpansionBox =
            new JComboBox<>(GraphExpansionPolicy.values());
    private final JLabel graphPatternValue = new JLabel(" ");

    // One editor for identity and same-key handling, shared with every other construct.
    private final ClassIdentityEditor identityEditor = new ClassIdentityEditor();
    private final JPanel keyFieldsPanel =
            new JPanel(new GridBagLayout());
    private final Map<String, JCheckBox> keyFieldBoxes =
            new LinkedHashMap<>();
    private final JComboBox<CanonicalSpec.DuplicatePolicy> duplicatePolicyBox =
            new JComboBox<>(CanonicalSpec.DuplicatePolicy.values());

    // Mode, field and template. This was a field box alone, so a class named by a
    // template had nothing to show it in and the template was put into the box as an
    // uneditable string.
    private final DisplayNameEditor displayNameEditor = new DisplayNameEditor();
    /** #92: which collection field marks the canonical copy of a shared statement.
     *  "" = infer structurally (right when there is exactly one candidate). */
    private final JComboBox<String> primaryListFieldBox =
            new JComboBox<>();

    private final JLabel identityValue = new JLabel(" ");
    private final JLabel subjectFallbackValue = new JLabel(" ");
    private final JLabel statementValueFallbackValue =
            new JLabel(" ");
    private final JLabel dedupValue = new JLabel(" ");

    private final wikidata.ui.WikidataIdText qualifiersArea =
            WikidataIdLines.text();

    public StatementSourcePanel() {
        buildUi();
    }

    public void afterChange(Consumer<Void> afterChange) {
        this.afterChange =
                afterChange == null ? ignored -> {} : afterChange;
    }


    /**
     * The project is needed both to resolve source-class names and to derive the
     * exact runtime reification recipe shown in the read-only section.
     */
    public void setProjectModel(
            GeneratedProjectModel projectModel) {

        this.projectModel = projectModel;
    }

    public void edit(GeneratedClassModel clazz) {
        this.clazz = clazz;

        if (clazz == null) {
            clear();
            refreshConfiguration();
            return;
        }

        header.show(clazz);

        StatementClassSource source =
                clazz.statementSource();
        propertyRoleField = source == null ? "" : source.propertyRoleField();
        propertyRoles = source == null ? List.of() : List.copyOf(source.propertyRoles());
        editPropertyRoles.setText(propertyRoles.isEmpty() ? "Property roles…"
                : "Property roles (" + propertyRoles.size() + ")…");
        editPropertyRoles.setEnabled(!clazz.isImported());

        refreshValueDomainChoices(source == null ? "" : source.valueSelectionName());

        // No value-type control. It showed instanceMapping.sourceQid — where a
        // statement class kept an object type filter before the object END had a bound —
        // and it was never written back from here. Nothing authors that field now, so
        // the control could only ever show a blank; the object's bound is in the triple.
        graphExpansionBox.setSelectedItem(source == null
                ? GraphExpansionPolicy.NONE : source.graphExpansionPolicy());

        identityEditor.show(clazz);
        refreshTriple();
        rebuildCanonicalControls();
        refreshDerived();
        refreshConfiguration();
    }





    /**
     * The triple's two entity legs, shown whether or not they are configured.
     *
     * <p>An unconfigured leg is a STATE, not an absence: a model may legitimately declare
     * a triple with neither end settled and leave that to the domain that generates it.
     * Hiding an unset leg is what made the subject invisible in the editor named after
     * the statement — every other leg was on screen and that one was configured, if at
     * all, from the field editor.
     */
    private void refreshTriple() {
        // Everything this box needs, it asks of the class: which elements this kind
        // authors, where each end is projected, which vocabularies exist, which classes
        // could populate the subject. The panel used to gather all of that and hand it
        // over in five calls, which is how the same component came to have a different
        // entry point per kind.
        triple.show(clazz, projectModel);
    }

    /** The placeholder class a leg's field is typed as, or blank when it names none. */
    /** The datatype the receiving field declares — entity, date, string, and so on. */
    private String valueKindOf(String fieldName) {
        if (clazz == null || fieldName == null || fieldName.isBlank()) return "";
        return clazz.fields().stream()
                .filter(candidate -> candidate != null
                        && fieldName.equals(candidate.name()))
                .findFirst()
                .map(field -> field.type() == null ? "" : field.type().name())
                .orElse("");
    }

    private String targetClassOf(String fieldName) {
        if (clazz == null || fieldName == null || fieldName.isBlank()) return "";
        return clazz.fields().stream()
                .filter(candidate -> candidate != null
                        && fieldName.equals(candidate.name()))
                .findFirst().map(GeneratedFieldModel::entityClassName).orElse("");
    }

    /** Instances to try the identity configuration against, before applying it. */

    public void applyEdits() {
        if (clazz == null) {
            return;
        }

        if (!header.applyEdits()) return;

        writeProduction(clazz, false);
        triple.refreshConfigurationStatus(clazz, projectModel);
        writeCanonical(clazz);
        refreshDerived();
        refreshConfiguration();
        afterChange.accept(null);
    }

    void refreshDraftControlAvailability() {
        duplicatePolicyBox.setEnabled(false);
    }

    void deferClassEdits() {
        displayNameEditor.deferEdits();
        identityEditor.deferEdits();
    }

    ClassHeaderEditor classHeader() { return header; }

    java.util.List<Consumer<GeneratedClassModel>> draftSections() {
        return java.util.List.of(header::writeEdits, identityEditor::writeEdits,
                this::writeCanonical, target -> writeProduction(target, true));
    }

    private void writeProduction(GeneratedClassModel clazz, boolean draft) {
        if (draft) triple.writeDraft(clazz);
        else triple.applyEdits(clazz);
        if (clazz.statementSource() != null) {
            clazz.statementSource().graphExpansionPolicy(
                    (GraphExpansionPolicy) graphExpansionBox.getSelectedItem());
            clazz.statementSource().propertyRoleField(propertyRoleField);
            clazz.statementSource().propertyRoles().clear();
            clazz.statementSource().propertyRoles().addAll(propertyRoles);
        }
    }

    private void editPropertyRoles() {
        if (clazz == null || clazz.isImported()) return;
        var choices = StatementPropertyRoles.edit(propertyRoles);
        var fields = new JComboBox<String>();
        fields.addItem("");
        clazz.fields().stream().filter(field -> field.type() == FieldType.STRING && field.collection())
                .map(GeneratedFieldModel::name).forEach(fields::addItem);
        fields.setSelectedItem(propertyRoleField);
        var form = new JPanel(new BorderLayout(4, 4));
        var fieldRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        fieldRow.add(new JLabel("Store roles in"));
        fieldRow.add(fields);
        form.add(fieldRow, BorderLayout.NORTH);
        form.add(choices, BorderLayout.CENTER);
        if (Dialogs.confirmResizable(this, form, "Property roles", null, null) == JOptionPane.OK_OPTION) {
            propertyRoles = choices.chosen();
            propertyRoleField = propertyRoles.isEmpty() ? "" : (String) fields.getSelectedItem();
            editPropertyRoles.setText(propertyRoles.isEmpty() ? "Property roles…"
                    : "Property roles (" + propertyRoles.size() + ")…");
        }
    }

    private void refreshValueDomainChoices(String selected) {
        valueDomainBox.removeAllItems();
        valueDomainBox.addItem(NO_VALUE_DOMAIN);
        boolean found = false;
        if (projectModel != null) for (var selection : projectModel.selections()) {
            if (selection instanceof domain.config.VocabularySelection) {
                valueDomainBox.addItem(selection.name());
                found |= selection.name().equals(selected);
            }
        }
        // An unresolved declaration is a validation problem, not permission for an
        // editor merely being opened to erase it. Keep it visible and selected until
        // the vocabulary is restored or the user explicitly chooses "none".
        if (selected != null && !selected.isBlank() && !found) {
            valueDomainBox.addItem(selected);
        }
        valueDomainBox.setSelectedItem(selected == null || selected.isBlank()
                ? NO_VALUE_DOMAIN : selected);
    }

    /**
     * Builds the class-level grain editor. Only fields that can exist when the
     * statement record is first constructed are candidates: scalar, non-name,
     * AUTO-production fields. COMPANION_MATCH fields such as Oscar
     * {@code won} are post-transform facts and must never enter identity.
     */


    private void rebuildCanonicalControls() {
        keyFieldsPanel.removeAll();
        keyFieldBoxes.clear();

        displayNameEditor.show(clazz);
        primaryListFieldBox.removeAllItems();
        primaryListFieldBox.addItem(INFER_PRIMARY_LIST);

        if (clazz == null) {
            keyFieldsPanel.revalidate();
            keyFieldsPanel.repaint();
            return;
        }

        CanonicalSpec canonical = clazz.canonical();
        duplicatePolicyBox.setSelectedItem(canonical.duplicatePolicy());

        int row = 0;
        for (GeneratedFieldModel field : clazz.fields()) {
            if (!StatementFieldSemantics.isCanonicalKeyCandidate(field)) {
                continue;
            }

            JCheckBox box =
                    new JCheckBox(field.name());
            box.setSelected(
                    canonical.keyFields()
                             .contains(field.name()));

            GridBagConstraints c =
                    new GridBagConstraints();
            c.gridx = 0;
            c.gridy = row++;
            c.weightx = 1.0;
            c.anchor = GridBagConstraints.WEST;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.insets = new Insets(1, 2, 1, 2);

            keyFieldsPanel.add(box, c);
            keyFieldBoxes.put(field.name(), box);
        }

        // The canonical-list candidates are the multi-valued ENTITY qualifiers — the
        // shared-award recipient list. Listing them is what makes a second one visible
        // instead of being silently outranked by field order.
        for (GeneratedFieldModel field : clazz.fields()) {
            if (StatementFieldSemantics.isRuntimeStatementField(field)
                    && field.mapping().isQualifier()
                    && field.type() == domain.datasource.schema.FieldType.ENTITY
                    && field.cardinality() != null
                    && field.cardinality().isCollection()) {
                primaryListFieldBox.addItem(field.name());
            }
        }
        primaryListFieldBox.setSelectedItem(
                canonical.primaryListField().isBlank()
                        ? INFER_PRIMARY_LIST : canonical.primaryListField());

        if (row == 0) {
            GridBagConstraints c =
                    new GridBagConstraints();
            c.gridx = 0;
            c.gridy = 0;
            c.weightx = 1.0;
            c.anchor = GridBagConstraints.WEST;
            c.fill = GridBagConstraints.HORIZONTAL;

            keyFieldsPanel.add(
                    new JLabel(
                            "No scalar statement fields are available yet."),
                    c);
        }

        keyFieldsPanel.revalidate();
        keyFieldsPanel.repaint();
    }

    private void writeCanonical(GeneratedClassModel clazz) {
        CanonicalSpec canonical = clazz.canonical();

        canonical.duplicatePolicy(
                (CanonicalSpec.DuplicatePolicy) duplicatePolicyBox.getSelectedItem());

        String primaryList = selectedText(primaryListFieldBox);
        canonical.primaryListField(
                INFER_PRIMARY_LIST.equals(primaryList) ? "" : primaryList);

        // The key is NOT written here. It belongs to the identity editor, which keeps
        // it as an ordered list. Rebuilding it from checkbox order silently rewrote any
        // key authored in a different order — and identity joins a key's values IN
        // order, so that changed every instance's identifier. It went unnoticed because
        // all three shipped models happen to have been authored in field order.

        clazz.canonical(canonical);

        // All three modes are editable here now, so there is nothing to preserve
        // around. The rule "keep whatever this editor could not show" existed because
        // it could not show a template; it wrote the spec last, so it goes last.
        displayNameEditor.writeEdits(clazz);
    }

    /**
     * Renders the actual runtime recipe, not a second approximation of it.
     * This keeps the editor's explanation aligned with generation.
     */
    private void refreshDerived() {
        if (clazz == null) {
            return;
        }

        Reification reification = null;
        if (projectModel != null) {
            try {
                var compiled = domain.compile.ProjectModelCompiler
                        .compile(projectModel);
                reification = ModelStatementReifications.deriveOne(
                        compiled.findClass(clazz.className()).orElse(null), compiled);
            } catch (IllegalArgumentException | IllegalStateException ignored) {
                // An editor routinely holds an incomplete draft. Runtime derivation
                // starts only after that draft passes the same compiler as generation.
            }
        }

        if (reification == null) {
            identityValue.setText(
                    "derived natural key");
            subjectFallbackValue.setText("—");
            statementValueFallbackValue.setText("—");
            dedupValue.setText("—");
            qualifiersArea.setPlainText(
                    " (not a reifying class yet — set "
                            + "\"Reify from\" and a statement property, "
                            + "then add qualifier fields)");
            refreshGraphPattern();
            return;
        }

        ReifyConstruct reify =
                reification.reify();
        QualifierLoadConfig load =
                reification.load();

        List<String> subjectFallbacks =
                new ArrayList<>();
        List<String> valueFallbacks =
                new ArrayList<>();

        for (ReifyConstruct.Role role
                : reify.roles()) {
            if (role.fallbackToSource()) {
                subjectFallbacks.add(
                        role.field());
            } else if (load.valueField()
                           .equals(role.from())
                    && !role.field()
                            .equals(role.from())) {
                valueFallbacks.add(
                        role.field());
            }
        }

        // The object role is explicit on its receiving field. The statement owns the
        // PID; a field says only that it stores that statement's object.
        String explicitValue =
                StatementFieldSemantics.statementValueFieldName(clazz);
        boolean maps = reification.maps() != null;
        String valuePart = maps ? " · keyed by the two linked instances" : explicitValue.isEmpty()
                ? " · ⚠ no object field — set a field's Load as to Statement object"
                : " · statement object = " + explicitValue;
        identityValue.setText(
                "derived natural key" + valuePart
                        + (reify.canonicalizesByList()
                        ? " · canonical list = "
                          + reify.primaryListField()
                        : ""));
        identityValue.setForeground(!maps && explicitValue.isEmpty()
                ? new java.awt.Color(0xB0, 0x00, 0x20)
                : javax.swing.UIManager.getColor("Label.foreground"));

        subjectFallbackValue.setText(
                display(subjectFallbacks));

        statementValueFallbackValue.setText(
                display(valueFallbacks));

        dedupValue.setText(
                maps ? "One entry per pair" : reify.dedupBy().isEmpty()
                        ? "—"
                        : String.join(
                        " + ",
                        reify.dedupBy()));

        StringBuilder qualifiers =
                new StringBuilder();

        for (QualifierLoadConfig.Qualifier qualifier
                : load.qualifiers()) {
            qualifiers.append(" ")
                      .append(
                              qualifier.fieldName())
                      .append(" ← ")
                      .append(qualifier.pid());

            if (qualifier.multi()) {
                qualifiers.append(" (list)");
            }
            if (qualifier.kind() == QualifierLoadConfig.Kind.DATE) {
                qualifiers.append(" (date)");
            } else if (qualifier.kind() == QualifierLoadConfig.Kind.YEAR) {
                // Distinguished, because the difference is what the load keeps.
                qualifiers.append(" (year)");
            }

            qualifiers.append('\n');
        }

        qualifiersArea.setPlainText(
                qualifiers.length() == 0
                        ? " (no qualifier fields yet)"
                        : qualifiers.toString());
        refreshGraphPattern();
    }

    private void refreshGraphPattern() {
        // Read the CHOICE, not the stored policy: this row sits directly under the
        // combo and must not contradict what the reader has just selected while the
        // edit is unapplied.
        if (clazz == null || graphExpansionBox.getSelectedItem()
                != GraphExpansionPolicy.CURATED) {
            graphPatternValue.setText("Disabled — statements are still generated normally.");
            return;
        }
        GraphExpansionPattern pattern = WikidataGraphDiscoveryState
                .structuralPattern(projectModel, clazz.className());
        if (pattern == null) {
            graphPatternValue.setText("⚠ Unavailable — requires direct subject discovery, "
                    + "explicit object QIDs, and a Statement object field.");
            return;
        }
        int seeds = clazz.statementSource().objectBound().qids().size();
        graphPatternValue.setText("<html>" + pattern.sourceNodeClass()
                + " &mdash; " + pattern.relation().relationId() + " / "
                + pattern.statementClass() + " &rarr; " + pattern.targetNodeClass()
                + "<br>Initial " + pattern.targetNodeClass() + " nodes: " + seeds
                + " · new " + pattern.targetNodeClass()
                + " values become a curated frontier.</html>");
    }

    private static String displayIdentityFields(List<String> fields) {
        return fields == null || fields.isEmpty()
                ? "(no fields — surrogate identity)" : String.join(" + ", fields);
    }

    private void clear() {
        header.show(null);
        triple.clear();
        graphExpansionBox.setSelectedItem(GraphExpansionPolicy.NONE);
        graphPatternValue.setText(" ");
        keyFieldsPanel.removeAll();
        keyFieldBoxes.clear();
        duplicatePolicyBox.setSelectedItem(CanonicalSpec.DuplicatePolicy.KEEP_ONE);
        displayNameEditor.show(null);
        identityValue.setText(" ");
        subjectFallbackValue.setText(" ");
        statementValueFallbackValue.setText(" ");
        dedupValue.setText(" ");
        qualifiersArea.setPlainText("");
    }

    private void buildUi() {
        configuration.header(header);
        var production = new JPanel(new BorderLayout(4, 4));
        production.add(triple, BorderLayout.CENTER);
        var roles = new JPanel(new FlowLayout(FlowLayout.LEFT));
        roles.add(editPropertyRoles);
        production.add(roles, BorderLayout.SOUTH);
        editPropertyRoles.addActionListener(event -> editPropertyRoles());
        configuration.detail(ClassConfigurationProjection.PRODUCTION, production);

        JPanel graphDiscovery = new JPanel(new GridBagLayout());
        graphDiscovery.setBorder(BorderFactory.createTitledBorder("Graph discovery"));
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(3, 4, 3, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;
        graphExpansionBox.setToolTipText("Whether this statement relation exposes "
                + "newly reached value entities as an expandable graph frontier.");
        graphExpansionBox.addActionListener(event -> refreshGraphPattern());
        GridBagUtils.labeledRow(graphDiscovery, gc, 0,
                "Expansion policy:", graphExpansionBox);
        GridBagUtils.labeledRow(graphDiscovery, gc, 1,
                "Resolved pattern:", graphPatternValue);

        JPanel canonical =
                new JPanel(new GridBagLayout());
        // No title: the boxes inside are titled "Identity" and "When the same key
        // occurs", and a third border reading "Canonical identity" around them was a
        // heading for its own contents.
        canonical.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));

        GridBagConstraints cc =
                new GridBagConstraints();
        cc.insets = new Insets(3, 4, 3, 4);
        cc.anchor = GridBagConstraints.NORTHWEST;
        cc.fill = GridBagConstraints.HORIZONTAL;

        // The shared editor replaces the checkbox grid: an ordered key, and a reducer
        // per field, asked the same way on every construct.
        GridBagUtils.wideRow(canonical, 0, identityEditor);
        configuration.detail(ClassConfigurationProjection.DISPLAY_NAME, displayNameEditor);

        // Superseded, and shown saying so rather than left looking live. It is a
        // class-wide policy, so it could never express "union the laureates while
        // requiring the category to agree" — the per-field rules above do, and the
        // reify path now reads those. Nothing in a run consults this any more. It stays
        // visible only because the shipped models still carry it, and it goes when they
        // are regenerated.
        duplicatePolicyBox.setEnabled(false);
        duplicatePolicyBox.setToolTipText(
                "Superseded by the per-field rules above. It no longer affects a run.");
        GridBagUtils.labeledRow(canonical, cc, 1,
            "When duplicates occur (superseded):", duplicatePolicyBox);

        primaryListFieldBox.setToolTipText("<html>Which multi-valued entity qualifier "
                + "marks the CANONICAL copy of a shared statement (#92).<br>"
                + "Wikidata records a shared award on every recipient, so the same "
                + "nomination arrives once per endpoint.<br>The copy carrying the full "
                + "recipient list is the complete one; the others are denormalized "
                + "duplicates and are dropped.<br><b>" + INFER_PRIMARY_LIST + "</b> takes "
                + "the first such qualifier — correct with one candidate, decided by "
                + "field order with two.</html>");
        GridBagUtils.labeledRow(canonical, cc, 2,
            "Canonical list:",
            primaryListFieldBox);

        // The offer moved into the identity editor, where the key is.

        // No "Re-derive identity" button. It replaced the configured key with a
        // guess swept from the scalar AUTO fields, which is why its purpose was
        // unanswerable: identity is configured in this box, and a button that
        // overwrites that configuration is not a derivation.
        //
        // No "Refresh derived view" either. It called applyEdits() and then a refresh
        // that applyEdits() already ends with — an Apply button wearing an inspection
        // label, which is directive 10 inverted.
        configuration.detail(ClassConfigurationProjection.IDENTITY, canonical);

        JPanel derived =
                new JPanel(new GridBagLayout());
        derived.setBorder(
                BorderFactory.createTitledBorder(
                        "Derived runtime recipe"));

        GridBagConstraints dc =
                new GridBagConstraints();
        dc.insets = new Insets(3, 4, 3, 4);
        dc.anchor = GridBagConstraints.WEST;
        dc.fill = GridBagConstraints.HORIZONTAL;

        int derivedRow = 0;

        GridBagUtils.labeledRow(derived, dc, derivedRow++,
            "Identity:",
            identityValue);

        subjectFallbackValue.setToolTipText(
                "Qualifier fields that use the statement "
                        + "subject when absent.");
        GridBagUtils.labeledRow(derived, dc, derivedRow++,
            "Subject fallback:",
            subjectFallbackValue);

        statementValueFallbackValue.setToolTipText(
                "Qualifier fields that use the statement's "
                        + "main ps: value when absent.");
        GridBagUtils.labeledRow(derived, dc, derivedRow++,
            "Value fallback:",
            statementValueFallbackValue);

        GridBagUtils.labeledRow(derived, dc, derivedRow++,
            "Canonical key:",
            dedupValue);

        qualifiersArea.setBorder(
                BorderFactory.createTitledBorder(
                        "Qualifier fields"));
        qualifiersArea.setPreferredSize(new java.awt.Dimension(360, 96));

        GridBagUtils.wideRow(derived, derivedRow++,
             qualifiersArea);
        configuration.detail(ClassConfigurationProjection.RUNTIME_RECIPE, derived);
        configuration.detail(ClassConfigurationProjection.GRAPH_EXPANSION, graphDiscovery);

        setLayout(new BorderLayout());
        add(configuration, BorderLayout.CENTER);
    }

    ClassConfigurationEditor configurationEditor() { return configuration; }

    private void refreshConfiguration() { configuration.showClass(projectModel, clazz); }

    private static String display(
            List<String> values) {

        return values == null || values.isEmpty()
                ? "—"
                : String.join(", ", values);
    }

    private static String selectedText(
            JComboBox<String> box) {

        Object selected =
                box.getSelectedItem();
        return selected == null
                ? ""
                : selected.toString().trim();
    }
}
