package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.datasource.wikipedia.WikipediaPairPreviewQuery;
import domain.datasource.wikipedia.WikipediaPairPreviewQuery.Outcome;
import domain.datasource.wikipedia.WikipediaPairPreviewQuery.Pair;
import domain.datasource.wikipedia.WikipediaPairAcceptance.Request;
import domain.datasource.wikipedia.WikipediaPairPreviewQuery.Result;
import domain.datasource.wikipedia.WikipediaPairPreviewQuery.SavedProject;
import domain.provenance.SourceIdentities;
import domain.transform.DynamicViewable;
import domain.transform.ui.BoundedInstanceSelection;
import domain.transform.ui.ProjectBacking;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.WorkbenchResultViews;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.utils.swing.WrapLayout;
import objectview.view.SearchableView;
import process.swing.SwingCancellationConfirmation;
import wikipedia.WikipediaArticleClient;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

final class WikipediaPairPreviewPanel extends JPanel implements AutoCloseable {
    static final String ACTION = "wikipedia.preview-pairs";
    static final String TITLE = "Preview pairs from a list";
    private static final String TYPE = "Wikipedia pair";
    private static final String READY = "Enter an English Wikipedia title or article URL. "
            + "Context links are optional article titles, separated by commas.";
    private static final String UNAVAILABLE = "Open a project with saved instances and loaded member cards.";

    static {
        RecordTypes.declare(TYPE, RecordTypes.display("Pair"), RecordTypes.value("Matched cards"),
                RecordTypes.text("Finding"), RecordTypes.value("List entry"), RecordTypes.value("Linked articles"));
    }

    private final Supplier<DomainModel> domain;
    private final BoundedInstanceSelection scope;
    private final SwingQuerySession queries;
    private final JTextField list = new JTextField(WikipediaPairPreviewQuery.MYTHOLOGICAL_PAIRS, 27);
    private final JTextField contexts = new JTextField("Greek mythology, Roman mythology", 25);
    private final JComboBox<String> memberClass = new JComboBox<>();
    private final JButton preview = new JButton("Preview pairs");
    private final JButton cancel = new JButton("Cancel");
    private final JTextArea status = new JTextArea(2, 28);
    private final WorkbenchResultViews results = new WorkbenchResultViews();
    private final List<SearchableView> views = new ArrayList<>();
    private DiscoveryResultListener listener = DiscoveryResultListener.NONE;
    private Function<Request, List<Pair>> acceptPairs;
    private JButton acceptSelected;
    private List<Pair> selected = List.of();
    private boolean running;
    private boolean closed;

    WikipediaPairPreviewPanel(Supplier<DomainModel> domain, BoundedInstanceSelection scope,
            SwingQuerySession hostQueries) {
        super(new BorderLayout(4, 4));
        this.domain = domain;
        this.scope = scope;
        queries = hostQueries == null ? SwingQuerySession.openWorkbench() : hostQueries.companion();
        setName(ACTION);
        list.setName("wikipedia.pairs.list");
        contexts.setName("wikipedia.pairs.context");
        memberClass.setName("wikipedia.pairs.member-class");
        JPanel inputs = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        addInput(inputs, "Wikipedia list", list);
        addInput(inputs, "Member class", memberClass);
        addInput(inputs, "Context links", contexts);
        contexts.setToolTipText("Keep entries with any of these links. Clear for an untagged list.");

        JPanel tools = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        tools.add(preview);
        tools.add(cancel);
        var logs = new JButton("Query logs");
        tools.add(logs);
        logs.addActionListener(event -> queries.showLogs(this));

        var header = new JPanel(new BorderLayout(4, 4));
        header.add(inputs, BorderLayout.NORTH);
        header.add(tools, BorderLayout.CENTER);
        status.setEditable(false);
        status.setOpaque(false);
        status.setLineWrap(true);
        status.setWrapStyleWord(true);
        header.add(status, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        add(results, BorderLayout.CENTER);

        preview.addActionListener(event -> preview());
        SwingCancellationConfirmation.wire(cancel, this, () -> running, queries.runner()::cancel);
        queries.runner().onRunningChanged(active -> {
            if (!active && running) {
                running = false;
                scope.setRunning(this, false);
                updateActions();
            }
        });
        scope.addHost(new BoundedInstanceSelection.Host() {
            @Override public void selectionChanged(String reason) { }
            @Override public void updateActions() { WikipediaPairPreviewPanel.this.updateActions(); }
        });
        refresh();
    }

    private static void addInput(JPanel row, String label, JComponent input) {
        var caption = new JLabel(label);
        caption.setLabelFor(input);
        row.add(caption);
        row.add(input);
    }

    void setResultListener(DiscoveryResultListener value) { listener = value; }
    void allowAcceptance(Function<Request, List<Pair>> accept) { acceptPairs = accept; }

    void refresh() {
        clearResults();
        String previous = (String) memberClass.getSelectedItem();
        memberClass.removeAllItems();
        var model = domain.get();
        if (savedProject(model) != null) {
            var loadedTypes = new LinkedHashSet<String>();
            for (var card : model.instances()) {
                if (SourceIdentities.wikidataQid(card) == null) continue;
                for (String direct : model.directClasses(card)) {
                    String type = direct;
                    while (type != null && loadedTypes.add(type)) type = model.baseType(type);
                }
            }
            loadedTypes.stream().filter(model::entityIdentity)
                    .sorted(String.CASE_INSENSITIVE_ORDER).forEach(memberClass::addItem);
        }
        if (previous != null) memberClass.setSelectedItem(previous);
        else memberClass.setSelectedItem("Character");
        status.setText(memberClass.getItemCount() == 0 ? UNAVAILABLE : READY);
        updateActions();
    }

    private static SavedProject savedProject(DomainModel model) {
        var project = model.capability(ProjectBacking.class);
        if (project == null || project.saveGuard() == null || !project.snapshotFile().isFile()) return null;
        return new SavedProject(project.snapshotFile(), project.modelFile(), project.saveGuard().storage());
    }

    private void updateActions() {
        preview.setEnabled(!closed && !running && scope.canRun() && memberClass.getItemCount() > 0);
        if (acceptSelected != null) {
            acceptSelected.setEnabled(!closed && !running && scope.canRun() && !selected.isEmpty());
        }
        cancel.setEnabled(!closed && running);
        list.setEnabled(!running);
        memberClass.setEnabled(!running);
        contexts.setEnabled(!running);
    }

    private void preview() {
        if (closed || running || !scope.canRun()) return;
        var model = domain.get();
        var baseline = savedProject(model);
        String type = (String) memberClass.getSelectedItem();
        if (baseline == null || type == null) {
            status.setText(UNAVAILABLE);
            return;
        }
        WikipediaPairPreviewQuery query;
        try {
            var selection = new WikipediaPairPreviewQuery.Selection(list.getText(),
                    Arrays.asList(contexts.getText().split(",")));
            query = new WikipediaPairPreviewQuery(selection, type, model.instancesOf(type), baseline);
        } catch (IllegalArgumentException ex) {
            status.setText(ex.getMessage());
            return;
        }
        clearResults();
        running = true;
        scope.setRunning(this, true);
        updateActions();
        status.setText("Reading the Wikipedia list and comparing it with the saved groups…");
        queries.runner().runOnCompletion(query, result -> {
            if (closed || model != domain.get()) return;
            showResults(model, type, result, 0);
            status.setText(result.pairs().isEmpty()
                    ? "No list entries matched. Check the article and the optional context links."
                    : query.summary(result) + ". Read-only preview.");
        }, error -> {
            if (!closed && model == domain.get()) status.setText("Preview failed. " + error.getMessage());
        }, () -> {
            if (!closed && model == domain.get()) status.setText("Preview cancelled.");
        });
    }

    private void showResults(DomainModel model, String type, Result result, int page) {
        addResults(model, type, result, Outcome.MISSING, "Missing from saved groups");
        addResults(model, type, result, Outcome.REVIEW, "Needs review");
        addResults(model, type, result, Outcome.SAVED, "Already saved");
        addResults(model, type, result, Outcome.DUPLICATE, "Repeated entries");
        if (result.count(Outcome.ACCEPTED) > 0) {
            addResults(model, type, result, Outcome.ACCEPTED, "Accepted in this session");
        }
        listener.published(ACTION, results, page);
    }

    private void addResults(DomainModel model, String memberType, Result result, Outcome outcome, String title) {
        boolean canAccept = outcome == Outcome.MISSING && acceptPairs != null;
        var cards = new ArrayList<DynamicViewable>();
        var rowsByCard = new IdentityHashMap<Object, Pair>();
        for (int index = 0; index < result.pairs().size(); index++) {
            var pair = result.pairs().get(index);
            if (pair.outcome() == outcome) {
                var card = card(result, pair, index);
                cards.add(card);
                if (canAccept) rowsByCard.put(card, pair);
            }
        }
        var builder = SearchableView.builder(cards).columns(1)
                .sample(DynamicViewable.recordSample("wikipedia-pair-sample", TYPE, cards))
                .typeSchemas(model::fieldSchema).emptyMessage("No pairs in this result.");
        if (canAccept) {
            builder.selectionSetListener(selection -> {
                selected = selection.stream().filter(rowsByCard::containsKey).map(rowsByCard::get).toList();
                updateActions();
            });
        }
        var view = builder.build();
        views.add(view);
        JComponent page = view;
        if (canAccept && !cards.isEmpty()) {
            acceptSelected = new JButton("Accept selected pairs");
            acceptSelected.setToolTipText("Select pair cards. Use Ctrl or Command to select more than one.");
            acceptSelected.addActionListener(event -> acceptSelected(model, memberType, result));
            var controls = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
            controls.add(acceptSelected);
            var content = new JPanel(new BorderLayout());
            content.add(controls, BorderLayout.NORTH);
            content.add(view, BorderLayout.CENTER);
            page = content;
            updateActions();
        }
        results.addResultTab(title, cards, page);
    }

    private void acceptSelected(DomainModel model, String memberType, Result result) {
        if (closed || running || !scope.canRun() || model != domain.get() || selected.isEmpty()) return;
        var selection = selected;
        var decisions = acceptPairs.apply(new Request(memberType, result, selection));
        if (decisions.isEmpty()) return;
        var replaced = new IdentityHashMap<Pair, Pair>();
        for (int index = 0; index < selection.size(); index++) replaced.put(selection.get(index), decisions.get(index));
        var updated = new Result(result.sourceUrl(), result.pairs().stream()
                .map(pair -> replaced.getOrDefault(pair, pair)).toList());
        long accepted = decisions.stream().filter(pair -> pair.outcome() == Outcome.ACCEPTED).count();
        long review = decisions.size() - accepted;
        clearResults();
        showResults(model, memberType, updated, accepted > 0 ? 4 : 1);
        status.setText((accepted == 0 ? "" : "Added " + accepted + " groups. See them in Show instances and use Save domain to keep them. ")
                + (review == 0 ? "" : review + " pairs need review."));
    }

    static DynamicViewable card(Result result, Pair pair, int position) {
        var card = new DynamicViewable("wikipedia-pair:" + position, pair.caption());
        card.type(TYPE);
        if (!pair.members().isEmpty()) {
            List<LinkedTextSequence.Part> names = new ArrayList<>();
            for (Viewable member : pair.members()) {
                if (!names.isEmpty()) names.add(LinkedTextSequence.text(", "));
                names.add(LinkedTextSequence.reference(member.getDisplayName(), member));
            }
            card.put("Matched cards", LinkedTextSequence.of(names.toArray(LinkedTextSequence.Part[]::new)));
        }
        card.put("Finding", pair.explanation());
        String section = pair.section().equals("Introduction") ? "Opening list" : pair.section();
        card.put("List entry", LinkedTextSequence.of(LinkedTextSequence.link(section,
                WikipediaPairPreviewQuery.sourceUrl(result, pair))));
        if (!pair.links().isEmpty()) {
            List<LinkedTextSequence.Part> articles = new ArrayList<>();
            for (var link : pair.links()) {
                if (!articles.isEmpty()) articles.add(LinkedTextSequence.text(", "));
                articles.add(LinkedTextSequence.link(link.text(), WikipediaArticleClient.pageUrl(link.targetTitle())));
            }
            card.put("Linked articles", LinkedTextSequence.of(articles.toArray(LinkedTextSequence.Part[]::new)));
        }
        return card;
    }

    private void clearResults() {
        views.forEach(SearchableView::dispose);
        views.clear();
        acceptSelected = null;
        selected = List.of();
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
        if (running) scope.setRunning(this, false);
        clearResults();
    }
}
