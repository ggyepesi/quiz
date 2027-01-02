package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.datasource.discovery.FindGaps;
import domain.datasource.discovery.FindGaps.Finding;
import domain.provenance.SourceIdentities;
import domain.transform.DynamicViewable;
import domain.transform.ui.BoundedInstanceSelection;
import domain.transform.ui.ProjectBacking;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.ExploreByExamplePanel;
import domain.workbench.ui.SimpleDocumentListener;
import domain.workbench.ui.WorkbenchResultViews;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.utils.swing.WrapLayout;
import objectview.view.SearchableView;
import process.swing.SwingCancellationConfirmation;
import wikidata.WikidataIds;
import wikidata.ui.WikidataLinks;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.function.Supplier;

/** A read-only comparison over Discovery's explicit instance selection. */
public final class FindGapsPanel extends JPanel implements AutoCloseable {
    static final String ACTION = "wikidata.find-gaps";
    static final String TITLE = "Find gaps";
    private static final String GAP = "Coverage finding";
    private static final String NO_FIELD = "No field selected";

    static {
        RecordTypes.declare(GAP, RecordTypes.display("Target"), RecordTypes.text("Finding"),
                RecordTypes.value("Owner"), RecordTypes.value("Wikidata item"), RecordTypes.text("Target class"),
                RecordTypes.text("Field"), RecordTypes.text("Position"), RecordTypes.text("Reason"), RecordTypes.value("Evidence"));
    }

    private final Supplier<DomainModel> domain;
    private final BoundedInstanceSelection selection;
    private final SwingQuerySession queries;
    private final JComboBox<String> evidence = new JComboBox<>(new String[]{"Saved relation routes", "Wikidata statement"});
    private final JTextField property = new JTextField(8);
    private final JButton chooseProperty = new JButton("Find property…");
    private final JComboBox<String> target = new JComboBox<>();
    private final JComboBox<String> field = new JComboBox<>();
    private final JPanel statementInputs = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 3));
    private final JButton selectInstances = new JButton("Select instances");
    private final JButton run = new JButton(TITLE);
    private final JButton cancel = new JButton("Cancel");
    private final JLabel scope = new JLabel();
    private final JEditorPane status = WikidataLinks.pane("");
    private final WorkbenchResultViews results = new WorkbenchResultViews();
    private SearchableView view;
    private DiscoveryResultListener listener = DiscoveryResultListener.NONE;
    private boolean closed;

    public FindGapsPanel(Supplier<DomainModel> domain, BoundedInstanceSelection selection, SwingQuerySession host) {
        super(new BorderLayout(6, 6));
        this.domain = domain;
        this.selection = selection;
        queries = host == null ? SwingQuerySession.openWorkbench() : host.companion();
        setName(ACTION);
        var controls = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 3));
        selectInstances.setVisible(false);
        controls.add(selectInstances);
        controls.add(scope);
        addInput(controls, "Evidence", evidence);
        controls.add(run);
        controls.add(cancel);
        var logs = new JButton("Query logs");
        logs.addActionListener(event -> queries.showLogs(this));
        controls.add(logs);

        property.setToolTipText("Enter a Wikidata property ID or choose a property from a selected card.");
        addInput(statementInputs, "Wikidata property", property);
        statementInputs.add(chooseProperty);
        addInput(statementInputs, "Target class", target);
        addInput(statementInputs, "Field to compare", field);
        var header = new JPanel(new BorderLayout(4, 4));
        header.add(controls, BorderLayout.NORTH);
        header.add(statementInputs, BorderLayout.CENTER);
        var message = new JScrollPane(status);
        message.setPreferredSize(new java.awt.Dimension(220, 54));
        message.setBorder(BorderFactory.createEmptyBorder());
        header.add(message, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        add(results, BorderLayout.CENTER);

        evidence.addActionListener(event -> { updateFields(); resetPreview(); });
        property.getDocument().addDocumentListener(SimpleDocumentListener.of(this::resetPreview));
        target.addActionListener(event -> { updateFields(); resetPreview(); });
        field.addActionListener(event -> resetPreview());
        chooseProperty.addActionListener(event -> pickProperty());
        run.addActionListener(event -> preview());
        queries.runner().registerCancelButton(cancel);
        queries.runner().onRunningChanged(running -> {
            selection.setRunning(this, running);
            updateActions();
        });
        selection.addHost(new BoundedInstanceSelection.Host() {
            @Override public void selectionChanged(String reason) { refresh(); }
            @Override public void updateActions() { FindGapsPanel.this.updateActions(); }
        });
        refresh();
    }

    private static void addInput(JPanel row, String name, JComponent input) {
        var label = new JLabel(name);
        label.setLabelFor(input);
        row.add(label);
        row.add(input);
    }

    void offerSelection(Runnable choose) {
        selectInstances.addActionListener(event -> choose.run());
        selectInstances.setVisible(true);
    }

    void setResultListener(DiscoveryResultListener listener) { this.listener = listener; }

    void refresh() {
        if (closed) return;
        var project = domain.get().capability(ProjectBacking.class);
        var classes = new TreeSet<>(domain.get().types());
        if (project != null) project.projectModel().classes().forEach(type -> classes.add(type.className()));
        String oldClass = (String) target.getSelectedItem();
        String ownerClass = selection.className();
        var choices = new DefaultComboBoxModel<>(classes.toArray(String[]::new));
        if (oldClass != null && classes.contains(oldClass)) choices.setSelectedItem(oldClass);
        else if (ownerClass != null && classes.contains(ownerClass)) choices.setSelectedItem(ownerClass);
        else choices.setSelectedItem(null);
        target.setModel(choices);
        updateFields();
        resetPreview();
    }

    private void updateFields() {
        if (!usesStatement()) return;
        var previous = field.getSelectedItem();
        var paths = FindGaps.referenceFields(domain.get(), selection.className(), (String) target.getSelectedItem());
        var choices = new DefaultComboBoxModel<String>();
        choices.addElement(NO_FIELD);
        paths.forEach(choices::addElement);
        if (previous != null && paths.contains(previous)) choices.setSelectedItem(previous);
        field.setModel(choices);
    }

    private void resetPreview() {
        clearResults();
        listener.invalidated(ACTION);
        setStatus(usesStatement()
                ? "Compare the selected cards’ outgoing Wikidata statements with the target class and field."
                : "Check whether the entities reached by the selected cards’ saved relation routes have cards and links.");
        updateActions();
    }

    private void updateActions() {
        if (closed) return;
        boolean available = selection.canRun() && !queries.runner().isRunning();
        scope.setText(selection.size() + " selected cards");
        selectInstances.setEnabled(available);
        evidence.setEnabled(available);
        statementInputs.setVisible(usesStatement());
        property.setEditable(available);
        target.setEnabled(available);
        field.setEnabled(available && field.getItemCount() > 1);
        chooseProperty.setEnabled(available && selection.size() > 0);
        run.setEnabled(available && selection.size() > 0 && selection.size() <= selection.maximum()
                && (!usesStatement() || WikidataIds.isPid(propertyId()) && target.getSelectedItem() != null));
        run.setText(queries.runner().isRunning() ? "Checking cards and links…" : TITLE);
    }

    private boolean usesStatement() { return evidence.getSelectedIndex() == 1; }
    private String propertyId() { return property.getText().strip().toUpperCase(Locale.ROOT); }

    private void pickProperty() {
        if (!chooseProperty.isEnabled()) return;
        var seed = selection.selected().getFirst();
        ExploreByExamplePanel.findProperty(this, queries.runner(), seed.qid(), seed.getDisplayName(),
                (pid, label) -> property.setText(pid));
    }

    private void preview() {
        if (!run.isEnabled()) return;
        var project = domain.get().capability(ProjectBacking.class);
        var comparison = usesStatement() ? new FindGaps.StatementScope(propertyId(), (String) target.getSelectedItem(),
                field.getSelectedIndex() < 1 ? "" : (String) field.getSelectedItem()) : null;
        var input = domain.get();
        var guard = project == null ? null : project.saveGuard();
        var query = new FindGaps(input, project == null ? null : project.projectModel().copy(), selection.className(),
                selection.selected(), comparison, guard == null ? null : guard.storage());
        setStatus("Checking " + selection.size() + " selected cards against "
                + (usesStatement() ? "Wikidata property " + propertyId() : "their saved relation routes") + "…");
        queries.runner().runOnCompletion(query, report -> {
            if (!closed && domain.get() == input) show(report);
        }, error -> setStatus("Could not check gaps. " + error.getMessage()), () -> setStatus("Find gaps cancelled."));
    }

    void show(FindGaps.Report report) {
        clearResults();
        var cards = new ArrayList<Viewable>();
        for (var gap : report.gaps()) cards.add(card(gap, cards.size()));
        view = SearchableView.builder(cards).columns(1)
                .sample(DynamicViewable.recordSample("coverage-finding", GAP, cards))
                .emptyMessage(report.examined() == 0 ? "No item links were available in the selected evidence."
                        : "No gaps found in the selected evidence.").build();
        results.addResultTab("Findings", cards, view);
        listener.published(ACTION, results, 0);
        setStatus(report.examined() + " source matches across " + report.owners() + " selected cards. "
                + report.present() + " links present. " + count(report, Finding.MISSING_CARD) + " missing cards, "
                + count(report, Finding.MISSING_LINK) + " missing links, " + count(report, Finding.NEEDS_REVIEW)
                + " need review.");
    }

    private static long count(FindGaps.Report report, Finding finding) {
        return report.gaps().stream().filter(gap -> gap.finding() == finding).count();
    }

    private static Viewable card(FindGaps.Gap gap, int index) {
        var card = new DynamicViewable("coverage-finding-" + index, gap.targetLabel());
        card.type(GAP);
        card.put("Finding", gap.finding().toString());
        card.put("Owner", LinkedTextSequence.of(LinkedTextSequence.link(gap.owner().getDisplayName(),
                SourceIdentities.wikidataUrl(gap.owner()))));
        card.put("Wikidata item", LinkedTextSequence.of(LinkedTextSequence.link(gap.targetLabel().equals(gap.target())
                ? gap.target() : gap.targetLabel() + " (" + gap.target() + ")", "https://www.wikidata.org/wiki/" + gap.target())));
        card.put("Target class", gap.targetClass());
        card.put("Field", gap.field());
        card.put("Position", gap.position());
        card.put("Reason", WikidataLinks.linksOnly(gap.reason()));
        card.put("Evidence", gap.evidence());
        return card;
    }

    private void clearResults() {
        results.removeAll();
        if (view != null) view.dispose();
        view = null;
    }

    private void setStatus(String message) { WikidataLinks.setLinkedText(status, message); }

    boolean requestStopRun(Component owner) {
        return !queries.runner().isRunning()
                || SwingCancellationConfirmation.requestForVisibleRun(owner, queries.runner()::cancel);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        queries.close();
        clearResults();
    }
}
