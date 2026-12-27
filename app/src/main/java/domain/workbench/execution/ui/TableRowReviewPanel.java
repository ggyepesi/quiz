package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.ProjectBuild;
import domain.build.TableRowDecisions;
import domain.config.GeneratedProjectModel;
import domain.curation.ManualCuration;
import domain.curation.TableRecordCuration.Action;
import domain.curation.TableRecordCuration.Decision;
import domain.datasource.SourceRef;
import domain.persistence.ProjectSaveGuard;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.field.RecordTypes;
import objectview.view.SearchableView;
import process.swing.Dialogs;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class TableRowReviewPanel<T> extends JPanel {
    private static final String CARD = "Table row assessment";
    static {
        RecordTypes.declare(CARD, RecordTypes.text("Decision"), RecordTypes.text("Reason"),
                RecordTypes.text("Field"), RecordTypes.text("First endpoint"), RecordTypes.text("Second endpoint"),
                RecordTypes.value("Wikipedia entry"));
    }

    private final GeneratedProjectModel model;
    private final DomainStorage storage;
    private final ProjectSaveGuard guard;
    private final Runnable curationWritten;
    private final ManualCuration curation;
    private final BooleanSupplier canReview;
    private final BuildProjectWorkflow.Reload<T> reload;
    private final Consumer<T> install;
    private final Consumer<Boolean> savingChanged;
    private SearchableView view;
    private boolean saving;

    TableRowReviewPanel(GeneratedProjectModel model, DomainStorage storage, ProjectSaveGuard guard,
            Runnable curationWritten, BooleanSupplier canReview, BuildProjectWorkflow.Reload<T> reload,
            Consumer<T> install, Consumer<Boolean> savingChanged) {
        super(new BorderLayout());
        this.model = model;
        this.storage = storage;
        this.guard = guard;
        this.curationWritten = curationWritten;
        this.canReview = canReview;
        this.reload = reload;
        this.install = install;
        this.savingChanged = savingChanged;
        curation = ManualCuration.forSnapshot(storage.snapshotFile(model.name()), guard);
        refresh();
    }

    private void refresh() {
        if (view != null) {
            view.dispose();
            view = null;
        }
        removeAll();
        add(new JLabel("Reading saved table rows…"), BorderLayout.NORTH);
        new SwingWorker<List<ProjectBuild.TableReviewRow>, Void>() {
            @Override protected List<ProjectBuild.TableReviewRow> doInBackground() throws Exception {
                guard.check();
                var rows = ProjectBuild.tableRowReview(model, storage, curation);
                guard.check();
                return rows;
            }

            @Override protected void done() {
                removeAll();
                try {
                    showRows(get());
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    add(new JLabel("Review was interrupted."));
                } catch (ExecutionException failed) {
                    add(Dialogs.wrapped("Could not read the saved review rows. " + failed.getCause().getMessage()));
                }
                revalidate();
                repaint();
            }
        }.execute();
    }

    private void showRows(List<ProjectBuild.TableReviewRow> rows) {
        if (rows.isEmpty()) {
            add(Dialogs.wrapped("No saved table rows to review. After a successful Build, rows that need a decision appear here."));
            return;
        }
        var cards = new ArrayList<Viewable>();
        var decisions = new IdentityHashMap<Viewable, ProjectBuild.TableReviewRow>();
        long waiting = rows.stream().filter(TableRowReviewPanel::awaitsDecision).count();
        for (var entry : rows) {
            var row = entry.evidence();
            var decision = entry.decision();
            var card = BuildProjectWorkflow.reviewEvidenceCard(row.site().rowId(), row.caption(), CARD,
                    awaitsDecision(entry) ? "Awaiting review" : status(decision), row.reason(), new SourceRef("Wikipedia", "Open Wikipedia row", row.sourceUrl(), "", row.caption(), ""));
            card.put("Field", row.site().field());
            card.put("First endpoint", endpointText(row.first().text(), entry, decision == null ? null : decision.firstValue()));
            card.put("Second endpoint", endpointText(row.second().text(), entry, decision == null ? null : decision.secondValue()));
            cards.add(card);
            decisions.put(card, entry);
        }
        var selected = new AtomicReference<ProjectBuild.TableReviewRow>();
        var choose = new JButton("Choose endpoints…");
        var reject = new JButton("Reject row");
        choose.setEnabled(false);
        reject.setEnabled(false);
        view = SearchableView.builder(cards).sample(cards.getFirst()).columns(1).selectionListener(value -> {
            var row = decisions.get(value);
            selected.set(row);
            choose.setEnabled(row != null && !row.endpoints().isEmpty());
            reject.setEnabled(row != null);
        }).build();
        choose.addActionListener(event -> chooseEndpoints(selected.get()));
        reject.addActionListener(event -> {
            var row = selected.get().evidence();
            save(new Decision(row.site(), row.proof(), Action.REJECT, null, null, false, ""), this, () -> { });
        });
        var buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        buttons.add(choose);
        buttons.add(reject);
        add(new JLabel(waiting + (waiting == 1 ? " row awaiting review" : " rows awaiting review")), BorderLayout.NORTH);
        add(view, BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);
    }

    private static boolean awaitsDecision(ProjectBuild.TableReviewRow row) {
        var decision = row.decision();
        if (decision == null || decision.action() == Action.REVIEW) return true;
        if (decision.action() == Action.REJECT) return false;
        var ids = row.endpoints().stream().map(WikidataDynamicObject::getIdentifier)
                .collect(java.util.stream.Collectors.toSet());
        return !ids.containsAll(List.of(decision.firstValue(), decision.secondValue()));
    }

    private static String status(Decision decision) {
        return decision.action() == Action.ACCEPT ? "Accepted for this evidence" : "Rejected for this evidence";
    }

    private static String endpointText(String text, ProjectBuild.TableReviewRow row, String id) {
        if (id == null) return text;
        return text + " → " + row.endpoints().stream().filter(card -> id.equals(card.getIdentifier()))
                .map(WikidataDynamicObject::getDisplayName).findFirst().orElse(id);
    }

    private void chooseEndpoints(ProjectBuild.TableReviewRow entry) {
        var row = entry.evidence();
        var dialog = Dialogs.reviewDialog(this, "Choose endpoints for " + row.caption());
        var first = new AtomicReference<WikidataDynamicObject>();
        var second = new AtomicReference<WikidataDynamicObject>();
        var accept = new JButton("Accept");
        accept.setEnabled(false);
        Runnable check = () -> accept.setEnabled(first.get() != null && second.get() != null);
        var firstPicker = picker(entry, first, check);
        var secondPicker = picker(entry, second, check);
        var saved = entry.decision();
        select(firstPicker, entry.endpoints(), saved == null ? null : saved.firstValue(), row.first().linkedIds());
        select(secondPicker, entry.endpoints(), saved == null ? null : saved.secondValue(), row.second().linkedIds());
        var panels = new JPanel(new java.awt.GridLayout(1, 2, 8, 0));
        panels.add(endpointPanel(row.first().text(), firstPicker));
        panels.add(endpointPanel(row.second().text(), secondPicker));
        var buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        var identity = new JCheckBox("Use linked Wikidata record " + row.recordId(), saved != null && saved.useRecordId());
        if (!row.recordId().isEmpty()) buttons.add(identity);
        var cancel = new JButton("Cancel");
        buttons.add(cancel);
        buttons.add(accept);
        var form = new JPanel(new BorderLayout(8, 8));
        form.add(Dialogs.wrapped("Choose one saved card for each endpoint. Accept saves your choice and updates both neighbour cards."),
                BorderLayout.NORTH);
        form.add(panels, BorderLayout.CENTER);
        form.add(buttons, BorderLayout.SOUTH);
        cancel.addActionListener(event -> dialog.dispose());
        accept.addActionListener(event -> {
            var choice = new Decision(row.site(), row.proof(), Action.ACCEPT, first.get().getIdentifier(),
                    second.get().getIdentifier(), identity.isSelected(), "");
            save(choice, dialog, dialog::dispose);
        });
        dialog.setContentPane(form);
        dialog.setSize(950, 620);
        dialog.setLocationRelativeTo(this);
        try {
            dialog.setVisible(true);
        } finally {
            firstPicker.dispose();
            secondPicker.dispose();
            dialog.dispose();
        }
    }

    private static SearchableView picker(ProjectBuild.TableReviewRow row,
            AtomicReference<WikidataDynamicObject> selected, Runnable check) {
        return SearchableView.builder(row.endpoints()).columns(1).selectionListener(value -> {
            selected.set(value instanceof WikidataDynamicObject card ? card : null);
            check.run();
        }).build();
    }

    private static void select(SearchableView picker, List<WikidataDynamicObject> endpoints, String saved, List<String> linked) {
        var ids = saved == null ? linked : List.of(saved);
        var matches = endpoints.stream().filter(card -> ids.contains(card.getIdentifier())).toList();
        if (matches.size() == 1) picker.renderContext().select(matches.getFirst(), true);
    }

    private static JPanel endpointPanel(String label, SearchableView picker) {
        var panel = new JPanel(new BorderLayout());
        panel.add(Dialogs.wrapped(label), BorderLayout.NORTH);
        panel.add(picker, BorderLayout.CENTER);
        return panel;
    }

    private void save(Decision choice, java.awt.Component owner, Runnable finished) {
        if (saving || !canReview.getAsBoolean()) return;
        saving = true;
        savingChanged.accept(true);
        new SwingWorker<T, Void>() {
            private boolean saved;

            @Override protected T doInBackground() throws Exception {
                TableRowDecisions.save(model, storage, curation, choice);
                saved = true;
                return reload.read(ignored -> { }).value();
            }

            @Override protected void done() {
                try {
                    if (saved) curationWritten.run();
                    var refreshed = get();
                    if (canReview.getAsBoolean()) install.accept(refreshed);
                    finished.run();
                    refresh();
                } catch (Exception failure) {
                    if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                    var cause = failure instanceof ExecutionException ? failure.getCause() : failure;
                    String detail = saved ? "The decision was saved. Could not refresh the open instances.\n" : "";
                    Dialogs.showMessage(owner, detail + cause.getMessage(), "Table row review", JOptionPane.ERROR_MESSAGE);
                } finally {
                    saving = false;
                    savingChanged.accept(false);
                }
            }
        }.execute();
    }
}
