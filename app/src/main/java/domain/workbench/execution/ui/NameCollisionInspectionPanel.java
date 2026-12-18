package domain.workbench.execution.ui;

import domain.DomainModel;
import domain.build.NameCollisions.InstanceIdentity;
import domain.workbench.execution.NameCollision;
import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.render.Card;
import objectview.render.ReferenceRow;
import objectview.render.RenderContext;
import objectview.render.RenderingMode;
import objectview.view.SearchableView;
import org.slf4j.LoggerFactory;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;

/** Searchable collision names beside the actual instance cards and their incoming references. */
final class NameCollisionInspectionPanel extends JPanel implements AutoCloseable {
    private static final Comparator<NameCollision> DISPLAY_ORDER =
            Comparator.comparing(NameCollision::name, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(NameCollision::className, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(NameCollision::name)
                    .thenComparing(NameCollision::className);
    private static final int COLUMN_WIDTH = 300;
    private static final int COLUMN_GAP = 8;
    private static final int USED_BY_MAX_HEIGHT = 140;

    private final List<NameCollision> collisions;
    private final RenderContext memberContext;
    private final RenderContext referringCardContext;
    private final JPanel membersHost = new JPanel(new BorderLayout());
    private final SearchableView collisionView;
    private final Map<InstanceIdentity, JPanel> visibleReferences = new LinkedHashMap<>();
    private Map<InstanceIdentity, List<NameCollisionReferences.Use>> references = Map.of();
    private SwingWorker<Map<InstanceIdentity, List<NameCollisionReferences.Use>>, Void> referenceWorker;
    private boolean referenceReadFailed;
    private NameCollision selectedCollision;

    NameCollisionInspectionPanel(Collection<NameCollision> collisions,
            RenderContext memberContext, DomainModel domain, RenderContext referringCardContext) {
        super(new BorderLayout());
        this.memberContext = memberContext == null ? new RenderContext() : memberContext;
        this.referringCardContext = referringCardContext == null ? this.memberContext : referringCardContext;
        if (domain != null) this.memberContext.setSchemas(domain::fieldSchema);
        this.collisions = collisions == null ? List.of() : collisions.stream().sorted(DISPLAY_ORDER).toList();

        collisionView = SearchableView.builder(this.collisions)
                .type(NameCollision.class)
                .sample(this.collisions.isEmpty() ? null : this.collisions.getFirst())
                .mode(RenderingMode.TABLE)
                .collapsible(false)
                .selectionListener(value -> {
                    if (value instanceof NameCollision collision) selectCollision(collision);
                })
                .emptyMessage("No name collisions.")
                .build();

        JPanel collisionHost = new JPanel(new BorderLayout());
        collisionHost.setBorder(BorderFactory.createTitledBorder(
                "Shared names (" + this.collisions.size() + ")"));
        collisionHost.add(collisionView, BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, collisionHost, membersHost);
        split.setResizeWeight(0.28);
        split.setOneTouchExpandable(true);
        add(split, BorderLayout.CENTER);

        if (this.collisions.isEmpty()) {
            membersHost.add(new JLabel("Select a shared name."), BorderLayout.NORTH);
        } else {
            if (domain != null) findReferences(domain);
            collisionView.renderContext().select(this.collisions.getFirst());
        }
    }

    private void findReferences(DomainModel domain) {
        referenceWorker = new SwingWorker<>() {
            @Override protected Map<InstanceIdentity, List<NameCollisionReferences.Use>> doInBackground() {
                return NameCollisionReferences.find(domain, collisions);
            }

            @Override protected void done() {
                if (referenceWorker != this) return;
                referenceWorker = null;
                try {
                    references = get();
                } catch (ExecutionException failed) {
                    LoggerFactory.getLogger(NameCollisionInspectionPanel.class)
                            .warn("Could not read the fields referring to name collisions", failed.getCause());
                    referenceReadFailed = true;
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    referenceReadFailed = true;
                }
                visibleReferences.forEach(NameCollisionInspectionPanel.this::showReferences);
            }
        };
        referenceWorker.execute();
    }

    private void selectCollision(NameCollision collision) {
        if (collision == null || selectedCollision == collision) return;
        selectedCollision = collision;
        visibleReferences.clear();
        memberContext.setTopLevels(collision.entities());
        var columns = new JPanel(new GridLayout(1, 0, COLUMN_GAP, 0));
        columns.setName("nameCollisions.cards");
        columns.setPreferredSize(new Dimension(
                collision.instances() * (COLUMN_WIDTH + COLUMN_GAP) - COLUMN_GAP, 1));
        collision.entities().forEach(member -> columns.add(column(member)));
        var scroll = new JScrollPane(columns, JScrollPane.VERTICAL_SCROLLBAR_NEVER,
                JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        scroll.setBorder(null);
        membersHost.removeAll();
        membersHost.add(scroll, BorderLayout.CENTER);
        membersHost.setBorder(BorderFactory.createTitledBorder(collision.name() + " — "
                + collision.className() + " (" + collision.instances() + ")"));
        membersHost.revalidate();
        membersHost.repaint();
    }

    private JPanel column(Viewable member) {
        var card = new Card(member, null, memberContext, true);
        memberContext.registerTopLevel(member, card);

        var usedBy = new JPanel(new BorderLayout());
        usedBy.setName("nameCollisions.usedBy");
        usedBy.setBorder(BorderFactory.createTitledBorder("Used by"));
        InstanceIdentity identity = NameCollisionReferences.identity(member);
        visibleReferences.put(identity, usedBy);
        showReferences(identity, usedBy);

        var content = new JPanel(new BorderLayout(0, 4));
        content.add(card, BorderLayout.NORTH);
        content.add(usedBy, BorderLayout.CENTER);
        var body = new JPanel(new BorderLayout());
        body.add(content, BorderLayout.NORTH);
        var scroll = new JScrollPane(body);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(20);
        var column = new JPanel(new BorderLayout());
        column.add(scroll, BorderLayout.CENTER);
        return column;
    }

    private void showReferences(InstanceIdentity member, JPanel host) {
        host.removeAll();
        List<NameCollisionReferences.Use> uses = references.getOrDefault(member, List.of());
        if (uses.isEmpty()) {
            String message = referenceWorker != null ? "Looking for referring fields…"
                    : referenceReadFailed ? "Could not read referring fields." : "No referring fields found.";
            host.add(new JLabel(message), BorderLayout.CENTER);
        } else {
            var links = new JPanel();
            links.setLayout(new BoxLayout(links, BoxLayout.Y_AXIS));
            for (var use : uses) {
                var link = new ReferenceRow(use.field(), FieldPath.ROOT, use.owner(), referringCardContext,
                        null, use.owner().getDisplayName(), false, true);
                links.add(link);
            }
            var scroll = new JScrollPane(links);
            scroll.setBorder(null);
            scroll.getVerticalScrollBar().setUnitIncrement(20);
            scroll.setPreferredSize(new Dimension(0, Math.min(scroll.getPreferredSize().height, USED_BY_MAX_HEIGHT)));
            host.add(scroll, BorderLayout.CENTER);
        }
        host.revalidate();
        host.repaint();
    }

    List<NameCollision> collisions() { return collisions; }
    NameCollision selectedCollision() { return selectedCollision; }
    SearchableView collisionView() { return collisionView; }

    void selectForInspection(NameCollision collision) {
        collisionView.renderContext().select(collision);
    }

    @Override public void close() {
        var worker = referenceWorker;
        referenceWorker = null;
        if (worker != null) worker.cancel(true);
        collisionView.dispose();
        memberContext.setTopLevels(List.of());
    }
}
