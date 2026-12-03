package domain.workbench.modelbuilder.ui;

import objectview.utils.swing.GridBagUtils;
import domain.config.EntityBound;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * One end of a statement triple — the subject or the object — configured the same way.
 *
 * <p>The caller supplies the word. Nothing else here knows which end it is, and that is
 * the point: the two ends ask the same question, so the two controls were the same
 * control written twice, drifting apart in wording and in what each could express. The
 * object could be bounded by a vocabulary and the subject could not; the subject could be
 * bounded by explicit QIDs and the object could not.
 *
 * <p>What differs between the ends is the CONSEQUENCE, not the configuration: bounding
 * the object restricts which statements are collected, bounding the subject restricts
 * whose statements are. The hint says so, in the caller's words.
 */
final class EntityEndEditor extends JPanel {

    private static final String ANY = "Anything";

    /**
     * What a value at this end IS, once acquired — its datatype and its class.
     *
     * <p>Read from the field that receives the end, which is where both are authored.
     * Giving the end its own copy would be a second place to say one thing, and the two
     * could then disagree about whether an object is a date.
     */
    private static final String THESE_ENTITIES = "These QIDs";
    private static final String A_SELECTION = "A saved selection";
    // Not "Instances of": the bound carries ANY property, so P279 (subclass of) is as
    // expressible as P31, and the old wording named one of them as though it were the
    // construct. It also took the FIRST typed QID and dropped P279 closure — three
    // things the model could say and the editor could not, silently reduced on every
    // apply because bound() is read whether or not anything was touched.
    private static final String PROPERTY_INTO = "Property + QIDs";

    private final String end;
    private final JComboBox<String> mode = new JComboBox<>(
            new String[] {ANY, THESE_ENTITIES, A_SELECTION, PROPERTY_INTO});
    private final JTextField qids = new JTextField(16);
    private final JTextField relationPid = new JTextField(6);
    private final JComponent relationControl = WikidataIdLines.pid(relationPid);
    private final JCheckBox includeDescendants =
            new JCheckBox("include subclasses of these QIDs (P279*)");
    private final JComboBox<String> vocabulary = new JComboBox<>();
    private final JPanel value = new JPanel(new GridBagLayout());
    private final JPanel qidRow = new JPanel(new GridBagLayout());
    private boolean descendantOptionForExplicitQids;
    /** What bounding this end does — which differs by the kind of triple being
     * configured, so the shared editor is told rather than assuming statements. */
    private final JLabel hint = new JLabel(" ");
    private final String defaultConsequence;

    /**
     * @param end the word for this end — "Subject" or "Object"
     * @param consequence what bounding this end restricts, in one clause
     */
    EntityEndEditor(String end, String consequence) {
        super(new GridBagLayout());
        this.end = end;
        setBorder(BorderFactory.createTitledBorder(end));

        GridBagConstraints qc = new GridBagConstraints();
        qc.insets = new Insets(0, 0, 0, 4);
        relationPid.setToolTipText("The property that must point into those QIDs — P31 "
                + "for instances, P279 for subclasses, or any other.");
        qidRow.add(relationControl, qc);
        qc.gridx = 1;
        qc.weightx = 1;
        qc.fill = GridBagConstraints.HORIZONTAL;
        qidRow.add(WikidataIdLines.qidList(qids), qc);
        qc.gridx = 2;
        qc.weightx = 0;
        qc.fill = GridBagConstraints.NONE;
        includeDescendants.setToolTipText(
                "Follow P279 down from those QIDs as well, so a subclass counts.");
        qidRow.add(includeDescendants, qc);
        value.add(qidRow, GridBagUtils.row(0, 0, 1));
        value.add(vocabulary, GridBagUtils.row(0, 0, 1));

        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 4, 3, 4);
        // Three questions about one end, and they are not the same question. Having no
        // QIDs for an end is not the same as having no configuration for it: Nobel's
        // subject is bounded by nothing and modelled as Laureate, which is a configured
        // end with an unrestricted population. Tying the class to the field row said
        // those two together and left the bound row looking like the whole answer.
        JPanel bound = modeRow();
        bound.setToolTipText(
                "Population: which entities may occupy this end BEFORE acquisition. "
                        + "\"Anything\" restricts nothing; it does not mean unconfigured.");
        GridBagUtils.labeledRow(this, c, 0, "Entities allowed:", bound);

        defaultConsequence = consequence;
        consequence(consequence);
        GridBagConstraints hintCell = (GridBagConstraints) c.clone();
        hintCell.gridx = 0;
        hintCell.gridy = 1;
        hintCell.gridwidth = 2;
        hintCell.anchor = GridBagConstraints.WEST;
        add(hint, hintCell);

        mode.addActionListener(event -> showValueForMode());
        includeDescendants.setOpaque(false);
        showValueForMode();
    }

    private JPanel modeRow() {
        JPanel row = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(0, 0, 0, 6);
        row.add(mode, c);
        c.gridx = 1;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        row.add(value, c);
        return row;
    }

    /** Uses the caller's wording for the absence of an optional filter. */
    void unboundedLabel(String label) {
        mode.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list, ANY.equals(value) ? label : value,
                        index, selected, focus);
            }
        });
    }

    /**
     * Whether this end may be edited at all.
     *
     * <p>An element of the triple that is GIVEN — a source class's members, everything
     * about an owned class's — is shown and not editable, rather than being a different
     * control or no control. The reader sees the same rows on every kind and can tell at
     * a glance which of them this kind gets to answer.
     */
    void editable(boolean value) {
        mode.setEnabled(value);
        qids.setEnabled(value);
        relationPid.setEnabled(value);
        includeDescendants.setEnabled(value);
        vocabulary.setEnabled(value);
    }

    /**
     * The ways this end may be bounded, when its kind allows fewer than all of them.
     *
     * <p>A source class's objects are the QIDs its membership property points into, and
     * that property is the triple's own row — so "Property + QIDs" would nest a second
     * property inside an end that already has one. The excluded ways are not offered and
     * so are not editable; the rest of the end is unchanged.
     */
    void allowedModes(List<String> modes) {
        String selected = selected(mode);
        boolean wasEnabled = mode.isEnabled();
        mode.removeAllItems();
        for (String allowed : modes) mode.addItem(allowed);
        if (modes.contains(selected)) mode.setSelectedItem(selected);
        // One way of being bounded is not a choice. A disabled "These QIDs" selector
        // beside the actual QID list was a remnant of the old text-field editor and
        // looked like a second setting, so do not paint it at all.
        mode.setVisible(modes.size() > 1);
        mode.setEnabled(wasEnabled && modes.size() > 1);
        showValueForMode();
    }

    /**
     * What bounding this end does, for the kind of triple now being edited.
     *
     * <p>One editor serves every kind, so the sentence under it cannot be fixed when
     * it is built: a Source membership collects no statements, and telling its reader
     * that bounding the object "restricts WHICH statements are collected" describes a
     * different editor. Blank restores this end's own default.
     */
    void consequence(String text) {
        hint.setText("<html><i>" + (text == null || text.isBlank()
                ? defaultConsequence : text) + "</i></html>");
    }

    /** A Source class authors the relation property in the triple's Property column,
     * so its Object end is an explicit QID set while still offering subclass closure. */
    void descendantOptionForExplicitQids(boolean value) {
        descendantOptionForExplicitQids = value;
        showValueForMode();
    }

    void includeDescendants(boolean value) {
        includeDescendants.setSelected(value);
    }

    boolean includesDescendants() {
        return includeDescendants.isSelected();
    }

    /** Every way an end can be bounded, for a kind that may use them all. */
    static List<String> allModes() {
        return List.of(ANY, THESE_ENTITIES, A_SELECTION, PROPERTY_INTO);
    }

    /** Only an explicit set: what a membership triple's object end may be. */
    static List<String> explicitOnly() {
        return List.of(THESE_ENTITIES);
    }

    /** Discovery starts from concrete entities; it may name them directly or through
     * the one saved Selection construct. */
    static List<String> explicitOrSelection() {
        return List.of(ANY, THESE_ENTITIES, A_SELECTION);
    }

    /** Offers the saved vocabularies and populations this project has. */
    void selections(Supplier<List<String>> names) {
        String selected = selected(vocabulary);
        vocabulary.removeAllItems();
        for (String name : names.get()) vocabulary.addItem(name);
        if (!selected.isBlank()) select(vocabulary, selected);
    }

    List<String> offeredSelections() {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < vocabulary.getItemCount(); i++) {
            names.add(vocabulary.getItemAt(i));
        }
        return List.copyOf(names);
    }

    /**
     * Selects a name, adding it if the list does not offer it.
     *
     * <p>A bound may name a Selection this project cannot currently list — a model
     * mid-edit, or one whose vocabulary lives elsewhere. Silently leaving the box on
     * something else would then DELETE that reference on the next apply, because what
     * the control shows is what gets written.
     */
    private static void select(JComboBox<String> box, String name) {
        for (int i = 0; i < box.getItemCount(); i++) {
            if (name.equals(box.getItemAt(i))) {
                box.setSelectedIndex(i);
                return;
            }
        }
        box.addItem(name);
        box.setSelectedItem(name);
    }

    void show(EntityBound bound) {
        EntityBound shown = bound == null ? EntityBound.unbounded() : bound;
        mode.setSelectedItem(switch (shown.kind()) {
            case EXPLICIT -> THESE_ENTITIES;
            case VOCABULARY -> A_SELECTION;
            case RELATION -> PROPERTY_INTO;
            case UNBOUNDED -> ANY;
        });
        qids.setText(String.join(" ", shown.qids()));
        relationPid.setText(shown.relationPid());
        includeDescendants.setSelected(shown.includeDescendants());
        if (shown.kind() == EntityBound.Kind.VOCABULARY) {
            select(vocabulary, shown.selectionName());
        }
        showValueForMode();
    }

    /** What the controls currently say, as one value — never two that could compete. */
    EntityBound bound() {
        String chosen = selected(mode);
        if (THESE_ENTITIES.equals(chosen)) return EntityBound.explicit(typedQids());
        if (A_SELECTION.equals(chosen)) {
            return EntityBound.vocabulary(selected(vocabulary));
        }
        if (PROPERTY_INTO.equals(chosen)) {
            List<String> typed = typedQids();
            String pid = relationPid.getText() == null ? "" : relationPid.getText().trim();
            // Every QID and the property the reader actually chose. This used to build
            // instancesOf(first) — P31, one target, no closure — so a bound saying
            // "subclasses of these three" came back as "instances of that one".
            return typed.isEmpty() || !pid.matches("(?i)P\\d+")
                    ? EntityBound.unbounded()
                    : EntityBound.relation(pid, typed, includeDescendants.isSelected());
        }
        return EntityBound.unbounded();
    }

    EntityBound draftBound() {
        String chosen = selected(mode);
        if (THESE_ENTITIES.equals(chosen) || PROPERTY_INTO.equals(chosen)) {
            if (typedQids().stream().anyMatch(qid -> !wikidata.WikidataIds.isQid(qid))) {
                throw new IllegalArgumentException("Use Wikidata QIDs for the entity condition.");
            }
        }
        EntityBound bound = bound();
        if (PROPERTY_INTO.equals(chosen) && !bound.bounded()) {
            throw new IllegalArgumentException("Enter a property and at least one QID for the entity condition.");
        }
        return bound;
    }

    private List<String> typedQids() {
        List<String> out = new ArrayList<>();
        for (String part : qids.getText().split("[,\\s]+")) {
            if (!part.isBlank()) out.add(part.trim());
        }
        return out;
    }

    private void showValueForMode() {
        String chosen = selected(mode);
        boolean viaProperty = PROPERTY_INTO.equals(chosen);
        qidRow.setVisible(viaProperty || THESE_ENTITIES.equals(chosen));
        vocabulary.setVisible(A_SELECTION.equals(chosen));
        relationControl.setVisible(viaProperty);
        includeDescendants.setVisible(viaProperty
                || descendantOptionForExplicitQids && THESE_ENTITIES.equals(chosen));
        qids.setToolTipText(viaProperty
                ? "The QIDs the property points INTO, separated by spaces or commas."
                : "QIDs, separated by spaces or commas.");
    }

    private static String selected(JComboBox<String> box) {
        Object value = box.getSelectedItem();
        return value == null ? "" : value.toString();
    }
}
