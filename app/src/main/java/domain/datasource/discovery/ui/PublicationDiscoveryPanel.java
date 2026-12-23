package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.config.CitedPassageSave;
import domain.config.TextSource;
import domain.curation.Curatable;
import domain.curation.CurationStaging;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.text.PublicationSearch;
import domain.datasource.text.TextSourceReader;
import domain.datasource.text.TextSourceReader.Passage;
import domain.enrichment.LoadedNameMatches;
import domain.enrichment.CitedMembership;
import domain.enrichment.EnrichmentDecisionApplier;
import domain.enrichment.ui.FindDataBatchReviewPanel;
import domain.transform.DynamicViewable;
import domain.transform.app.ConfiguredGroups;
import domain.transform.ui.ProjectBacking;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.WorkbenchResultViews;
import domain.workbench.ui.SourceChoicePicker;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.group.ViewableGroup;
import objectview.utils.BrowserLauncher;
import objectview.utils.swing.WrapLayout;
import objectview.view.SearchableView;
import process.swing.SwingCancellationConfirmation;
import process.swing.Dialogs;
import work.Query;
import work.QueryContext;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Comparator;
import java.util.concurrent.ExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Searches for publications and reviews names in explicitly selected, cited text. */
public final class PublicationDiscoveryPanel extends JPanel implements AutoCloseable {
    public static final String ACTION = "publications.search";
    public static final String TITLE = "Search publications";
    private static final String RECORD = "Publication";

    static {
        RecordTypes.declare(RECORD, RecordTypes.display("Title"), RecordTypes.text("Authors"),
                RecordTypes.value("Publication link"), RecordTypes.value("PDF link"));
    }

    private record Location(TextSource source, String location) {
        @Override public String toString() { return source.displayName() + " · " + location; }
    }

    private record ReviewedPassage(DomainModel domain, String memberClass,
                                   EvidenceFragment evidence, List<Viewable> candidates) { }

    private final Supplier<DomainModel> domain;
    private final SwingQuerySession queries;
    private final WorkbenchResultViews results = new WorkbenchResultViews();
    private final Map<String, PublicationSearch.Work> works = new LinkedHashMap<>();
    private final JTextField terms = new JTextField(25);
    private final JSpinner limit = new JSpinner(new SpinnerNumberModel(10, 1, 25, 1));
    private final JTextField pdfUrl = new JTextField(30);
    private final JSpinner pdfPage = new JSpinner(new SpinnerNumberModel(1, 1, Integer.MAX_VALUE, 1));
    private final JButton search = new JButton(TITLE);
    private final JButton preview = new JButton("Preview PDF page");
    private final JButton configured = new JButton("Read a configured text source…");
    private final JButton cancel = new JButton("Cancel");
    private final JButton usePublication = new JButton("Use selected PDF");
    private final JButton openCitation = new JButton("Open citation");
    private final JButton review = new JButton("Review selected text");
    private final JButton savePassage = new JButton("Save as Text source…");
    private final JButton reviewLinks = new JButton("Review links to group…");
    private final JComboBox<Passage> passages = new JComboBox<>();
    private final JComboBox<String> targetClass = new JComboBox<>();
    private final JTextArea wording = new JTextArea(12, 72);
    private final JLabel status = new JLabel("Search Crossref, enter a PDF link, or read a configured text source.");
    private final JLabel reviewStatus = new JLabel("Select a passage or highlight part of its text to review.");
    private final JTextArea ambiguities = new JTextArea(3, 60);
    private final JPanel reader = new JPanel(new BorderLayout(4, 4));
    private final JPanel matches = new JPanel(new BorderLayout(4, 4));
    private final JSplitPane passageView = new JSplitPane(JSplitPane.VERTICAL_SPLIT, reader, matches);
    private DiscoveryResultListener resultListener = DiscoveryResultListener.NONE;
    private SearchableView publicationView;
    private SearchableView matchView;
    private PublicationSearch.Work selectedWork;
    private PublicationSearch.Work chosenPdf;
    private ReviewedPassage reviewed;
    private BooleanSupplier mayWrite = () -> true;
    private Consumer<TextSource> sourceSaved = source -> { };
    private Runnable linksAccepted = () -> { };
    private Consumer<Boolean> writing = active -> { };
    private boolean saving;
    private int projectVersion;
    private boolean closed;

    public PublicationDiscoveryPanel(Supplier<DomainModel> domain, SwingQuerySession hostQueries) {
        super(new BorderLayout(4, 4));
        this.domain = domain;
        queries = hostQueries == null ? new SwingQuerySession(new QueryContext()) : hostQueries.companion();
        setName(ACTION);
        var logs = new JButton("Query logs");
        logs.addActionListener(event -> queries.showLogs(this));
        var controls = new JPanel();
        controls.setLayout(new BoxLayout(controls, BoxLayout.Y_AXIS));
        controls.add(row(label("Search terms", terms), terms, label("Limit", limit), limit, search, cancel, logs));
        controls.add(row(label("HTTPS PDF link", pdfUrl), pdfUrl, label("PDF page", pdfPage), pdfPage, preview, configured));
        controls.add(status);
        add(controls, BorderLayout.NORTH);
        add(results, BorderLayout.CENTER);

        wording.setEditable(false);
        wording.setLineWrap(true);
        wording.setWrapStyleWord(true);
        passages.setPrototypeDisplayValue(new Passage("", "Select a passage", "", "", null));
        passages.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean selected, boolean focus) {
                String text = value instanceof Passage passage ? passage.label() : "";
                return super.getListCellRendererComponent(list, text, index, selected, focus);
            }
        });
        reader.add(row(label("Passage", passages), passages, openCitation, savePassage), BorderLayout.NORTH);
        reader.add(new JScrollPane(wording), BorderLayout.CENTER);
        reader.add(row(label("Match within class", targetClass), targetClass, review, reviewLinks), BorderLayout.SOUTH);
        matches.add(reviewStatus, BorderLayout.NORTH);
        ambiguities.setEditable(false);
        ambiguities.setLineWrap(true);
        ambiguities.setWrapStyleWord(true);
        passageView.setResizeWeight(0.55);
        passageView.setContinuousLayout(true);

        search.addActionListener(event -> search());
        terms.addActionListener(event -> { if (search.isEnabled()) search(); });
        preview.addActionListener(event -> readPdf());
        configured.addActionListener(event -> readConfigured());
        usePublication.addActionListener(event -> useSelectedPdf());
        passages.addActionListener(event -> showPassage());
        targetClass.addActionListener(event -> resetReview());
        openCitation.addActionListener(event -> {
            if (passages.getSelectedItem() instanceof Passage passage) {
                BrowserLauncher.open(passage.fragment().document().url());
            }
        });
        review.addActionListener(event -> reviewText());
        savePassage.addActionListener(event -> saveSelectedPassage());
        reviewLinks.addActionListener(event -> chooseGroup());
        SwingCancellationConfirmation.wire(cancel, this, () -> queries.runner().isRunning(), queries.runner()::cancel);
        queries.runner().onRunningChanged(active -> updateButtons());
        populateClasses();
        updateButtons();
    }

    public void setResultListener(DiscoveryResultListener listener) { resultListener = listener; }

    public void projectEdits(BooleanSupplier mayWrite, Consumer<TextSource> sourceSaved,
            Runnable linksAccepted, Consumer<Boolean> writing) {
        this.mayWrite = mayWrite;
        this.sourceSaved = sourceSaved;
        this.linksAccepted = linksAccepted;
        this.writing = writing;
    }

    private static JPanel row(Component... controls) {
        var row = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        for (var control : controls) row.add(control);
        return row;
    }

    private static JLabel label(String title, Component control) {
        var label = new JLabel(title);
        label.setLabelFor(control);
        return label;
    }

    private void updateButtons() {
        boolean ready = !closed && !saving && !queries.runner().isRunning();
        search.setEnabled(ready);
        preview.setEnabled(ready);
        configured.setEnabled(ready && !configuredLocations().isEmpty());
        usePublication.setEnabled(ready && selectedWork != null && !selectedWork.pdfUrl().isBlank());
        cancel.setEnabled(!closed && queries.runner().isRunning());
        openCitation.setEnabled(passages.getSelectedItem() != null);
        review.setEnabled(ready && passages.getSelectedItem() != null && targetClass.getSelectedItem() != null);
        var backing = domain.get().capability(ProjectBacking.class);
        boolean savedProject = backing != null && backing.saveGuard() != null;
        savePassage.setEnabled(ready && savedProject && passages.getSelectedItem() != null);
        var curated = domain.get().capability(Curatable.class);
        reviewLinks.setEnabled(ready && savedProject && curated != null && curated.curation() != null
                && reviewed != null && !reviewed.candidates().isEmpty());
    }

    private void search() {
        try {
            var query = new PublicationSearch(terms.getText(), (Integer) limit.getValue());
            run(query, "Searching Crossref for “" + query.terms() + "”…", this::showPublications);
        } catch (IllegalArgumentException ex) {
            status.setText(ex.getMessage());
        }
    }

    private <T> void run(Query<T> query, String running, java.util.function.Consumer<T> done) {
        if (closed || queries.runner().isRunning()) return;
        status.setText(running);
        int started = projectVersion;
        queries.runner().runOnCompletion(query, value -> { if (isCurrent(started)) done.accept(value); },
                error -> { if (isCurrent(started)) status.setText(error.getMessage()); },
                () -> { if (isCurrent(started)) status.setText("Request cancelled."); });
    }

    private boolean isCurrent(int version) { return !closed && projectVersion == version; }

    private void showPublications(List<PublicationSearch.Work> found) {
        int old = results.indexOfTab("Publications");
        if (old >= 0) results.removeTabAt(old);
        if (publicationView != null) publicationView.dispose();
        works.clear();
        selectedWork = null;
        List<DynamicViewable> cards = found.stream().map(work -> {
            works.put(work.doi(), work);
            var card = new DynamicViewable(work.doi(), work.title());
            card.type(RECORD);
            card.put("Authors", work.authors());
            card.put("Publication link", link("Open publication", work.recordUrl()));
            if (!work.pdfUrl().isBlank()) card.put("PDF link", link("Open PDF", work.pdfUrl()));
            return card;
        }).toList();
        publicationView = SearchableView.builder(cards).columns(1)
                .sample(DynamicViewable.recordSample("publication-sample", RECORD, cards))
                .emptyMessage("No publications found. Try other search terms or enter a known PDF link.")
                .selectionListener(selected -> {
                    selectedWork = selected instanceof Viewable value ? works.get(value.getIdentifier()) : null;
                    updateButtons();
                }).build();
        var panel = new JPanel(new BorderLayout());
        panel.add(row(usePublication), BorderLayout.NORTH);
        panel.add(publicationView, BorderLayout.CENTER);
        results.addResultTab("Publications", cards, panel);
        status.setText(found.size() + " publications in this search. Open a publication or select its PDF.");
        publish("Publications");
        updateButtons();
    }

    private static LinkedTextSequence link(String label, String url) {
        return LinkedTextSequence.of(LinkedTextSequence.link(label, url));
    }

    private void useSelectedPdf() {
        chosenPdf = selectedWork;
        pdfUrl.setText(chosenPdf.pdfUrl());
        pdfPage.setValue(1);
        status.setText("PDF selected. Choose the PDF page to preview.");
    }

    private void readPdf() {
        String url = pdfUrl.getText().strip();
        int page = (Integer) pdfPage.getValue();
        String title = chosenPdf != null && url.equals(chosenPdf.pdfUrl()) ? chosenPdf.title() : "";
        read("Preview PDF page " + page, url,
                context -> List.of(TextSourceReader.readPublicationPage(url, page, title, context)));
    }

    private List<Location> configuredLocations() {
        var backing = domain.get().capability(ProjectBacking.class);
        if (backing == null) return List.of();
        return backing.projectModel().textSources().stream().filter(TextSource::isConfigured)
                .flatMap(source -> source.pages().stream().map(location -> new Location(source, location))).toList();
    }

    private void readConfigured() {
        List<Location> options = configuredLocations();
        if (options.isEmpty()) return;
        var chosen = (Location) JOptionPane.showInputDialog(this, "Choose a configured location.",
                "Text sources", JOptionPane.PLAIN_MESSAGE, null, options.toArray(), options.getFirst());
        if (chosen == null) return;
        var source = chosen.source().copy();
        read("Read configured text source", chosen.toString(),
                context -> TextSourceReader.read(source, chosen.location(), context));
    }

    @FunctionalInterface
    private interface PassageRead {
        List<Passage> read(QueryContext context) throws Exception;
    }

    private void read(String purpose, String location, PassageRead reader) {
        var query = new Query<List<Passage>>() {
            @Override public String purpose() { return purpose; }
            @Override public String skeleton() { return "Read text at its cited location"; }
            @Override public String queryType() { return "Text sources"; }
            @Override public Map<String, String> parameters() { return Map.of("Location", location); }
            @Override public List<Passage> execute(QueryContext context) throws Exception { return reader.read(context); }
            @Override public int rowCount(List<Passage> value) { return value.size(); }
        };
        run(query, "Reading " + location + "…", read -> {
            passages.setModel(new DefaultComboBoxModel<>(read.toArray(Passage[]::new)));
            if (results.indexOfTab("Passage review") < 0) results.addResultTab("Passage review", List.of(), passageView);
            showPassage();
            status.setText(read.isEmpty() ? "No passages at this location."
                    : "Choose a passage or highlight text, then review the cards it names.");
        });
    }

    private void publish(String title) { resultListener.published(ACTION, results, results.indexOfTab(title)); }

    private void showPassage() {
        var passage = (Passage) passages.getSelectedItem();
        wording.setText(passage == null ? "" : passage.fragment().excerpt());
        wording.setCaretPosition(0);
        openCitation.setToolTipText(passage == null ? null : passage.citationLabel());
        resetReview();
        updateButtons();
    }

    private void populateClasses() {
        var model = domain.get();
        var present = new LinkedHashSet<String>();
        for (var instance : model.memberRoots()) {
            present.addAll(model.directClasses(instance));
        }
        targetClass.setModel(new DefaultComboBoxModel<>(present.stream().filter(model::entityIdentity)
                .sorted(String.CASE_INSENSITIVE_ORDER).toArray(String[]::new)));
    }

    private void reviewText() {
        var passage = (Passage) passages.getSelectedItem();
        String type = (String) targetClass.getSelectedItem();
        if (passage == null || type == null) return;
        var model = domain.get();
        List<? extends Viewable> scope = model.memberRoots().stream()
                .filter(card -> model.isInstanceOf(card, type)).toList();
        EvidenceFragment evidence = selectedEvidence(passage.fragment(),
                wording.getSelectionStart(), wording.getSelectionEnd());
        var found = LoadedNameMatches.of(scope, LoadedNameMatches::labelAndAliases).find(evidence.excerpt());
        clearMatches();
        reviewed = new ReviewedPassage(model, type, evidence,
                found.hits().stream().map(LoadedNameMatches.Hit::candidate).toList());
        var cards = new LinkedHashSet<Viewable>();
        found.hits().forEach(hit -> cards.add(hit.candidate()));
        found.ambiguous().forEach(hit -> cards.addAll(hit.candidates()));
        matchView = SearchableView.builder(new ArrayList<>(cards)).columns(1)
                .declaredRootType(type).sample(model.configSample(type))
                .fieldTypes(model.fieldTypes(type)).typeSchemas(model::fieldSchema)
                .emptyMessage("No loaded cards in this class matched names in the reviewed text.").build();
        matches.add(matchView, BorderLayout.CENTER);
        reviewStatus.setText(found.hits().size() + " named cards, " + found.ambiguous().size()
                + " ambiguous names. Check the passage before applying any claim.");
        if (!found.ambiguous().isEmpty()) {
            ambiguities.setText(String.join("\n", found.ambiguous().stream()
                    .map(hit -> "“" + hit.phrase() + "” names " + hit.candidates().size() + " cards.").toList()));
            matches.add(new JScrollPane(ambiguities), BorderLayout.SOUTH);
        }
        matches.setBorder(BorderFactory.createTitledBorder(passage.citationLabel()));
        if (evidence != passage.fragment()) {
            var excerpt = new JTextArea(evidence.excerpt(), 3, 60);
            excerpt.setEditable(false);
            excerpt.setLineWrap(true);
            excerpt.setWrapStyleWord(true);
            var header = new JPanel(new BorderLayout());
            header.add(new JScrollPane(excerpt), BorderLayout.CENTER);
            header.add(reviewStatus, BorderLayout.SOUTH);
            matches.add(header, BorderLayout.NORTH);
        }
        publishReview(List.copyOf(cards));
        updateButtons();
        matches.revalidate();
        matches.repaint();
    }

    private void saveSelectedPassage() {
        var passage = (Passage) passages.getSelectedItem();
        var project = domain.get().capability(ProjectBacking.class);
        if (passage == null || project == null || project.saveGuard() == null || !mayWrite.getAsBoolean()) return;
        var fragment = selectedEvidence(passage.fragment(), wording.getSelectionStart(), wording.getSelectionEnd());
        String name = JOptionPane.showInputDialog(this,
                "Name the passage to save in " + project.modelFile().getPath(), passage.citationLabel());
        if (name == null || name.isBlank()) return;
        var source = TextSource.citedPassage(name, fragment);
        if (project.projectModel().findTextSource(source.name()) != null) {
            saveError("A Text source named “" + source.name() + "” already exists.");
            return;
        }
        saving = true;
        writing.accept(true);
        status.setText("Saving the cited passage to " + project.modelFile().getName() + "…");
        updateButtons();
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                CitedPassageSave.save(source, project.modelFile(), project.saveGuard());
                return null;
            }

            @Override protected void done() {
                try {
                    get();
                    project.projectModel().addTextSource(source);
                    status.setText("Saved “" + source.name() + "” in Text sources.");
                    sourceSaved.accept(source);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    saveError("Saving the passage was interrupted.");
                } catch (ExecutionException ex) {
                    saveError(ex.getCause().getMessage());
                } finally {
                    saving = false;
                    writing.accept(false);
                    updateButtons();
                }
            }
        }.execute();
    }

    private void chooseGroup() {
        var result = reviewed;
        if (result == null || result.domain() != domain.get() || !mayWrite.getAsBoolean()) return;
        var groups = ConfiguredGroups.membershipTargets(result.domain(), result.memberClass()).stream()
                .sorted(Comparator.comparing(target -> target.group().getDisplayName(), String.CASE_INSENSITIVE_ORDER))
                .map(target -> new SourceChoicePicker.Choice<ViewableGroup<?>>(target.group(), target.group().getDisplayName(),
                        target.group().typeName(), "")).toList();
        if (groups.isEmpty()) {
            Dialogs.showMessage(this, "There are no loaded groups that accept " + result.memberClass() + " cards.",
                    "Review links to group", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        SourceChoicePicker.choose(this, "Choose a group", "Search", groups,
                "Choose the group that the selected passage describes.", null, null, group -> {
            if (result.domain() != domain.get() || !mayWrite.getAsBoolean()) return;
            var target = ConfiguredGroups.membershipTarget(result.domain(), group);
            var curated = result.domain().capability(Curatable.class);
            if (target == null || curated == null || curated.curation() == null) return;
            var proposals = CitedMembership.propose(result.domain(), target, result.evidence(), result.candidates());
            FindDataBatchReviewPanel.showExplicitReview(this, "Review cited membership — " + group.getDisplayName(),
                    "Select the cards the passage supports as members of “" + group.getDisplayName() + "”. "
                            + "An existing member gains the citation.",
                    proposals, decision -> {
                        try {
                            EnrichmentDecisionApplier.acceptAndSave(result.domain(),
                                    CurationStaging.forCuration(curated.curation()), decision.accepted());
                            status.setText("Saved cited membership for “" + group.getDisplayName() + "”.");
                            linksAccepted.run();
                            return true;
                        } catch (Exception ex) {
                            saveError(ex.getMessage());
                            return false;
                        }
                    });
        });
    }

    private void saveError(String message) {
        Dialogs.showMessage(this, message, "Could not save passage or links", JOptionPane.ERROR_MESSAGE);
    }

    static EvidenceFragment selectedEvidence(EvidenceFragment fragment, int start, int end) {
        if (start == end) return fragment;
        String selection = fragment.excerpt().substring(start, end);
        if (selection.isBlank()) return fragment;
        return fragment.startOffset() < 0
                ? EvidenceFragment.excerpt(fragment.document(), fragment.section(), selection)
                : EvidenceFragment.positioned(fragment.document(), fragment.section(),
                        fragment.startOffset() + start, selection);
    }

    private void resetReview() {
        clearMatches();
        if (results.indexOfTab("Passage review") >= 0) publishReview(List.of());
    }

    private void publishReview(List<Viewable> cards) {
        int index = results.indexOfTab("Passage review");
        if (index >= 0) results.removeTabAt(index);
        results.addResultTab("Passage review", cards, passageView);
        publish("Passage review");
    }

    private void clearMatches() {
        reviewed = null;
        if (matchView != null) matchView.dispose();
        matchView = null;
        matches.removeAll();
        matches.setBorder(null);
        reviewStatus.setText("Select a passage or highlight part of its text to review.");
        matches.add(reviewStatus, BorderLayout.NORTH);
        matches.revalidate();
        matches.repaint();
        updateButtons();
    }

    void refresh() {
        projectVersion++;
        clearMatches();
        results.removeAll();
        populateClasses();
        passages.removeAllItems();
        if (publicationView != null) publicationView.dispose();
        publicationView = null;
        works.clear();
        selectedWork = null;
        status.setText("Search Crossref, enter a PDF link, or read a configured text source.");
        resultListener.invalidated(ACTION);
        updateButtons();
    }

    public boolean requestStopRun(Component owner) {
        return !saving && (!queries.runner().isRunning()
                || SwingCancellationConfirmation.requestForVisibleRun(owner, queries.runner()::cancel));
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        queries.close();
        if (publicationView != null) publicationView.dispose();
        clearMatches();
    }
}
