package domain.transform.ui;

import domain.DomainSchemas;
import domain.config.GeneratedProjectModel;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.transform.PartOfGroupPreview;
import domain.workbench.execution.ui.SwingQueryRunner;
import objectview.Viewable;
import objectview.group.MultiRootGroup;
import objectview.group.ViewableGroupAdapter;
import objectview.render.GroupView;
import objectview.render.RenderContext;
import process.swing.Dialogs;
import process.swing.SwingCancellationConfirmation;
import wikidata.explore.query.logical.ConfiguredGraphDiscoveryQuery;
import wikidata.ui.WikidataLinks;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.List;

/** Read-only Transform inspection using the configured graph's type check. */
public final class PartOfGroupPreviewAction implements AutoCloseable {
    private static final String TITLE = "Preview Part of groups";

    private final Component owner;
    private final TransformController controller;
    private final SwingQueryRunner runner;
    private final JButton button = new JButton(TITLE + "…");
    private GeneratedProjectModel model;
    private List<GraphDiscoveryConfiguration> configurations = List.of();
    private List<Viewable> loaded = List.of();
    private JDialog results;
    private boolean running;
    private boolean closed;
    private boolean available = true;

    public PartOfGroupPreviewAction(Component owner, TransformController controller, SwingQueryRunner runner) {
        this.owner = owner;
        this.controller = controller;
        this.runner = runner;
        button.setName("transform.previewPartOfGroups");
        button.setToolTipText("Group the instances shown by their Wikidata Part of targets, using the configured graph's type check");
        button.addActionListener(event -> {
            if (running) {
                SwingCancellationConfirmation.requestForVisibleRun(owner, () -> {
                    if (running) runner.cancel();
                });
            } else run();
        });
        update(null, null, List.of());
    }

    public JButton button() { return button; }

    public void update(GeneratedProjectModel model, String type, List<Viewable> instances) {
        this.model = model;
        configurations = PartOfGroupPreview.configurations(model, type);
        loaded = instances;
        refresh();
    }

    public void enabled(boolean enabled) {
        available = enabled;
        refresh();
    }

    private void refresh() {
        button.setVisible(running || !configurations.isEmpty());
        button.setEnabled(running || available && !configurations.isEmpty()
                && !ConfiguredGraphDiscoveryQuery.loadedQids(loaded,
                        configurations.getFirst().startNode().qidSourceClass()).isEmpty());
        button.setText(running ? "Cancel Part of preview" : TITLE + "…");
    }

    private void run() {
        if (closed || !available || runner.isRunning() || configurations.isEmpty()) return;
        int index = 0;
        if (configurations.size() > 1) {
            String[] names = configurations.stream().map(GraphDiscoveryConfiguration::name).toArray(String[]::new);
            index = JOptionPane.showOptionDialog(owner, "Choose the graph whose classification to use.", TITLE,
                    JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, names, names[0]);
            if (index < 0) return;
        }
        var configuration = configurations.get(index);
        var inputs = List.copyOf(loaded);
        var query = ConfiguredGraphDiscoveryQuery.preview(model, configuration, inputs);
        running = true;
        refresh();
        runner.runOnCompletion(query, result -> {
                    finish();
                    show(configuration, inputs, result);
                },
                failure -> {
                    finish();
                    if (!closed) Dialogs.showMessage(owner, failure.getMessage(), TITLE, JOptionPane.ERROR_MESSAGE);
                }, this::finish);
    }

    private void finish() {
        running = false;
        refresh();
    }

    private void show(GraphDiscoveryConfiguration configuration, List<Viewable> inputs,
            ConfiguredGraphDiscoveryQuery.Result result) {
        if (closed) return;
        var groups = PartOfGroupPreview.groups(result, inputs);
        String check = configuration.nextNodes().getFirst().evidenceCondition().name();
        var node = result.graph().nodes().getFirst();
        JPanel content = new JPanel(new BorderLayout(8, 8));
        content.add(new JLabel("  " + groups.size() + " groups from " + result.graph().start().size()
                + " Wikidata identities · " + check), BorderLayout.NORTH);
        int unread = result.graph().unreadEntities().size();
        if (unread > 0 || !node.review().isEmpty()) {
            content.add(new JLabel("  Set aside " + node.review().size() + " unconfirmed targets · "
                    + unread + " entities could not be fully read"), BorderLayout.SOUTH);
        }
        if (groups.isEmpty()) {
            content.add(new JLabel("  No Part of targets passed the group check."), BorderLayout.CENTER);
        } else {
            var roots = groups.stream().map(PreviewGroup::new).toList();
            var root = MultiRootGroup.container(roots, "Part of groups", List.of());
            var renderContext = new RenderContext();
            renderContext.setValueLinker(WikidataLinks.valueLinker());
            renderContext.setTypeSchemaResolver(controller::fieldSchema);
            String type = configuration.startNode().qidSourceClass();
            var domain = controller.domain();
            content.add(GroupView.forest(root, renderContext, type,
                    controller.configSample(type), controller.fieldTypes(type),
                    DomainSchemas.subtypeConfigs(domain, type), null), BorderLayout.CENTER);
        }
        if (results != null) results.dispose();
        JDialog dialog = Dialogs.workbenchToolWindow(Dialogs.owner(owner), "Part of groups — preview");
        results = dialog;
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                if (results == dialog) results = null;
            }
        });
        dialog.setContentPane(content);
        dialog.setSize(1050, 670);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    @Override public void close() {
        closed = true;
        if (results != null) {
            results.dispose();
            results = null;
        }
    }

    private static final class PreviewGroup extends ViewableGroupAdapter {
        PreviewGroup(PartOfGroupPreview.Group group) {
            super(group.qid(), group.label());
            group.members().forEach(this::putMember);
        }

        @Override public String groupKey() { return getIdentifier(); }
    }
}
