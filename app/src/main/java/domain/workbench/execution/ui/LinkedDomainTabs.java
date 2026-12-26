package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.GenerationRun;
import domain.datasource.MapViews;
import domain.datasource.SettlementMapPoints;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.regionmap.RegionMapCatalogue;
import domain.config.DomainReference;
import domain.config.GeneratedProjectModel;
import domain.transform.app.LinkedDomains;
import objectview.Viewable;
import objectview.render.RenderContext;
import objectview.render.RenderContext.ReturnPoint;
import objectview.render.RenderRefreshHost;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;

/** Displays linked saved domains beside a project's instances and follows links between tabs. */
final class LinkedDomainTabs implements RenderContext.ReferenceOpener {
    private record Scope(String project, Path registry, Set<String> domains) { }

    private record FollowedLink(DomainReference target, String id, ReturnPoint origin, Runnable unavailable) { }

    private final QueryObjectResultPanel main;
    private final JPanel holder = new JPanel(new BorderLayout());
    private final JTabbedPane tabs = new JTabbedPane();
    private final RenderContext.NavigationHistory history = new RenderContext.NavigationHistory();
    private final JLabel status = new JLabel();
    private final Map<String, QueryObjectResultPanel> panels = new LinkedHashMap<>();
    private final Action sourceFields = new AbstractAction("Show source fields") {
        @Override public void actionPerformed(ActionEvent event) {
            main.refreshSourceFieldVisibility();
            panels.values().forEach(QueryObjectResultPanel::refreshSourceFieldVisibility);
        }
    };
    private LinkedDomains linked = LinkedDomains.none();
    private Scope scope;
    private volatile DomainStorage storage;
    private Path mapRegistry;
    private SourceRuntimeServices mapServices;
    private SwingWorker<LinkedDomains, String> worker;
    private GenerationRun accepted;
    private boolean reread;
    private FollowedLink pending;

    LinkedDomainTabs(QueryObjectResultPanel main) {
        this.main = main;
        tabs.addChangeListener(ignored -> history.refresh());
        sourceFields.putValue(Action.SELECTED_KEY, true);
        main.sourceFieldsAction(sourceFields);
        main.indexReferenceTargets();
        main.referenceOpener(this);
        status.setName("linked.domains.status");
        main.mapServices(this::mapServices);
        main.mapContextTargets(link -> mapContextCard(null, link));
        holder.add(status, BorderLayout.NORTH);
        holder.add(main, BorderLayout.CENTER);
    }

    JComponent component() { return holder; }

    /** All inline fields in this window reuse the locally loaded map data. */
    private synchronized SourceRuntimeServices mapServices() {
        var location = storage == null ? DomainStorage.inDefaultLocation() : storage;
        Path registry = location.registryFile().toPath().toAbsolutePath().normalize();
        if (!registry.equals(mapRegistry)) {
            mapServices = MapViews.services(NaturalEarthData.in(location), SettlementMapPoints.bundled(),
                    new RegionMapCatalogue.Loader(location));
            mapRegistry = registry;
        }
        return mapServices;
    }

    void use(GeneratedProjectModel project, DomainStorage storage) {
        use(project, storage, null);
    }

    /** Rechecks linked domains when their saved files or the accepted run change. */
    void use(GeneratedProjectModel project, DomainStorage storage, GenerationRun accepted) {
        this.storage = storage;
        if (project == null) {
            clearLinks();
            return;
        }
        Set<String> names = LinkedDomains.referencedBy(project);
        Path registry = storage == null ? null : storage.registryFile().toPath().toAbsolutePath().normalize();
        var next = new Scope(project.name(), registry, Set.copyOf(names));
        if (!next.equals(scope)) {
            clearLinks();
            scope = next;
        }
        if (names.isEmpty() || storage == null) return;
        if (worker != null) {
            if (this.accepted == accepted) return;
            cancelLoad();
        }
        this.accepted = accepted;

        status.setText("Loading linked domains: " + String.join(", ", names));
        GeneratedProjectModel snapshot = project.copy();
        LinkedDomains previous = reread ? LinkedDomains.none() : linked;
        reread = false;
        worker = new SwingWorker<>() {
            @Override protected LinkedDomains doInBackground() throws Exception {
                return LinkedDomains.load(snapshot, storage, accepted, previous, this::publish);
            }

            @Override protected void process(List<String> steps) {
                if (worker == this) status.setText(steps.getLast());
            }

            @Override protected void done() {
                if (worker != this) return;
                worker = null;
                try {
                    install(get());
                    status.setText(linked.failureSummary());
                } catch (ExecutionException failed) {
                    status.setText("Could not check the linked domains: " + failed.getCause().getMessage());
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
                refreshRenderedInstances(holder);
                var followed = pending;
                pending = null;
                if (followed != null) follow(followed);
            }
        };
        worker.execute();
    }

    void clear() {
        clearLinks();
    }

    void invalidateSavedRelationships() {
        cancelLoad();
        reread = true;
    }

    private void clearLinks() {
        cancelLoad();
        scope = null;
        pending = null;
        accepted = null;
        reread = false;
        history.clear();
        install(LinkedDomains.none());
        status.setText("");
    }

    private void cancelLoad() {
        if (worker != null) {
            var previous = worker;
            worker = null;
            previous.cancel(true);
        }
    }

    private void install(LinkedDomains result) {
        var previous = linked;
        linked = result;
        if (previous.domains().equals(result.domains())) return;

        String selected = tabs.getSelectedIndex() < 0 ? null : tabs.getTitleAt(tabs.getSelectedIndex());
        var nextPanels = new LinkedHashMap<String, QueryObjectResultPanel>();
        for (var domain : result.domains()) {
            String name = domain.model().name();
            var existing = panels.get(key(name));
            if (existing != null && previous.domain(name).orElse(null) == domain) {
                nextPanels.put(key(name), existing);
                continue;
            }
            var panel = new QueryObjectResultPanel(main.detachedSectionOwner());
            panel.referenceOpener(this);
            panel.mapServices(this::mapServices);
            panel.mapContextTargets(link -> mapContextCard(name, link));
            panel.sourceFieldsAction(sourceFields);
            ProjectInstancesPresentation.showSaved(panel, domain.model(), domain.domain(), List.of());
            nextPanels.put(key(name), panel);
        }

        panels.clear();
        panels.putAll(nextPanels);
        tabs.removeAll();
        holder.removeAll();
        holder.add(status, BorderLayout.NORTH);
        if (panels.isEmpty()) {
            holder.add(main, BorderLayout.CENTER);
        } else {
            tabs.addTab(scope.project(), main);
            result.domains().forEach(domain -> tabs.addTab(domain.model().name(),
                    panels.get(key(domain.model().name()))));
            int selectedIndex = selected == null ? -1 : tabs.indexOfTab(selected);
            if (selectedIndex >= 0) tabs.setSelectedIndex(selectedIndex);
            holder.add(tabs, BorderLayout.CENTER);
        }
        holder.revalidate();
        holder.repaint();
    }

    @Override public boolean open(Viewable link, Component origin, Runnable unavailable) {
        var target = DomainReference.targetOf(link).orElse(null);
        if (target == null) return false;
        var followed = new FollowedLink(target, link.getIdentifier(), captureReturnPoint(origin), unavailable);
        if (worker == null) follow(followed);
        else pending = followed;
        return true;
    }

    private void follow(FollowedLink followed) {
        var target = followed.target();
        var failure = linked.failure(target.domainName());
        if (failure.isPresent()) {
            status.setText(failure.get());
            return;
        }
        var found = locate(target, followed.id());
        if (found == null) {
            followed.unavailable().run();
            return;
        }
        var context = found.panel().activeRenderContext();
        if (context != null) context.focusWithReturn(found.instance(), followed.origin());
    }

    @Override public ReturnPoint captureReturnPoint(Component origin) {
        if (origin != null) {
            var panel = SwingUtilities.getAncestorOfClass(QueryObjectResultPanel.class, origin);
            if (panel == main) return RenderContext.captureReturnPoint(origin, main::activeRenderContext);
            for (var entry : panels.entrySet()) {
                if (entry.getValue() != panel) continue;
                String name = entry.getKey();
                return RenderContext.captureReturnPoint(origin, () -> {
                    var current = panels.get(name);
                    return current == null ? null : current.activeRenderContext();
                });
            }
        }
        return RenderContext.ReferenceOpener.super.captureReturnPoint(origin);
    }

    @Override public boolean available(Viewable link) {
        var target = DomainReference.targetOf(link).orElse(null);
        // An unreadable snapshot leaves availability unknown. Its load error is shown
        // separately and the address can work on a later refresh.
        return target == null || scope == null || storage == null || worker != null
                || linked.failure(target.domainName()).isPresent()
                || locate(target, link.getIdentifier()) != null;
    }

    @Override public RenderContext.NavigationHistory navigationHistory() { return history; }

    @Override public String caption(Viewable link) {
        var address = DomainReference.targetOf(link).orElse(null);
        if (address == null) return null;
        var found = locate(address, link.getIdentifier());
        return found == null ? null : found.instance().getDisplayName();
    }

    private record Found(QueryObjectResultPanel panel, Viewable instance) { }

    private MapViewOperation.LinkedCard mapContextCard(String linkedOwner, Viewable link) {
        var target = DomainReference.targetOf(link).orElse(null);
        if (target == null) {
            String type = link.typeName();
            if (linkedOwner == null) {
                return main.referenceTarget(type, link.getIdentifier()).map(card -> main.mapCard(type, card)).orElse(null);
            }
            target = new DomainReference(linkedOwner, type);
        }
        var found = locate(target, link.getIdentifier());
        return found == null ? null : found.panel().mapCard(target.className(), found.instance());
    }

    private Found locate(DomainReference target, String id) {
        if (scope == null) return null;
        if (target.domainName().equalsIgnoreCase(scope.project())) {
            return main.referenceTarget(target.className(), id).map(value -> new Found(main, value)).orElse(null);
        }
        var panel = panels.get(key(target.domainName()));
        return panel == null ? null : linked.find(target, id).map(value -> new Found(panel, value)).orElse(null);
    }

    /** Both cards and table rows implement the same rendering boundary. */
    static void refreshRenderedInstances(Component root) {
        if (root instanceof RenderRefreshHost host) {
            host.refreshRenderedContent();
        } else if (root instanceof Container container) {
            for (Component child : container.getComponents()) refreshRenderedInstances(child);
        }
    }

    private static String key(String name) { return name.toLowerCase(Locale.ROOT); }
}
