package domain.workbench.ui;

import javax.swing.JButton;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import java.awt.Component;
import java.awt.Container;
import java.util.Arrays;
import java.util.List;

public final class FieldReadingMenus {
    private FieldReadingMenus() { }

    public static JButton select(Container root, String datasource, String operation) {
        JButton readsFrom = readsFrom(root);
        items(readsFrom, datasource).stream()
                .filter(item -> operation.equals(item.getText())).findFirst().orElseThrow().doClick();
        return readsFrom;
    }

    public static List<JMenuItem> items(JButton readsFrom, String datasource) {
        JMenu group = Arrays.stream(readsFrom.getComponentPopupMenu().getComponents())
                .filter(JMenu.class::isInstance).map(JMenu.class::cast)
                .filter(menu -> datasource.equals(menu.getText())).findFirst().orElseThrow();
        return Arrays.stream(group.getMenuComponents()).map(JMenuItem.class::cast).toList();
    }

    public static OrderedChoiceList<String> infoboxKeys(Container root) {
        return choices(root, "field.source.infobox-key");
    }

    @SuppressWarnings("unchecked")
    public static <T> OrderedChoiceList<T> choices(Container root, String name) {
        Container editor = namedChoices(root, name);
        if (editor == null) throw new AssertionError("Missing source choice editor " + name);
        return (OrderedChoiceList<T>) editor;
    }

    private static Container namedChoices(Container root, String name) {
        for (Component component : root.getComponents()) {
            if (component instanceof OrderedChoiceList<?> list && name.equals(list.getName())) {
                return list;
            }
            if (component instanceof Container child) {
                Container found = namedChoices(child, name);
                if (found != null) return found;
            }
        }
        return null;
    }

    public static JButton readsFrom(Container root) {
        for (Component component : root.getComponents()) {
            if (component instanceof JButton button && "field.source.reads-from".equals(button.getName())) {
                return button;
            }
            if (component instanceof Container child) {
                JButton found = readsFrom(child);
                if (found != null) return found;
            }
        }
        return null;
    }
}
