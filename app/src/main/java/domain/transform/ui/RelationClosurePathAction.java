package domain.transform.ui;

import domain.transform.RelationClosureGroup;
import graphview.InteractiveGraphView;
import objectview.Viewable;
import objectview.group.ViewableGroup;
import process.swing.Dialogs;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.ScrollPaneConstants;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.List;

/** Inspect the retained path to a selected member of a relation-closure group. */
public final class RelationClosurePathAction {
    private final Component owner;
    private final TransformController controller;
    private final JButton button = new JButton("Show path to selected instance…");
    private RelationClosureGroup closure;
    private Viewable target;

    public RelationClosurePathAction(Component owner, TransformController controller) {
        this.owner = owner;
        this.controller = controller;
        button.addActionListener(event -> show());
        update(null, List.of());
    }

    public JButton button() { return button; }

    public void update(ViewableGroup<?> group, List<Viewable> selected) {
        closure = group instanceof RelationClosureGroup relation ? relation : null;
        String unavailable = closure == null ? null : closurePathUnavailable(closure, selected);
        target = closure != null && unavailable == null ? selected.getFirst() : null;
        button.setVisible(closure != null);
        button.setEnabled(target != null);
        button.setToolTipText(unavailable == null
                ? "Show the shortest stored-instance path from this group's seed"
                : unavailable);
    }

    private void show() {
        if (target == null) return;
        var path = closure.relationPathTo(target);
        if (path.isEmpty()) return;
        var graph = new InteractiveGraphView();
        JPanel content = new JPanel(new BorderLayout(4, 4));
        content.add(new JLabel(closurePathHeader(closure, path, target)), BorderLayout.NORTH);
        content.add(relationClosurePathView(controller, closure, path, graph), BorderLayout.CENTER);
        JDialog dialog = Dialogs.workbenchToolWindow(Dialogs.owner(owner),
                "Path to " + target.getDisplayName());
        dialog.setContentPane(content);
        dialog.setSize(1120, 780);
        dialog.setLocationRelativeTo(owner);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                graph.close();
            }
        });
        dialog.setVisible(true);
    }

    /** Why the path cannot be shown for this selection, or null when it can. A disabled
     *  command says what would enable it. */
    static String closurePathUnavailable(RelationClosureGroup closure,
                                         List<Viewable> selected) {
        if (selected == null || selected.isEmpty()) {
            return "Select one instance of this group to show its path";
        }
        if (selected.size() > 1) return "Select a single instance to show its path";
        if (closure.relationPathTo(selected.getFirst()).isEmpty()) {
            return selected.getFirst().getDisplayName() + " is not reached by this group";
        }
        return null;
    }

    /** Path, timeline and instances are views of one retained path. Domain instances
     * keep the same ObjectView cards, schemas, links, search and field configuration. */
    static JComponent relationClosurePathView(
            TransformController controller,
            RelationClosureGroup closure,
            RelationClosureGroup.RelationPath path,
            InteractiveGraphView graph) {
        graph.model(RelationClosurePathProjection.graph(path));
        graph.setMinimumSize(new Dimension(320, 220));

        List<Viewable> instances = path.instances();
        java.util.IdentityHashMap<Viewable, Integer> steps = new java.util.IdentityHashMap<>();
        java.util.IdentityHashMap<Viewable, String> roles = new java.util.IdentityHashMap<>();
        for (int index = 0; index < instances.size(); index++) {
            steps.put(instances.get(index), index + 1);
            roles.put(instances.get(index), RelationClosurePathProjection.roleLabel(
                    path.nodes().get(index), index));
        }
        objectview.render.RenderContext context = new objectview.render.RenderContext();
        context.setInPlaceNavigation(true);
        context.setValueLinker(wikidata.ui.WikidataLinks.valueLinker());
        instances.forEach(context::addTopLevel);
        JComponent instanceView = objectview.view.SearchableView.builder(instances)
                .sample(instances.getFirst())
                .renderContext(context)
                .fieldSchemas(value -> controller.renderedFieldSchema(
                        value, value.typeName()))
                .typeSchemas(controller::fieldSchema)
                .cardDecorator(value -> new JLabel("Path node " + steps.get(value)
                        + " of " + instances.size() + " · " + roles.get(value)))
                .collapsible(true)
                .build();
        String entityType = path.nodes().stream()
                .filter(node -> node.role()
                        == RelationClosureGroup.PathRole.ENTITY)
                .map(node -> node.instance().typeName()).filter(java.util.Objects::nonNull)
                .filter(type -> !type.isBlank()).findFirst().orElse("Entity");
        String memberType = path.nodes().stream()
                .filter(node -> node.role()
                        == RelationClosureGroup.PathRole.MEMBER)
                .map(node -> node.instance().typeName()).filter(java.util.Objects::nonNull)
                .filter(type -> !type.isBlank()).findFirst().orElse("Member");
        graph.setBorder(BorderFactory.createTitledBorder(entityType + " / " + memberType
                + " path — arrows are the connecting relation instances"));
        instanceView.setBorder(BorderFactory.createTitledBorder(
                "The same path instances in ObjectView"));
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Path", graph);
        tabs.addTab("Timeline", relationClosureTimelineView(
                controller, closure.bridgeType(), path));
        tabs.addTab("Instances", instanceView);
        return tabs;
    }

    static String closurePathHeader(RelationClosureGroup closure,
                                    RelationClosureGroup.RelationPath path,
                                    Viewable target) {
        return path.nodes().getFirst().instance().getDisplayName() + " → "
                + target.getDisplayName() + " · shortest path · " + path.nodes().size()
                + " instances · " + path.edges().size() + " " + closure.bridgeType()
                + " links. A " + closure.entityField() + " between two "
                + closure.memberType() + " instances is the shared "
                + closure.entityField() + ".";
    }

    /** Timeline and selected holding detail are two views of the same retained edges. */
    static JComponent relationClosureTimelineView(
            TransformController controller, String bridgeType,
            RelationClosureGroup.RelationPath path) {
        RelationClosureTimeline.DateFields fields =
                RelationClosureTimeline.configuredFields(controller, bridgeType);
        RelationClosureTimeline.Model model = RelationClosureTimeline.of(path, fields);
        JPanel detail = new JPanel(new BorderLayout());
        detail.setMinimumSize(new Dimension(320, 190));
        java.util.function.Consumer<RelationClosureTimeline.Holding> inspect = holding -> {
            detail.removeAll();
            detail.setBorder(BorderFactory.createTitledBorder("Selected "
                    + holding.relation().typeName() + " — "
                    + holding.position().getDisplayName() + " / "
                    + holding.member().getDisplayName()));
            detail.add(relationClosureHoldingView(controller, holding.relation()),
                    BorderLayout.CENTER);
            detail.revalidate();
            detail.repaint();
        };
        RelationClosureTimelinePanel timeline =
                new RelationClosureTimelinePanel(model, inspect);
        JScrollPane scroll = new JScrollPane(timeline,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        JButton fit = new JButton("Fit");
        fit.addActionListener(event -> timeline.fit());
        JButton zoomIn = new JButton("Zoom in");
        zoomIn.addActionListener(event -> timeline.zoom(1.5));
        JButton zoomOut = new JButton("Zoom out");
        zoomOut.addActionListener(event -> timeline.zoom(1 / 1.5));
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        controls.add(fit);
        controls.add(zoomIn);
        controls.add(zoomOut);
        controls.add(new JLabel("  Date fields: "
                + (fields.configured() ? fields.description() : "not configured")
                + " · " + model.holdings().size() + " " + bridgeType
                + " instances · " + model.unplaced().size()
                + " undated or invalid"));
        JPanel timelineArea = new JPanel(new BorderLayout(4, 4));
        timelineArea.add(controls, BorderLayout.NORTH);
        timelineArea.add(scroll, BorderLayout.CENTER);
        if (model.holdings().isEmpty()) {
            detail.add(new JLabel("  This path has no relation instance to inspect."),
                    BorderLayout.CENTER);
        } else {
            inspect.accept(model.holdings().getFirst());
        }
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, timelineArea, detail);
        split.setResizeWeight(0.62);
        split.setDividerLocation(390);
        split.setContinuousLayout(true);
        split.setOneTouchExpandable(true);
        return split;
    }

    private static JComponent relationClosureHoldingView(
            TransformController controller, Viewable holding) {
        objectview.render.RenderContext context = new objectview.render.RenderContext();
        context.setInPlaceNavigation(true);
        context.setValueLinker(wikidata.ui.WikidataLinks.valueLinker());
        context.addTopLevel(holding);
        return objectview.view.SearchableView.builder(List.of(holding))
                .sample(controller.configSample(holding.typeName()))
                .fieldTypes(controller.fieldTypes(holding.typeName()))
                .renderContext(context)
                .fieldSchemas(value -> controller.renderedFieldSchema(
                        value, value.typeName()))
                .typeSchemas(controller::fieldSchema)
                .collapsible(true)
                .build();
    }

}
