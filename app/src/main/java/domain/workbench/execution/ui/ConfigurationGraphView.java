package domain.workbench.execution.ui;

import domain.build.BuildSources;
import graphview.InteractiveGraphView;
import objectview.utils.swing.WrapLayout;
import process.swing.Dialogs;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.HierarchyEvent;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;

/** The graph, its controls and the explanation of the selected connection. */
final class ConfigurationGraphView extends JPanel {
    static final String TITLE = "Configuration graph";

    private final InteractiveGraphView graph = InteractiveGraphView.diagram();
    private final ConfigurationGraphOverview overview;
    private final Consumer<Object> openPath;
    private final ConfigurationGraphOverview.View overviewView;
    private final Deque<String> focusedClasses = new ArrayDeque<>();
    private final JLabel disclosureHint = new JLabel("Click + on a class to show its fields.");
    private ConfigurationGraphOverview.View view;
    private JDialog explanation;

    ConfigurationGraphView(ConfigurationGraphOverview overview, Runnable showDatasourceIndex,
            Consumer<Object> openPath) {
        super(new BorderLayout());
        this.overview = overview;
        this.openPath = openPath;
        overviewView = overview.overview();
        view = overviewView;
        graph.setName("configuration.graph.diagram");
        graph.onActivated(this::inspect);
        graph.onDisclosure(this::toggleFields);
        graph.model(view.model());

        var controls = new JPanel(new WrapLayout(FlowLayout.LEADING, 5, 5));
        var index = new JButton(BuildSources.TITLE);
        index.setName("configuration.graph.datasource-index");
        index.addActionListener(event -> showDatasourceIndex.run());
        var fit = new JButton("Fit graph");
        fit.addActionListener(event -> graph.refresh());
        var help = new JButton("Graph controls…");
        help.addActionListener(event -> Dialogs.showMessage(this, """
                Click a box or arrow to open its explanation. When an explanation has an Open configuration path button, use it to inspect the corresponding saved rule.

                Click + on a class to focus on its fields and their direct connections. You can use + again on a connected class. Click − on the focused class to return to the previous view.

                In the overview, click a summary arrow to read the connections of folded fields.

                Drag the background to pan, scroll to zoom, or choose Fit graph to see the whole diagram. In Unified Workbench, use To window in the Configuration graph tab for more space.

                Use the left mouse button for graph controls. Right-click leaves the view in place.
                """, "Graph controls", JOptionPane.INFORMATION_MESSAGE));
        controls.add(index);
        controls.add(fit);
        controls.add(help);
        if (!overview.foldableClasses().isEmpty()) controls.add(disclosureHint);
        add(controls, BorderLayout.NORTH);
        add(graph, BorderLayout.CENTER);
        addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !isShowing()
                    && explanation != null) {
                explanation.dispose();
                explanation = null;
            }
        });
    }

    @Override public void removeNotify() {
        super.removeNotify();
        // Moving the graph between the panel and its window reattaches it in the same event.
        SwingUtilities.invokeLater(() -> {
            if (!isDisplayable()) graph.close();
        });
    }

    private void toggleFields(String node) {
        if (!view.details().containsKey(node) || !overview.foldableClasses().contains(node)) return;
        if (explanation != null) explanation.setVisible(false);
        if (node.equals(focusedClasses.peek())) {
            focusedClasses.pop();
            view = focusedClasses.isEmpty() ? overviewView : overview.focus(focusedClasses.peek());
            graph.popModel(view.model(), 1);
        } else if (focusedClasses.contains(node)) {
            // Following + back to a class already on the trail returns to that earlier focus.
            int levels = 0;
            while (!node.equals(focusedClasses.peek())) {
                focusedClasses.pop();
                levels++;
            }
            view = overview.focus(node);
            graph.popModel(view.model(), levels);
        } else {
            focusedClasses.push(node);
            view = overview.focus(node);
            graph.pushModel(view.model());
        }
        disclosureHint.setText(focusedClasses.isEmpty() ? "Click + on a class to show its fields."
                : "Click − on " + focusedClasses.peek() + " to go back.");
    }

    private void inspect(String element) {
        var detail = view.details().get(element);
        if (detail == null || !isShowing()) return;
        if (explanation == null) {
            explanation = Dialogs.workbenchToolWindow(SwingUtilities.getWindowAncestor(this), detail.title());
            explanation.setSize(610, 380);
            explanation.setLocationRelativeTo(this);
        }
        explanation.setTitle(detail.title());
        var content = new JPanel(new BorderLayout(0, 8));
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
        var scroll = new JScrollPane(Dialogs.wrapped(detail.explanation()));
        scroll.setBorder(null);
        content.add(scroll, BorderLayout.CENTER);
        if (detail.path() != null) {
            var footer = new JPanel(new FlowLayout(FlowLayout.TRAILING));
            var open = new JButton("Open configuration path");
            open.addActionListener(event -> {
                explanation.setVisible(false);
                openPath.accept(detail.path());
            });
            footer.add(open);
            content.add(footer, BorderLayout.SOUTH);
        }
        explanation.setContentPane(content);
        explanation.setVisible(true);
        explanation.toFront();
    }
}
