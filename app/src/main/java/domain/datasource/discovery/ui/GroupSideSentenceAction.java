package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.curation.ManualCuration;
import domain.membership.CorroboratedMembership.WikipediaSentenceList;
import domain.transform.ui.ProjectBacking;
import process.swing.Dialogs;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Saves the same cited group-side sentence from either review view. */
final class GroupSideSentenceAction extends AbstractAction {
    static final String TITLE = "Use selected sentence as group-side list";

    record Link(int index, String label) {
        @Override public String toString() { return label; }
    }

    record Candidate(WikipediaSentenceList sentence, String group, List<Link> links, boolean chooseLinks) {
        Candidate {
            links = List.copyOf(links);
        }

        WikipediaSentenceList approve(List<Link> selected) {
            if (selected.isEmpty() || !links.containsAll(selected)) {
                throw new IllegalArgumentException("Select the compatible source links to save.");
            }
            return new WikipediaSentenceList(sentence.site(), sentence.documentId(), sentence.contentKey(),
                    selected.stream().map(Link::index).toList());
        }
    }

    private final Component owner;
    private final Supplier<DomainModel> domain;
    private final Supplier<Candidate> selection;
    private final BooleanSupplier mayWrite;
    private final Consumer<Boolean> runningChanged;
    private final Consumer<String> status;
    private boolean saving;

    GroupSideSentenceAction(Component owner, Supplier<DomainModel> domain, Supplier<Candidate> selection,
            BooleanSupplier mayWrite, Consumer<Boolean> runningChanged, Consumer<String> status) {
        super(TITLE);
        this.owner = owner;
        this.domain = domain;
        this.selection = selection;
        this.mayWrite = mayWrite;
        this.runningChanged = runningChanged;
        this.status = status;
        refresh();
    }

    void refresh() {
        var backing = domain.get().capability(ProjectBacking.class);
        setEnabled(!saving && backing != null && backing.saveGuard() != null && selection.get() != null);
    }

    @Override public void actionPerformed(ActionEvent event) {
        refresh();
        if (!isEnabled() || !mayWrite.getAsBoolean()) return;
        var loaded = domain.get();
        var project = loaded.capability(ProjectBacking.class);
        var candidate = selection.get();
        if (project == null || candidate == null) return;
        var links = candidate.chooseLinks() ? choose(candidate) : candidate.links();
        if (links.isEmpty() || loaded != domain.get()) return;
        var sentence = candidate.approve(links);
        var curation = ManualCuration.forSnapshot(project.snapshotFile(), project.saveGuard());
        try {
            var previous = curation.membershipSentenceLists().stream()
                    .filter(choice -> choice.site().equals(sentence.site())).findFirst().orElse(null);
            if (sentence.equals(previous)) {
                status.accept(candidate.group() + ": these links are already saved as the group-side list.");
                return;
            }
            String description = (previous == null ? "Save " : "Replace the saved list with ")
                    + String.join(", ", links.stream().map(Link::label).toList()) + " from the selected Wikipedia sentence for “"
                    + candidate.group() + "” in " + curation.file() + ".";
            if (!Dialogs.confirmPersistence(owner, TITLE, description)) return;
            saving = true;
            refresh();
            runningChanged.accept(true);
            new SwingWorker<Void, Void>() {
                @Override protected Void doInBackground() throws IOException {
                    curation.saveMembershipSentenceList(sentence);
                    return null;
                }

                @Override protected void done() {
                    saving = false;
                    runningChanged.accept(false);
                    refresh();
                    if (loaded != domain.get()) return;
                    try {
                        get();
                        status.accept(candidate.group() + ": saved " + sentence.approvedLinks().size()
                                + " Wikipedia links as group-side evidence. The group's members have not changed.");
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                    } catch (ExecutionException unavailable) {
                        status.accept("Could not save membership evidence: " + unavailable.getCause().getMessage());
                    }
                }
            }.execute();
        } catch (IOException unavailable) {
            status.accept("Could not read the saved membership evidence: " + unavailable.getMessage());
        }
    }

    private List<Link> choose(Candidate candidate) {
        var dialog = Dialogs.reviewDialog(owner, TITLE);
        var choices = new JList<>(candidate.links().toArray(Link[]::new));
        choices.setVisibleRowCount(Math.min(12, candidate.links().size()));
        var approved = new AtomicReference<List<Link>>(List.of());
        var next = new JButton("Review selection");
        next.setEnabled(false);
        choices.addListSelectionListener(event -> next.setEnabled(!choices.isSelectionEmpty()));
        next.addActionListener(event -> {
            approved.set(choices.getSelectedValuesList());
            dialog.dispose();
        });
        var cancel = new JButton("Cancel");
        cancel.addActionListener(event -> dialog.dispose());
        var actions = new JPanel();
        actions.add(next);
        actions.add(cancel);
        var contents = new JPanel(new BorderLayout(6, 6));
        contents.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        contents.add(new JLabel("Select the source links that name members of “" + candidate.group() + "”."), BorderLayout.NORTH);
        contents.add(new JScrollPane(choices), BorderLayout.CENTER);
        contents.add(actions, BorderLayout.SOUTH);
        dialog.setContentPane(contents);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return approved.get();
    }
}
