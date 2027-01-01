package domain.workbench.ui;

import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * A list of chosen items with Add and Remove. Callers supply the available choices
 * or provide their own picker through {@link #chooseUsing(String, Runnable)}.
 *
 * <p>Written three times before this — the identity key, an aggregate's grouping pairs,
 * a class's contextual representations — and each copy carried the same two defects,
 * because both follow from using a Swing control's SELECTION as configuration.
 *
 * <p><b>Clicking a row is inspection.</b> A multi-select list replaces its selection on a
 * plain click, so clicking one row to read it deselected every other, and applying wrote
 * the class with only that one. On Nobel that turned a two-part key into a one-part key,
 * silently, from a click that looked like looking. Here the list HOLDS the choice;
 * selecting a row only says what Remove and the move buttons would act on.
 *
 * <p><b>Nothing chosen is a state.</b> A JComboBox selects its first item the moment one
 * is added, so Add acted on something nobody had picked — after removing a pair, the box
 * showed it again and Add put it straight back. The dropdown defaults to an empty choice.
 * A visible list can instead highlight its first row without adding it.
 *
 * @param <T> what is being chosen; its {@code toString} is what the reader sees
 */
public final class OrderedChoiceList<T> extends AddRemoveList<T> {

    private final DefaultComboBoxModel<T> options = new DefaultComboBoxModel<>();
    private final JComboBox<T> available;
    private final JList<T> availableList;
    private final UnaryOperator<T> newOccurrence;
    private final Function<T, ?> uniqueKey;
    private final Comparator<? super T> availableOrder;
    private Runnable browse;
    private Runnable onChange = () -> { };

    /**
     * @param ordered whether position carries meaning. It does for an identity key —
     *                an identifier joins a key's values IN order — and does not for a
     *                set, where offering Up and Down would imply a difference there is
     *                none of.
     */
    public OrderedChoiceList(boolean ordered) {
        this(ordered, UnaryOperator.identity(), Function.identity());
    }

    /** Keeps the available choices in view and lets Add take several at once. */
    public OrderedChoiceList(String availableLabel, String chosenLabel) {
        this(availableLabel, chosenLabel, null);
    }

    /** Orders the available choices, including choices returned by Remove. */
    public OrderedChoiceList(String availableLabel, String chosenLabel, Comparator<? super T> availableOrder) {
        this(false, UnaryOperator.identity(), Function.identity(), availableLabel, 8, availableOrder);
        chosenListTitle(chosenLabel);
    }

    /** Add creates an occurrence. A null key means a choice may be used repeatedly. */
    public OrderedChoiceList(boolean ordered, UnaryOperator<T> newOccurrence, Function<T, ?> uniqueKey) {
        this(ordered, newOccurrence, uniqueKey, "Available:", 0, null);
    }

    private OrderedChoiceList(boolean ordered, UnaryOperator<T> newOccurrence,
            Function<T, ?> uniqueKey, String availableLabel, int visibleRows, Comparator<? super T> availableOrder) {
        super(ordered);
        this.newOccurrence = newOccurrence;
        this.uniqueKey = uniqueKey;
        this.availableOrder = availableOrder;
        if (visibleRows > 0) {
            available = null;
            availableList = new JList<>(options);
            availableList.setName("available.choices");
            availableList.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
            availableList.setVisibleRowCount(visibleRows);
            availableList.getAccessibleContext().setAccessibleName(availableLabel);
            availableList.addListSelectionListener(event -> refreshEnablement());
            primarySpecifier(availableLabel, new JScrollPane(availableList), 3);
        } else {
            available = new JComboBox<>(options);
            availableList = null;
            available.addActionListener(event -> refreshEnablement());
            specifier(availableLabel, available);
        }
        chosen.addListSelectionListener(event -> refreshEnablement());
        add.addActionListener(event -> {
            if (browse != null) browse.run();
            else if (availableList != null) appendAll(availableList.getSelectedValuesList());
            else append(availableChoice());
        });
        remove.addActionListener(event -> removeSelected());
        up.addActionListener(event -> move(-1));
        down.addActionListener(event -> move(1));
        refreshEnablement();
    }

    /**
     * How a choice reads, in BOTH halves.
     *
     * <p>One rule, because the list and the chooser show the same things: describing them
     * only in the list is how a row and the entry that would add it came to read
     * differently — the same class named two ways in one control.
     */
    public void describe(Function<T, String> text) {
        var renderer = labels(text);
        chosen.setCellRenderer(renderer);
        if (availableList != null) availableList.setCellRenderer(renderer);
        else available.setRenderer(renderer);
    }

    public void title(String title) {
        setBorder(BorderFactory.createTitledBorder(title));
    }

    public void onChange(Runnable listener) {
        onChange = listener == null ? () -> { } : listener;
    }

    /** What is chosen, in order — the list's CONTENTS, never its selection. */
    public List<T> chosen() {
        return rows();
    }

    /**
     * Replaces both halves: what is chosen, and what remains addable.
     *
     * <p>For unique choices, anything already chosen is dropped from the offer. Repeatable
     * choices stay available because each occurrence is a separate row.
     */
    public void show(List<T> alreadyChosen, List<T> addable) {
        chosenModel.clear();
        if (alreadyChosen != null) alreadyChosen.forEach(chosenModel::addElement);
        options.removeAllElements();
        if (availableList == null) options.addElement(null);
        if (addable != null) {
            var candidates = addable.stream().filter(Objects::nonNull).filter(candidate -> !alreadyChosen(candidate));
            if (availableOrder != null) candidates = candidates.sorted(availableOrder);
            candidates.forEach(options::addElement);
        }
        resetAvailableSelection();
        refreshEnablement();
    }

    private T availableChoice() {
        return availableList == null ? available.getItemAt(available.getSelectedIndex())
                : availableList.getSelectedValue();
    }

    private void resetAvailableSelection() {
        if (availableList == null) {
            options.setSelectedItem(null);
        } else if (options.getSize() > 0) {
            availableList.setSelectedIndex(0);
            availableList.ensureIndexIsVisible(0);
        }
    }

    /**
     * Which edits a caller permits.
     */
    public enum Mode {
        /** Add, remove and reorder freely. */
        EDITABLE,
        /** The choices are fixed, but their order is editable. */
        REORDER_ONLY,
        /**
         * The contents are a DEFAULT that adding replaces. A Source class shows "source
         * identity" until a field key is chosen; removing it would leave the class with
         * no identity at all, which is not what the reader means by removing a default.
         */
        REPLACED_BY_ADDING,
        /** Supplied by production and not a choice — an owned part's owner plus site. */
        FIXED
    }

    private Mode mode = Mode.EDITABLE;
    private boolean editingEnabled = true;

    public void setEditingEnabled(boolean enabled) {
        editingEnabled = enabled;
        refreshEnablement();
    }

    public void mode(Mode value) {
        mode = value == null ? Mode.EDITABLE : value;
        chosen.setEnabled(mode != Mode.FIXED);
        boolean showMembershipControls = mode != Mode.REORDER_ONLY;
        add.setVisible(showMembershipControls);
        remove.setVisible(showMembershipControls);
        showSpecifier(showMembershipControls && browse == null);
        refreshEnablement();
    }

    /** Uses a separate picker when the available choices need their own view. */
    public void chooseUsing(String caption, Runnable picker) {
        browse = picker;
        add.setText(caption);
        mode(mode);
    }

    /** Displays one value. A choice replaces it. */
    public void chooseOneUsing(Runnable picker) {
        mode(Mode.REPLACED_BY_ADDING);
        chooseUsing(SourceChoicePicker.CHOOSE, picker);
        chosen.setVisibleRowCount(1);
        remove.setVisible(false);
    }

    /** Adds the value returned by a picker. */
    public void append(T candidate) {
        if (candidate != null) appendAll(List.of(candidate));
    }

    private void appendAll(List<T> candidates) {
        boolean changed = false;
        for (T candidate : candidates) {
            if (alreadyChosen(candidate)) continue;
            // The default is replaced by the first real choice.
            if (!changed && mode == Mode.REPLACED_BY_ADDING) chosenModel.clear();
            chosenModel.addElement(newOccurrence.apply(candidate));
            if (uniqueKey.apply(candidate) != null) options.removeElement(candidate);
            changed = true;
        }
        if (!changed) return;
        chosen.ensureIndexIsVisible(chosenModel.size() - 1);
        resetAvailableSelection();
        refreshEnablement();
        onChange.run();
    }

    private void removeSelected() {
        int index = chosen.getSelectedIndex();
        if (index < 0) return;
        T removed = chosenModel.remove(index);
        if (browse == null && uniqueKey.apply(removed) != null && !alreadyChosen(removed)) {
            if (availableOrder == null) {
                options.addElement(removed);
            } else {
                int position = 0;
                while (position < options.getSize() && availableOrder.compare(options.getElementAt(position), removed) <= 0) {
                    position++;
                }
                options.insertElementAt(removed, position);
            }
            if (availableList != null && availableList.isSelectionEmpty()) resetAvailableSelection();
        }
        refreshEnablement();
        onChange.run();
    }

    private void move(int by) {
        int index = chosen.getSelectedIndex();
        int target = index + by;
        if (index < 0 || target < 0 || target >= chosenModel.size()) return;
        moveRow(index, target);
        onChange.run();
    }

    private boolean alreadyChosen(T candidate) {
        Object key = uniqueKey.apply(candidate);
        if (key == null) return false;
        for (int i = 0; i < chosenModel.size(); i++) {
            if (key.equals(uniqueKey.apply(chosenModel.get(i)))) return true;
        }
        return false;
    }

    /** Every button says whether it can do anything, before it is pressed. */
    private void refreshEnablement() {
        boolean modifiable = editingEnabled && mode == Mode.EDITABLE;
        boolean reorderable = editingEnabled && (mode == Mode.EDITABLE || mode == Mode.REORDER_ONLY);
        boolean addable = editingEnabled && (mode == Mode.EDITABLE || mode == Mode.REPLACED_BY_ADDING);
        if (availableList != null) availableList.setEnabled(addable);
        else available.setEnabled(addable);
        enableActions(addable && (browse != null || availableChoice() != null),
                modifiable, reorderable);
    }
}
