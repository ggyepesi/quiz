package domain.workbench.ui;

import javax.swing.JButton;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** A single chooser whose menu groups related values under named headings. */
public final class GroupedChoiceButton<T> extends JButton {
    private final Map<T, String> captions = new LinkedHashMap<>();
    private final Map<String, JMenu> groups = new LinkedHashMap<>();
    private final JPopupMenu menu = new JPopupMenu();
    private T selected;
    private Runnable changed = () -> { };

    public GroupedChoiceButton() {
        setComponentPopupMenu(menu);
        addActionListener(event -> menu.show(this, 0, getHeight()));
        setSelectedItem(null);
    }

    public void addChoice(String group, T choice, String label) {
        captions.put(choice, group.isBlank() ? label : group + " — " + label);
        var item = new JMenuItem(label);
        item.addActionListener(event -> {
            if (isEnabled() && !Objects.equals(selected, choice)) {
                setSelectedItem(choice);
                changed.run();
            }
        });
        if (group.isBlank()) menu.add(item);
        else groups.computeIfAbsent(group, title -> {
            var branch = new JMenu(title);
            menu.add(branch);
            return branch;
        }).add(item);
    }

    public T getSelectedItem() { return selected; }

    public void clearChoices() {
        captions.clear();
        groups.clear();
        menu.removeAll();
        setSelectedItem(null);
    }

    public void setSelectedItem(T choice) {
        selected = choice;
        setText(captions.getOrDefault(choice, "Choose a source") + " ▾");
    }

    public void onChange(Runnable changed) { this.changed = changed; }
}
