package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.datasource.manto.MantoArgonautsQuery;
import domain.provenance.SourceIdentities;
import domain.transform.DynamicViewable;
import domain.transform.ui.BoundedInstanceSelection;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.WorkbenchResultViews;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.utils.swing.WrapLayout;
import objectview.view.SearchableView;
import process.swing.SwingCancellationConfirmation;
import work.QueryContext;

import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Citation-led inspection: it does not read the sampled instance selection or write to the project. */
final class MantoDiscoveryPanel extends JPanel implements AutoCloseable {
    static final String ACTION = "manto.read-argonauts-assertions";
    private static final String TYPE = "MANTO assertion";
    private static final MantoArgonautsQuery QUERY = new MantoArgonautsQuery();
    private static final String READY = MantoArgonautsQuery.SCOPE
            + ". " + QUERY.description() + " No instance selection is needed. Results are read-only. "
            + "MANTO data release: CC BY-NC 4.0.";

    static {
        RecordTypes.declare(TYPE, RecordTypes.display("Assertion"), RecordTypes.value("MANTO record"),
                RecordTypes.value("Ancient citations"), RecordTypes.text("Other MANTO source references"),
                RecordTypes.value("Roles and candidate links"), RecordTypes.text("Source notes"));
    }

    private final Supplier<DomainModel> domain;
    private final BoundedInstanceSelection selection;
    private final SwingQuerySession queries;
    private final JButton fetch = new JButton("Read Argonauts assertions");
    private final JButton cancel = new JButton("Cancel");
    private final JButton logs = new JButton("Query logs");
    private final JTextArea status = new JTextArea(4, 28);
    private final WorkbenchResultViews results = new WorkbenchResultViews();
    private DiscoveryResultListener listener = DiscoveryResultListener.NONE;
    private SearchableView view;
    private boolean running;
    private boolean closed;

    MantoDiscoveryPanel(Supplier<DomainModel> domain, BoundedInstanceSelection selection,
            SwingQuerySession hostQueries) {
        super(new BorderLayout(4, 4));
        this.domain = domain;
        this.selection = selection;
        queries = hostQueries == null ? new SwingQuerySession(new QueryContext()) : hostQueries.companion();
        setName(ACTION);
        var controls = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        controls.add(fetch);
        controls.add(cancel);
        controls.add(logs);
        var header = new JPanel(new BorderLayout(4, 4));
        header.add(controls, BorderLayout.NORTH);
        status.setText(READY);
        status.setEditable(false);
        status.setOpaque(false);
        status.setLineWrap(true);
        status.setWrapStyleWord(true);
        header.add(status, BorderLayout.CENTER);
        add(header, BorderLayout.NORTH);
        add(results, BorderLayout.CENTER);
        fetch.addActionListener(event -> fetch());
        logs.addActionListener(event -> queries.showLogs(this));
        SwingCancellationConfirmation.wire(cancel, this, () -> running, queries.runner()::cancel);
        queries.runner().onRunningChanged(active -> {
            if (!active && running) {
                running = false;
                selection.setRunning(this, false);
                updateButtons();
            }
        });
        selection.addHost(new BoundedInstanceSelection.Host() {
            @Override public void selectionChanged(String reason) { }
            @Override public void updateActions() { updateButtons(); }
        });
        updateButtons();
    }

    void setResultListener(DiscoveryResultListener value) { listener = value; }

    private void fetch() {
        if (closed || running || !selection.canRun()) return;
        clearResult();
        running = true;
        selection.setRunning(this, true);
        updateButtons();
        status.setText("Reading MANTO assertions for " + MantoArgonautsQuery.SCOPE
                + ". Checking passage references, then reading the referenced entity mappings. "
                + "See Query logs for the requests. The project will not change.");
        queries.runner().runOnCompletion(QUERY, this::showResult,
                error -> { if (!closed) status.setText("MANTO failed: " + error.getMessage()); },
                () -> { if (!closed) status.setText("MANTO read cancelled. The project was not changed."); });
    }

    private void updateButtons() {
        fetch.setEnabled(!closed && !running && selection.canRun());
        fetch.setText(running ? "Reading Argonauts assertions…" : "Read Argonauts assertions");
        cancel.setEnabled(!closed && running);
    }

    private void showResult(MantoArgonautsQuery.Result result) {
        if (closed) return;
        DomainModel model = domain.get();
        // A candidate is any loaded instance whose own Wikidata identity is the published QID,
        // whatever its class; owned parts carry their owner's identity and are not candidates.
        var shown = cards(result, model.instances().stream()
                .filter(value -> !(value instanceof domain.runtime.WikidataDynamicObject part && part.isPart()))
                .map(Viewable.class::cast).toList());
        view = SearchableView.builder(shown.cards()).columns(1)
                .sample(DynamicViewable.recordSample("manto-assertion-sample", TYPE, shown.cards()))
                .typeSchemas(model::fieldSchema)
                .emptyMessage("No assertions matched the verified MANTO passage references.").build();
        results.addTab("Assertions — " + result.assertions().size(), view);
        status.setText(result.assertions().size() + " MANTO assertions; " + shown.matched()
                + " referenced MANTO entities with a candidate link to a loaded instance. Read-only. "
                + (result.warnings().isEmpty() ? "MANTO data release: CC BY-NC 4.0."
                        : "Partial: " + String.join("; ", result.warnings()) + "."));
        listener.published(ACTION, results, 0);
    }

    record Cards(List<DynamicViewable> cards, int matched) { }

    /** Exact typed links only. Missing, conflicting and non-unique identities stay visibly unlinked. */
    static Cards cards(MantoArgonautsQuery.Result result, List<Viewable> loaded) {
        Map<String, List<Viewable>> byQid = new LinkedHashMap<>();
        for (Viewable instance : loaded) {
            String qid = SourceIdentities.wikidataQid(instance);
            if (qid != null) byQid.computeIfAbsent(qid, ignored -> new ArrayList<>()).add(instance);
        }
        var matched = new LinkedHashSet<String>();
        var cards = result.assertions().stream().map(assertion -> {
            var card = new DynamicViewable(assertion.id(),
                    assertion.predicate().isBlank() ? "MANTO " + assertion.id()
                            : assertion.predicate() + " — " + assertion.id());
            card.type(TYPE);
            card.put("MANTO record", LinkedTextSequence.of(
                    LinkedTextSequence.link("MANTO " + assertion.id(), assertion.url())));
            List<LinkedTextSequence.Part> citations = new ArrayList<>();
            for (var citation : assertion.citations()) {
                if (!citations.isEmpty()) citations.add(LinkedTextSequence.text("\n"));
                citations.add(LinkedTextSequence.link(citation.label()
                        + (citation.range() ? " (overlapping range)" : ""), citation.url()));
            }
            card.put("Ancient citations", sequence(citations));
            if (!assertion.otherSourceRefs().isEmpty()) {
                card.put("Other MANTO source references", String.join(", ", assertion.otherSourceRefs()));
            }
            List<LinkedTextSequence.Part> roles = new ArrayList<>();
            for (var role : assertion.roles()) {
                if (!roles.isEmpty()) roles.add(LinkedTextSequence.text("\n"));
                roles.add(LinkedTextSequence.text(role.name() + ": "));
                for (int i = 0; i < role.participants().size(); i++) {
                    if (i > 0) roles.add(LinkedTextSequence.text("; "));
                    var participant = role.participants().get(i);
                    roles.add(LinkedTextSequence.link(participant.label(), participant.url()));
                    appendCandidate(roles, result, participant, byQid, matched);
                }
            }
            if (!roles.isEmpty()) card.put("Roles and candidate links", sequence(roles));
            if (!assertion.notes().isEmpty()) card.put("Source notes", String.join("; ", assertion.notes()));
            return card;
        }).toList();
        return new Cards(cards, matched.size());
    }

    private static void appendCandidate(List<LinkedTextSequence.Part> parts, MantoArgonautsQuery.Result result,
            MantoArgonautsQuery.Participant participant, Map<String, List<Viewable>> byQid,
            LinkedHashSet<String> matched) {
        List<String> ids = result.qids().get(participant.id());
        if (ids == null || ids.isEmpty()) {
            parts.add(LinkedTextSequence.text(ids == null ? " (entity not read)" : " (no published QID)"));
            return;
        }
        parts.add(LinkedTextSequence.text(" ("));
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) parts.add(LinkedTextSequence.text(", "));
            parts.add(LinkedTextSequence.link(ids.get(i), "https://www.wikidata.org/wiki/" + ids.get(i)));
        }
        List<Viewable> matches = ids.size() == 1 ? byQid.getOrDefault(ids.getFirst(), List.of()) : List.of();
        if (matches.size() == 1) {
            matched.add(participant.id());
            var instance = matches.getFirst();
            parts.add(LinkedTextSequence.text(" → candidate: "));
            parts.add(LinkedTextSequence.reference(instance.getDisplayName(), instance));
            parts.add(LinkedTextSequence.text(" (" + instance.typeName() + ")"));
        } else {
            parts.add(LinkedTextSequence.text(ids.size() > 1 ? " — ambiguous MANTO mapping"
                    : matches.isEmpty() ? " — no loaded instance" : " — ambiguous loaded instances"));
        }
        parts.add(LinkedTextSequence.text(")"));
    }

    private static LinkedTextSequence sequence(List<LinkedTextSequence.Part> parts) {
        return LinkedTextSequence.of(parts.toArray(LinkedTextSequence.Part[]::new));
    }

    void refresh() {
        clearResult();
        status.setText(READY);
    }

    private void clearResult() {
        if (view != null) view.dispose();
        view = null;
        results.removeAll();
        listener.invalidated(ACTION);
    }

    boolean requestStopRun(Component owner) {
        return !running || SwingCancellationConfirmation.requestForVisibleRun(owner, queries.runner()::cancel);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        queries.close();
        if (running) selection.setRunning(this, false);
        clearResult();
    }
}
