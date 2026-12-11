package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.curation.ManualCuration;
import domain.datasource.discovery.MembershipSourceDiscovery;
import domain.datasource.discovery.MembershipSourceDiscovery.Occurrence;
import domain.datasource.discovery.MembershipSourceDiscovery.Report;
import domain.datasource.discovery.MembershipSourceDiscovery.Retention;
import domain.datasource.discovery.MembershipSourceDiscovery.Scope;
import domain.provenance.SourceIdentities;
import domain.transform.DynamicViewable;
import domain.transform.ui.ProjectBacking;
import domain.workbench.ui.WorkbenchResultViews;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.utils.swing.WrapLayout;
import objectview.view.SearchableView;
import process.swing.Dialogs;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

final class MembershipSourceDiscoveryPanel extends JPanel implements AutoCloseable {
    static final String ACTION = "inspect-membership-sources";
    private static final String OWNER = "Membership evidence owner";
    private static final String ROUTE = "Membership route coverage";
    private static final String ROUTE_OWNER = "Membership route owner";
    private static final String ROW = "Membership infobox coverage";
    private static final String OVERLAP = "Membership evidence overlap";
    private static final String EVIDENCE = "Membership source evidence";

    static {
        RecordTypes.declare(OWNER, RecordTypes.display("Group"),
                RecordTypes.value("Rendered infobox"), RecordTypes.value("Structured article"));
        RecordTypes.declare(ROUTE, RecordTypes.display("Route"),
                RecordTypes.text("Coverage"), RecordTypes.records("Groups", ROUTE_OWNER));
        RecordTypes.declare(ROUTE_OWNER, RecordTypes.display("Group"),
                RecordTypes.text("Coverage"), RecordTypes.references("Saved route matches"),
                RecordTypes.references("Statements"));
        RecordTypes.declare(ROW, RecordTypes.display("Row"),
                RecordTypes.text("Coverage"), RecordTypes.records("Groups", EVIDENCE));
        RecordTypes.declare(EVIDENCE, RecordTypes.display("Location"),
                RecordTypes.value("Group"), RecordTypes.value("Source"), RecordTypes.text("Text"),
                RecordTypes.text("Coverage"), RecordTypes.references("Compatible members"),
                RecordTypes.references("Ambiguous candidates"), RecordTypes.references("Outside member class"),
                RecordTypes.references("Unknown link targets"));
        RecordTypes.declare(OVERLAP, RecordTypes.display("Comparison"),
                RecordTypes.value("Group"), RecordTypes.value("Source"),
                RecordTypes.text("Coverage"), RecordTypes.references("Seen in both"),
                RecordTypes.references("Infobox only"), RecordTypes.references("Wikidata route only"));
    }

    private final Supplier<DomainModel> domain;
    private final JComboBox<Scope> field = new JComboBox<>();
    private final JButton inspect = new JButton("Inspect retained membership sources");
    private final JPanel status = new JPanel(new BorderLayout());
    private final JPanel body = new JPanel(new BorderLayout());
    private DiscoveryResultListener results = DiscoveryResultListener.NONE;
    private SwingWorker<Report, Void> running;
    private List<Scope> offered = List.of();
    private boolean closed;

    MembershipSourceDiscoveryPanel(Supplier<DomainModel> domain) {
        super(new BorderLayout(4, 4));
        this.domain = domain;
        setName(ACTION);
        var controls = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 3));
        controls.add(field);
        controls.add(inspect);
        var header = new JPanel(new BorderLayout());
        header.add(controls, BorderLayout.NORTH);
        header.add(status, BorderLayout.CENTER);
        add(header, BorderLayout.NORTH);
        add(body, BorderLayout.CENTER);
        field.addActionListener(event -> clearResults());
        inspect.addActionListener(event -> inspect());
        refresh();
    }

    boolean modelBacked() {
        return domain.get().capability(ProjectBacking.class) != null;
    }

    void setResultListener(DiscoveryResultListener results) {
        this.results = results;
    }

    void reveal() {
        if (!offered.equals(currentScopes())) refresh();
    }

    void refresh() {
        closeRun();
        Scope selected = (Scope) field.getSelectedItem();
        offered = currentScopes();
        field.removeAllItems();
        offered.forEach(field::addItem);
        if (selected != null && offered.contains(selected)) field.setSelectedItem(selected);
        clearResults();
    }

    private List<Scope> currentScopes() {
        var project = domain.get().capability(ProjectBacking.class);
        return project == null ? List.of() : MembershipSourceDiscovery.scopes(project.projectModel());
    }

    private void clearResults() {
        results.invalidated(ACTION);
        body.removeAll();
        body.revalidate();
        body.repaint();
        boolean available = !closed && field.getItemCount() != 0;
        inspect.setEnabled(available && running == null);
        field.setEnabled(available && running == null);
        status(available ? "Inspect all loaded groups for this field, not the datasource sample. "
                + "Reads retained evidence only; makes no requests or changes."
                : "Open a project with a declared group-members field to inspect membership sources.");
    }

    private void inspect() {
        Scope scope = (Scope) field.getSelectedItem();
        var loaded = domain.get();
        var project = loaded.capability(ProjectBacking.class);
        if (closed || running != null || scope == null || project == null) return;
        var model = project.projectModel().copy();
        clearResults();
        status("Inspecting retained membership evidence for " + scope + " across all loaded groups…");
        inspect.setEnabled(false);
        field.setEnabled(false);
        running = new SwingWorker<>() {
            @Override protected Report doInBackground() {
                return MembershipSourceDiscovery.inspect(loaded, model, scope);
            }

            @Override protected void done() {
                if (running != this || closed) return;
                running = null;
                inspect.setEnabled(true);
                field.setEnabled(true);
                try {
                    Report report = get();
                    long unreadBoxes = report.owners().stream().filter(owner -> owner.infobox() == Retention.UNREAD).count();
                    long unreadArticles = report.owners().stream().filter(owner -> owner.article() == Retention.UNREAD).count();
                    status(scope + ": " + report.owners().size() + " loaded groups; "
                            + unreadBoxes + " without a saved rendered-infobox check, "
                            + unreadArticles + " without a saved structured-article check. "
                            + "See Owners for which groups need Enrich. Nothing was fetched or changed.");
                    var tabs = views(report, loaded, project);
                    body.add(tabs, BorderLayout.CENTER);
                    results.published(ACTION, tabs, 0);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    status("Membership source inspection was interrupted.");
                } catch (ExecutionException failure) {
                    status("Could not inspect retained membership sources: " + failure.getCause().getMessage());
                }
                body.revalidate();
                body.repaint();
            }
        };
        running.execute();
    }

    private WorkbenchResultViews views(Report report, DomainModel loaded, ProjectBacking project) {
        var tabs = new WorkbenchResultViews();
        add(tabs, "Owners", report.owners().stream().map(owner -> row(OWNER,
                label(owner.instance()), "Group", caption(owner.instance()),
                "Rendered infobox", owner.infobox(), "Structured article", owner.article())).toList());
        add(tabs, "Wikidata routes", report.routes().stream().map(route -> row(ROUTE, route.route().id(),
                "Route", route.route().label(),
                "Coverage", route.reachedOwners() + " of " + route.owners().size() + " groups have saved matches",
                "Groups", route.owners().entrySet().stream().map(entry -> row(ROUTE_OWNER,
                        label(entry.getKey()), "Group", caption(entry.getKey()),
                        "Coverage", entry.getValue().isEmpty() ? "No saved matches"
                                : entry.getValue().size() + " saved matches",
                        "Saved route matches", entry.getValue(), "Statements",
                        entry.getValue().stream().flatMap(match -> match.statements().stream()).distinct()
                                .map(id -> linked(id, SourceIdentities.wikidataStatementPermalink(id))).toList()))
                        .toList())).toList());

        add(tabs, "Wikipedia infobox rows", report.infoboxRows().entrySet().stream()
                .map(entry -> row(ROW, entry.getKey(), "Row", entry.getKey(),
                        "Coverage", supported(entry.getValue()) + " of " + report.owners().size()
                                + " groups have resolved compatible links; row retained for "
                                + entry.getValue().size() + " groups",
                        "Groups", entry.getValue().stream().map(MembershipSourceDiscoveryPanel::evidence).toList()))
                .toList());
        addStructures(tabs, report.structures(), loaded, project);
        add(tabs, "Source overlap", report.comparisons().stream().map(value -> row(OVERLAP,
                label(value.infobox().owner()) + " — " + value.infobox().location() + " ↔ " + value.route().id(),
                "Comparison", value.infobox().location() + " ↔ " + value.route().label(),
                "Group", caption(value.infobox().owner()),
                "Source", linked("Retained infobox revision", value.infobox().sourceUrl()),
                "Coverage", value.inBoth().size() + " shared, " + value.infoboxOnly().size()
                        + " infobox only, " + value.routeOnly().size() + " route only; comparison of known links, not a decision",
                "Seen in both", value.inBoth().stream().map(MembershipSourceDiscoveryPanel::caption).toList(),
                "Infobox only", value.infoboxOnly().stream().map(MembershipSourceDiscoveryPanel::caption).toList(),
                "Wikidata route only", value.routeOnly())).toList());
        return tabs;
    }

    private void addStructures(WorkbenchResultViews tabs, List<Occurrence> structures,
            DomainModel loaded, ProjectBacking project) {
        var cards = structures.stream().map(MembershipSourceDiscoveryPanel::evidence).toList();
        if (cards.isEmpty() || project.saveGuard() == null) {
            add(tabs, "Wikipedia article structures", cards);
            return;
        }
        var selected = new AtomicReference<Occurrence>();
        var savingSelection = new AtomicBoolean();
        var save = new JButton("Use selected sentence as group-side list");
        save.setEnabled(false);
        var view = SearchableView.builder(cards).sample(cards.getFirst()).columns(1)
                .selectionListener(value -> {
                    int index = cards.indexOf(value);
                    var occurrence = index < 0 ? null : structures.get(index);
                    selected.set(occurrence);
                    save.setEnabled(!savingSelection.get() && canSelectSentence(occurrence));
                }).build();
        save.addActionListener(event -> {
            var occurrence = selected.get();
            if (savingSelection.get() || loaded != domain.get() || !canSelectSentence(occurrence)) return;
            var sentence = occurrence.sentenceList();
            String group = occurrence.owner().getDisplayName();
            var curation = ManualCuration.forSnapshot(project.snapshotFile(), project.saveGuard());
            try {
                var previous = curation.membershipSentenceLists().stream()
                        .filter(choice -> choice.site().equals(sentence.site())).findFirst().orElse(null);
                if (sentence.equals(previous)) {
                    status(group + ": this sentence is already saved as membership evidence.");
                    return;
                }
                if (previous != null && !Dialogs.confirmPersistence(this, "Replace selected sentence",
                        "Replace the saved Wikipedia membership sentence for " + group + " with this one?")) return;
                savingSelection.set(true);
                save.setEnabled(false);
                new SwingWorker<Void, Void>() {
                    @Override protected Void doInBackground() throws Exception {
                        curation.saveMembershipSentenceList(sentence);
                        return null;
                    }

                    @Override protected void done() {
                        savingSelection.set(false);
                        if (closed || loaded != domain.get()) return;
                        save.setEnabled(canSelectSentence(selected.get()));
                        try {
                            get();
                            status(group + ": saved this Wikipedia sentence as a group-side list. "
                                    + "Build will use it when the field's membership policy is enabled.");
                        } catch (InterruptedException stopped) {
                            Thread.currentThread().interrupt();
                        } catch (ExecutionException unavailable) {
                            status("Could not save membership evidence: " + unavailable.getCause().getMessage());
                        }
                    }
                }.execute();
            } catch (java.io.IOException unavailable) {
                status("Could not read the saved membership evidence: " + unavailable.getMessage());
            }
        });
        var panel = new JPanel(new BorderLayout());
        panel.add(view, BorderLayout.CENTER);
        var actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        actions.add(save);
        panel.add(actions, BorderLayout.SOUTH);
        tabs.addResultTab("Wikipedia article structures", cards, panel);
    }

    private static boolean canSelectSentence(Occurrence occurrence) {
        return occurrence != null && occurrence.sentenceList() != null
                && !occurrence.links().matches().isEmpty()
                && occurrence.links().ambiguities().isEmpty()
                && occurrence.links().unresolvedLinks().isEmpty();
    }

    private static long supported(List<Occurrence> rows) {
        return Report.supported(rows);
    }

    private static Viewable evidence(Occurrence item) {
        return row(EVIDENCE, label(item.owner()) + " — " + item.location(),
                "Location", item.owner().getDisplayName() + " — " + item.location(),
                "Group", caption(item.owner()),
                "Source", linked("Retained Wikipedia evidence", item.sourceUrl()),
                "Text", item.text(),
                "Coverage", item.links().matches().size() + " compatible member(s); "
                        + item.links().ambiguities().size() + " ambiguous link(s)",
                "Compatible members", item.links().matches().stream().map(match -> caption(match.candidate())).toList(),
                "Ambiguous candidates", item.links().ambiguities().stream().flatMap(value -> value.candidates().stream())
                        .distinct().map(MembershipSourceDiscoveryPanel::caption).toList(),
                "Outside member class", item.outsidePopulation().entrySet().stream().map(entry ->
                        outsideTarget(entry.getKey(), entry.getValue())).toList(),
                "Unknown link targets", item.links().unresolvedLinks().stream()
                        .filter(link -> !item.outsidePopulation().containsKey(link.targetTitle()))
                        .map(link -> linked(link.targetTitle(), wikipedia.WikipediaArticleClient.pageUrl(link.targetTitle())))
                        .distinct().toList());
    }

    private static LinkedTextSequence outsideTarget(String title, MembershipSourceDiscovery.LinkedEntity entity) {
        var parts = new ArrayList<LinkedTextSequence.Part>();
        parts.add(LinkedTextSequence.link(title + " (" + entity.qid() + ")", "https://www.wikidata.org/wiki/" + entity.qid()));
        if (entity.instanceOf().isEmpty()) parts.add(LinkedTextSequence.text(" — no retained P31 evidence"));
        else {
            parts.add(LinkedTextSequence.text(" — retained P31: "));
            for (String type : entity.instanceOf().stream().sorted().toList()) {
                if (parts.size() > 2) parts.add(LinkedTextSequence.text(", "));
                parts.add(LinkedTextSequence.link(type, "https://www.wikidata.org/wiki/" + type));
            }
        }
        return LinkedTextSequence.of(parts.toArray(LinkedTextSequence.Part[]::new));
    }

    private static void add(WorkbenchResultViews tabs, String name, List<? extends Viewable> values) {
        JComponent view = values.isEmpty() ? new JScrollPane(Dialogs.wrapped("No retained evidence to show."))
                : SearchableView.builder(values).sample(values.getFirst()).columns(1).build();
        tabs.addResultTab(name, values, view);
    }

    private static DynamicViewable row(String type, String id, Object... pairs) {
        var item = new DynamicViewable(id, id);
        item.type(type);
        for (int i = 0; i < pairs.length; i += 2) item.put((String) pairs[i], pairs[i + 1]);
        return item;
    }

    private static String label(Viewable value) { return value.identityTypeName() + " " + value.getIdentifier(); }

    private static LinkedTextSequence caption(Viewable value) {
        return LinkedTextSequence.of(LinkedTextSequence.reference(value.getDisplayName(), value));
    }

    private static LinkedTextSequence linked(String label, String url) {
        return LinkedTextSequence.of(url.isBlank() ? LinkedTextSequence.text(label) : LinkedTextSequence.link(label, url));
    }

    private void status(String text) {
        status.removeAll();
        status.add(Dialogs.wrapped(text), BorderLayout.CENTER);
        status.revalidate();
        status.repaint();
    }

    private void closeRun() {
        if (running != null) running.cancel(true);
        running = null;
    }

    @Override public void close() {
        closed = true;
        closeRun();
    }
}
