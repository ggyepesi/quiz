package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.build.MembershipBuild;
import domain.config.GroupTemplate;
import domain.curation.ReviewedAdmission;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Group;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Member;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Passage;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Problem;
import domain.datasource.wikipedia.discovery.WikipediaMembershipSuggestion;
import domain.datasource.wikipedia.discovery.WikipediaMembershipSuggestion.Provider;
import domain.datasource.wikipedia.discovery.WikipediaMembershipSuggestion.Suggestion;
import domain.membership.CorroboratedMembership.WikipediaSentenceList;
import domain.provenance.SourceIdentities;
import domain.runtime.WikidataDynamicObject;
import domain.transform.DynamicViewable;
import domain.transform.app.ConfiguredGroups;
import domain.transform.ui.BoundedInstanceSelection;
import domain.transform.ui.ProjectBacking;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.WorkbenchResultViews;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.utils.swing.WrapLayout;
import objectview.view.SearchableView;
import anthropic.ClaudeMessages;
import openai.OpenAiResponses;
import process.swing.Dialogs;
import process.swing.SwingCancellationConfirmation;
import wikidata.WikidataIds;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Explicit discovery, source review and curation over saved class instances. */
final class WikipediaMembershipDiscoveryPanel extends JPanel implements AutoCloseable {
    static final String ACTION = "wikipedia.discover-memberships";
    static final String TITLE = "Discover groups from Wikipedia";
    private static final String GROUP = "Wikipedia group candidate";
    private static final String MEMBER = "Wikipedia member candidate";
    private static final String REVIEW = "Wikipedia discovery review item";
    private static final String SUGGESTION = "Suggested configuration";
    private static final String SAMPLE = "Sample preview";

    static {
        RecordTypes.declare(GROUP, RecordTypes.display("Group"), RecordTypes.value("Wikidata"),
                RecordTypes.value("Wikipedia"), RecordTypes.value("Biography evidence"));
        RecordTypes.declare(MEMBER, RecordTypes.display("Name"), RecordTypes.text("Saved card"),
                RecordTypes.value("Wikidata"), RecordTypes.value("Evidence"));
        RecordTypes.declare(REVIEW, RecordTypes.display("Item"), RecordTypes.text("Finding"),
                RecordTypes.value("Wikipedia"), RecordTypes.value("Wikidata"));
        RecordTypes.declare(SUGGESTION, RecordTypes.display("Suggestion"), RecordTypes.text("Model"),
                RecordTypes.text("Introduction link after phrase"), RecordTypes.value("Group instance of"),
                RecordTypes.value("Evidence"));
    }

    private record Destination(GroupTemplate template, String groupClass, String declaration) {
        @Override public String toString() { return template.name(); }
    }

    private record CitedMember(Member member, Passage passage) {
        EvidenceFragment evidence() { return passage.evidence(); }
    }

    private final Supplier<DomainModel> domain;
    private final BoundedInstanceSelection selection;
    private final SwingQuerySession queries;
    private WikipediaMembershipDiscovery discovery = new WikipediaMembershipDiscovery();
    private final WorkbenchResultViews results = new WorkbenchResultViews();
    private final List<SearchableView> views = new ArrayList<>();
    private final JTextField phrases = new JTextField(21);
    private final JTextField type = new JTextField(8);
    private final JComboBox<Destination> template = new JComboBox<>();
    private final JTextField prefix = new JTextField(21);
    private final JButton scan = new JButton(TITLE);
    private final JButton suggest = new JButton("Suggest configuration…");
    private final JButton previewSuggestion = new JButton("Preview sample");
    private final JButton applySuggestion = new JButton("Apply suggestion");
    private final JButton read = new JButton("Read members");
    private final JButton addGroup = new JButton("Review group card…");
    private final JButton addMembers = new JButton("Review missing member cards…");
    private final GroupSideSentenceAction sentenceAction;
    private final JButton saveMembership;
    private final JButton cancel = new JButton("Cancel");
    private final JTextArea status = new JTextArea(3, 32);
    private DiscoveryResultListener listener = DiscoveryResultListener.NONE;
    private BooleanSupplier mayWrite = () -> false;
    private BiConsumer<String, List<ReviewedAdmission>> generate;
    private File snapshot;
    private String scannedClass;
    private Group selectedGroup;
    private Group membersOf;
    private WikipediaMembershipDiscovery.Scan report;
    private ClaudeMessages claude;
    private Suggestion suggestion;
    private String suggestionClass;
    private List<WikidataDynamicObject> suggestionCards = List.of();
    private WikipediaMembershipDiscovery.Scan suggestionPreview;
    private List<Passage> passages = List.of();
    private List<CitedMember> selectedMembers = List.of();
    private boolean closed;
    private boolean refreshing;

    WikipediaMembershipDiscoveryPanel(Supplier<DomainModel> domain, BoundedInstanceSelection selection,
            SwingQuerySession host) {
        super(new BorderLayout(4, 4));
        this.domain = domain;
        this.selection = selection;
        queries = host == null ? SwingQuerySession.openWorkbench() : host.companion();
        sentenceAction = new GroupSideSentenceAction(this, domain, this::sentenceCandidate,
                () -> mayWrite.getAsBoolean(), busy -> {
                    selection.setRunning(this, busy);
                    updateActions();
                }, status::setText);
        saveMembership = new JButton(sentenceAction);
        setName(ACTION);
        var inputs = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        input(inputs, "Introduction link after phrase (use | for alternatives)", phrases);
        input(inputs, "Group instance of (Wikidata ID)", type);
        input(inputs, "Group template", template);
        input(inputs, "Members sentence starts with", prefix);
        scan.setName(ACTION + ".scan");
        suggest.setToolTipText("Use Add selection to choose 1–" + WikipediaMembershipSuggestion.MAX_SAMPLE
                + " saved cards in Datasource instance selection.");
        read.setName(ACTION + ".read-members");
        var logs = new JButton("Query logs");
        logs.addActionListener(event -> queries.showLogs(this));
        var buttons = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        for (var button : List.of(scan, suggest, cancel, logs)) buttons.add(button);
        var header = new JPanel(new BorderLayout(4, 4));
        header.add(inputs, BorderLayout.NORTH);
        header.add(buttons, BorderLayout.CENTER);
        status.setEditable(false);
        status.setOpaque(false);
        status.setLineWrap(true);
        status.setWrapStyleWord(true);
        header.add(status, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        add(results, BorderLayout.CENTER);
        scan.addActionListener(event -> scan());
        suggest.addActionListener(event -> suggest());
        previewSuggestion.addActionListener(event -> previewSuggestion());
        applySuggestion.addActionListener(event -> applySuggestion());
        read.addActionListener(event -> read());
        addGroup.addActionListener(event -> generateGroup());
        addMembers.addActionListener(event -> generateMembers());
        template.addActionListener(event -> updateActions());
        SwingCancellationConfirmation.wire(cancel, this, queries.runner()::isRunning, queries.runner()::cancel);
        queries.runner().onRunningChanged(active -> {
            selection.setRunning(this, active);
            updateActions();
        });
        selection.addHost(new BoundedInstanceSelection.Host() {
            @Override public void selectionChanged(String reason) {
                if (!refreshing) { rebindTemplates(); showScope(); }
            }
            @Override public void updateActions() { WikipediaMembershipDiscoveryPanel.this.updateActions(); }
        });
        showScope();
    }

    private static void input(JPanel panel, String text, JComponent field) {
        var label = new JLabel(text);
        label.setLabelFor(field);
        panel.add(label);
        panel.add(field);
    }

    void setResultListener(DiscoveryResultListener listener) { this.listener = listener; }

    void projectEdits(BooleanSupplier mayWrite,
            BiConsumer<String, List<ReviewedAdmission>> generate) {
        this.mayWrite = mayWrite;
        this.generate = generate;
        refresh();
    }

    void beginRefresh() { refreshing = true; }

    void refresh() {
        refreshing = false;
        boolean hadSuggestion = suggestion != null;
        resetSuggestion();
        var backing = domain.get().capability(ProjectBacking.class);
        File file = backing == null ? null : backing.snapshotFile();
        if (!Objects.equals(snapshot, file)) {
            snapshot = file;
            discovery = new WikipediaMembershipDiscovery();
            resetReport();
            clearResults();
        }
        rebindTemplates();
        showScope();
        if (report != null && Objects.equals(scannedClass, selection.className())) {
            publish(membersOf == null ? 0 : 1);
            status.setText(report.summary() + ". Saved-card links reflect the current project.");
        } else if (hadSuggestion) {
            clearResults();
        }
    }

    private void rebindTemplates() {
        var old = (Destination) template.getSelectedItem();
        template.removeAllItems();
        var model = domain.get();
        var backing = model.capability(ProjectBacking.class);
        if (backing == null || selection.className() == null) return;
        var project = backing.projectModel();
        for (var choice : project.groupTemplates()) {
            if (!choice.recordAsCard()) continue;
            var group = project.findClassById(choice.sourceClassId());
            if (group == null || group.isImported() || !group.classKind().identityFromSource()) continue;
            var schema = model.fieldSchema(group.className());
            var field = schema == null ? null : schema.field(choice.membersField());
            if (field == null || field.targetType().isBlank()
                    || !model.isSubclassOf(selection.className(), field.targetType())) continue;
            var option = new Destination(choice, group.className(), group.declarationId());
            template.addItem(option);
            if (old != null && old.template().id().equals(choice.id())) template.setSelectedItem(option);
        }
    }

    private void showScope() {
        if ((report != null && !Objects.equals(scannedClass, selection.className()))
                || (suggestion != null && !Objects.equals(suggestionClass, selection.className()))) {
            resetReport();
            resetSuggestion();
            clearResults();
        }
        if (report == null && suggestion == null) {
            status.setText("Scope: " + selection.availableInstances().size() + " saved "
                    + (selection.className() == null ? "cards" : selection.className() + " cards")
                    + " in Datasource instance selection. This action reads the whole class scope.");
        }
        updateActions();
    }

    private void updateActions() {
        boolean running = queries.runner().isRunning();
        boolean ready = !closed && !running && selection.canRun();
        scan.setEnabled(ready && snapshot != null && !selection.availableInstances().isEmpty());
        scan.setText(running ? "Reading Wikipedia…" : TITLE);
        int sampleSize = selection.size();
        suggest.setEnabled(ready && snapshot != null && sampleSize > 0
                && sampleSize <= WikipediaMembershipSuggestion.MAX_SAMPLE);
        previewSuggestion.setEnabled(ready && suggestion != null);
        applySuggestion.setEnabled(ready && suggestion != null);
        cancel.setEnabled(running);
        phrases.setEnabled(!running);
        type.setEnabled(!running);
        prefix.setEnabled(!running);
        template.setEnabled(!running);
        boolean groupSelected = selectedGroup != null;
        read.setEnabled(ready && groupSelected);
        var destination = (Destination) template.getSelectedItem();
        boolean writable = ready && destination != null && generate != null;
        addGroup.setEnabled(writable && groupSelected && findCard(destination.groupClass(), selectedGroup.qid()) == null);
        addMembers.setEnabled(writable && selectedMembers.stream().anyMatch(value ->
                value.member().qid() != null && findCard(scannedClass, value.member().qid()) == null));
        sentenceAction.refresh();
    }

    private void scan() {
        if (!scan.isEnabled()) return;
        WikipediaMembershipDiscovery.Settings config;
        try {
            config = new WikipediaMembershipDiscovery.Settings(Arrays.asList(phrases.getText().split("\\|")),
                    type.getText());
        } catch (IllegalArgumentException invalid) {
            status.setText(invalid.getMessage());
            return;
        }
        var input = selection.availableInstances();
        File file = snapshot;
        resetReport();
        clearResults();
        scannedClass = selection.className();
        status.setText("Checking " + input.size() + " " + scannedClass + " cards in " + file
                + ". See Query logs for progress.");
        queries.runner().runOnCompletion(discovery.groups(input, config), value -> {
            if (closed || !Objects.equals(file, snapshot)) return;
            report = value;
            publish(0);
            status.setText(value.summary() + ". Select a group to review its sources.");
        }, error -> reportError("Group discovery"), () -> status.setText("Group discovery cancelled."));
    }

    private void suggest() {
        if (!suggest.isEnabled()) return;
        var sample = selection.selected();
        var goal = new JTextArea(3, 42);
        goal.setLineWrap(true);
        goal.setWrapStyleWord(true);
        var provider = new JComboBox<>(Provider.values());
        var model = new JTextField(Provider.OPENAI.defaultModel(), 21);
        provider.addActionListener(event -> {
            boolean proposed = Arrays.stream(Provider.values())
                    .anyMatch(each -> each.defaultModel().equals(model.getText().strip()));
            if (proposed) model.setText(((Provider) provider.getSelectedItem()).defaultModel());
        });
        var form = new JPanel(new BorderLayout(6, 6));
        form.add(new JLabel("The chosen provider will receive public Wikipedia passages from up to "
                + sample.size() + " selected cards and the linked items’ Wikidata types."), BorderLayout.NORTH);
        var prompt = new JPanel(new BorderLayout(3, 3));
        var label = new JLabel("What groups should Discovery find?");
        label.setLabelFor(goal);
        prompt.add(label, BorderLayout.NORTH);
        prompt.add(new JScrollPane(goal), BorderLayout.CENTER);
        form.add(prompt, BorderLayout.CENTER);
        var modelRow = new JPanel(new FlowLayout(FlowLayout.LEADING));
        input(modelRow, "Provider", provider);
        input(modelRow, "Model", model);
        form.add(modelRow, BorderLayout.SOUTH);
        if (Dialogs.confirmResizable(this, form, "Suggest configuration",
                new Dimension(650, 230), new Dimension(500, 205)) != JOptionPane.OK_OPTION) return;

        var chosen = (Provider) provider.getSelectedItem();
        var request = new WikipediaMembershipSuggestion(discovery);
        work.Query<Suggestion> query;
        try {
            query = switch (chosen) {
                case OPENAI -> request.suggest(sample, goal.getText().strip(), model.getText().strip(),
                        OpenAiResponses.fromEnvironment());
                case CLAUDE -> request.suggest(sample, goal.getText().strip(), model.getText().strip(), claude());
            };
        } catch (IllegalStateException unavailable) {
            status.setText(chosen == Provider.OPENAI
                    ? "Set OPENAI_API_KEY in the Unified Workbench launch environment to request an OpenAI suggestion."
                    : unavailable.getMessage());
            return;
        } catch (IllegalArgumentException invalid) {
            status.setText(invalid.getMessage());
            return;
        }
        var target = domain.get();
        var typeName = selection.className();
        status.setText("Reading the selected cards’ Wikipedia passages and requesting one " + chosen + " suggestion.");
        queries.runner().runOnCompletion(query, value -> {
            if (closed || target != domain.get() || !Objects.equals(typeName, selection.className())) return;
            showSuggestion(value, typeName, sample);
        }, failure -> {
            if (!closed) status.setText("Configuration suggestion could not finish. " + failure.getMessage());
        }, () -> status.setText("Configuration suggestion cancelled."));
    }

    private ClaudeMessages claude() {
        if (claude == null) claude = ClaudeMessages.fromEnvironment();
        return claude;
    }

    private void showSuggestion(Suggestion value, String typeName, List<WikidataDynamicObject> sample) {
        suggestion = value;
        suggestionClass = typeName;
        suggestionCards = List.copyOf(sample);
        suggestionPreview = null;
        publish(SUGGESTION);
        status.setText("Review the proposed settings and evidence. Preview sample uses the same "
                + sample.size() + " cards. Apply suggestion copies the settings into the Discovery form.");
    }

    private void previewSuggestion() {
        if (!previewSuggestion.isEnabled()) return;
        var draft = suggestion;
        status.setText("Running Discovery with the proposed settings on " + suggestionCards.size() + " sampled cards.");
        queries.runner().runOnCompletion(discovery.groups(suggestionCards, draft.settings()), value -> {
            if (closed || draft != suggestion) return;
            suggestionPreview = value;
            publish(SAMPLE);
            status.setText("Sample preview · " + value.summary());
        }, failure -> reportError("Sample preview"), () -> status.setText("Sample preview cancelled."));
    }

    private void applySuggestion() {
        if (!applySuggestion.isEnabled()) return;
        var settings = suggestion.settings();
        phrases.setText(String.join(" | ", settings.phrases()));
        type.setText(settings.groupType());
        status.setText("Copied the proposed settings into the editable Discovery form.");
    }

    private void resetSuggestion() {
        suggestion = null;
        suggestionClass = null;
        suggestionCards = List.of();
        suggestionPreview = null;
    }

    private void read() {
        if (!read.isEnabled()) return;
        var group = selectedGroup;
        if (prefix.getText().isBlank()) {
            status.setText("Enter the start of the members sentence to read from the selected group article.");
            return;
        }
        status.setText("Reading member passages in “" + group.articleTitle() + "”.");
        queries.runner().runOnCompletion(discovery.members(group, prefix.getText()), value -> {
            if (closed) return;
            passages = value;
            membersOf = group;
            publish(1);
            status.setText(value.size() + " cited passages from “" + group.articleTitle()
                    + "”. Select links from one sentence before saving it as a group-side list.");
        }, error -> reportError("Read members"), () -> status.setText("Member discovery cancelled."));
    }

    private void reportError(String action) {
        if (!closed) status.setText(action + " could not finish. See Query logs for the failed request.");
    }

    private void resetReport() {
        report = null;
        scannedClass = null;
        selectedGroup = null;
        passages = List.of();
        membersOf = null;
        selectedMembers = List.of();
    }

    private void publish(int active) {
        publish(active == 1 && membersOf != null ? "Members of " + membersOf.name() : "Groups");
    }

    private void publish(String active) {
        clearResults();
        selectedGroup = null;
        selectedMembers = List.of();
        if (report != null) addDiscoveryResults();
        if (suggestion != null) addSuggestionResults();
        listener.published(ACTION, results, Math.max(0, results.indexOfTab(active)));
        updateActions();
    }

    private void addDiscoveryResults() {
        var byCard = new LinkedHashMap<Viewable, Group>();
        report.groups().forEach(group -> byCard.put(groupCard(group), group));
        var groups = SearchableView.builder(List.copyOf(byCard.keySet())).columns(1)
                .sample(DynamicViewable.recordSample("wikipedia-discovered-group", GROUP, byCard.keySet()))
                .selectionListener(card -> { selectedGroup = byCard.get(card); updateActions(); })
                .emptyMessage("No matching groups.").build();
        views.add(groups);
        results.addResultTab("Groups", List.copyOf(byCard.keySet()), controls(groups, read, addGroup));
        if (membersOf != null) {
            var members = new LinkedHashMap<Viewable, CitedMember>();
            for (var passage : passages) for (Member member : passage.members()) {
                var value = new CitedMember(member, passage);
                members.put(memberCard(value), value);
            }
            var view = SearchableView.builder(List.copyOf(members.keySet())).columns(1)
                    .sample(DynamicViewable.recordSample("wikipedia-discovered-member", MEMBER, members.keySet()))
                    .selectionSetListener(cards -> {
                        selectedMembers = cards.stream().map(members::get).filter(Objects::nonNull).toList();
                        updateActions();
                    }).emptyMessage("No linked members matched the sentence prefix.").build();
            views.add(view);
            results.addResultTab("Members of " + membersOf.name(), List.copyOf(members.keySet()),
                    controls(view, addMembers, saveMembership));
        }
        addProblems("Needs review", report.problems());
    }

    private void addSuggestionResults() {
        var card = new DynamicViewable("wikipedia-discovery-suggestion", SUGGESTION);
        card.type(SUGGESTION);
        card.put("Model", suggestion.provider() + " · " + suggestion.model());
        card.put("Introduction link after phrase", String.join(" | ", suggestion.settings().phrases()));
        card.put("Group instance of", link(suggestion.typeLabel() + " (" + suggestion.settings().groupType() + ")",
                "https://www.wikidata.org/wiki/" + suggestion.settings().groupType()));
        card.put("Evidence", suggestion.evidence().stream().map(WikipediaMembershipDiscoveryPanel::quotedPassage).toList());
        var view = SearchableView.builder(List.of(card)).columns(1).sample(card).build();
        views.add(view);
        results.addResultTab(SUGGESTION, List.of(card), controls(view, previewSuggestion, applySuggestion));
        if (suggestionPreview != null) {
            var groups = suggestionPreview.groups().stream().map(WikipediaMembershipDiscoveryPanel::groupCard).toList();
            var preview = SearchableView.builder(groups).columns(1)
                    .sample(DynamicViewable.recordSample("wikipedia-discovery-sample", GROUP, groups))
                    .emptyMessage("The proposed settings found no groups on these cards.").build();
            views.add(preview);
            results.addResultTab(SAMPLE, groups, preview);
            addProblems("Sample needs review", suggestionPreview.problems());
        }
    }

    private void addProblems(String title, List<Problem> problems) {
        if (problems.isEmpty()) return;
        var cards = new ArrayList<Viewable>();
        for (var problem : problems) cards.add(reviewCard(problem, cards.size()));
        var view = SearchableView.builder(cards).columns(1)
                .sample(DynamicViewable.recordSample("wikipedia-discovery-review", REVIEW, cards)).build();
        views.add(view);
        results.addResultTab(title, cards, view);
    }

    private static JPanel controls(JComponent content, JButton... buttons) {
        var panel = new JPanel(new BorderLayout());
        var actions = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        for (var button : buttons) actions.add(button);
        panel.add(content, BorderLayout.CENTER);
        panel.add(actions, BorderLayout.SOUTH);
        return panel;
    }

    static DynamicViewable reviewCard(Problem problem, int position) {
        var card = new DynamicViewable("wikipedia-discovery-review:" + position, problem.subject());
        card.type(REVIEW);
        card.put("Finding", problem.detail());
        if (!problem.articleTitle().isBlank()) {
            card.put("Wikipedia", link(problem.articleTitle(),
                    wikipedia.WikipediaArticleClient.pageUrl(problem.articleTitle())));
        }
        if (!problem.wikidataId().isBlank()) card.put("Wikidata", itemLink(problem.wikidataId()));
        return card;
    }

    private static DynamicViewable groupCard(Group group) {
        var card = new DynamicViewable(group.qid(), group.name());
        card.type(GROUP);
        card.put("Wikidata", itemLink(group.qid()));
        card.put("Wikipedia", link(group.articleTitle(), wikipedia.WikipediaArticleClient.pageUrl(group.articleTitle())));
        card.put("Biography evidence", group.mentions().stream().map(mention ->
                quotedPassage(mention.evidence())).toList());
        return card;
    }

    private DynamicViewable memberCard(CitedMember cited) {
        var member = cited.member();
        var card = new DynamicViewable(cited.evidence().document().versionId() + ":"
                + cited.evidence().excerpt().hashCode() + ":" + member.title(), member.label());
        card.type(MEMBER);
        card.put("Wikidata", itemLink(member.qid()));
        card.put("Saved card", member.qid() == null ? "Unresolved article identity"
                : findCard(scannedClass, member.qid()) == null ? "Outside the saved class" : "In the saved class");
        card.put("Evidence", quotedPassage(cited.evidence()));
        return card;
    }

    private static LinkedTextSequence itemLink(String qid) {
        return qid == null ? LinkedTextSequence.of(LinkedTextSequence.text("Unresolved"))
                : link(qid, "https://www.wikidata.org/wiki/" + qid);
    }

    private static LinkedTextSequence quotedPassage(EvidenceFragment evidence) {
        return LinkedTextSequence.of(LinkedTextSequence.link(evidence.document().title(),
                WikipediaMembershipDiscovery.revisionUrl(evidence)),
                LinkedTextSequence.text(" · " + evidence.excerpt()));
    }

    private static LinkedTextSequence link(String label, String url) {
        return LinkedTextSequence.of(LinkedTextSequence.link(label, url));
    }

    private Viewable findCard(String className, String qid) {
        if (className == null || !WikidataIds.isQid(qid)) return null;
        return domain.get().instancesOf(className).stream().filter(card ->
                qid.equals(SourceIdentities.wikidataQid(card))).findFirst().orElse(null);
    }

    private void generateGroup() {
        if (!addGroup.isEnabled()) return;
        var destination = (Destination) template.getSelectedItem();
        var group = selectedGroup;
        generate.accept(destination.groupClass(), group.mentions().stream().map(mention ->
                WikipediaMembershipDiscovery.admission(destination.declaration(), group.qid(),
                        mention.qid(), "member of", mention.evidence())).toList());
    }

    private void generateMembers() {
        if (!addMembers.isEnabled()) return;
        var backing = domain.get().capability(ProjectBacking.class);
        var type = backing.projectModel().findClass(scannedClass);
        if (type == null || type.isImported() || !type.classKind().identityFromSource()) {
            status.setText("The selected class cannot acquire reviewed Wikidata identities.");
            return;
        }
        var admissions = selectedMembers.stream().filter(value -> value.member().qid() != null
                && findCard(scannedClass, value.member().qid()) == null).map(value ->
                WikipediaMembershipDiscovery.admission(type.declarationId(), value.member().qid(), membersOf.qid(),
                        "has member", value.evidence())).distinct().toList();
        if (!admissions.isEmpty()) generate.accept(scannedClass, admissions);
    }

    private GroupSideSentenceAction.Candidate sentenceCandidate() {
        var destination = (Destination) template.getSelectedItem();
        if (closed || !selection.canRun() || destination == null || membersOf == null || selectedMembers.isEmpty()) return null;
        var passage = selectedMembers.getFirst().passage();
        if (selectedMembers.stream().anyMatch(value -> value.passage() != passage
                || findCard(scannedClass, value.member().qid()) == null)) return null;
        var model = domain.get();
        var backing = model.capability(ProjectBacking.class);
        var card = findCard(destination.groupClass(), membersOf.qid());
        if (backing == null || card == null || ConfiguredGroups.membershipTarget(model, destination.groupClass(),
                membersOf.qid(), destination.template().membersField()) == null) return null;
        var site = MembershipBuild.site(backing.projectModel(), card, destination.template().membersField());
        var sentence = new WikipediaSentenceList(site, passage.evidence().document().documentId(), passage.sentenceKey());
        var links = selectedMembers.stream().map(value -> new GroupSideSentenceAction.Link(
                value.member().linkIndex(), value.member().label())).toList();
        return new GroupSideSentenceAction.Candidate(sentence, membersOf.name(), links, false);
    }

    private void clearResults() {
        views.forEach(SearchableView::dispose);
        views.clear();
        results.removeAll();
        listener.invalidated(ACTION);
    }

    boolean requestStopRun(Component owner) { return !queries.runner().isRunning()
                || SwingCancellationConfirmation.requestForVisibleRun(owner, queries.runner()::cancel); }

    @Override public void close() {
        closed = true;
        clearResults();
        queries.close();
    }
}
