package domain.workbench.ui;

import objectview.Viewable;

import javax.swing.JComponent;
import javax.swing.JTabbedPane;
import javax.swing.plaf.basic.BasicTabbedPaneUI;
import java.awt.Graphics;
import java.awt.Component;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.List;

/**
 * A result deck whose navigation is owned by {@link WorkbenchActionResultNavigator}.
 *
 * <p>It deliberately keeps the {@link JTabbedPane} selection model and component API used
 * by existing result producers, but paints no second horizontal tab navigator. The action
 * tree is the one visible route between result views.</p>
 */
public final class WorkbenchResultViews extends JTabbedPane {
    private final Map<Component, Runnable> initializers = new IdentityHashMap<>();
    private final Map<Component, List<Viewable>> resultMembers = new IdentityHashMap<>();

    public WorkbenchResultViews() {
        setName("workbench.result.views");
    }

    /** Adds a result and the exact records it presents as members of its outline group. */
    public void addResultTab(String title, List<? extends Viewable> members, JComponent view) {
        addTab(title, view);
        resultMembers.put(view, List.copyOf(members));
    }

    List<Viewable> membersAt(int index) {
        return resultMembers.get(getComponentAt(index));
    }

    public void addLazyTab(String title, JComponent view, Runnable initialize) {
        initializers.put(view, initialize);
        addTab(title, view);
    }

    void revealTab(int index) {
        if (index < 0) return;
        setSelectedIndex(index);
        Runnable initialize = initializers.remove(getComponentAt(index));
        if (initialize != null) initialize.run();
    }

    @Override public void removeTabAt(int index) {
        Component view = getComponentAt(index);
        resultMembers.remove(view);
        initializers.remove(view);
        super.removeTabAt(index);
    }

    @Override public void updateUI() {
        setUI(new TablessUi());
    }

    private static final class TablessUi extends BasicTabbedPaneUI {
        @Override protected int calculateTabAreaHeight(
                int placement, int horizontalRuns, int maximumTabHeight) {
            return 0;
        }

        @Override protected int calculateTabAreaWidth(
                int placement, int verticalRuns, int maximumTabWidth) {
            return 0;
        }

        @Override protected void paintTabArea(Graphics graphics,
                int placement, int selectedIndex) {
            // The workbench tree paints the result navigation.
        }
    }
}
