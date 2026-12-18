package domain.workbench.ui;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** A visible list whose selected row is the target of Remove or a move. */
public abstract class AddRemoveList<T> extends JPanel {
    protected final DefaultListModel<T> chosenModel = new DefaultListModel<>();
    protected final JList<T> chosen = new JList<>(chosenModel);
    protected final JButton add = new JButton("Add");
    protected final JButton remove = new JButton("Remove");
    protected final JButton up = new JButton("Up");
    protected final JButton down = new JButton("Down");
    private final JScrollPane chosenScroll = new JScrollPane(chosen);
    private final JPanel controls = new JPanel(new BorderLayout(4, 0));
    private final JLabel specifierLabel = new JLabel();
    private JComponent specifier;

    protected AddRemoveList(boolean ordered) {
        super(new BorderLayout(4, 4));
        chosen.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        chosen.setVisibleRowCount(4);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING, 4, 0));
        buttons.add(add);
        buttons.add(remove);
        if (ordered) {
            buttons.add(up);
            buttons.add(down);
        }
        controls.add(buttons, BorderLayout.EAST);
        add(chosenScroll, BorderLayout.CENTER);
        add(controls, BorderLayout.SOUTH);
    }

    /** Optional input for Add. Its width cannot displace the list. */
    protected final void specifier(String label, JComponent input) {
        specifier = input;
        specifierLabel.setText(label);
        specifierLabel.setLabelFor(input);
        controls.add(specifierLabel, BorderLayout.WEST, 0);
        controls.add(input, BorderLayout.CENTER, 1);
    }

    /** Give the available choices the main area when the input is itself a list. */
    protected final void primarySpecifier(String label, JComponent input, int chosenRows) {
        var choices = new JPanel(new BorderLayout(0, 4));
        specifierLabel.setText(label);
        specifierLabel.setLabelFor(input);
        choices.add(specifierLabel, BorderLayout.NORTH);
        choices.add(input, BorderLayout.CENTER);
        specifier = choices;

        chosen.setVisibleRowCount(chosenRows);
        var selection = new JPanel(new BorderLayout(0, 4));
        selection.add(chosenScroll, BorderLayout.CENTER);
        selection.add(controls, BorderLayout.SOUTH);
        add(choices, BorderLayout.CENTER);
        add(selection, BorderLayout.SOUTH);
    }

    protected final void chosenListTitle(String title) {
        chosenScroll.setBorder(BorderFactory.createTitledBorder(title));
        chosen.getAccessibleContext().setAccessibleName(title);
    }

    protected final void showSpecifier(boolean visible) {
        specifierLabel.setVisible(visible);
        if (specifier != null) specifier.setVisible(visible);
    }

    protected final void enableActions(boolean canAdd, boolean canRemove, boolean canMove) {
        int index = chosen.getSelectedIndex();
        add.setEnabled(canAdd);
        remove.setEnabled(canRemove && index >= 0);
        up.setEnabled(canMove && index > 0);
        down.setEnabled(canMove && index >= 0 && index < chosenModel.size() - 1);
    }

    protected final List<T> rows() {
        List<T> values = new ArrayList<>(chosenModel.size());
        for (int i = 0; i < chosenModel.size(); i++) values.add(chosenModel.get(i));
        return values;
    }

    protected final void moveRow(int index, int target) {
        chosenModel.add(target, chosenModel.remove(index));
        chosen.setSelectedIndex(target);
        chosen.ensureIndexIsVisible(target);
    }

    protected static <T> DefaultListCellRenderer labels(Function<T, String> describe) {
        Function<T, String> text = describe == null ? String::valueOf : describe;
        return new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                @SuppressWarnings("unchecked") T item = (T) value;
                setText(item == null ? " " : text.apply(item));
                return this;
            }
        };
    }
}
