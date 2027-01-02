package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.config.GeneratedClassModel;
import domain.config.WebPageSource;
import domain.datasource.text.WebPageSourcePreview;
import domain.provenance.SourceIdentities;
import domain.transform.DynamicViewable;
import domain.transform.ui.BoundedInstanceSelection;
import domain.transform.ui.ProjectBacking;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.ProjectManagement;

import domain.workbench.ui.WorkbenchResultViews;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.utils.swing.WrapLayout;
import objectview.view.SearchableView;
import process.swing.Dialogs;
import process.swing.SwingCancellationConfirmation;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Saved source rules and their read-only comparison with the open project's cards. */
final class WebSourcesPanel extends JPanel implements AutoCloseable {
    static final String ACTION = "web-sources.preview";
    private static final String RESULT = "Source match";

    static {
        RecordTypes.declare(RESULT, RecordTypes.display("Name"), RecordTypes.text("Finding"),
                RecordTypes.value("Wikidata matches"), RecordTypes.value("Citations"), RecordTypes.text("Reason"));
    }

    private final Supplier<DomainModel> domain;
    private final SwingQuerySession queries;
    private final BoundedInstanceSelection scope;
    private final DefaultListModel<WebPageSource> sources = new DefaultListModel<>();
    private final JList<WebPageSource> list = new JList<>(sources);
    private final JTextArea rule = textArea(4, 36);
    private final JTextArea status = textArea(2, 36);
    private final JButton add = new JButton("Add source…");
    private final JButton edit = new JButton("Edit source…");
    private final JButton remove = new JButton("Remove source…");
    private final JButton preview = new JButton("Preview source");
    private final JButton cancel = new JButton("Cancel");
    private final WorkbenchResultViews results = new WorkbenchResultViews();
    private BooleanSupplier mayWrite = () -> false;
    private Runnable edited;
    private DiscoveryResultListener listener = DiscoveryResultListener.NONE;
    private SearchableView view;
    private boolean closed;

    WebSourcesPanel(Supplier<DomainModel> domain, SwingQuerySession host, BoundedInstanceSelection scope) {
        super(new BorderLayout(6, 6));
        this.domain = domain;
        this.scope = scope;
        queries = host == null ? SwingQuerySession.openWorkbench() : host.companion();
        setName(ACTION);
        list.setName("web-sources.list");
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setVisibleRowCount(6);
        var sourceLabel = new JLabel("Saved sources");
        sourceLabel.setLabelFor(list);
        var sourceList = new JPanel(new BorderLayout(4, 4));
        sourceList.add(sourceLabel, BorderLayout.NORTH);
        sourceList.add(new JScrollPane(list), BorderLayout.CENTER);
        var edits = new JPanel(new WrapLayout(FlowLayout.LEADING, 4, 3));
        edits.add(add);
        edits.add(edit);
        edits.add(remove);
        sourceList.add(edits, BorderLayout.SOUTH);

        var actions = new JPanel(new WrapLayout(FlowLayout.LEADING, 4, 3));
        var logs = new JButton("Query logs");
        logs.addActionListener(event -> queries.showLogs(this));
        actions.add(preview);
        actions.add(cancel);
        actions.add(logs);
        var header = new JPanel(new BorderLayout(4, 4));
        header.add(new JScrollPane(rule), BorderLayout.NORTH);
        header.add(actions, BorderLayout.CENTER);
        header.add(new JScrollPane(status), BorderLayout.SOUTH);
        var detail = new JPanel(new BorderLayout(4, 4));
        detail.add(header, BorderLayout.NORTH);
        detail.add(results, BorderLayout.CENTER);
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, sourceList, detail);
        split.setResizeWeight(0.25);
        add(split, BorderLayout.CENTER);

        list.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) showRule();
        });
        add.addActionListener(event -> editSource(null));
        edit.addActionListener(event -> editSource(list.getSelectedValue()));
        remove.addActionListener(event -> removeSource(list.getSelectedValue()));
        preview.addActionListener(event -> preview());
        queries.runner().registerCancelButton(cancel);
        queries.runner().onRunningChanged(running -> {
            scope.setRunning(this, running);
            updateActions();
        });
        scope.addHost(new BoundedInstanceSelection.Host() {
            @Override public void selectionChanged(String reason) { }
            @Override public void updateActions() { WebSourcesPanel.this.updateActions(); }
        });
        refresh();
    }

    void projectEdits(BooleanSupplier mayWrite, Runnable edited) {
        this.mayWrite = mayWrite;
        this.edited = edited;
        refresh();
    }

    void setResultListener(DiscoveryResultListener listener) { this.listener = listener; }

    private ProjectBacking backing() { return domain.get().capability(ProjectBacking.class); }

    void refresh() {
        if (closed) return;
        var previous = list.getSelectedValue();
        var backing = backing();
        sources.clear();
        if (backing != null) sources.addAll(backing.projectModel().webPageSources());
        if (previous != null) list.setSelectedValue(previous, true);
        if (list.isSelectionEmpty() && !sources.isEmpty()) list.setSelectedIndex(0);
        showRule();
    }

    private void showRule() {
        clearResults();
        var source = list.getSelectedValue();
        var target = target(source);
        rule.setText(source == null ? "Add a source to read names from labelled rows on web pages."
                : "Field label: " + source.fieldLabel() + "\nRead name from: " + source.nameText()
                  + "\nMatch: exact Wikidata label or alias of an instance of " + source.matchType()
                  + "\nTarget class: "
                  + (target == null ? "Choose a target class in Edit source." : target.className())
                  + "\nPages\n" + String.join("\n", source.pages())
                  + (source.problem().isEmpty() ? "" : "\nNeeds fixing: " + source.problem()));
        rule.setCaretPosition(0);
        status.setText("");
        updateActions();
    }

    private GeneratedClassModel target(WebPageSource source) {
        var project = backing();
        return source == null || project == null ? null : project.projectModel().findClassById(source.classDeclarationId());
    }

    private void updateActions() {
        boolean available = !closed && scope.canRun() && !queries.runner().isRunning();
        list.setEnabled(available);
        add.setEnabled(available && edited != null && backing() != null);
        edit.setEnabled(add.isEnabled() && list.getSelectedValue() != null);
        remove.setEnabled(edit.isEnabled());
        preview.setEnabled(available && target(list.getSelectedValue()) != null
                && list.getSelectedValue().problem().isEmpty());
    }

    private void editSource(WebPageSource previous) {
        var project = backing();
        if (project == null || !mayWrite.getAsBoolean()) return;
        var model = project.projectModel();
        var classes = model.classes().stream().filter(c -> !c.isImported() && c.classKind().identityFromSource())
                .map(GeneratedClassModel::className).sorted().toArray(String[]::new);
        var target = new JComboBox<>(classes);
        var previousClass = target(previous);
        target.setSelectedItem(previousClass == null ? null : previousClass.className());
        var name = new JTextField(previous == null ? "" : previous.name(), 24);
        var pages = new JTextArea(previous == null ? "" : String.join("\n", previous.pages()), 5, 42);
        var label = new JTextField(previous == null ? "" : previous.fieldLabel(), 24);
        var text = new JComboBox<>(WebPageSource.NameText.values());
        var matchType = new JTextField(previous == null ? WebPageSource.PEOPLE : previous.matchType(), 10);
        if (previous != null) text.setSelectedItem(previous.nameText());
        var form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        input(form, "Source name", name, name);
        input(form, "Source page URLs (one HTTPS URL per line)", pages, new JScrollPane(pages));
        input(form, "Field label", label, label);
        input(form, "Read name from", text, text);
        input(form, "Match instances of (Wikidata item, Q5 is human)", matchType, matchType);
        input(form, "Target class", target, target);
        var save = ProjectManagement.saveAction(model.projectKind());
        form.add(Dialogs.wrapped("The source reads the specified row on each page and matches each name "
                + "to Wikidata instances of the given item by exact label or alias. "
                + save + " keeps the rule."));
        String verb = previous == null ? "Add source" : "Apply source";
        while (Dialogs.choose(this, verb, form, new String[]{verb, "Cancel"}, 1) == 0) {
            if (project != backing()) return;
            try {
                var clazz = model.findClass((String) target.getSelectedItem());
                var source = new WebPageSource(name.getText(), pages.getText().lines().toList(), label.getText(),
                        (WebPageSource.NameText) text.getSelectedItem(), clazz == null ? "" : clazz.declarationId(),
                        matchType.getText());
                model.putWebPageSource(previous, source);
                refresh();
                list.setSelectedValue(source, true);
                edited.run();
                status.setText("Applied “" + source.name() + "”. Use " + save + " to keep it.");
                return;
            } catch (IllegalArgumentException refused) {
                Dialogs.showMessage(this, refused.getMessage(), "Could not apply source", JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    private void removeSource(WebPageSource source) {
        var project = backing();
        if (source == null || project == null || !mayWrite.getAsBoolean()) return;
        var save = ProjectManagement.saveAction(project.projectModel().projectKind());
        if (Dialogs.choose(this, "Remove source", "Remove the web page source “" + source.name() + "”? "
                + save + " writes the change to the model.", new String[]{"Remove source", "Cancel"}, 1) != 0) return;
        if (project != backing()) return;
        try {
            project.projectModel().removeWebPageSource(source);
        } catch (IllegalArgumentException changed) {
            Dialogs.showMessage(this, changed.getMessage(), "Could not remove source", JOptionPane.WARNING_MESSAGE);
            refresh();
            return;
        }
        refresh();
        edited.run();
        status.setText("Removed “" + source.name() + "”. Use " + save + " to keep the change.");
    }

    private void preview() {
        if (!preview.isEnabled()) return;
        var input = domain.get();
        var source = list.getSelectedValue();
        String type = target(source).className();
        Set<String> saved = input.instancesOf(type).stream().map(SourceIdentities::wikidataQid)
                .filter(id -> id != null && !id.isBlank()).collect(Collectors.toSet());
        clearResults();
        status.setText("Reading " + source.pages().size() + " pages from “" + source.name() + "”…");
        queries.runner().runOnCompletion(new WebPageSourcePreview(source, saved), report -> {
            if (!closed && domain.get() == input && source.equals(list.getSelectedValue())) show(report, type, source.matchType());
        }, failure -> status.setText("Could not preview the source. " + failure.getMessage()),
                () -> status.setText("Preview cancelled."));
    }

    void show(WebPageSourcePreview.Report report, String type, String matchType) {
        var cards = new ArrayList<Viewable>();
        for (var match : report.matches()) {
            var card = card(cards.size(), match.name(), match.saved() ? "Already saved" : match.missing() ? "Missing card" : "Needs review");
            card.put("Wikidata matches", links(match.candidates().stream().map(identity -> LinkedTextSequence.link(
                    identity.label() + " (" + identity.qid() + ")"
                            + (identity.description() == null || identity.description().isBlank() ? "" : " · " + identity.description())
                            + (identity.saved() ? " · saved " + type : ""), wikidata.ui.WikidataLinks.url(identity.qid()))).toList()));
            card.put("Citations", links(match.citations().stream().map(fragment -> LinkedTextSequence.link(
                    fragment.excerpt() + " · " + fragment.document().title(), fragment.document().url())).toList()));
            if (match.candidates().isEmpty()) {
                card.put("Reason", "No Wikidata instance of " + matchType + " has this exact label or alias.");
            } else if (match.candidates().size() > 1) {
                card.put("Reason", "Several Wikidata instances of " + matchType + " have this exact label or alias.");
            }
            cards.add(card);
        }
        for (var issue : report.issues()) {
            var card = card(cards.size(), "Source page", "Needs review");
            card.put("Citations", LinkedTextSequence.of(LinkedTextSequence.link(issue.url(), issue.url())));
            card.put("Reason", issue.reason());
            cards.add(card);
        }
        view = SearchableView.builder(cards).columns(1)
                .sample(DynamicViewable.recordSample("web-source-finding", RESULT, cards))
                .emptyMessage("No names found.").build();
        results.addResultTab("Source preview", cards, view);
        listener.published(ACTION, results, 0);
        long missing = report.matches().stream().filter(WebPageSourcePreview.Match::missing).count();
        long saved = report.matches().stream().filter(WebPageSourcePreview.Match::saved).count();
        status.setText(missing + " missing " + type + " cards · " + saved + " saved · "
                + (report.matches().size() - missing - saved + report.issues().size()) + " need review");
    }

    private static DynamicViewable card(int index, String name, String finding) {
        var card = new DynamicViewable("web-source-finding-" + index, name);
        card.type(RESULT);
        card.put("Finding", finding);
        return card;
    }

    private static LinkedTextSequence links(List<LinkedTextSequence.Part> values) {
        var parts = new ArrayList<LinkedTextSequence.Part>();
        for (var value : values) {
            if (!parts.isEmpty()) parts.add(LinkedTextSequence.text("\n"));
            parts.add(value);
        }
        return LinkedTextSequence.of(parts.toArray(LinkedTextSequence.Part[]::new));
    }

    private void clearResults() {
        if (view == null) return;
        listener.invalidated(ACTION);
        results.removeAll();
        view.dispose();
        view = null;
    }

    private static JTextArea textArea(int rows, int columns) {
        var area = new JTextArea(rows, columns);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        return area;
    }

    private static void input(JPanel form, String name, JComponent input, JComponent displayed) {
        var label = new JLabel(name);
        label.setLabelFor(input);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        displayed.setAlignmentX(Component.LEFT_ALIGNMENT);
        form.add(label);
        form.add(displayed);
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
