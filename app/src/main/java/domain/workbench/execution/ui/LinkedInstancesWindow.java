package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.config.DomainReference;
import domain.config.GeneratedProjectModel;
import domain.transform.ui.ProjectBacking;
import objectview.Viewable;
import objectview.render.RenderContext;
import process.swing.Dialogs;

import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Window;
import java.util.List;

/**
 * Follows a link to another domain from a view that has no domain tabs of its own, such as a
 * quiz card. The first link opens one inspection-only window beside its owner. The window shows the
 * saved domain and every domain its links reach, using the instances window's tabs. Each later
 * link selects the target's tab and focuses its card there. Nothing loads until a link is
 * followed; a link followed while loading opens when loading finishes. Links within the same
 * domain are left to the host.
 */
public final class LinkedInstancesWindow implements RenderContext.ReferenceOpener {
    private final String name;
    private final DomainModel domain;
    private final GeneratedProjectModel model;
    private final DomainStorage storage;
    private LinkedDomainTabs tabs;
    private JDialog window;

    private LinkedInstancesWindow(String name, DomainModel domain, GeneratedProjectModel model,
                                  DomainStorage storage) {
        this.name = name;
        this.domain = domain;
        this.model = model;
        this.storage = storage;
    }

    /** The link handler for a saved domain, or {@code null} when it links to no other domain. */
    public static LinkedInstancesWindow forDomain(String name, DomainModel domain) {
        var backing = domain == null ? null : domain.capability(ProjectBacking.class);
        var model = backing == null ? null : backing.projectModel();
        var guard = backing == null ? null : backing.saveGuard();
        if (model == null || guard == null || DomainReference.declaredBy(model).isEmpty()) return null;
        return new LinkedInstancesWindow(name, domain, model, guard.storage());
    }

    @Override public boolean open(Viewable link, Component origin, Runnable unavailable) {
        if (DomainReference.targetOf(link).isEmpty()) return false;
        show(origin);
        // The origin lives in another window, so Back in this window starts here.
        return tabs.open(link, null, unavailable);
    }

    @Override public boolean available(Viewable link) {
        return tabs == null || tabs.available(link);
    }

    @Override public String caption(Viewable link) {
        return tabs == null ? null : tabs.caption(link);
    }

    private void show(Component origin) {
        Window owner = origin == null ? null : SwingUtilities.getWindowAncestor(origin);
        if (tabs == null) {
            var main = new QueryObjectResultPanel(owner);
            tabs = new LinkedDomainTabs(main);
            ProjectInstancesPresentation.showSaved(main, model, domain, List.of());
            tabs.use(model, storage);
        }
        if (window == null || !window.isDisplayable()) {
            window = Dialogs.workbenchToolWindow(owner, "Linked instances — " + name);
            window.setContentPane(tabs.component());
            window.setSize(new Dimension(1200, 800));
            window.setLocationRelativeTo(owner);
        }
        window.setVisible(true);
        window.toFront();
    }

    /** The window, once a link has opened it. */
    JDialog window() { return window; }
}
