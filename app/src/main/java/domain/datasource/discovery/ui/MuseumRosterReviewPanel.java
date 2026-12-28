package domain.datasource.discovery.ui;

import domain.datasource.text.CitedGroupDiscovery.Identity;
import domain.datasource.text.MuseumRosterMembers.Citation;
import domain.datasource.text.MuseumRosterMembers.Member;
import domain.transform.DynamicViewable;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.view.SearchableView;
import process.swing.Dialogs;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** An explicit choice of which identified people to generate from a cited roster. */
final class MuseumRosterReviewPanel {
    private static final String RECORD = "Member list entry";

    static {
        RecordTypes.declare(RECORD, RecordTypes.display("Name in the member list"), RecordTypes.value("Wikidata identity"),
                RecordTypes.text("Saved card"), RecordTypes.value("Cited pages"));
    }

    private MuseumRosterReviewPanel() { }

    /** Ranked populations record all selected roster members before the next Build. */
    @FunctionalInterface
    interface Approval {
        void save(Map<String, List<Citation>> selected, Consumer<Boolean> finished);
    }

    static void show(Component owner, String group, String type, List<Member> people, Set<String> saved,
                     Consumer<Map<String, List<Citation>>> generate, Approval approve) {
        boolean ranked = approve != null;
        var cards = new ArrayList<DynamicViewable>();
        var candidates = new LinkedHashMap<String, Option>();
        var unambiguous = new ArrayList<Viewable>();
        for (var member : people) {
            if (member.choices().isEmpty()) cards.add(card(member, null, false));
            for (var choice : member.choices()) {
                boolean present = saved.contains(choice.qid());
                var card = card(member, choice, present);
                cards.add(card);
                if (ranked || !present) {
                    candidates.put(card.getIdentifier(), new Option(member, choice));
                    if (member.choices().size() == 1) unambiguous.add(card);
                }
            }
        }

        var dialog = Dialogs.reviewDialog(owner, "Review member list — " + group);
        String action = ranked ? "Approve selected for Build" : "Accept selected for generation";
        String instruction = ranked
                ? "Select the members to keep within the population limit at the next Build."
                : "Select missing " + type + " cards. Choose one Wikidata identity per name.";
        var accept = new JButton(action);
        accept.setEnabled(false);
        var chooseUnambiguous = new JButton(ranked ? "Select unambiguous matches" : "Select unambiguous missing cards");
        chooseUnambiguous.setEnabled(!unambiguous.isEmpty());
        var close = new JButton("Close");
        var status = new JLabel(instruction);
        var saving = new java.util.concurrent.atomic.AtomicBoolean();
        var view = SearchableView.builder(cards).columns(1)
                .sample(DynamicViewable.recordSample("museum-member-sample", RECORD, cards))
                .selectionSetListener(selection -> {
                    if (saving.get()) return;
                    var choices = selected(selection, candidates);
                    accept.setEnabled(!choices.isEmpty());
                    accept.setText(choices.isEmpty() ? action
                            : ranked ? "Approve " + choices.size() + " for Build"
                            : "Accept " + choices.size() + " for generation");
                    status.setText(choices.isEmpty() ? instruction : choices.size() + " " + type + " cards selected");
                }).build();
        chooseUnambiguous.addActionListener(event -> {
            view.renderContext().clearSelection();
            unambiguous.forEach(card -> view.renderContext().select(card, true));
        });
        var done = Dialogs.<Map<String, List<Citation>>>completion(dialog, decision -> {
            view.dispose();
            if (decision != null) javax.swing.SwingUtilities.invokeLater(() -> generate.accept(decision));
        });
        Dialogs.<Map<String, List<Citation>>>completeOnClose(dialog, decision -> {
            if (!saving.get()) done.accept(decision);
        }, () -> null);
        close.addActionListener(event -> done.accept(null));
        accept.addActionListener(event -> {
            var choices = selected(view.renderContext().selectedObjects(), candidates);
            if (choices.isEmpty()) return;
            if (!ranked) {
                done.accept(choices);
                return;
            }
            saving.set(true);
            status.setText("Saving approved members…");
            accept.setEnabled(false);
            close.setEnabled(false);
            chooseUnambiguous.setEnabled(false);
            approve.save(choices, success -> {
                saving.set(false);
                if (success) {
                    done.accept(null);
                } else {
                    status.setText(instruction);
                    accept.setEnabled(!selected(view.renderContext().selectedObjects(), candidates).isEmpty());
                    close.setEnabled(true);
                    chooseUnambiguous.setEnabled(!unambiguous.isEmpty());
                }
            });
        });
        var actions = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        actions.add(chooseUnambiguous);
        actions.add(accept);
        actions.add(close);
        var content = new JPanel(new BorderLayout(6, 6));
        content.add(status, BorderLayout.NORTH);
        content.add(view, BorderLayout.CENTER);
        content.add(actions, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.setSize(new Dimension(790, 610));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    static List<domain.curation.ReviewedAdmission> admissions(String declaration, Map<String, List<Citation>> selected) {
        return selected.entrySet().stream().flatMap(member -> member.getValue().stream().map(citation ->
                new domain.curation.ReviewedAdmission(null,
                        new domain.membership.CorroboratedMembership.Identity(declaration, member.getKey()),
                        new domain.curation.ValueSource(citation.kind(), citation.id(), null, citation.claim(),
                                null, citation.url(), List.of(citation.evidence()))))).toList();
    }

    record Option(Member member, Identity identity) { }

    static Map<String, List<Citation>> selected(List<?> selection, Map<String, Option> missing) {
        var choices = new LinkedHashMap<String, List<Citation>>();
        var names = new LinkedHashSet<String>();
        for (var item : selection) {
            if (!(item instanceof Viewable card)) continue;
            var option = missing.get(card.getIdentifier());
            if (option == null) continue;
            if (!names.add(option.member().name())) return Map.of();
            choices.merge(option.identity().qid(), option.member().citations(), (first, extra) -> {
                var both = new LinkedHashSet<>(first);
                both.addAll(extra);
                return List.copyOf(both);
            });
        }
        return java.util.Collections.unmodifiableMap(choices);
    }

    private static DynamicViewable card(Member member, Identity choice, boolean saved) {
        var card = new DynamicViewable(member.name() + "/" + (choice == null ? "" : choice.qid()), member.name());
        card.type(RECORD);
        if (choice != null) {
            String description = choice.description();
            String label = choice.qid() + " · " + choice.label()
                    + (description == null || description.isBlank() ? "" : " · " + description);
            card.put("Wikidata identity", LinkedTextSequence.of(
                    LinkedTextSequence.link(label, "https://www.wikidata.org/wiki/" + choice.qid())));
        }
        card.put("Saved card", choice == null ? "Could not identify" : saved ? "Already saved"
                : member.choices().size() > 1 ? "Missing · choose identity" : "Missing");
        var links = new ArrayList<LinkedTextSequence.Part>();
        for (var citation : member.citations()) {
            if (!links.isEmpty()) links.add(LinkedTextSequence.text(" · "));
            links.add(LinkedTextSequence.link(citation.claim() + " · " + citation.title(), citation.url()));
        }
        card.put("Cited pages", LinkedTextSequence.of(links.toArray(LinkedTextSequence.Part[]::new)));
        return card;
    }
}
