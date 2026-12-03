package domain.curation.ui;

import domain.config.GeneratedProjectModel;
import domain.curation.Curatable;
import domain.curation.ManualCuration;
import domain.curation.TableMembershipReview;
import domain.curation.TableMembershipReview.Decision;
import domain.curation.TableMembershipReview.Group;
import domain.curation.TableMembershipReview.Row;
import domain.datasource.evidence.EvidenceFragment;
import domain.enrichment.ui.EvidencePresentation;
import domain.persistence.ProjectSaveGuard;
import domain.provenance.WikipediaCorrespondence;
import domain.transform.DynamicViewable;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.ProjectBacking;
import objectview.field.FieldPath;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.render.TextRow;
import objectview.utils.swing.WrapLayout;
import objectview.view.SearchableView;
import process.swing.Dialogs;
import wikidata.ui.WikidataLinks;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingWorker;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/** Review saved table citations alongside the class and identity already used by the group. */
public final class TableMembershipReviewPanel extends JPanel {
    private static final String CARD = "Table membership review";

    static {
        RecordTypes.declare(CARD, RecordTypes.text("Class"), RecordTypes.text("Identity"),
                RecordTypes.text("Review"), RecordTypes.text("Source"),
                RecordTypes.text("Table row"));
    }

    record Loaded(List<Group> groups, Set<Decision> confirmed, ManualCuration curation) { }

    /** Read the saved rows; the returned curation writes through {@code guard}. */
    static Loaded load(File model, File snapshot, ProjectSaveGuard guard) throws Exception {
        guard.check();
        var domain = DomainCatalog.openProject(snapshot, model, guard.storage());
        GeneratedProjectModel project = domain.capability(ProjectBacking.class).projectModel();
        var rows = TableMembershipReview.read(project, domain, domain.capability(Curatable.class).curation());
        var curation = ManualCuration.forSnapshot(snapshot, guard);
        var confirmed = Set.copyOf(curation.membershipIdentityReviews());
        guard.check();
        return new Loaded(rows, confirmed, curation);
    }

    /**
     * Confirmations are written through {@code guard}, the caller's copy of its session guard, so
     * {@code saved} can advance the session from the same copy after each write.
     */
    public static void show(Component owner, File model, File snapshot, ProjectSaveGuard guard,
                            Runnable saved) {
        var dialog = Dialogs.reviewDialog(owner, "Review retained table rows");
        dialog.setSize(930, 690);
        dialog.setLocationRelativeTo(owner);
        dialog.add(Dialogs.wrapped("Reading retained evidence from " + snapshot.getPath()
                + " and " + ManualCuration.fileForSnapshot(snapshot).getPath() + "…"));
        SwingWorker<Loaded, Void> load = new SwingWorker<>() {
            @Override protected Loaded doInBackground() throws Exception {
                return load(model, snapshot, guard);
            }

            @Override protected void done() {
                if (isCancelled()) return;
                try {
                    var loaded = get();
                    if (loaded.groups().isEmpty()) {
                        dialog.setContentPane(Dialogs.wrapped("No saved group members have retained table rows to review."));
                    } else {
                        dialog.setContentPane(new TableMembershipReviewPanel(loaded.groups(), loaded.confirmed(),
                                loaded.curation(), saved,
                                writing -> dialog.setDefaultCloseOperation(writing
                                        ? WindowConstants.DO_NOTHING_ON_CLOSE : WindowConstants.DISPOSE_ON_CLOSE)));
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    dialog.setContentPane(Dialogs.wrapped("Reading saved evidence was interrupted."));
                } catch (ExecutionException failure) {
                    dialog.setContentPane(Dialogs.wrapped("Could not read the retained table rows. "
                            + failure.getCause().getMessage()));
                }
                dialog.revalidate();
                dialog.repaint();
            }
        };
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        load.execute();
        try {
            dialog.setVisible(true);
        } finally {
            load.cancel(true);
            if (dialog.getContentPane() instanceof TableMembershipReviewPanel panel) panel.disposeView();
            dialog.dispose();
        }
    }

    private final JComboBox<Group> groups;
    private final JLabel counts = new JLabel();
    private final JPanel citation = new JPanel(new BorderLayout());
    private final JLabel status = new JLabel("Select a row to review its current class and identity.");
    private final JButton confirm = new JButton("Confirm class and identity");
    private final Set<Decision> confirmed;
    private final ManualCuration curation;
    private final Runnable saved;
    private final Consumer<Boolean> writing;
    private SearchableView view;
    private boolean saving;
    private Row selected;
    private DynamicViewable selectedCard;

    TableMembershipReviewPanel(List<Group> rows, Set<Decision> confirmed, ManualCuration curation,
                               Runnable saved, Consumer<Boolean> writing) {
        super(new BorderLayout(6, 6));
        this.confirmed = new HashSet<>(confirmed);
        this.curation = curation;
        this.saved = saved;
        this.writing = writing;
        groups = new JComboBox<>(rows.toArray(Group[]::new));
        groups.getAccessibleContext().setAccessibleName("Group");
        var header = new JPanel(new BorderLayout(4, 4));
        header.add(groups, BorderLayout.NORTH);
        header.add(counts, BorderLayout.CENTER);
        header.add(citation, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        var actions = new JPanel(new WrapLayout(FlowLayout.LEFT, 5, 5));
        actions.add(confirm);
        actions.add(status);
        add(actions, BorderLayout.SOUTH);
        groups.addActionListener(event -> showGroup());
        confirm.addActionListener(event -> confirmSelected());
        showGroup();
    }

    private void showGroup() {
        disposeView();
        selected = null;
        selectedCard = null;
        confirm.setEnabled(false);
        var group = (Group) groups.getSelectedItem();
        var cards = new LinkedHashMap<DynamicViewable, Row>();
        for (Row row : group.rows()) {
            var card = card(row, confirmed.contains(row.decision()));
            cards.put(card, row);
        }
        var sources = cards.keySet().stream().map(card -> ((LinkedTextSequence) card.get("Source")).parts())
                .distinct().limit(2).toList();
        citation.removeAll();
        boolean sharedSource = sources.size() == 1;
        if (sharedSource) {
            var link = LinkedTextSequence.of(sources.getFirst().toArray(LinkedTextSequence.Part[]::new));
            citation.add(new TextRow("Source", FieldPath.ROOT, link));
        }
        view = SearchableView.builder(cards.keySet()).columns(1)
                .hiddenFields(sharedSource ? Set.of("Source") : Set.of())
                .selectionListener(value -> {
                    selected = cards.get(value);
                    selectedCard = selected == null ? null : (DynamicViewable) value;
                    updateConfirm();
                }).build();
        add(view, BorderLayout.CENTER);
        showCounts(group);
        revalidate();
        repaint();
    }

    private void showCounts(Group group) {
        long records = group.rows().stream().filter(Row::tableRecord).count();
        long reviewed = group.rows().stream().filter(row -> confirmed.contains(row.decision())).count();
        counts.setText(group.memberCount() + " current members • " + records + " accepted table records • "
                + (group.rows().size() - records) + " linked instances with table evidence • "
                + reviewed + " of " + group.rows().size() + " confirmed"
                + (group.notCurrent() == 0 ? "" : " • " + group.notCurrent()
                        + " saved table contributions name an instance that is no longer a member"));
    }

    private void confirmSelected() {
        Row row = selected;
        DynamicViewable card = selectedCard;
        if (saving || row == null || confirmed.contains(row.decision())) return;
        saving = true;
        updateConfirm();
        groups.setEnabled(false);
        writing.accept(true);
        status.setText("Saving confirmation for " + row.member().getDisplayName() + "…");
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws IOException {
                curation.confirmMembershipIdentity(row.decision());
                return null;
            }

            @Override protected void done() {
                try {
                    get();
                    saved.run();
                    confirmed.add(row.decision());
                    card.put("Review", "Confirmed");
                    view.refreshViewables(List.of(card));
                    showCounts((Group) groups.getSelectedItem());
                    status.setText("Confirmed " + row.member().getDisplayName() + ".");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    status.setText("The confirmation was interrupted.");
                } catch (ExecutionException failure) {
                    status.setText("Could not save confirmation.");
                    Dialogs.showMessage(TableMembershipReviewPanel.this, failure.getCause().getMessage(),
                            "Could not save confirmation", javax.swing.JOptionPane.ERROR_MESSAGE);
                } finally {
                    writing.accept(false);
                    groups.setEnabled(true);
                    saving = false;
                    updateConfirm();
                }
            }
        }.execute();
    }

    private void updateConfirm() {
        confirm.setEnabled(!saving && selected != null && !confirmed.contains(selected.decision()));
    }

    private void disposeView() {
        if (view == null) return;
        view.dispose();
        remove(view);
        view = null;
    }

    static DynamicViewable card(Row row, boolean confirmed) {
        String id = row.member().getIdentifier();
        var card = new DynamicViewable(row.memberClass() + ':' + id, row.member().getDisplayName());
        card.type(CARD);
        card.put("Class", row.memberClass());
        String wikidata = WikidataLinks.url(id);
        card.put("Identity", row.tableRecord() ? "Accepted table record"
                : wikidata == null ? row.member().getDisplayName()
                : LinkedTextSequence.of(LinkedTextSequence.link("Linked Wikidata instance (" + id + ")", wikidata)));
        card.put("Review", confirmed ? "Confirmed" : "To review");
        var fragments = row.evidence().stream().flatMap(claim -> claim.evidence().stream()).distinct().toList();
        var sources = new ArrayList<LinkedTextSequence.Part>();
        for (var document : fragments.stream().map(EvidenceFragment::document).distinct().toList()) {
            if (!sources.isEmpty()) sources.add(LinkedTextSequence.text("\n"));
            String revision = WikipediaCorrespondence.revisionUrl(document);
            String url = revision.isBlank() ? document.url() : revision;
            String label = document.title() + (revision.isBlank() ? "" : " — saved Wikipedia revision");
            sources.add(url.isBlank() ? LinkedTextSequence.text(label) : LinkedTextSequence.link(label, url));
        }
        card.put("Source", LinkedTextSequence.of(sources.toArray(LinkedTextSequence.Part[]::new)));
        var excerpts = new ArrayList<LinkedTextSequence.Part>();
        for (var fragment : fragments) {
            if (!excerpts.isEmpty()) excerpts.add(LinkedTextSequence.text("\n\n"));
            var excerpt = EvidencePresentation.linkedExcerpt(fragment);
            if (excerpt instanceof LinkedTextSequence linked) excerpts.addAll(linked.parts());
            else excerpts.add(LinkedTextSequence.text(excerpt.toString()));
        }
        card.put("Table row", LinkedTextSequence.of(excerpts.toArray(LinkedTextSequence.Part[]::new)));
        return card;
    }
}
