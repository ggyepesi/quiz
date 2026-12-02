package domain.workbench.execution.ui;

import domain.build.ConfigurationPaths;
import domain.datasource.api.BindingScope;
import domain.workbench.ui.TreeAndDetailPanel;
import objectview.utils.BrowserLauncher;
import process.swing.Dialogs;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Point;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;

/** A class-and-field outline opens short paths with links to their dependencies. */
final class ConfigurationPathsView extends JPanel {
    private final TreeAndDetailPanel<Object> graph =
            new TreeAndDetailPanel<>("configuration.paths", "Configuration paths");
    private final JPanel detail = new JPanel(new BorderLayout());
    private final ConfigurationPaths paths;
    private final Function<String, String> labels;
    private final Function<String, String> propertyNames;

    record MembershipPolicy(ConfigurationPaths.Destination destination) { }
    private record Fields(String className) { }

    ConfigurationPathsView(ConfigurationPaths paths, Function<String, String> labels,
                           Function<String, String> propertyNames, Runnable back) {
        super(new BorderLayout());
        this.paths = paths;
        this.labels = labels;
        this.propertyNames = propertyNames;
        var toolbar = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var returnToIndex = new JButton("Back");
        returnToIndex.setName("configuration.paths.back");
        returnToIndex.addActionListener(event -> back.run());
        toolbar.add(returnToIndex);
        add(toolbar, BorderLayout.NORTH);
        add(graph, BorderLayout.CENTER);

        var classes = new LinkedHashMap<String, List<ConfigurationPaths.Path>>();
        for (var path : paths.paths()) {
            classes.computeIfAbsent(path.destination().className(), ignored -> new ArrayList<>()).add(path);
        }
        graph.replaceRoots(classes.entrySet().stream().map(entry ->
                classBranch(entry.getKey(), entry.getValue())).toList());
        graph.setSelectionListener(selection -> show(selection.id(), selection.caption()));
        if (!classes.isEmpty()) graph.select(classes.keySet().iterator().next());
    }

    private TreeAndDetailPanel.Branch<Object> classBranch(String name, List<ConfigurationPaths.Path> classPaths) {
        var classSettings = new ArrayList<TreeAndDetailPanel.Branch<Object>>();
        var fields = new ArrayList<TreeAndDetailPanel.Branch<Object>>();
        for (var path : classPaths) {
            if (path.destination().scope() == BindingScope.FIELD_VALUE) fields.add(branch(path));
            else classSettings.add(branch(path));
        }
        if (!fields.isEmpty()) {
            classSettings.add(new TreeAndDetailPanel.Branch<>(new Fields(name), "Fields", detail, fields));
        }
        return new TreeAndDetailPanel.Branch<>(name, name, detail, classSettings);
    }

    private TreeAndDetailPanel.Branch<Object> branch(ConfigurationPaths.Path path) {
        var children = new ArrayList<TreeAndDetailPanel.Branch<Object>>();
        path.graphs().forEach(producer -> children.add(
                new TreeAndDetailPanel.Branch<>(producer, producer.graph().name(), detail)));
        path.rules().forEach(rule -> children.add(new TreeAndDetailPanel.Branch<>(rule,
                rule.datasource() + " — " + rule.pathCaption(labels), detail)));
        if (!path.membershipPolicy().isBlank()) {
            children.add(new TreeAndDetailPanel.Branch<>(new MembershipPolicy(path.destination()),
                    "Membership policy", detail));
        }
        return new TreeAndDetailPanel.Branch<>(path.destination(), path.destination().section(), detail, children);
    }

    void select(Object node) {
        selectNode(node);
        graph.tree().requestFocusInWindow();
    }

    private void selectNode(Object node) {
        graph.select(node);
        if (SwingUtilities.getAncestorOfClass(JViewport.class, graph.tree()) instanceof JViewport viewport) {
            viewport.setViewPosition(new Point(0, viewport.getViewPosition().y));
        }
    }

    private void show(Object id, String caption) {
        var content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        if (id instanceof ConfigurationPaths.Rule rule) {
            ruleDetails(content, rule);
        } else if (id instanceof ConfigurationPaths.Destination destination) {
            var path = paths.path(destination);
            text(content, destination.caption() + "\n\n" + path.overview(labels));
            if (path.graphs().isEmpty() && path.rules().isEmpty()) text(content, "No datasource rules listed here.");
        } else if (id instanceof ConfigurationPaths.GraphProducer producer) {
            text(content, caption + "\n\n" + producer.description(propertyNames, labels));
            link(content, "Uses ", producer.start());
        } else if (id instanceof MembershipPolicy policy) {
            text(content, policy.destination().caption() + "\n\n" + paths.path(policy.destination()).membershipPolicy());
        } else if (id instanceof Fields fields) {
            text(content, fields.className() + " → Fields\n\nChoose a field to inspect its rules.");
        } else {
            text(content, caption + "\n\nChoose a population or field to inspect its rules.\n\n"
                    + "This preview uses the saved configuration. Links to the editors and individual saved evidence "
                    + "are planned.");
        }
        var body = new JPanel(new BorderLayout());
        body.add(content, BorderLayout.NORTH);
        var scroll = new JScrollPane(body);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        detail.removeAll();
        detail.add(scroll, BorderLayout.CENTER);
        detail.revalidate();
        detail.repaint();
    }

    private void ruleDetails(JPanel content, ConfigurationPaths.Rule rule) {
        text(content, rule.destination().caption() + "\n\n" + rule.caption(labels) + "\n\n" + rule.description(labels));
        rule.inputs().forEach(input -> link(content, "Uses ", input));
        if (rule.destination().scope() == BindingScope.SOURCE_CORRESPONDENCE) {
            paths.rules().stream().filter(candidate -> candidate.inputs().contains(rule.destination()))
                    .map(ConfigurationPaths.Rule::destination).distinct()
                    .forEach(destination -> link(content, "Used by ", destination));
        }
        var policy = new MembershipPolicy(rule.destination());
        if (graph.contains(policy)) button(content, "Membership policy", () -> selectNode(policy));
        var reviewed = rule.item().mapping().reviewed();
        if (reviewed != null && !reviewed.admission().source().recordUrl().isBlank()) {
            button(content, "Open source for " + reviewed.memberName(),
                    () -> BrowserLauncher.open(reviewed.admission().source().recordUrl()));
        }
    }

    private void link(JPanel content, String prefix, ConfigurationPaths.Destination destination) {
        if (destination != null && graph.contains(destination)) {
            button(content, prefix + destination.caption(), () -> selectNode(destination));
        }
    }

    private static void button(JPanel content, String caption, Runnable action) {
        var button = new JButton(caption);
        button.setAlignmentX(Component.LEFT_ALIGNMENT);
        button.addActionListener(event -> action.run());
        content.add(button);
    }

    private static void text(JPanel content, String value) {
        JComponent text = Dialogs.wrapped(value);
        text.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(text);
    }
}
