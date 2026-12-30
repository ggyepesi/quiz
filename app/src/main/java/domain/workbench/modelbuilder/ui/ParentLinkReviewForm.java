package domain.workbench.modelbuilder.ui;

import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate.ParentLinkReview;
import domain.runtime.TemplateGroupSnapshot.InstanceRef;
import domain.workbench.ui.AddRemoveList;
import domain.workbench.ui.SourceChoicePicker;
import objectview.Viewable;
import objectview.field.FieldSet;
import wikidata.ui.WikidataLinks;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

final class ParentLinkReviewForm extends AddRemoveList<ParentLinkReview> {
    ParentLinkReviewForm(GeneratedProjectModel project, GeneratedClassModel type, String field,
            Collection<? extends Viewable> cards, List<ParentLinkReview> pending) {
        super(false);
        var names = GroupTemplateEditor.referenceCards(project, type, cards);
        var savedLinks = new LinkedHashSet<ParentLinkReview>();
        for (var card : cards) {
            var child = InstanceRef.of(project, card);
            if (!names.containsKey(child) || card.isPart()) continue;
            var value = FieldSet.of(card).read(field);
            Collection<?> parents = value instanceof Map<?, ?> map ? map.values()
                    : value instanceof Collection<?> values ? values : value == null ? List.of() : List.of(value);
            for (var item : parents) {
                if (!(item instanceof Viewable reference)) continue;
                var parent = InstanceRef.of(project, reference);
                if (names.containsKey(parent) && !child.equals(parent)) {
                    savedLinks.add(new ParentLinkReview(child, parent, ""));
                }
            }
        }
        chosenListTitle("Saved links awaiting review");
        chosen.setVisibleRowCount(10);
        chosen.setCellRenderer(labels((ParentLinkReview link) -> GroupTemplateEditor.referenceLabel(project, names, link.child())
                + " → " + GroupTemplateEditor.referenceLabel(project, names, link.parent())));
        chosenModel.addAll(pending);
        var detail = WikidataLinks.pane("");
        add(detail, BorderLayout.NORTH);
        add.setText("Set aside a saved link…");
        remove.setText("Use selected link in outline");

        Runnable refresh = () -> {
            var link = chosen.getSelectedValue();
            WikidataLinks.setHtml(detail, link == null
                    ? "Select a parent link to see its evidence and reason."
                    : WikidataLinks.linkHtml(link.child().id(),
                            GroupTemplateEditor.referenceLabel(project, names, link.child()))
                            + " → " + WikidataLinks.linkHtml(link.parent().id(),
                            GroupTemplateEditor.referenceLabel(project, names, link.parent()))
                            + "<br>" + WikidataLinks.html(link.reason()));
            enableActions(savedLinks.stream().anyMatch(this::available), true, false);
        };
        chosen.addListSelectionListener(event -> refresh.run());
        add.addActionListener(event -> SourceChoicePicker.choose(this, "Set aside a saved parent link", "Find a link",
                savedLinks.stream().filter(this::available).map(link -> new SourceChoicePicker.Choice<>(link,
                        GroupTemplateEditor.referenceLabel(project, names, link.child()) + " → "
                                + GroupTemplateEditor.referenceLabel(project, names, link.parent()))).toList(),
                "Choose the link to hold out of the outline.", null, null, link -> {
                    var reason = new JTextField(32);
                    var panel = new JPanel(new BorderLayout(6, 6));
                    panel.add(new JLabel("Reason for review"), BorderLayout.NORTH);
                    panel.add(reason, BorderLayout.CENTER);
                    if (GroupTemplateEditor.confirm(this, panel, "Reason for review")) {
                        chosenModel.addElement(new ParentLinkReview(link.child(), link.parent(), reason.getText()));
                        chosen.setSelectedIndex(chosenModel.size() - 1);
                    }
                }));
        remove.addActionListener(event -> {
            int index = chosen.getSelectedIndex();
            if (index >= 0) chosenModel.remove(index);
            chosen.setSelectedIndex(Math.min(index, chosenModel.size() - 1));
            refresh.run();
        });
        if (!chosenModel.isEmpty()) chosen.setSelectedIndex(0);
        refresh.run();
    }

    private boolean available(ParentLinkReview candidate) {
        return rows().stream().noneMatch(link ->
                link.child().equals(candidate.child()) && link.parent().equals(candidate.parent()));
    }

    List<ParentLinkReview> value() {
        return List.copyOf(rows());
    }
}
