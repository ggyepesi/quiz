package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.datasource.wikipedia.WikipediaCategoryMatchQuery;
import domain.datasource.wikipedia.WikipediaCategoryMatchQuery.Match;
import domain.datasource.wikipedia.WikipediaCategoryMatchQuery.Outcome;
import domain.datasource.wikipedia.WikipediaCategoryMatchQuery.Target;
import domain.provenance.SourceIdentities;
import domain.transform.DynamicViewable;
import domain.transform.ui.BoundedInstanceSelection;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.WorkbenchResultViews;
import objectview.Viewable;
import objectview.field.FieldKind;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.media.MediaValue;
import objectview.utils.swing.WrapLayout;
import objectview.view.SearchableView;
import process.swing.SwingCancellationConfirmation;
import wikidata.explore.CommonsMedia;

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
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/** Category-led inspection. The displayed field identifies the scope across all loaded classes. */
final class WikipediaCategoryMatchPanel extends JPanel implements AutoCloseable {
    static final String ACTION = "wikipedia.preview-category-matches";
    static final String TITLE = "Preview category matches";
    private static final String TYPE = "Wikipedia category match";
    private static final String READY = "Match direct category articles to loaded instances through their configured Wikidata relationship. "
            + "The displayed image field selects the classes to check. This is a read-only preview.";

    static {
        RecordTypes.declare(TYPE, RecordTypes.display("Article"), RecordTypes.value("Wikipedia article"),
                RecordTypes.value("Loaded instances"), RecordTypes.value("Displayed images"),
                RecordTypes.value("Images recorded in Wikidata"), RecordTypes.text("Finding"));
    }

    private final Supplier<DomainModel> domain;
    private final BoundedInstanceSelection scope;
    private final SwingQuerySession queries;
    private final JTextField category = new JTextField(22);
    private final JTextField relationship = new JTextField(6);
    private final JTextField images = new JTextField(6);
    private final JComboBox<String> field = new JComboBox<>();
    private final JButton preview = new JButton(TITLE);
    private final JButton cancel = new JButton("Cancel");
    private final JTextArea status = new JTextArea(2, 30);
    private final WorkbenchResultViews results = new WorkbenchResultViews();
    private final List<SearchableView> views = new ArrayList<>();
    private DiscoveryResultListener listener = DiscoveryResultListener.NONE;
    private boolean closed;

    WikipediaCategoryMatchPanel(Supplier<DomainModel> domain, BoundedInstanceSelection scope,
            SwingQuerySession hostQueries) {
        super(new BorderLayout(4, 4));
        this.domain = domain;
        this.scope = scope;
        queries = hostQueries == null ? SwingQuerySession.openWorkbench() : hostQueries.companion();
        setName(ACTION);
        JPanel inputs = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        addInput(inputs, "Wikipedia category", category);
        addInput(inputs, "Wikidata relationship property", relationship);
        addInput(inputs, "Wikidata image property", images);
        addInput(inputs, "Displayed image field", field);

        JPanel buttons = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        buttons.add(preview);
        buttons.add(cancel);
        var logs = new JButton("Query logs");
        buttons.add(logs);
        logs.addActionListener(event -> queries.showLogs(this));

        JPanel header = new JPanel(new BorderLayout(4, 4));
        header.add(inputs, BorderLayout.NORTH);
        header.add(buttons, BorderLayout.CENTER);
        status.setEditable(false);
        status.setOpaque(false);
        status.setLineWrap(true);
        status.setWrapStyleWord(true);
        header.add(status, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        add(results, BorderLayout.CENTER);

        preview.addActionListener(event -> preview());
        SwingCancellationConfirmation.wire(cancel, this, queries.runner()::isRunning, queries.runner()::cancel);
        queries.runner().onRunningChanged(active -> {
            scope.setRunning(this, active);
            updateActions();
        });
        scope.addHost(new BoundedInstanceSelection.Host() {
            @Override public void selectionChanged(String reason) { }
            @Override public void updateActions() { WikipediaCategoryMatchPanel.this.updateActions(); }
        });
        refresh();
    }

    private static void addInput(JPanel inputs, String name, JComponent control) {
        var label = new JLabel(name);
        label.setLabelFor(control);
        inputs.add(label);
        inputs.add(control);
    }

    void setResultListener(DiscoveryResultListener listener) { this.listener = listener; }

    void refresh() {
        clearResults();
        Object selected = field.getSelectedItem();
        field.removeAllItems();
        DomainModel model = domain.get();
        if (!model.memberRoots().isEmpty()) {
            model.types().stream().filter(model::entityIdentity).map(model::fieldSchema).filter(Objects::nonNull)
                    .map(FieldSchema::fields).flatMap(List::stream)
                    .filter(value -> value.valueKind() == FieldKind.MEDIA).map(value -> value.name())
                    .distinct().sorted().forEach(field::addItem);
        }
        if (selected != null) field.setSelectedItem(selected);
        status.setText(field.getItemCount() == 0 ? "Load a project with an image field." : READY);
        updateActions();
    }

    private void updateActions() {
        boolean running = queries.runner().isRunning();
        preview.setEnabled(!closed && scope.canRun() && !running && field.getItemCount() > 0);
        preview.setText(running ? "Reading category matches…" : TITLE);
        cancel.setEnabled(!closed && running);
        category.setEnabled(!running);
        relationship.setEnabled(!running);
        images.setEnabled(!running);
        field.setEnabled(!running);
    }

    private void preview() {
        if (closed || !scope.canRun()) return;
        DomainModel model = domain.get();
        String fieldName = (String) field.getSelectedItem();
        WikipediaCategoryMatchQuery query;
        try {
            query = new WikipediaCategoryMatchQuery(category.getText().strip(), relationship.getText().strip(),
                    images.getText().strip(), targets(model, fieldName));
        } catch (IllegalArgumentException ex) {
            status.setText(ex.getMessage());
            return;
        }
        clearResults();
        status.setText("Reading Wikipedia category articles and matching them to loaded instances through Wikidata.");
        queries.runner().runOnCompletion(query, matches -> {
            if (closed || model != domain.get()) return;
            showResults(model, matches);
            status.setText(query.summary(matches) + ". Read-only preview.");
        }, error -> {
            if (!closed) status.setText("The category preview could not finish. See Query logs for details.");
        }, () -> { if (!closed) status.setText("Category preview cancelled."); });
    }

    static List<Target> targets(DomainModel model, String fieldName) {
        List<Target> found = new ArrayList<>();
        for (Viewable instance : model.memberRoots()) {
            String type = model.mostSpecificClass(instance);
            if (type == null || !model.entityIdentity(type)) continue;
            FieldSchema schema = model.fieldSchema(type);
            var field = schema == null ? null : schema.field(fieldName);
            if (field == null || field.valueKind() != FieldKind.MEDIA) continue;
            String qid = SourceIdentities.wikidataQid(instance);
            if (qid != null) found.add(new Target(instance, qid,
                    displayedFiles(FieldSet.of(instance, schema).read(fieldName))));
        }
        return List.copyOf(found);
    }

    static List<String> displayedFiles(Object value) {
        Collection<?> values = value instanceof Collection<?> many ? many : value == null ? List.of() : List.of(value);
        return values.stream().map(item -> item instanceof MediaValue media ? media.mediaUrl() : item instanceof String text ? text : "")
                .filter(Objects::nonNull).filter(url -> url.startsWith("https://commons.wikimedia.org/wiki/Special:FilePath/")
                        || url.startsWith("https://upload.wikimedia.org/wikipedia/commons/"))
                .map(CommonsMedia::fileName).map(WikipediaCategoryMatchQuery::normalizeFile).distinct().toList();
    }

    private void showResults(DomainModel model, List<Match> matches) {
        addResults(model, "Matched", matches, Outcome.MATCHED);
        addResults(model, "Needs review", matches, Outcome.REVIEW);
        addResults(model, "Unmatched", matches, Outcome.UNMATCHED);
        listener.published(ACTION, results, 0);
    }

    private void addResults(DomainModel model, String name, List<Match> matches, Outcome outcome) {
        var cards = matches.stream().filter(match -> match.outcome() == outcome)
                .map(WikipediaCategoryMatchPanel::card).toList();
        var view = SearchableView.builder(cards).columns(1)
                .sample(DynamicViewable.recordSample("wikipedia-category-match", TYPE, cards))
                .typeSchemas(model::fieldSchema).emptyMessage("No articles in this result.").build();
        views.add(view);
        results.addTab(name + " — " + cards.size(), view);
    }

    static DynamicViewable card(Match match) {
        var article = match.article();
        var card = new DynamicViewable("wikipedia-category-page:" + article.pageId(), article.title());
        card.type(TYPE);
        card.put("Wikipedia article", LinkedTextSequence.of(LinkedTextSequence.link(article.title(), article.wikipediaUrl())));
        card.put("Loaded instances", match.candidates().stream().map(candidate -> candidate.target().instance()).toList());
        putFiles(card, "Displayed images", match.candidates().stream().flatMap(c -> c.target().displayedFiles().stream()).toList());
        putFiles(card, "Images recorded in Wikidata", match.candidates().stream().flatMap(c -> c.recordedFiles().stream()).toList());
        card.put("Finding", match.reason());
        return card;
    }

    private static void putFiles(DynamicViewable card, String field, List<String> names) {
        if (!names.isEmpty()) card.put(field, names.stream().distinct()
                .map(name -> LinkedTextSequence.of(LinkedTextSequence.link(name, CommonsMedia.filePathUrl(name)))).toList());
    }

    private void clearResults() {
        views.forEach(SearchableView::dispose);
        views.clear();
        results.removeAll();
        listener.invalidated(ACTION);
    }

    boolean requestStopRun(Component owner) {
        return !queries.runner().isRunning()
                || SwingCancellationConfirmation.requestForVisibleRun(owner, queries.runner()::cancel);
    }

    @Override public void close() {
        closed = true;
        queries.close();
        clearResults();
    }
}
