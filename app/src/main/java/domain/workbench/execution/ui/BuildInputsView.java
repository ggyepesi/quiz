package domain.workbench.execution.ui;

import domain.build.ConfigurationPaths;

import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeSelectionModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * An index of datasource inputs: datasource, class, the destination it supplies, then one link per
 * configured contribution. Activating a link opens the corresponding configuration rule.
 */
final class BuildInputsView extends JPanel {
    private static final String DIAGRAM = "diagram";
    private static final String INDEX = "index";
    private static final String PATHS = "paths";
    private final CardLayout layout = new CardLayout();
    private final ConfigurationPathsView details;
    private String returnTo = DIAGRAM;

    BuildInputsView(ConfigurationGraphOverview overview, ConfigurationPaths paths,
            Map<String, String> labels, Map<String, String> propertyNames) {
        setLayout(layout);
        Function<String, String> names = id -> labels.getOrDefault(id, id);
        details = new ConfigurationPathsView(paths, names, pid -> propertyNames.getOrDefault(pid, ""),
                () -> layout.show(this, returnTo));
        add(new ConfigurationGraphView(overview, () -> layout.show(this, INDEX),
                node -> openPath(node, DIAGRAM)), DIAGRAM);
        var index = new JPanel(new BorderLayout());
        var tree = new JTree(new DefaultTreeModel(indexNodes(paths, names)));
        tree.setName("build.inputs.links");
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        // Open on the datasources' classes; their destinations and links stay folded.
        for (int row = tree.getRowCount() - 1; row >= 0; row--) tree.expandRow(row);
        index.add(new JScrollPane(tree), BorderLayout.CENTER);

        var open = new JButton("Open configuration path");
        open.setName("build.inputs.open-path");
        open.setEnabled(false);
        tree.addTreeSelectionListener(event -> open.setEnabled(selectedRule(tree) != null));
        open.addActionListener(event -> {
            var rule = selectedRule(tree);
            if (rule == null) return;
            openPath(rule, INDEX);
        });
        tree.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "openConfigurationPath");
        tree.getActionMap().put("openConfigurationPath", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { open.doClick(); }
        });
        tree.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2 && tree.getPathForLocation(event.getX(), event.getY()) != null) {
                    open.doClick();
                }
            }
        });
        var browse = new JButton("Back to configuration graph");
        browse.addActionListener(event -> layout.show(this, DIAGRAM));
        var controls = new JPanel(new FlowLayout(FlowLayout.LEADING));
        controls.add(open);
        controls.add(browse);
        index.add(controls, BorderLayout.SOUTH);
        add(index, INDEX);
        add(details, PATHS);
    }

    private void openPath(Object node, String origin) {
        returnTo = origin;
        layout.show(this, PATHS);
        details.select(node);
    }

    private record Link(String caption, ConfigurationPaths.Rule rule) {
        @Override public String toString() { return caption; }
    }

    private static ConfigurationPaths.Rule selectedRule(JTree tree) {
        if (tree.getLastSelectedPathComponent() instanceof DefaultMutableTreeNode node
                && node.getUserObject() instanceof Link link) {
            return link.rule();
        }
        return null;
    }

    private static DefaultMutableTreeNode indexNodes(ConfigurationPaths paths, Function<String, String> labels) {
        var root = new DefaultMutableTreeNode();
        var datasources = new LinkedHashMap<String, DefaultMutableTreeNode>();
        var classes = new LinkedHashMap<DefaultMutableTreeNode, Map<String, DefaultMutableTreeNode>>();
        var destinations = new LinkedHashMap<DefaultMutableTreeNode,
                Map<ConfigurationPaths.Destination, DefaultMutableTreeNode>>();
        for (var rule : paths.rules()) {
            var datasource = datasources.computeIfAbsent(rule.datasource(), name -> add(root, name));
            var byClass = classes.computeIfAbsent(datasource, ignored -> new LinkedHashMap<>());
            var owner = byClass.computeIfAbsent(rule.destination().className(), name -> add(datasource, name));
            var destination = destinations.computeIfAbsent(owner, ignored -> new LinkedHashMap<>())
                    .computeIfAbsent(rule.destination(), target -> add(owner, target.section()));
            add(destination, new Link(rule.caption(labels), rule));
        }
        return root;
    }

    private static DefaultMutableTreeNode add(DefaultMutableTreeNode parent, Object value) {
        var child = new DefaultMutableTreeNode(value);
        parent.add(child);
        return child;
    }
}
