package domain.datasource.discovery.ui;

import domain.config.ClassSourceBindings;
import domain.curation.ManualCuration;
import domain.curation.ReviewedAdmission;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.build.ProjectLoad;
import domain.config.CitedPassageSave;
import domain.config.GeneratedProjectModel;
import domain.config.TextSource;
import domain.curation.Curatable;
import domain.curation.CurationStaging;
import domain.datasource.Datasources;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.acquisition.AcquiringClassPopulationOperation;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.text.CitedGroupDiscovery;
import domain.datasource.text.MuseumRosterMembers;
import domain.datasource.text.PublicationSearch;
import domain.datasource.text.TextSourceReader;
import domain.datasource.text.TextSourceReader.Passage;
import domain.datasource.wikidata.CollectionCandidateDiscovery;
import domain.datasource.wikidata.CollectionCandidateDiscovery.Candidate;
import domain.datasource.wikidata.CollectionCreatorsDiscovery;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.enrichment.LoadedNameMatches;
import domain.enrichment.CitedMembership;
import domain.enrichment.EnrichmentDecisionApplier;
import domain.enrichment.ui.FindDataBatchReviewPanel;
import domain.runtime.WikidataDynamicObject;
import domain.transform.DynamicViewable;
import domain.transform.app.ConfiguredGroups;
import domain.transform.ui.ProjectBacking;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.DatasourceOperationForm;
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
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Searches for publications and reviews names in explicitly selected, cited text. */
public final class PublicationDiscoveryPanel extends JPanel implements AutoCloseable {
    public static final String ACTION = "publications.search";
    public static final String TITLE = "Search publications";
    private static final String RECORD = "Publication";
    private static final String GROUP_CANDIDATE = "Cited group candidate";
    private static final String GROUP_PREVIEW = "Member lists";
    private static final String MUSEUM_ROSTER = "Member list comparison";
    private static final String COLLECTION_PREVIEW = "Museums and collections";
    private static final String CREATOR_PREVIEW = "Collection creators";

    static {
        RecordTypes.declare(RECORD, RecordTypes.display("Title"), RecordTypes.text("Authors"),
                RecordTypes.value("Publication link"), RecordTypes.value("PDF link"));
        RecordTypes.declare(GROUP_CANDIDATE, RecordTypes.display("Group"), RecordTypes.value("Wikidata"),
                RecordTypes.value("Source excerpts"), RecordTypes.text("Review"),
                RecordTypes.records("Member lists", MUSEUM_ROSTER));
        RecordTypes.declare(MUSEUM_ROSTER, RecordTypes.display("Comparison"), RecordTypes.value("Cited page"),
                RecordTypes.text("Names in the list"), RecordTypes.value("Wikidata group"),
                RecordTypes.value("Matching Wikidata members"));
    }

    private record Location(TextSource source, String location) {
        @Override public String toString() { return source.displayName() + " · " + location; }
    }

    private record ReviewedPassage(DomainModel domain, String memberClass,
                                   EvidenceFragment evidence, List<Viewable> candidates) { }

    private record RosterReview(List<MuseumRosterMembers.Member> members, Set<String> saved) { }

    record CheckRoster(MuseumRosterMembers names, String type, GeneratedProjectModel model,
                       DomainStorage storage, File snapshot) implements Query<RosterReview> {
        @Override public String purpose() { return "Check member list against saved " + type + " cards"; }
        @Override public String skeleton() { return "Names on cited pages → Wikidata identities → saved card check"; }
        @Override public Map<String, String> parameters() {
            return Map.of("Class", type, "Snapshot", snapshot.getPath(), "Group", names.group().group().label());
        }
        @Override public RosterReview execute(QueryContext context) throws Exception {
            var members = names.execute(context);
            if (!snapshot.isFile()) return new RosterReview(members, Set.of());
            var saved = context.step("Check saved " + type + " cards", "Saved instances", snapshot.getPath(),
                    Map.of("Class", type), step -> ProjectLoad.project(model, storage, snapshot).objects().stream()
                            .filter(object -> object.directClassNames().stream()
                                    .anyMatch(clazz -> model.isSameOrSubclass(clazz, type)))
                            .map(WikidataDynamicObject::qid).filter(id -> !id.isBlank())
                            .collect(java.util.stream.Collectors.toUnmodifiableSet()));
            return new RosterReview(members, saved);
        }
        @Override public int rowCount(RosterReview result) { return result.members().size(); }
    }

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
    private final JButton institutions = new JButton("Preview museums and collections…");
    private final JButton museumGroups = new JButton("Read member lists from web pages…");
    private final JButton museumMembers = new JButton("Review member list…");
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
    private SearchableView groupPreview;
    private CollectionDiscoveryResults collectionPreview;
    private SearchableView creatorPreview;
    private SearchableView matchView;
    private PublicationSearch.Work selectedWork;
    private PublicationSearch.Work chosenPdf;
    private List<CitedGroupDiscovery.Candidate> museumRosters = List.of();
    private BiConsumer<String, List<ReviewedAdmission>> generateMembers;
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
        queries = hostQueries == null ? SwingQuerySession.openWorkbench() : hostQueries.companion();
        setName(ACTION);
        var logs = new JButton("Query logs");
        logs.addActionListener(event -> queries.showLogs(this));
        var controls = new JPanel();
        controls.setLayout(new BoxLayout(controls, BoxLayout.Y_AXIS));
        controls.add(row(label("Search terms", terms), terms, label("Limit", limit), limit, search, cancel, logs));
        controls.add(row(label("HTTPS PDF link", pdfUrl), pdfUrl, label("PDF page", pdfPage), pdfPage, preview, configured, museumGroups));
        controls.add(row(institutions));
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
        museumGroups.addActionListener(event -> findMuseumGroups());
        institutions.addActionListener(event -> previewCollections());
        museumMembers.addActionListener(event -> reviewMuseumRoster());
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
            Runnable linksAccepted, Consumer<Boolean> writing,
            BiConsumer<String, List<ReviewedAdmission>> generateMembers) {
        this.mayWrite = mayWrite;
        this.sourceSaved = sourceSaved;
        this.linksAccepted = linksAccepted;
        this.writing = writing;
        this.generateMembers = generateMembers;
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
        museumGroups.setEnabled(ready);
        institutions.setEnabled(ready);
        if (collectionPreview != null) collectionPreview.ready(ready);
        preview.setEnabled(ready);
        configured.setEnabled(ready && !configuredLocations().isEmpty());
        usePublication.setEnabled(ready && selectedWork != null && !selectedWork.pdfUrl().isBlank());
        cancel.setEnabled(!closed && queries.runner().isRunning());
        openCitation.setEnabled(passages.getSelectedItem() != null);
        review.setEnabled(ready && passages.getSelectedItem() != null && targetClass.getSelectedItem() != null);
        var backing = domain.get().capability(ProjectBacking.class);
        boolean savedProject = backing != null && backing.saveGuard() != null;
        museumMembers.setEnabled(ready && savedProject && generateMembers != null && !museumRosters.isEmpty());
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

    private static DatasourceOperationForm holdingsForm() {
        String provider = WikidataDatasourceProvider.ID;
        String operation = WikidataDatasourceProvider.COLLECTION_HOLDINGS;
        var editor = new DatasourceOperationForm(Datasources.standard(), BindingScope.CLASS_POPULATION,
                choice -> choice.providerId().equals(provider) && choice.operationId().equals(operation));
        editor.operationChooserVisible(false);
        return editor;
    }

    private void previewCollections() {
        var editor = holdingsForm();
        editor.showOnlyParameters(parameter ->
                Set.of("workTypes", "collectionProperty").contains(parameter.key()));
        editor.show(new SourceRecipe(WikidataDatasourceProvider.ID, WikidataDatasourceProvider.COLLECTION_HOLDINGS, Map.of()));
        var cap = new JSpinner(new SpinnerNumberModel(CollectionCandidateDiscovery.DEFAULT_LIMIT, 1,
                CollectionCandidateDiscovery.MAX_LIMIT, 1));
        var input = new JPanel(new BorderLayout(6, 6));
        input.add(editor, BorderLayout.CENTER);
        input.add(row(label("Maximum collections", cap), cap), BorderLayout.SOUTH);
        if (Dialogs.confirmResizable(this, input, "Preview museums and collections",
                new Dimension(650, 310), null) != JOptionPane.OK_OPTION) return;
        try {
            var query = new CollectionCandidateDiscovery(editor.recipe(), (Integer) cap.getValue());
            run(query, "Counting Wikidata works by collection…", found -> showCollections(query, found));
        } catch (IllegalArgumentException invalid) {
            status.setText(invalid.getMessage());
        }
    }

    private void showCollections(CollectionCandidateDiscovery query, List<Candidate> found) {
        int previous = results.indexOfTab(COLLECTION_PREVIEW);
        if (previous >= 0) results.removeTabAt(previous);
        if (collectionPreview != null) collectionPreview.close();
        collectionPreview = new CollectionDiscoveryResults(found, query.skeleton(),
                selected -> previewCreators(query.holdings(), selected), this::findMuseumGroups);
        results.addResultTab(COLLECTION_PREVIEW, collectionPreview.cards(), collectionPreview);
        status.setText("Collections ordered by recorded works. Use Sort to compare Wikidata statement counts.");
        publish(COLLECTION_PREVIEW);
        updateButtons();
    }

    private void previewCreators(SourceRecipe scope, List<Candidate> selected) {
        if (selected.isEmpty()) return;
        var fixed = new LinkedHashMap<>(scope.parameters());
        fixed.put("collections", String.join(" ", selected.stream().map(candidate -> candidate.collection().qid()).toList()));
        if (selected.size() == 1) fixed.put("minimumCollections", "1");
        var editor = holdingsForm();
        editor.showOnlyParameters(parameter -> Set.of("creatorProperty", "minimumCollections").contains(parameter.key()));
        editor.show(new SourceRecipe(scope.providerId(), scope.operationId(), fixed));
        var input = new JPanel(new BorderLayout(6, 6));
        var collectionNames = new JTextArea(String.join("\n", selected.stream()
                .map(candidate -> candidate.collection().label()).toList()), Math.min(selected.size(), 8), 42);
        collectionNames.setEditable(false);
        input.add(new JScrollPane(collectionNames), BorderLayout.NORTH);
        input.add(editor, BorderLayout.CENTER);
        if (Dialogs.confirmResizable(this, input, "Preview creators in selected collections",
                new Dimension(650, 330), null) != JOptionPane.OK_OPTION) return;
        fixed.putAll(editor.recipe().parameters());
        var recipe = new SourceRecipe(scope.providerId(), scope.operationId(), fixed);
        try {
            var operation = Datasources.standard().require(recipe.providerId(), recipe.operationId(),
                    AcquiringClassPopulationOperation.class);
            run(new CollectionCreatorsDiscovery(operation.acquisition(recipe)),
                    "Reading holdings in " + selected.size() + " selected collections…", this::showCreators);
        } catch (IllegalArgumentException invalid) {
            status.setText(invalid.getMessage());
        }
    }

    private void showCreators(CollectionCreatorsDiscovery.Result found) {
        int previous = results.indexOfTab(CREATOR_PREVIEW);
        if (previous >= 0) results.removeTabAt(previous);
        if (creatorPreview != null) creatorPreview.dispose();
        var cards = found.shown().stream().map(CollectionDiscoveryResults::creatorCard).toList();
        creatorPreview = SearchableView.builder(cards).columns(1).sample(DynamicViewable.recordSample(
                        "creator-candidate-sample", CollectionDiscoveryResults.CREATOR, cards))
                .emptyMessage("No creators met the holdings criteria.").build();
        var panel = new JPanel(new BorderLayout());
        panel.add(new JLabel("Showing " + cards.size() + " of " + found.qualifyingCreators()
                + " qualifying creators from the selected collections."), BorderLayout.NORTH);
        panel.add(creatorPreview, BorderLayout.CENTER);
        results.addResultTab(CREATOR_PREVIEW, cards, panel);
        status.setText(found.qualifyingCreators() + " creators qualify.");
        publish(CREATOR_PREVIEW);
    }

    private void findMuseumGroups() {
        findMuseumGroups(List.of());
    }

    private void findMuseumGroups(List<Candidate> selected) {
        var links = new ArrayList<JTextArea>();
        var types = new JTextField(22);
        var records = new JPanel();
        records.setLayout(new BoxLayout(records, BoxLayout.Y_AXIS));
        if (selected.isEmpty()) {
            addRecordLinks(records, links, "HTTPS page links, one per line", 5);
        } else {
            records.add(new JLabel("Enter the HTTPS page links for each selected institution."));
            for (var candidate : selected) {
                addRecordLinks(records, links, candidate.collection().label(), 2);
            }
        }
        var input = new JPanel(new BorderLayout(4, 4));
        input.add(new JLabel("Reads text like “members of [group] (names)” or “[group] (including names)”."),
                BorderLayout.NORTH);
        input.add(new JScrollPane(records), BorderLayout.CENTER);
        input.add(row(label("Wikidata QIDs for group types", types), types), BorderLayout.SOUTH);
        if (Dialogs.confirmResizable(this, input, "Read member lists from web pages",
                new Dimension(650, 310), null) != JOptionPane.OK_OPTION) return;
        try {
            var query = new CitedGroupDiscovery(links.stream().flatMap(area -> area.getText().lines()).map(String::strip)
                    .filter(url -> !url.isEmpty()).toList(),
                    Arrays.stream(types.getText().strip().split("[,\\s]+")).filter(id -> !id.isBlank()).toList());
            run(query, "Reading pages and comparing named members with Wikidata…", this::showMuseumGroups);
        } catch (IllegalArgumentException invalid) {
            status.setText(invalid.getMessage());
        }
    }

    private static void addRecordLinks(JPanel panel, List<JTextArea> links, String title, int rows) {
        var input = new JTextArea(rows, 48);
        links.add(input);
        panel.add(label(title, input));
        panel.add(new JScrollPane(input));
    }

    private void showMuseumGroups(CitedGroupDiscovery.Result found) {
        int previous = results.indexOfTab(GROUP_PREVIEW);
        if (previous >= 0) results.removeTabAt(previous);
        if (groupPreview != null) groupPreview.dispose();
        List<DynamicViewable> cards = new ArrayList<>();
        for (var group : found.candidates()) {
            var card = new DynamicViewable(group.group().qid(), group.group().label());
            card.type(GROUP_CANDIDATE);
            card.put("Wikidata", LinkedTextSequence.of(groupLink(group.group())));
            List<LinkedTextSequence.Part> evidence = new ArrayList<>();
            for (var mention : group.mentions()) {
                if (!evidence.isEmpty()) evidence.add(LinkedTextSequence.text(" · "));
                evidence.add(LinkedTextSequence.link("“" + mention.excerpt() + "” in " + mention.document().title(),
                        mention.document().url()));
            }
            card.put("Source excerpts", LinkedTextSequence.of(evidence.toArray(LinkedTextSequence.Part[]::new)));
            card.put("Review", group.mentions().size() + (group.mentions().size() == 1
                    ? " record with matching wording" : " records with matching wording"));
            if (!group.rosters().isEmpty()) card.put("Member lists", rosterCards(group.rosters()));
            cards.add(card);
        }
        for (var match : found.ambiguous()) {
            var card = new DynamicViewable(match.source().documentId() + "#" + match.phrase(), match.phrase());
            card.type(GROUP_CANDIDATE);
            card.put("Source excerpts", link(match.source().title(), match.source().url()));
            List<LinkedTextSequence.Part> choices = new ArrayList<>();
            for (var option : match.options()) {
                if (!choices.isEmpty()) choices.add(LinkedTextSequence.text(" · "));
                choices.add(groupLink(option));
            }
            card.put("Wikidata", LinkedTextSequence.of(choices.toArray(LinkedTextSequence.Part[]::new)));
            card.put("Review", match.reason());
            if (!match.rosters().isEmpty()) card.put("Member lists", rosterCards(match.rosters()));
            cards.add(card);
        }
        groupPreview = SearchableView.builder(cards).columns(1)
                .sample(DynamicViewable.recordSample("museum-group-sample", GROUP_CANDIDATE, cards))
                .emptyMessage("No group names of the selected types matched these pages.").build();
        museumRosters = found.candidates().stream().filter(group -> !group.rosters().isEmpty()).toList();
        var resultView = new JPanel(new BorderLayout());
        if (generateMembers != null) resultView.add(row(museumMembers), BorderLayout.NORTH);
        resultView.add(groupPreview, BorderLayout.CENTER);
        results.addResultTab(GROUP_PREVIEW, cards, resultView);
        status.setText(found.sourcesRead() + " web pages read · " + found.candidates().size()
                + " group candidates · " + found.ambiguous().size() + " mentions needing closer review");
        publish(GROUP_PREVIEW);
        updateButtons();
    }

    private void reviewMuseumRoster() {
        var current = domain.get();
        var backing = current.capability(ProjectBacking.class);
        if (backing == null || generateMembers == null || museumRosters.isEmpty()) return;
        var groups = museumRosters.stream().map(group -> new SourceChoicePicker.Choice<>(group,
                group.group().label() + " (" + group.group().qid() + ")")).toList();
        if (groups.size() == 1) {
            chooseRosterClass(current, backing, groups.getFirst().value());
        } else {
            SourceChoicePicker.choose(this, "Choose a group", "Group", groups,
                    "Choose the group whose member list you want to review.", null, null,
                    group -> chooseRosterClass(current, backing, group));
        }
    }

    private void chooseRosterClass(DomainModel current, ProjectBacking backing, CitedGroupDiscovery.Candidate group) {
        var classes = backing.projectModel().classes().stream()
                .filter(clazz -> !clazz.isImported() && clazz.classKind().identityFromSource()
                        && current.entityIdentity(clazz.className()))
                .map(clazz -> new SourceChoicePicker.Choice<>(clazz.className(), clazz.className()))
                .sorted(Comparator.comparing(SourceChoicePicker.Choice::label)).toList();
        if (classes.isEmpty()) {
            status.setText("This project has no class that can load Wikidata identities.");
            return;
        }
        SourceChoicePicker.choose(this, "Choose the class for the member list", "Class", classes,
                "Check which names in the member list already have a card in this class.",
                (String) targetClass.getSelectedItem(), null, type -> {
                    if (current != domain.get()) return;
                    var query = new CheckRoster(new MuseumRosterMembers(group), type, backing.projectModel().copy(),
                            backing.saveGuard().storage(), backing.snapshotFile());
                    run(query, "Matching the member list to Wikidata and checking saved cards…", review ->
                            SwingUtilities.invokeLater(() -> {
                                if (closed || current != domain.get()) return;
                                status.setText(review.members().size() + " names in the member list.");
                                var model = backing.projectModel();
                                var clazz = model.findClass(type);
                                if (clazz == null) return;
                                int limit = ClassSourceBindings.rankedPopulationLimit(model, clazz);
                                String declaration = clazz.declarationId();
                                MuseumRosterReviewPanel.show(this, group.group().label(), type,
                                        review.members(), review.saved(), selected -> {
                                            if (current == domain.get()) generateMembers.accept(type,
                                                    MuseumRosterReviewPanel.admissions(declaration, selected));
                                        }, limit == 0 ? null : (selected, done) -> {
                                            if (current != domain.get()) {
                                                done.accept(false);
                                                return;
                                            }
                                            approveRoster(backing, declaration, limit,
                                                    MuseumRosterReviewPanel.admissions(declaration, selected), done);
                                        });
                            }));
                });
    }

    private void approveRoster(ProjectBacking backing, String declaration, int limit,
            List<ReviewedAdmission> admissions, Consumer<Boolean> done) {
        if (!mayWrite.getAsBoolean()) {
            done.accept(false);
            return;
        }
        saving = true;
        writing.accept(true);
        var guard = backing.saveGuard().copy();
        updateButtons();
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                ManualCuration.forSnapshot(backing.snapshotFile(), guard)
                        .saveReviewedAdmissionsWithinLimit(declaration, limit, admissions);
                return null;
            }

            @Override protected void done() {
                boolean saved = false;
                try {
                    get();
                    backing.saveGuard().acceptWritesFrom(guard);
                    long members = admissions.stream().map(row -> row.member().id()).distinct().count();
                    status.setText("Approved " + members + " members for the next Build.");
                    saved = true;
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException unavailable) {
                    Dialogs.showMessage(PublicationDiscoveryPanel.this, unavailable.getCause().getMessage(),
                            "Could not save approved members", JOptionPane.ERROR_MESSAGE);
                } finally {
                    saving = false;
                    writing.accept(false);
                    updateButtons();
                    done.accept(saved);
                }
                if (saved) linksAccepted.run();
            }
        }.execute();
    }

    private static List<DynamicViewable> rosterCards(List<CitedGroupDiscovery.RosterReview> reviews) {
        return reviews.stream().map(review -> {
            var evidence = review.evidence();
            var source = evidence.document();
            String id = source.documentId() + "#" + evidence.section() + ":" + evidence.startOffset()
                    + "/" + review.group().qid();
            String caption = review.matches().size() + " of " + review.names().size()
                    + " names match Wikidata membership" + (review.partial() ? " · partial member list" : "");
            var card = new DynamicViewable(id, caption);
            card.type(MUSEUM_ROSTER);
            card.put("Cited page", link(source.title(), source.url()));
            card.put("Names in the list", String.join(", ", review.names()));
            card.put("Wikidata group", LinkedTextSequence.of(groupLink(review.group())));
            List<LinkedTextSequence.Part> links = new ArrayList<>();
            for (var member : review.matches()) {
                if (!links.isEmpty()) links.add(LinkedTextSequence.text(" · "));
                for (String statement : member.statements()) {
                    if (!statement.equals(member.statements().getFirst())) links.add(LinkedTextSequence.text(" / "));
                    links.add(LinkedTextSequence.link(member.name(), statement));
                }
            }
            card.put("Matching Wikidata members", links.isEmpty() ? "No names uniquely match Wikidata members."
                    : LinkedTextSequence.of(links.toArray(LinkedTextSequence.Part[]::new)));
            return card;
        }).toList();
    }

    private static LinkedTextSequence.Part groupLink(CitedGroupDiscovery.Identity group) {
        String description = group.description();
        String label = group.qid() + (description == null || description.isBlank() ? "" : " – " + description);
        return LinkedTextSequence.link(label, "https://www.wikidata.org/wiki/" + group.qid());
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
        if (groupPreview != null) groupPreview.dispose();
        groupPreview = null;
        if (collectionPreview != null) collectionPreview.close();
        collectionPreview = null;
        if (creatorPreview != null) creatorPreview.dispose();
        creatorPreview = null;
        museumRosters = List.of();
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
        if (groupPreview != null) groupPreview.dispose();
        if (collectionPreview != null) collectionPreview.close();
        if (creatorPreview != null) creatorPreview.dispose();
        clearMatches();
    }
}
