package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.build.MembershipBuild;
import domain.curation.ReviewedAdmission;
import domain.curation.ValueSource;
import domain.datasource.EntityRef;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.ExtractedClaim;
import domain.datasource.text.PageMembershipDiscovery;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Group;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Member;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Passage;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Problem;
import domain.datasource.wikipedia.discovery.WikipediaMembershipSuggestion;
import domain.datasource.wikipedia.discovery.WikipediaMembershipSuggestion.Clarification;
import domain.datasource.wikipedia.discovery.WikipediaMembershipSuggestion.Exchange;
import domain.datasource.wikipedia.discovery.WikipediaMembershipSuggestion.Provider;
import domain.datasource.wikipedia.discovery.WikipediaMembershipSuggestion.Suggestion;
import domain.membership.CorroboratedMembership.WikipediaSentenceList;
import domain.membership.CorroboratedMembership.Identity;
import domain.enrichment.CitedMembership;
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
import wikidata.ui.WikidataLinks;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.CardLayout;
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
    private static final String NAME_MATCH = "Wikidata name match";
    private static final String REVIEW = "Wikipedia discovery review item";
    private static final String SUGGESTION = "Suggested configuration";
    private static final String SAMPLE = "Sample preview";

    static {
        RecordTypes.declare(GROUP, RecordTypes.display("Group"), RecordTypes.value("Wikidata"),
                RecordTypes.value("Wikipedia"), RecordTypes.value("Biography evidence"),
                RecordTypes.text("Pattern"), RecordTypes.value("Page evidence"));
        RecordTypes.declare(MEMBER, RecordTypes.display("Name"), RecordTypes.text("Saved card"),
                RecordTypes.value("Wikidata"), RecordTypes.value("Evidence"), RecordTypes.reference("Matching card"));
        RecordTypes.declare(NAME_MATCH, RecordTypes.display("Name"), RecordTypes.text("Marked as"),
                RecordTypes.value("Match"), RecordTypes.value("Candidates"), RecordTypes.value("Evidence"));
        RecordTypes.declare(REVIEW, RecordTypes.display("Item"), RecordTypes.text("Finding"),
                RecordTypes.value("Wikipedia"), RecordTypes.value("Wikidata"));
        RecordTypes.declare(SUGGESTION, RecordTypes.display("Suggestion"), RecordTypes.text("Model"),
                RecordTypes.text("Introduction link after phrase"), RecordTypes.value("Group instance of"),
                RecordTypes.value("Evidence"), RecordTypes.value("Dropped during validation"));
    }

    private record CitedMember(Member member, Passage passage) {
        EvidenceFragment evidence() { return passage.evidence(); }
    }

    private record SuggestionRequest(List<WikidataDynamicObject> cards, String goal, Provider provider,
                                     String model, List<Exchange> exchanges) {}

    private final Supplier<DomainModel> domain;
    private final BoundedInstanceSelection selection;
    private final SwingQuerySession queries;
    private WikipediaMembershipDiscovery discovery = new WikipediaMembershipDiscovery();
    private final WorkbenchResultViews results = new WorkbenchResultViews();
    private final CardLayout resultLayout = new CardLayout();
    private final JPanel resultArea = new JPanel(resultLayout);
    private final List<SearchableView> views = new ArrayList<>();
    private final JTextField phrases = new JTextField(21);
    private final JTextField type = new JTextField(8);
    private final JComboBox<GroupReviewDestination> template = new JComboBox<>();
    private final JTextField prefix = new JTextField(21);
    private final JTabbedPane entry = new JTabbedPane();
    private final JTextField pageUrl = new JTextField(30);
    private final JButton openPage = new JButton("Open page…");
    private final JButton reviewPageMembers = new JButton("Review cited membership…");
    private final PageMembershipDiscovery pageDiscovery = new PageMembershipDiscovery();
    private PageMembershipDiscovery.Page page;
    private PageMembershipDiscovery.Marks marks;
    private PageMembershipDiscovery.Preview pagePreview;
    private String openedUrl;
    private final JButton scan = new JButton(TITLE);
    private final JButton selectInstances = new JButton("Select instances");
    private final JButton suggest = new JButton("Suggest configuration…");
    private final JButton previewSuggestion = new JButton("Preview sample");
    private final JButton applySuggestion = new JButton("Apply suggestion");
    private final JButton read = new JButton("Read members");
    private final JButton addGroup = new JButton("Review group card…");
    private final JButton addMembers = new JButton("Review missing member cards…");
    private final GroupSideSentenceAction sentenceAction;
    private final JButton saveMembership;
    private final JButton cancel = new JButton("Cancel");
    private final JEditorPane status = WikidataLinks.pane("");
    private final JScrollPane statusScroll = scroll(status);
    private final JTextArea selectedCardsNotice = new JTextArea(2, 32);
    private DiscoveryResultListener listener = DiscoveryResultListener.NONE;
    private BooleanSupplier mayWrite = () -> false;
    private Runnable linksAccepted = () -> { };
    private BiConsumer<String, List<ReviewedAdmission>> generate;
    private File snapshot;
    private String scannedClass;
    private Group selectedGroup;
    private Group membersOf;
    private WikipediaMembershipDiscovery.Scan report;
    private ClaudeMessages claude;
    private String previousGoal = "";
    private Suggestion suggestion;
    private String suggestionClass;
    private List<WikidataDynamicObject> suggestionCards = List.of();
    private WikipediaMembershipDiscovery.Scan suggestionPreview;
    private List<Passage> passages = List.of();
    private List<CitedMember> selectedMembers = List.of();
    private boolean closed;
    private boolean refreshing;
    private boolean rebindingTemplates;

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
                }, this::setStatus);
        saveMembership = new JButton(sentenceAction);
        setName(ACTION);
        var inputs = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        input(inputs, "Introduction link after phrase (use | for alternatives)", phrases);
        input(inputs, "Group instance of (Wikidata ID)", type);
        input(inputs, "Members sentence starts with", prefix);
        scan.setName(ACTION + ".scan");
        suggest.setToolTipText("Use Add selection to choose 1–" + WikipediaMembershipSuggestion.MAX_SAMPLE
                + " saved cards in Datasource instance selection.");
        selectInstances.setVisible(false);
        read.setName(ACTION + ".read-members");
        var logs = new JButton("Query logs");
        logs.addActionListener(event -> queries.showLogs(this));
        var buttons = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        for (var button : List.of(scan, selectInstances, suggest)) buttons.add(button);
        var savedInstances = new JPanel(new BorderLayout(4, 4));
        savedInstances.add(inputs, BorderLayout.NORTH);
        savedInstances.add(buttons, BorderLayout.CENTER);
        selectedCardsNotice.setEditable(false);
        selectedCardsNotice.setOpaque(false);
        selectedCardsNotice.setLineWrap(true);
        selectedCardsNotice.setWrapStyleWord(true);
        var notices = new JPanel(new BorderLayout(2, 2));
        var selectedNotice = scroll(selectedCardsNotice);
        selectedNotice.setPreferredSize(new Dimension(200, 47));
        notices.add(selectedNotice, BorderLayout.NORTH);
        statusScroll.setPreferredSize(new Dimension(200, 57));
        savedInstances.add(notices, BorderLayout.SOUTH);
        var pageForm = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        input(pageForm, "Page URL", pageUrl);
        pageForm.add(openPage);
        entry.addTab("From a page", pageForm);
        entry.addTab("From saved instances", savedInstances);
        var header = new JPanel(new BorderLayout(4, 4));
        var groupTemplate = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        input(groupTemplate, "Group template", template);
        groupTemplate.add(cancel);
        groupTemplate.add(logs);
        header.add(entry, BorderLayout.NORTH);
        header.add(groupTemplate, BorderLayout.CENTER);
        header.add(statusScroll, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        var empty = new JPanel(new BorderLayout());
        empty.setBorder(BorderFactory.createTitledBorder("Discovery results"));
        empty.add(Dialogs.wrapped("Run Suggest configuration or Discover groups from Wikipedia to see results here."),
                BorderLayout.NORTH);
        resultArea.add(empty, "empty");
        resultArea.add(results, "results");
        add(resultArea, BorderLayout.CENTER);
        scan.addActionListener(event -> scan());
        suggest.addActionListener(event -> suggest());
        previewSuggestion.addActionListener(event -> previewSuggestion());
        applySuggestion.addActionListener(event -> applySuggestion());
        read.addActionListener(event -> read());
        openPage.addActionListener(event -> openPage());
        pageUrl.addActionListener(event -> openPage());
        reviewPageMembers.addActionListener(event -> reviewPageMembers());
        entry.addChangeListener(event -> {
            rebindTemplates();
            showScope();
        });
        addGroup.addActionListener(event -> generateGroup());
        addMembers.addActionListener(event -> generateMembers());
        template.addActionListener(event -> {
            if (rebindingTemplates) return;
            if (pagePreview != null) {
                resetReport();
                clearResults();
                setStatus("Open the page again to preview your marks for the selected group template.");
            }
            updateActions();
        });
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

    void offerSelection(Runnable choose) {
        selectInstances.addActionListener(event -> choose.run());
        selectInstances.setVisible(true);
    }

    void projectEdits(BooleanSupplier mayWrite, Runnable linksAccepted,
            BiConsumer<String, List<ReviewedAdmission>> generate) {
        this.mayWrite = mayWrite;
        this.linksAccepted = linksAccepted;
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
            page = null;
            marks = null;
            openedUrl = null;
            discovery = new WikipediaMembershipDiscovery();
            resetReport();
            clearResults();
        }
        rebindTemplates();
        showScope();
        if (report != null && (pagePreview != null || Objects.equals(scannedClass, selection.className()))) {
            publish(membersOf == null || pagePreview != null && passages.isEmpty() ? 0 : 1);
            if (pagePreview != null) showPagePreviewStatus();
            else setStatus(report.summary() + ". Saved-card links reflect the current project.");
        } else if (hadSuggestion) {
            clearResults();
        }
    }

    private void rebindTemplates() {
        var old = (GroupReviewDestination) template.getSelectedItem();
        var model = domain.get();
        boolean fromPage = entry.getSelectedIndex() == 0;
        rebindingTemplates = true;
        try {
            template.removeAllItems();
            for (var option : GroupReviewDestination.available(model)) {
                if (!fromPage && (selection.className() == null
                        || !model.isSubclassOf(selection.className(), option.memberClass()))) continue;
                template.addItem(option);
                if (old != null && old.template().id().equals(option.template().id())) template.setSelectedItem(option);
            }
        } finally {
            rebindingTemplates = false;
        }
        if (pagePreview != null && !Objects.equals(templateId(old),
                templateId((GroupReviewDestination) template.getSelectedItem()))) {
            resetReport();
            clearResults();
        }
    }

    private static String templateId(GroupReviewDestination destination) {
        return destination == null ? null : destination.template().id();
    }

    private void showScope() {
        if ((report != null && pagePreview == null && !Objects.equals(scannedClass, selection.className()))
                || (suggestion != null && !Objects.equals(suggestionClass, selection.className()))) {
            resetReport();
            resetSuggestion();
            clearResults();
        }
        if (report == null && suggestion == null) {
            setStatus(entry.getSelectedIndex() == 0 ? "Open a page, then mark the group and any member names."
                    : "Scope: " + selection.availableInstances().size() + " saved "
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
        openPage.setEnabled(ready);
        openPage.setText(running && entry.getSelectedIndex() == 0 ? "Reading page…" : "Open page…");
        pageUrl.setEditable(!running);
        int sampleSize = selection.size();
        selectInstances.setEnabled(ready);
        selectedCardsNotice.setText(sampleSize == 0 ? "No cards selected for Suggest configuration."
                : sampleSize > WikipediaMembershipSuggestion.MAX_SAMPLE
                ? sampleSize + " cards selected. Reduce the selection to at most " + WikipediaMembershipSuggestion.MAX_SAMPLE + "."
                : "Selected for Suggest configuration (" + sampleSize + ")\n" + cardNames(selection.selected(), ", "));
        suggest.setEnabled(ready && snapshot != null && sampleSize > 0
                && sampleSize <= WikipediaMembershipSuggestion.MAX_SAMPLE);
        previewSuggestion.setEnabled(ready && suggestion != null);
        applySuggestion.setEnabled(ready && suggestion != null);
        cancel.setEnabled(running);
        phrases.setEnabled(!running);
        type.setEnabled(!running);
        prefix.setEnabled(!running);
        template.setEnabled(!running);
        boolean groupSelected = selectedGroup != null && selectedGroup.qid() != null;
        read.setEnabled(ready && groupSelected && pagePreview == null);
        var destination = (GroupReviewDestination) template.getSelectedItem();
        boolean writable = ready && destination != null && generate != null;
        addGroup.setEnabled(writable && groupSelected && findCard(destination.groupClass(), selectedGroup.qid()) == null);
        addMembers.setEnabled(writable && selectedMembers.stream().anyMatch(value ->
                value.member().qid() != null && findCard(memberClass(), value.member().qid()) == null)
                && (pagePreview == null || pageMembershipTarget(destination) != null));
        reviewPageMembers.setEnabled(ready && pagePreview != null && pageMembershipTarget(destination) != null
                && passages.stream().flatMap(passage -> passage.members().stream())
                        .anyMatch(member -> findCard(memberClass(), member.qid()) != null));
        sentenceAction.refresh();
    }

    private void openPage() {
        if (!openPage.isEnabled()) return;
        var url = pageUrl.getText().strip();
        if (page != null && url.equals(openedUrl)) {
            markPage(page);
            return;
        }
        try {
            var read = pageDiscovery.open(url);
            var project = snapshot;
            setStatus("Opening " + url + "…");
            queries.runner().runOnCompletion(read, loaded -> SwingUtilities.invokeLater(() -> {
                if (closed || !Objects.equals(project, snapshot) || !url.equals(pageUrl.getText().strip())) return;
                page = loaded;
                openedUrl = url;
                marks = null;
                markPage(loaded);
            }), error -> setStatus("Could not open the page. " + error.getMessage()),
                    () -> setStatus("Page loading cancelled."));
        } catch (IllegalArgumentException invalid) {
            setStatus(invalid.getMessage());
        }
    }

    private void markPage(PageMembershipDiscovery.Page loaded) {
        PageMembershipPicker.open(this, loaded, marks, approved -> {
            marks = approved;
            var destination = (GroupReviewDestination) template.getSelectedItem();
            var groupNames = savedNames(destination == null ? null : destination.groupClass());
            var memberNames = savedNames(destination == null ? selection.className() : destination.memberClass());
            setStatus("Matching the marked names to Wikipedia, Wikidata and saved cards…");
            queries.runner().runOnCompletion(pageDiscovery.preview(approved, groupNames::get, memberNames::get),
                    result -> {
                        if (!closed && page == loaded) showPagePreview(result);
                    }, error -> setStatus("Could not preview matches. " + error.getMessage()),
                    () -> setStatus("Preview cancelled."));
        });
    }

    private Map<String, String> savedNames(String className) {
        var names = new LinkedHashMap<String, String>();
        if (className != null) {
            for (var card : domain.get().instancesOf(className)) {
                // A second card with the same name leaves the selection unresolved.
                names.merge(card.getDisplayName(), Objects.requireNonNullElse(SourceIdentities.wikidataQid(card), ""),
                        (first, second) -> "");
            }
        }
        names.values().removeIf(String::isBlank);
        return names;
    }

    void showPagePreview(PageMembershipDiscovery.Preview preview) {
        resetReport();
        resetSuggestion();
        pagePreview = preview;
        scannedClass = selection.className();
        report = new WikipediaMembershipDiscovery.Scan(List.of(preview.group()), 1, 0, List.of());
        membersOf = preview.group();
        passages = preview.passages();
        publish(passages.isEmpty() ? 0 : 1);
        showPagePreviewStatus();
    }

    private void showPagePreviewStatus() {
        long count = passages.stream().mapToLong(passage -> passage.members().size()).sum();
        setStatus(membersOf.name() + " · " + count + (count == 1 ? " member name" : " member names") + " in the preview."
                + (membersOf.qid() == null ? " The group identity needs review." : "")
                + (pagePreview.nameMatches().isEmpty() ? "" : " See Wikidata candidates for the name matches and sources."));
    }

    private void scan() {
        if (!scan.isEnabled()) return;
        WikipediaMembershipDiscovery.Settings config;
        try {
            config = new WikipediaMembershipDiscovery.Settings(Arrays.asList(phrases.getText().split("\\|")),
                    type.getText());
        } catch (IllegalArgumentException invalid) {
            setStatus(invalid.getMessage());
            return;
        }
        var input = selection.availableInstances();
        File file = snapshot;
        resetReport();
        clearResults();
        scannedClass = selection.className();
        setStatus("Checking " + input.size() + " " + scannedClass + " cards in " + file
                + ". See Query logs for progress.");
        queries.runner().runOnCompletion(discovery.groups(input, config), value -> {
            if (closed || !Objects.equals(file, snapshot)) return;
            report = value;
            publish(0);
            setStatus(value.summary() + ". Select a group to review its sources.");
        }, error -> reportError("Group discovery"), () -> setStatus("Group discovery cancelled."));
    }

    private void suggest() {
        if (!suggest.isEnabled()) return;
        var sample = selection.selected();
        var goal = goalEditor(previousGoal);
        var provider = new JComboBox<>(Provider.values());
        var model = new JTextField(Provider.OPENAI.defaultModel(), 21);
        provider.addActionListener(event -> {
            boolean proposed = Arrays.stream(Provider.values())
                    .anyMatch(each -> each.defaultModel().equals(model.getText().strip()));
            if (proposed) model.setText(((Provider) provider.getSelectedItem()).defaultModel());
        });
        var form = new JPanel(new BorderLayout(6, 6));
        var information = scroll(Dialogs.wrapped("Selected cards\n" + cardNames(sample, "\n")
                + "\n\nThe chosen provider will receive your goal, public Wikipedia passages from these cards,"
                + " and the linked items’ Wikidata types."));
        information.setPreferredSize(new Dimension(325, 140));
        form.add(information, BorderLayout.NORTH);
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
        int answer = Dialogs.confirmResizable(this, form, "Suggest configuration",
                new Dimension(680, 380), new Dimension(550, 340));
        previousGoal = goal.getText();
        if (answer != JOptionPane.OK_OPTION) return;
        runSuggestion(new SuggestionRequest(sample, previousGoal.strip(), (Provider) provider.getSelectedItem(),
                model.getText().strip(), List.of()));
    }

    static JTextArea goalEditor(String draft) {
        var goal = new JTextArea(draft, 3, 32);
        goal.setLineWrap(true);
        goal.setWrapStyleWord(true);
        return goal;
    }

    private static String cardNames(List<WikidataDynamicObject> cards, String separator) {
        return String.join(separator, cards.stream().map(WikidataDynamicObject::getDisplayName).toList());
    }

    private void runSuggestion(SuggestionRequest input) {
        if (!suggest.isEnabled() || !input.cards().equals(selection.selected())) return;
        var request = new WikipediaMembershipSuggestion(discovery);
        work.Query<WikipediaMembershipSuggestion.Outcome> query;
        try {
            query = switch (input.provider()) {
                case OPENAI -> request.suggest(input.cards(), input.goal(), input.exchanges(), input.model(),
                        OpenAiResponses.fromEnvironment());
                case CLAUDE -> request.suggest(input.cards(), input.goal(), input.exchanges(), input.model(), claude());
            };
        } catch (IllegalStateException unavailable) {
            setStatus(input.provider() == Provider.OPENAI
                    ? "Set OPENAI_API_KEY in the Unified Workbench launch environment to request an OpenAI suggestion."
                    : unavailable.getMessage());
            return;
        } catch (IllegalArgumentException invalid) {
            setStatus(invalid.getMessage());
            return;
        }
        var target = domain.get();
        var typeName = selection.className();
        setStatus("Reading the selected cards’ Wikipedia passages and asking " + input.provider() + ".");
        queries.runner().runOnCompletion(query, value -> {
            if (closed || target != domain.get() || !Objects.equals(typeName, selection.className())) return;
            if (value instanceof Suggestion proposal) {
                showSuggestion(proposal, typeName, input.cards());
            } else if (value instanceof Clarification question) {
                setStatus(input.provider() + " asked a question about the Discovery goal.");
                SwingUtilities.invokeLater(() -> {
                    if (!closed && target == domain.get() && Objects.equals(typeName, selection.className())
                            && input.cards().equals(selection.selected())) clarify(input, question);
                });
            }
        }, failure -> {
            if (!closed) setStatus("Configuration suggestion could not finish. " + failure.getMessage());
        }, () -> setStatus("Configuration suggestion cancelled."));
    }

    private void clarify(SuggestionRequest input, Clarification question) {
        var transcript = new StringBuilder("Discovery goal\n").append(input.goal());
        for (var exchange : input.exchanges()) {
            transcript.append("\n\n").append(input.provider()).append(" asked\n").append(exchange.question())
                    .append("\nYour reply\n").append(exchange.reply());
        }
        transcript.append("\n\n").append(input.provider()).append(" asks\n").append(question.question());
        var replies = scroll(Dialogs.wrapped(transcript.toString()));
        replies.setPreferredSize(new Dimension(325, 145));
        var reply = goalEditor("");
        var form = new JPanel(new BorderLayout(6, 6));
        form.add(replies, BorderLayout.CENTER);
        var response = new JPanel(new BorderLayout(3, 3));
        var label = new JLabel("Your reply");
        label.setLabelFor(reply);
        response.add(label, BorderLayout.NORTH);
        response.add(new JScrollPane(reply), BorderLayout.CENTER);
        form.add(response, BorderLayout.SOUTH);
        if (Dialogs.confirmResizable(this, form, "Clarify Discovery goal",
                new Dimension(660, 350), new Dimension(530, 290)) != JOptionPane.OK_OPTION) {
            setStatus("Configuration suggestion cancelled.");
            return;
        }
        var exchanges = new ArrayList<>(input.exchanges());
        exchanges.add(new Exchange(question.question(), reply.getText().strip()));
        runSuggestion(new SuggestionRequest(input.cards(), input.goal(), input.provider(), input.model(), List.copyOf(exchanges)));
    }

    private static JScrollPane scroll(JComponent content) {
        var pane = new JScrollPane(content, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        pane.setBorder(BorderFactory.createEmptyBorder());
        return pane;
    }

    private void setStatus(String message) {
        WikidataLinks.setLinkedText(status, message);
        int height = message != null && message.contains("\n") ? 122 : 57;
        if (height != statusScroll.getPreferredSize().height) {
            statusScroll.setPreferredSize(new Dimension(200, height));
            revalidate();
        }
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
        String dropped = value.dropped().isEmpty() ? "" : " See Dropped during validation for the citations and phrases that were removed.";
        setStatus("Review the proposed settings and evidence." + dropped + " Preview sample uses the same "
                + sample.size() + " cards. Apply suggestion copies the settings into the Discovery form.");
    }

    private void previewSuggestion() {
        if (!previewSuggestion.isEnabled()) return;
        var draft = suggestion;
        setStatus("Running Discovery with the proposed settings on " + suggestionCards.size() + " sampled cards.");
        queries.runner().runOnCompletion(discovery.groups(suggestionCards, draft.settings()), value -> {
            if (closed || draft != suggestion) return;
            suggestionPreview = value;
            publish(SAMPLE);
            setStatus("Sample preview · " + value.summary());
        }, failure -> reportError("Sample preview"), () -> setStatus("Sample preview cancelled."));
    }

    private void applySuggestion() {
        if (!applySuggestion.isEnabled()) return;
        var settings = suggestion.settings();
        phrases.setText(String.join(" | ", settings.phrases()));
        type.setText(settings.groupType());
        setStatus("Copied the proposed settings into the editable Discovery form.");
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
            setStatus("Enter the start of the members sentence to read from the selected group article.");
            return;
        }
        setStatus("Reading member passages in “" + group.articleTitle() + "”.");
        queries.runner().runOnCompletion(discovery.members(group, prefix.getText()), value -> {
            if (closed) return;
            passages = value;
            membersOf = group;
            publish(1);
            setStatus(value.size() + " cited passages from “" + group.articleTitle()
                    + "”. Select links from one sentence before saving it as a group-side list.");
        }, error -> reportError("Read members"), () -> setStatus("Member discovery cancelled."));
    }

    private void reportError(String action) {
        if (!closed) setStatus(action + " could not finish. See Query logs for the failed request.");
    }

    private void resetReport() {
        pagePreview = null;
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
        resultLayout.show(resultArea, "results");
        int tab = Math.max(0, results.indexOfTab(active));
        if (results.getTabCount() != 0) results.setSelectedIndex(tab);
        listener.published(ACTION, results, tab);
        updateActions();
    }

    private void addDiscoveryResults() {
        var byCard = new LinkedHashMap<Viewable, Group>();
        report.groups().forEach(group -> {
            var card = groupCard(group);
            if (pagePreview != null) {
                card.put("Pattern", pagePreview.pattern());
                card.put("Page evidence", quotedPassage(pagePreview.evidence()));
            }
            byCard.put(card, group);
        });
        var groups = SearchableView.builder(List.copyOf(byCard.keySet())).columns(1)
                .sample(DynamicViewable.recordSample("wikipedia-discovered-group", GROUP, byCard.keySet()))
                .selectionListener(card -> { selectedGroup = byCard.get(card); updateActions(); })
                .emptyMessage("No matching groups.").build();
        views.add(groups);
        results.addResultTab("Groups", List.copyOf(byCard.keySet()), pagePreview == null
                ? controls(groups, read, addGroup) : controls(groups, addGroup));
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
                    }).emptyMessage(pagePreview == null ? "No linked members matched the sentence prefix."
                            : "No member names were marked.").build();
            views.add(view);
            var detail = pagePreview == null ? controls(view, addMembers, saveMembership)
                    : controls(view, addMembers, reviewPageMembers);
            if (pagePreview != null) {
                detail.add(Dialogs.wrapped("Pattern · " + pagePreview.pattern()), BorderLayout.NORTH);
            }
            results.addResultTab("Members of " + membersOf.name(), List.copyOf(members.keySet()), detail);
        }
        if (pagePreview != null && !pagePreview.nameMatches().isEmpty()) {
            var cards = new ArrayList<Viewable>();
            for (var match : pagePreview.nameMatches()) cards.add(nameMatchCard(match, cards.size()));
            var view = SearchableView.builder(cards).columns(1)
                    .sample(DynamicViewable.recordSample("wikidata-name-match", NAME_MATCH, cards)).build();
            views.add(view);
            results.addResultTab("Wikidata candidates", cards, view);
        }
        addProblems("Needs review", report.problems());
    }

    private static Viewable nameMatchCard(PageMembershipDiscovery.NameMatch match, int index) {
        var card = new DynamicViewable("wikidata-name-match-" + index, match.name());
        card.type(NAME_MATCH);
        card.put("Marked as", match.group() ? "Group" : "Member");
        card.put("Match", match.lookupError().isEmpty() ? match.candidates().stream()
                .filter(candidate -> candidate.qid().equals(match.qid())).findFirst()
                .map(candidate -> LinkedTextSequence.of(candidateLink(candidate))).orElseGet(() -> itemLink(null))
                : WikidataLinks.linkedText("Wikidata lookup failed. " + match.lookupError()));
        var candidates = new ArrayList<LinkedTextSequence.Part>();
        for (var candidate : match.candidates()) {
            if (!candidates.isEmpty()) candidates.add(LinkedTextSequence.text("\n"));
            candidates.add(candidateLink(candidate));
            if (!candidate.description().isBlank()) candidates.add(LinkedTextSequence.text(" · " + candidate.description()));
        }
        if (!candidates.isEmpty()) card.put("Candidates", LinkedTextSequence.of(candidates.toArray(LinkedTextSequence.Part[]::new)));
        else if (match.lookupError().isEmpty()) card.put("Candidates", "No candidates found");
        card.put("Evidence", quotedPassage(match.evidence()));
        return card;
    }

    private static LinkedTextSequence.Part candidateLink(wikidata.api.WikidataApiClient.SearchResult candidate) {
        String label = candidate.label().isBlank() ? candidate.qid() : candidate.label() + " (" + candidate.qid() + ")";
        return LinkedTextSequence.link(label, "https://www.wikidata.org/wiki/" + candidate.qid());
    }

    private void addSuggestionResults() {
        var card = new DynamicViewable("wikipedia-discovery-suggestion", SUGGESTION);
        card.type(SUGGESTION);
        card.put("Model", suggestion.provider() + " · " + suggestion.model());
        card.put("Introduction link after phrase", String.join(" | ", suggestion.settings().phrases()));
        card.put("Group instance of", link(suggestion.typeLabel() + " (" + suggestion.settings().groupType() + ")",
                "https://www.wikidata.org/wiki/" + suggestion.settings().groupType()));
        card.put("Evidence", suggestion.evidence().stream().map(WikipediaMembershipDiscoveryPanel::quotedPassage).toList());
        card.put("Dropped during validation", suggestion.dropped().stream().map(WikidataLinks::linkedText).toList());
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
        var card = new DynamicViewable(Objects.requireNonNullElse(group.qid(), group.name()), group.name());
        card.type(GROUP);
        card.put("Wikidata", itemLink(group.qid()));
        if (!group.articleTitle().isBlank()) {
            card.put("Wikipedia", link(group.articleTitle(), wikipedia.WikipediaArticleClient.pageUrl(group.articleTitle())));
        }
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
        var saved = findCard(memberClass(), member.qid());
        card.put("Saved card", member.qid() == null ? "Identity needs review"
                : saved == null ? "Outside the saved class" : "In the saved class");
        if (pagePreview != null && saved != null) card.put("Matching card", saved);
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
        return GroupReviewDestination.findCard(domain.get(), className, qid);
    }

    private void generateGroup() {
        if (!addGroup.isEnabled()) return;
        var destination = (GroupReviewDestination) template.getSelectedItem();
        var group = selectedGroup;
        generate.accept(destination.groupClass(), pagePreview == null
                ? destination.groupAdmissions(group.qid(), group.mentions())
                : List.of(pageAdmission(destination.declaration(), group.qid(), group.qid(),
                        "identifies group", pagePreview.evidence())));
    }

    private void generateMembers() {
        if (!addMembers.isEnabled()) return;
        var backing = domain.get().capability(ProjectBacking.class);
        var className = memberClass();
        var type = backing.projectModel().findClass(className);
        if (type == null || type.isImported() || !type.classKind().identityFromSource()) {
            setStatus("The selected class cannot acquire reviewed Wikidata identities.");
            return;
        }
        var admissions = selectedMembers.stream().filter(value -> value.member().qid() != null
                && findCard(className, value.member().qid()) == null).map(value -> pagePreview == null
                ? WikipediaMembershipDiscovery.admission(type.declarationId(), value.member().qid(), membersOf.qid(),
                        "has member", value.evidence())
                : pageAdmission(type.declarationId(), value.member().qid(), membersOf.qid(), "has member", value.evidence()))
                .distinct().toList();
        if (!admissions.isEmpty()) generate.accept(className, admissions);
    }

    private String memberClass() {
        var destination = (GroupReviewDestination) template.getSelectedItem();
        return pagePreview != null && destination != null ? destination.memberClass() : scannedClass;
    }

    private ConfiguredGroups.MembershipTarget pageMembershipTarget(GroupReviewDestination destination) {
        return membersOf == null || membersOf.qid() == null || destination == null ? null
                : ConfiguredGroups.membershipTarget(domain.get(), destination.groupClass(), membersOf.qid(),
                        destination.template().membersField());
    }

    private void reviewPageMembers() {
        if (!reviewPageMembers.isEnabled() || !mayWrite.getAsBoolean()) return;
        var model = domain.get();
        var target = pageMembershipTarget((GroupReviewDestination) template.getSelectedItem());
        if (target == null) return;
        var className = memberClass();
        var proposals = passages.stream().flatMap(passage -> CitedMembership.propose(model, target,
                passage.evidence(), WikipediaMembershipDiscovery.revisionUrl(passage.evidence()),
                passage.members().stream().map(member -> findCard(className, member.qid()))
                        .filter(Objects::nonNull).distinct().toList()).stream()).toList();
        CitedMembershipReview.open(this, model, membersOf.name(), proposals,
                () -> {
                    if (model != domain.get()) return false;
                    // Resolving unapplied edits can replace the domain while asking for permission to write.
                    return mayWrite.getAsBoolean() && model == domain.get();
                }, () -> {
                    setStatus("Saved cited membership for “" + membersOf.name() + "”.");
                    linksAccepted.run();
                    updateActions();
                });
    }

    private static ReviewedAdmission pageAdmission(String declaration, String qid, String group,
            String relationship, EvidenceFragment evidence) {
        var document = evidence.document();
        var claim = new ExtractedClaim(EntityRef.wikidata(group), relationship,
                qid.equals(group) ? evidence.excerpt() : null, qid.equals(group) ? null : EntityRef.wikidata(qid),
                List.of(evidence), "Selected page passage", "1", "", 1, List.of());
        String kind = document.kind().startsWith("Wikipedia") ? "wikipedia" : document.kind();
        return new ReviewedAdmission(null, new Identity(declaration, qid),
                new ValueSource(kind, document.sourceId(), "", relationship, "",
                        WikipediaMembershipDiscovery.revisionUrl(evidence), List.of(claim)));
    }

    private GroupSideSentenceAction.Candidate sentenceCandidate() {
        var destination = (GroupReviewDestination) template.getSelectedItem();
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
        resultLayout.show(resultArea, "empty");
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
