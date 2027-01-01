package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.config.GeneratedProjectModel;
import domain.config.PageMap;
import domain.curation.Curatable;
import domain.curation.ReviewedAdmission;
import domain.datasource.text.LinkedListGroupDiscovery;
import domain.datasource.text.LinkedListGroupDiscovery.Candidate;
import domain.datasource.text.LinkedListGroupDiscovery.Member;
import domain.datasource.text.LinkedListGroupDiscovery.Review;
import domain.datasource.text.PageLinkMap;
import domain.datasource.text.PageLinks;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery;
import domain.enrichment.CitedMembership;
import domain.enrichment.EnrichmentProposal;
import domain.provenance.SourceIdentities;
import domain.transform.DynamicViewable;
import domain.transform.app.ConfiguredGroups;
import domain.transform.ui.BoundedInstanceSelection;
import domain.transform.ui.ProjectBacking;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.PageMapPicker;
import domain.workbench.ui.ProjectManagement;
import domain.workbench.ui.SimpleDocumentListener;
import domain.workbench.ui.WorkbenchResultViews;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.utils.swing.WrapLayout;
import objectview.view.SearchableView;
import process.swing.Dialogs;
import process.swing.SwingCancellationConfirmation;
import wikidata.ui.WikidataLinks;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** A read-only preview with explicit handoffs to reviewed generation and membership. */
final class LinkedListGroupDiscoveryPanel extends JPanel implements AutoCloseable {
    static final String ACTION = "wikipedia.preview-linked-list-groups";
    static final String TITLE = "Preview groups from a linked list";
    private static final String GROUP = "Linked list group candidate";
    private static final String MEMBER = "Linked list member match";
    private static final String REVIEW = "Linked list review item";
    private static final String SOURCE = "Membership evidence";
    private static final String CITED = "Additional cited list";

    static {
        RecordTypes.declare(GROUP, RecordTypes.display("Group"), RecordTypes.value("Wikidata"),
                RecordTypes.text("Finding"), RecordTypes.value("Source list"), RecordTypes.value(SOURCE),
                RecordTypes.value("Links from entries"), RecordTypes.value("Matched members"), RecordTypes.value("Members without a match"));
        RecordTypes.declare(MEMBER, RecordTypes.display("Member"), RecordTypes.value("Wikidata"), RecordTypes.value("List entries"));
        RecordTypes.declare(REVIEW, RecordTypes.display("Item"), RecordTypes.value("Source"),
                RecordTypes.value("Wikipedia"), RecordTypes.value("Wikidata"), RecordTypes.text("Finding"));
    }

    private final SwingQuerySession queries;
    private final Supplier<DomainModel> domain;
    private final BoundedInstanceSelection scope;
    private final JTextField listUrl = new JTextField(32);
    private final JTextField entrySelector = new JTextField(21);
    private final JTextField articleSelector = new JTextField(21);
    private final JTextField phrases = new JTextField(24);
    private final JTextField groupType = new JTextField(10);
    private final JTextField sentence = new JTextField(22);
    private final JTextField citedGroup = new JTextField(18);
    private final JTextField citedUrl = new JTextField(32);
    private final JTextField before = new JTextField(21);
    private final JTextField after = new JTextField(15);
    private final JButton mapLinks = new JButton("Map page links…");
    private final JComboBox<PageMap> savedMaps = new JComboBox<>();
    private final JButton saveMap = new JButton("Add page map…");
    private final JButton preview = new JButton(TITLE);
    private final JButton cancel = new JButton("Cancel");
    private final JComboBox<GroupReviewDestination> template = new JComboBox<>();
    private final JButton reviewGroup = new JButton("Review group card…");
    private final JButton reviewMissing = new JButton("Review missing member cards…");
    private final JButton reviewMembers = new JButton("Review cited membership…");
    private final JTextArea reviewStatus = new JTextArea(2, 30);
    private final JEditorPane status = WikidataLinks.pane("");
    private final WorkbenchResultViews results = new WorkbenchResultViews();
    private final List<SearchableView> views = new ArrayList<>();
    private DiscoveryResultListener listener = DiscoveryResultListener.NONE;
    private BooleanSupplier mayWrite = () -> false;
    private Runnable linksAccepted = () -> { };
    /** Tells the host the open model changed; null where no host saves the model, so nothing can be added. */
    private Runnable pageMapAdded;
    private BiConsumer<String, List<ReviewedAdmission>> generate;
    private File snapshot;
    /** The open project model whose page maps are offered; null when no project is open. */
    private GeneratedProjectModel mapModel;
    private PageMap displayedMap;
    private PageLinkMap reviewedMap;
    private String statusMessage = "";
    private String displayedStatus = "";
    private Candidate selectedGroup;
    /** Whether the runner's current work belongs to the page map (list page or sample profile), not the group preview. */
    private boolean mapping;
    private boolean closed;

    LinkedListGroupDiscoveryPanel(Supplier<DomainModel> domain, BoundedInstanceSelection scope, SwingQuerySession host) {
        super(new BorderLayout(6, 6));
        this.domain = domain;
        this.scope = scope;
        queries = host == null ? SwingQuerySession.openWorkbench() : host.companion();
        setName(ACTION);
        var inputs = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 3));
        input(inputs, "List URL", listUrl, "HTTPS page containing links to the list entries. Press Enter to preview its links.");
        var savedLabel = new JLabel("Saved page map");
        savedLabel.setLabelFor(savedMaps);
        savedMaps.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list, value == null ? "Choose links on the page" : value,
                        index, selected, focus);
            }
        });
        var mapControls = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
        mapControls.add(savedLabel);
        mapControls.add(savedMaps);
        mapControls.add(mapLinks);
        mapControls.add(saveMap);
        inputs.add(mapControls);
        mapLinks.addActionListener(event -> mapLinks());
        savedMaps.addActionListener(event -> showSelectedMap());
        saveMap.addActionListener(event -> savePageMap());
        listUrl.addActionListener(event -> mapLinks());
        var rules = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 3));
        input(rules, "Entry link rule", entrySelector, "CSS rule for the entry links on the list page.");
        input(rules, "Profile link rule", articleSelector, "CSS rule for the Wikipedia article link on each entry profile.");
        for (var field : List.of(listUrl, entrySelector, articleSelector)) {
            field.getDocument().addDocumentListener(SimpleDocumentListener.of(this::updateMapActions));
        }
        rules.setVisible(false);
        var showRules = new JCheckBox("Show link rules");
        showRules.addActionListener(event -> rules.setVisible(showRules.isSelected()));
        inputs.add(showRules);
        input(inputs, "Introduction link after phrase", phrases, "Separate alternative phrases with |.");
        input(inputs, "Group instance of", groupType, "Wikidata item ID for the direct type of the linked group.");
        input(inputs, "Members sentence starts with", sentence, "Start of the sentence that lists members in each group article.");
        var citation = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 3));
        citation.setBorder(BorderFactory.createTitledBorder(CITED));
        input(citation, "Group name", citedGroup, "Optional. A group named by an additional cited list.");
        input(citation, "Cited list URL", citedUrl, "HTTPS page with a comma-separated member list in its text.");
        input(citation, "Text before names", before, "Exact wording immediately before the names.");
        input(citation, "Text after names", after, "Exact wording immediately after the names.");
        var form = new JTabbedPane();
        var listForm = new JPanel(new BorderLayout());
        listForm.add(inputs, BorderLayout.NORTH);
        listForm.add(rules, BorderLayout.CENTER);
        form.addTab("Linked list", listForm);
        form.addTab(CITED, citation);
        var actions = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        actions.add(preview);
        actions.add(cancel);
        var logs = new JButton("Query logs");
        actions.add(logs);
        logs.addActionListener(event -> queries.showLogs(this));
        var header = new JPanel(new BorderLayout(4, 4));
        header.add(form, BorderLayout.NORTH);
        header.add(actions, BorderLayout.CENTER);
        var message = new JScrollPane(status, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        message.setBorder(BorderFactory.createEmptyBorder());
        message.setPreferredSize(new java.awt.Dimension(220, 48));
        header.add(message, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        add(results, BorderLayout.CENTER);
        setStatus("Choose the list and the links to follow. The preview compares source evidence without changing the project.");
        preview.addActionListener(event -> run());
        template.addActionListener(event -> updateReviewActions());
        reviewGroup.addActionListener(event -> reviewGroup());
        reviewMissing.addActionListener(event -> reviewMissing());
        reviewMembers.addActionListener(event -> reviewMembers());
        reviewStatus.setEditable(false);
        reviewStatus.setOpaque(false);
        reviewStatus.setLineWrap(true);
        reviewStatus.setWrapStyleWord(true);
        SwingCancellationConfirmation.wire(cancel, this, queries.runner()::isRunning, queries.runner()::cancel);
        queries.runner().onRunningChanged(active -> {
            scope.setRunning(this, active);
            updateMapActions();
            preview.setEnabled(!active);
            preview.setText(active && !mapping ? "Reading list entries…" : TITLE);
            cancel.setEnabled(active);
            List.of(listUrl, phrases, groupType, sentence, citedGroup, citedUrl, before, after)
                    .forEach(field -> field.setEditable(!active));
        });
        scope.addHost(new BoundedInstanceSelection.Host() {
            @Override public void selectionChanged(String reason) { }
            @Override public void updateActions() { updateReviewActions(); }
        });
        cancel.setEnabled(false);
        updateMapActions();
    }

    private static void input(JPanel panel, String label, JTextField field, String help) {
        var row = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
        var caption = new JLabel(label);
        caption.setLabelFor(field);
        field.setToolTipText(help);
        row.add(caption);
        row.add(field);
        panel.add(row);
    }

    void setResultListener(DiscoveryResultListener listener) { this.listener = listener; }

    void projectEdits(BooleanSupplier mayWrite, Runnable linksAccepted, Runnable pageMapAdded,
            BiConsumer<String, List<ReviewedAdmission>> generate) {
        this.mayWrite = mayWrite;
        this.linksAccepted = linksAccepted;
        this.pageMapAdded = pageMapAdded;
        this.generate = generate;
        refreshProject();
    }

    void refreshProject() {
        var backing = domain.get().capability(ProjectBacking.class);
        File file = backing == null ? null : backing.snapshotFile();
        if (!Objects.equals(snapshot, file)) {
            snapshot = file;
            clearResults();
        }
        var model = backing == null ? null : backing.projectModel();
        var maps = model == null ? List.<PageMap>of() : model.pageMaps();
        var selected = model == mapModel ? restoreSelectedMap(maps) : null;
        if (model != mapModel) {
            displayedMap = null;
            clearMapRules();
        }
        mapModel = model;
        showSavedMaps(maps, selected);
        var previous = (GroupReviewDestination) template.getSelectedItem();
        var destinations = GroupReviewDestination.available(domain.get());
        template.setModel(new DefaultComboBoxModel<>(destinations.toArray(GroupReviewDestination[]::new)));
        if (previous != null) destinations.stream().filter(value -> value.template().id().equals(previous.template().id()))
                .findFirst().ifPresent(template::setSelectedItem);
        updateReviewActions();
    }

    private PageMap selectedMap() { return (PageMap) savedMaps.getSelectedItem(); }

    private PageMap restoreSelectedMap(List<PageMap> maps) {
        var selected = selectedMap();
        if (selected == null || maps.stream().anyMatch(map -> map == selected)) return selected;

        // A rename or rule edit replaces the selected record. A map that was already offered
        // is a different entry, even if a duplicate name or rule pair survived removal.
        var previousChoices = savedMaps.getModel();
        var previous = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<PageMap, Boolean>());
        for (int i = 0; i < previousChoices.getSize(); i++) previous.add(previousChoices.getElementAt(i));
        var replacements = maps.stream().filter(map -> !previous.contains(map))
                .filter(map -> map.rules().equals(selected.rules()) || map.name().equalsIgnoreCase(selected.name()))
                .toList();
        return replacements.size() == 1 ? replacements.getFirst() : null;
    }

    private void showSavedMaps(List<PageMap> maps, PageMap selected) {
        var choices = new DefaultComboBoxModel<PageMap>();
        choices.addElement(null);
        maps.forEach(choices::addElement);
        choices.setSelectedItem(selected != null && maps.contains(selected) ? selected : null);
        savedMaps.setModel(choices);
        showSelectedMap();
    }

    private void showSelectedMap() {
        var saved = selectedMap();
        if (saved != null) {
            entrySelector.setText(saved.rules().entryLinks());
            articleSelector.setText(saved.rules().profileLinks());
        } else if (displayedMap != null) {
            clearMapRules();
            setStatus("Use Map page links… to choose the entry link rule and the profile link rule.");
        }
        displayedMap = saved;
        updateMapActions();
    }

    private void clearMapRules() {
        reviewedMap = null;
        entrySelector.setText("");
        articleSelector.setText("");
    }

    private boolean matchesReviewedMap() {
        return reviewedMap != null
                && reviewedMap.url().equals(listUrl.getText().strip())
                && reviewedMap.entryLinks().equals(entrySelector.getText().strip())
                && reviewedMap.profileLinks().equals(articleSelector.getText().strip());
    }

    private void updateMapActions() {
        boolean active = queries.runner().isRunning();
        var selected = selectedMap();
        mapLinks.setEnabled(!active);
        mapLinks.setText(active && mapping ? "Reading page links…"
                : selected == null ? "Map page links…" : "Preview page map…");
        savedMaps.setEnabled(!active && savedMaps.getItemCount() > 1);
        entrySelector.setEditable(!active && selected == null);
        articleSelector.setEditable(!active && selected == null);
        saveMap.setEnabled(!active && canAddPageMap());
        refreshStatus();
    }

    private boolean canAddPageMap() {
        return mapModel != null && pageMapAdded != null && selectedMap() == null && matchesReviewedMap()
                && existingMapForReview() == null;
    }

    private PageMap existingMapForReview() {
        return mapModel != null && matchesReviewedMap() ? mapModel.findPageMapByRules(reviewedMap.rules()) : null;
    }

    private void savePageMap() {
        if (closed || !canAddPageMap() || !scope.canRun()) return;
        var model = mapModel;
        var rules = reviewedMap.rules();
        var saveAction = ProjectManagement.saveAction(model.projectKind());
        var form = new JPanel(new BorderLayout(4, 6));
        var name = new JTextField(22);
        var row = new JPanel();
        input(row, "Page map name", name, "A name for these link rules in the project's Page maps.");
        form.add(row, BorderLayout.NORTH);
        form.add(Dialogs.wrapped("Add the two reviewed link rules to the Page maps of " + model.name()
                + ". " + saveAction + " writes them to the model file."), BorderLayout.CENTER);
        while (Dialogs.choose(this, "Add page map", form, new String[]{"Add page map", "Cancel"}, 1) == 0) {
            if (model != mapModel) return;
            try {
                var added = new PageMap(name.getText(), rules);
                model.addPageMap(added);
                showSavedMaps(model.pageMaps(), added);
                setStatus("Added page map “" + added.name() + "” to " + model.name()
                        + ". " + saveAction + " writes it to the model file.");
                pageMapAdded.run();
                return;
            } catch (IllegalArgumentException refused) {
                Dialogs.showMessage(this, refused.getMessage(), "Could not add page map", JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    private void mapLinks() {
        if (closed || !scope.canRun()) return;
        var url = listUrl.getText().strip();
        var selected = selectedMap();
        var model = mapModel;
        try {
            var read = PageLinks.read(url);
            mapping = true;
            setStatus("Reading the list page…");
            queries.runner().runOnCompletion(read, page -> SwingUtilities.invokeLater(() -> {
                if (closed) return;
                if (!listUrl.getText().strip().equals(url) || !Objects.equals(selected, selectedMap())
                        || model != mapModel) {
                    setStatus("The page map inputs changed while the page was loading. Open the preview again.");
                    return;
                }
                setStatus("Review links in the page preview.");
                PageMapPicker.open(this, page, LinkedListGroupDiscovery::isWikipediaArticle,
                        LinkedListGroupDiscovery.MAX_ENTRIES, selected == null ? null : selected.rules(),
                        queries.runner(), this::usePageMap);
            }), error -> setStatus("Could not read the list page. " + error.getMessage()),
                    () -> setStatus("Page loading cancelled."));
        } catch (IllegalArgumentException invalid) {
            setStatus(invalid.getMessage());
        }
    }

    private void usePageMap(PageLinkMap map) {
        if (closed || !listUrl.getText().strip().equals(map.url())) return;
        reviewedMap = map;
        entrySelector.setText(map.entryLinks());
        articleSelector.setText(map.profileLinks());
        updateMapActions();
        setStatus("Page map ready. Run “" + TITLE + "” to find candidate groups.");
    }

    private void run() {
        if (closed) return;
        if (!scope.canRun()) {
            setStatus("Wait for the current Discovery operation to finish.");
            return;
        }
        var saved = selectedMap();
        if (saved != null && (!matchesReviewedMap() || !saved.rules().equals(reviewedMap.rules()))) {
            setStatus("Use Preview page map… to review the matched entries and a sample profile for this List URL.");
            return;
        }
        if (entrySelector.getText().isBlank() || articleSelector.getText().isBlank()) {
            setStatus("Use Map page links… to choose the entry link rule and the profile link rule.");
            return;
        }
        LinkedListGroupDiscovery query;
        mapping = false;
        try {
            var cited = List.of(citedGroup, citedUrl, before, after).stream().anyMatch(field -> !field.getText().isBlank())
                    ? new LinkedListGroupDiscovery.CitedList(citedGroup.getText().strip(), citedUrl.getText().strip(),
                            before.getText(), after.getText()) : null;
            var map = new PageLinkMap(listUrl.getText().strip(), entrySelector.getText().strip(),
                    articleSelector.getText().strip());
            query = new LinkedListGroupDiscovery(new LinkedListGroupDiscovery.Settings(map,
                    new WikipediaMembershipDiscovery.Settings(Arrays.asList(phrases.getText().split("\\|")), groupType.getText()),
                    sentence.getText().strip(), cited));
        } catch (IllegalArgumentException ex) {
            setStatus(ex.getMessage());
            return;
        }
        clearResults();
        setStatus("Reading list entries and comparing their Wikipedia links with cited membership evidence.");
        queries.runner().runOnCompletion(query, result -> {
            if (closed) return;
            showResults(result);
            setStatus(query.summary(result) + ". Read-only preview.");
        }, error -> {
            if (!closed) setStatus("The linked list preview could not finish. " + error.getMessage());
        }, () -> { if (!closed) setStatus("Linked list preview cancelled."); });
    }

    private void setStatus(String text) {
        statusMessage = text;
        refreshStatus();
    }

    private void refreshStatus() {
        var existing = selectedMap() == null && pageMapAdded != null ? existingMapForReview() : null;
        String text = existing == null ? statusMessage
                : "These link rules are already saved as page map “" + existing.name() + "”.\n" + statusMessage;
        if (!text.equals(displayedStatus)) {
            displayedStatus = text;
            WikidataLinks.setLinkedText(status, text);
        }
    }

    void showResults(LinkedListGroupDiscovery.Result result) {
        var candidates = new LinkedHashMap<Viewable, Candidate>();
        result.groups().forEach(group -> candidates.put(groupCard(group, result.listUrl()), group));
        var cards = List.copyOf(candidates.keySet());
        var groups = SearchableView.builder(cards).columns(1)
                .sample(DynamicViewable.recordSample(ACTION + ":groups", GROUP, cards))
                .selectionListener(card -> {
                    selectedGroup = candidates.get(card);
                    updateReviewActions();
                }).emptyMessage("No groups with cited membership were found.").build();
        views.add(groups);
        var controls = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        var label = new JLabel("Group template");
        label.setLabelFor(template);
        for (var control : List.of(label, template, reviewGroup, reviewMissing, reviewMembers)) controls.add(control);
        var footer = new JPanel(new BorderLayout());
        footer.add(controls, BorderLayout.NORTH);
        footer.add(reviewStatus, BorderLayout.CENTER);
        var content = new JPanel(new BorderLayout());
        content.add(groups, BorderLayout.CENTER);
        if (generate != null) content.add(footer, BorderLayout.SOUTH);
        results.addResultTab("Group candidates", cards, content);
        addResults("Needs review", REVIEW, result.review().stream().map(LinkedListGroupDiscoveryPanel::reviewCard).toList());
        listener.published(ACTION, results, 0);
        updateReviewActions();
    }

    private void updateReviewActions() {
        var destination = (GroupReviewDestination) template.getSelectedItem();
        var group = selectedGroup;
        var model = domain.get();
        var backing = model.capability(ProjectBacking.class);
        boolean eligible = !closed && scope.canRun() && generate != null && backing != null
                && snapshot != null && snapshot.equals(backing.snapshotFile()) && snapshot.isFile()
                && destination != null && group != null && group.qid() != null;
        var groupCard = eligible ? GroupReviewDestination.findCard(model, destination.groupClass(), group.qid()) : null;
        reviewGroup.setEnabled(eligible && groupCard == null && !group.mentions().isEmpty());
        var members = eligible && groupCard != null && !group.sources().isEmpty() ? loadedMembers(model, destination, group) : List.<Viewable>of();
        int knownCount = eligible ? (int) group.members().stream().filter(member -> member.qid() != null).count() : 0;
        var memberType = eligible ? backing.projectModel().findClass(destination.memberClass()) : null;
        reviewMissing.setEnabled(groupCard != null && knownCount > members.size() && !group.sources().isEmpty()
                && memberType != null && !memberType.isImported() && memberType.classKind().identityFromSource());
        reviewMembers.setEnabled(!members.isEmpty() && model.capability(Curatable.class) != null
                && ConfiguredGroups.membershipTarget(model, destination.groupClass(),
                group.qid(), destination.template().membersField()) != null);
        if (group == null) reviewStatus.setText("Select a group candidate to review its card or membership.");
        else if (group.qid() == null) reviewStatus.setText("The cited group has no confirmed Wikidata identity. Review its sources before adding a card or members.");
        else if (snapshot == null || !snapshot.isFile()) reviewStatus.setText("Load saved instances to review this group and its members.");
        else if (destination == null) reviewStatus.setText("A configured group template with group cards is needed to review these links.");
        else if (eligible && groupCard == null) reviewStatus.setText("Review and save the " + destination.groupClass()
                + " card before reviewing its membership.");
        else if (groupCard != null) reviewStatus.setText(members.size() + " of " + knownCount
                + " identified members have a loaded " + destination.memberClass() + " card.");
    }

    private void reviewGroup() {
        updateReviewActions();
        if (!reviewGroup.isEnabled()) return;
        var destination = (GroupReviewDestination) template.getSelectedItem();
        generate.accept(destination.groupClass(), destination.groupAdmissions(selectedGroup.qid(), selectedGroup.mentions()));
    }

    private void reviewMissing() {
        updateReviewActions();
        if (!reviewMissing.isEnabled()) return;
        var destination = (GroupReviewDestination) template.getSelectedItem();
        var model = domain.get();
        var project = model.capability(ProjectBacking.class).projectModel();
        var memberType = project.findClass(destination.memberClass());
        var admitted = loadedMembers(model, destination, selectedGroup).stream().map(SourceIdentities::wikidataQid).toList();
        var group = selectedGroup;
        var admissions = group.members().stream().filter(member -> member.qid() != null && !admitted.contains(member.qid()))
                .map(member -> WikipediaMembershipDiscovery.admission(memberType.declarationId(), member.qid(),
                        group.qid(), "has member", group.sources().getFirst())).toList();
        if (!admissions.isEmpty()) generate.accept(memberType.className(), admissions);
    }

    private void reviewMembers() {
        updateReviewActions();
        if (!reviewMembers.isEnabled() || !mayWrite.getAsBoolean()) return;
        updateReviewActions();
        if (!reviewMembers.isEnabled()) return;
        var destination = (GroupReviewDestination) template.getSelectedItem();
        var model = domain.get();
        var group = selectedGroup;
        var proposals = memberProposals(model, destination, group);
        CitedMembershipReview.open(this, model, group.name(), proposals,
                () -> model == domain.get() && mayWrite.getAsBoolean() && model == domain.get(), () -> {
                    setStatus("Saved cited membership for “" + group.name() + "”.");
                    linksAccepted.run();
                    updateReviewActions();
                });
    }

    static List<EnrichmentProposal> memberProposals(DomainModel model, GroupReviewDestination destination, Candidate candidate) {
        if (candidate.qid() == null || candidate.sources().isEmpty()) return List.of();
        var target = ConfiguredGroups.membershipTarget(model, destination.groupClass(), candidate.qid(),
                destination.template().membersField());
        if (target == null) return List.of();
        var evidence = candidate.sources().getFirst();
        return CitedMembership.propose(model, target, evidence, WikipediaMembershipDiscovery.revisionUrl(evidence),
                loadedMembers(model, destination, candidate));
    }

    static List<Viewable> loadedMembers(DomainModel model, GroupReviewDestination destination, Candidate candidate) {
        var cards = new LinkedHashMap<String, Viewable>();
        for (var card : model.instancesOf(destination.memberClass())) {
            String qid = SourceIdentities.wikidataQid(card);
            if (qid != null) cards.putIfAbsent(qid, card);
        }
        return candidate.members().stream().map(member -> cards.get(member.qid())).filter(Objects::nonNull).distinct().toList();
    }

    private void addResults(String title, String type, List<? extends Viewable> cards) {
        var view = SearchableView.builder(cards).columns(1)
                .sample(DynamicViewable.recordSample(ACTION + ":" + title, type, cards))
                .emptyMessage("No items in this result.").build();
        views.add(view);
        results.addResultTab(title, List.copyOf(cards), view);
    }

    private static DynamicViewable groupCard(Candidate group, String listUrl) {
        String key = group.qid() == null ? group.sources().getFirst().document().documentId() : group.qid();
        var card = card(key, group.name(), GROUP);
        if (group.qid() == null) card.put("Finding", "Cited group. Wikidata identity needs review.");
        else card.put("Wikidata", item(group.name(), group.qid()));
        card.put("Source list", link("Source list", listUrl));
        card.put(SOURCE, group.sources().stream().map(evidence -> LinkedTextSequence.of(
                LinkedTextSequence.link(evidence.document().title(), WikipediaMembershipDiscovery.revisionUrl(evidence)),
                LinkedTextSequence.text(" · " + evidence.excerpt()))).toList());
        card.put("Links from entries", group.mentions().stream().map(mention -> LinkedTextSequence.of(
                LinkedTextSequence.link(mention.name(), WikipediaMembershipDiscovery.revisionUrl(mention.evidence())),
                LinkedTextSequence.text(" · " + mention.evidence().excerpt()))).toList());
        card.put("Matched members", group.members().stream().filter(member -> !member.matches().isEmpty())
                .map(LinkedListGroupDiscoveryPanel::memberCard).toList());
        card.put("Members without a match", group.members().stream().filter(member -> member.matches().isEmpty() && member.qid() != null)
                .map(LinkedListGroupDiscoveryPanel::memberCard).toList());
        return card;
    }

    private static DynamicViewable memberCard(Member member) {
        var card = card(member.qid(), member.name(), MEMBER);
        card.put("Wikidata", item(member.name(), member.qid()));
        card.put("List entries", member.matches().stream().map(entry -> LinkedTextSequence.of(
                LinkedTextSequence.link(entry.name(), entry.url()), LinkedTextSequence.text(" · "),
                LinkedTextSequence.link("Wikipedia article", entry.articleUrl()))).toList());
        return card;
    }

    private static DynamicViewable reviewCard(Review row) {
        var card = card(row.name() + ":" + row.reason(), row.name(), REVIEW);
        if (!row.url().isBlank()) card.put("Source", link("Source page", row.url()));
        if (!row.articleUrl().isBlank()) card.put("Wikipedia", link("Wikipedia article", row.articleUrl()));
        if (row.qid() != null && !row.qid().isBlank()) card.put("Wikidata", item(row.name(), row.qid()));
        card.put("Finding", row.reason());
        return card;
    }

    private static DynamicViewable card(String key, String name, String type) {
        var card = new DynamicViewable(ACTION + ":" + type + ":" + key, name);
        card.type(type);
        return card;
    }

    private static LinkedTextSequence item(String label, String qid) {
        return link(label + " (" + qid + ")", WikidataLinks.url(qid));
    }

    private static LinkedTextSequence link(String label, String url) {
        return LinkedTextSequence.of(LinkedTextSequence.link(label, url));
    }

    private void clearResults() {
        selectedGroup = null;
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
