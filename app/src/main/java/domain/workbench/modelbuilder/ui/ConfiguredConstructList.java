package domain.workbench.modelbuilder.ui;

import domain.workbench.ui.AddRemoveList;

import javax.swing.BorderFactory;
import javax.swing.JComboBox;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A visible list of configured child constructs and an explicit way to add one.
 *
 * <p>The combo chooses only what the <em>Add</em> command will create. It never stands
 * in for the configured children. Selecting a configured row is inspection and chooses
 * what the detail editor and Remove command act on; it never changes the list.</p>
 */
final class ConfiguredConstructList<T, K> extends AddRemoveList<T> {
    private final JComboBox<K> kind = new JComboBox<>();
    private Function<K, T> factory = ignored -> null;
    private Consumer<T> beforeSelectionChanges = ignored -> { };
    private Consumer<T> selectionChanged = ignored -> { };
    private Runnable changed = () -> { };
    private boolean addingEnabled = true;
    private boolean updating;

    ConfiguredConstructList(String title) {
        super(true);
        setBorder(BorderFactory.createTitledBorder(title));
        chosen.setName("configured.constructs");
        kind.setName("configured.construct.kind");
        add.setName("configured.construct.add");
        remove.setName("configured.construct.remove");
        up.setName("configured.construct.up");
        down.setName("configured.construct.down");
        chosen.addListSelectionListener(event -> {
            if (event.getValueIsAdjusting() || updating) return;
            selectionChanged.accept(chosen.getSelectedValue());
            refreshButtons();
        });
        kind.addActionListener(event -> refreshButtons());
        add.addActionListener(event -> addSelectedKind());
        remove.addActionListener(event -> removeSelected());
        up.addActionListener(event -> moveSelected(-1));
        down.addActionListener(event -> moveSelected(1));

        specifier("Add:", kind);
        refreshButtons();
    }

    void kinds(List<K> values) {
        kind.removeAllItems();
        kind.addItem(null);
        if (values != null) values.forEach(kind::addItem);
        kind.setSelectedItem(null);
        refreshButtons();
    }

    void factory(Function<K, T> value) {
        factory = value == null ? ignored -> null : value;
    }

    void beforeSelectionChanges(Consumer<T> value) {
        beforeSelectionChanges = value == null ? ignored -> { } : value;
    }

    void selectionChanged(Consumer<T> value) {
        selectionChanged = value == null ? ignored -> { } : value;
    }

    void onChange(Runnable value) {
        changed = value == null ? () -> { } : value;
    }

    void describe(Function<T, String> value) {
        chosen.setCellRenderer(labels(value));
    }

    void show(List<T> values) {
        updating = true;
        try {
            chosenModel.clear();
            if (values != null) values.forEach(chosenModel::addElement);
            if (!chosenModel.isEmpty()) chosen.setSelectedIndex(0);
        } finally {
            updating = false;
        }
        selectionChanged.accept(chosen.getSelectedValue());
        refreshButtons();
    }

    List<T> values() {
        return List.copyOf(rows());
    }

    T selected() { return chosen.getSelectedValue(); }

    List<T> valuesWithSelected(T value) {
        int index = chosen.getSelectedIndex();
        if (index < 0 || value == null) return values();
        var result = new java.util.ArrayList<>(values());
        result.set(index, value);
        return List.copyOf(result);
    }

    void selectIndex(int index) {
        if (index < 0 || index >= chosenModel.size()) return;
        chosen.setSelectedIndex(index);
        chosen.ensureIndexIsVisible(index);
    }

    void selectValue(T value) {
        for (int index = 0; index < chosenModel.size(); index++) {
            if (java.util.Objects.equals(chosenModel.get(index), value)) {
                selectIndex(index);
                return;
            }
        }
    }

    /** Availability of the explicit Add command. Existing children remain inspectable
     *  and removable when the current owner shape cannot accept another child. */
    void allowAdding(boolean value) {
        addingEnabled = value;
        kind.setEnabled(value);
        refreshButtons();
    }

    void add(K value) {
        kind.setSelectedItem(value);
        addSelectedKind();
    }

    void replaceSelected(T value) {
        int index = chosen.getSelectedIndex();
        if (index < 0 || value == null) return;
        updating = true;
        try {
            chosenModel.set(index, value);
            chosen.setSelectedIndex(index);
        } finally {
            updating = false;
        }
    }

    private void addSelectedKind() {
        @SuppressWarnings("unchecked") K selectedKind = (K) kind.getSelectedItem();
        if (selectedKind == null) return;
        beforeSelectionChanges.accept(chosen.getSelectedValue());
        T value = factory.apply(selectedKind);
        if (value == null) return;
        chosenModel.addElement(value);
        selectIndex(chosenModel.size() - 1);
        kind.setSelectedItem(null);
        changed.run();
    }

    private void removeSelected() {
        int index = chosen.getSelectedIndex();
        if (index < 0) return;
        beforeSelectionChanges.accept(chosen.getSelectedValue());
        chosenModel.remove(index);
        if (!chosenModel.isEmpty()) selectIndex(Math.min(index, chosenModel.size() - 1));
        else selectionChanged.accept(null);
        refreshButtons();
        changed.run();
    }

    /** The children are an ordered list: their order is authored (written back with the
     *  rest of the list on Apply), and a child's place in it is how the action tree
     *  identifies it. Moving keeps the same child selected. */
    private void moveSelected(int by) {
        int index = chosen.getSelectedIndex();
        int target = index + by;
        if (index < 0 || target < 0 || target >= chosenModel.size()) return;
        beforeSelectionChanges.accept(chosen.getSelectedValue());
        updating = true;
        try {
            moveRow(index, target);
        } finally {
            updating = false;
        }
        refreshButtons();
        changed.run();
    }

    private void refreshButtons() {
        enableActions(addingEnabled && kind.getSelectedItem() != null, true, true);
    }
}
