package domain.workbench.modelbuilder.ui;

import domain.transform.DynamicViewable;
import objectview.field.RecordTypes;
import objectview.field.RecordTypes;
import objectview.render.RenderingMode;
import objectview.view.SearchableView;
import process.swing.Dialogs;
import wikidata.explore.query.logical.PreviewRelatedPopulationTypesQuery;
import wikidata.explore.query.result.MembershipTypeCandidate.Member;
import wikidata.ui.WikidataLinks;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Read-only type evidence with a single handoff to the field draft. */
final class RelatedPopulationTypesPreview extends JPanel {
    private static final String RELATED_TYPE = "Related type";

    static {
        RecordTypes.declare(RELATED_TYPE, RecordTypes.text("Wikidata"),
                RecordTypes.number("Candidates"), RecordTypes.text("Examples"));
    }

    private final SearchableView view;

    RelatedPopulationTypesPreview(PreviewRelatedPopulationTypesQuery.Result result, boolean includesSubclasses,
            Consumer<List<String>> choose) {
        super(new BorderLayout(6, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        String count = (result.capped() ? "Showing the first " : "") + result.candidateCount()
                + (result.candidateCount() == 1 ? " candidate" : " candidates") + " before type filters and ranking.";
        if (result.untypedCount() > 0) count += " Without a reported type: " + result.untypedCount() + ".";
        var summary = new JPanel();
        summary.setLayout(new BoxLayout(summary, BoxLayout.Y_AXIS));
        summary.add(new JLabel(count));
        if (includesSubclasses) {
            summary.add(new JLabel("Counts show direct types. A selected type can also keep instances of its subclasses."));
        }
        add(summary, BorderLayout.NORTH);
        if (result.types().isEmpty()) {
            view = null;
            add(new JLabel("No types to select."), BorderLayout.CENTER);
            return;
        }
        RecordTypes.declare("Related type", RecordTypes.text("Wikidata"),
                RecordTypes.number("Candidates"), RecordTypes.text("Examples"));
        var rows = result.types().stream().map(type -> {
            var row = new DynamicViewable(type.qid(), type.label());
            row.type(RELATED_TYPE);
            row.put("Wikidata", type.qid());
            row.put("Candidates", type.count());
            row.put("Examples", type.examples().stream().map(Member::label).collect(Collectors.joining(", ")));
            return row;
        }).toList();
        var apply = new JButton("Add selected types to draft");
        apply.setName("related.population.preview.addTypes");
        apply.setEnabled(false);
        view = SearchableView.builder(rows).mode(RenderingMode.TABLE)
                .sample(rows.getFirst()).valueLinker(WikidataLinks.valueLinker())
                .selectionSetListener(selection -> apply.setEnabled(!selection.isEmpty())).build();
        apply.addActionListener(event -> choose.accept(view.renderContext().selectedObjects().stream()
                .map(DynamicViewable.class::cast).map(DynamicViewable::getIdentifier).toList()));
        add(view, BorderLayout.CENTER);
        var actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        actions.add(new JLabel("Ctrl/Cmd-click to select several types."));
        actions.add(apply);
        add(actions, BorderLayout.SOUTH);
    }

    static void show(Component parent, String subject, PreviewRelatedPopulationTypesQuery.Result result,
            boolean includesSubclasses, Consumer<List<String>> choose) {
        var dialog = Dialogs.reviewDialog(parent, "Related types — " + subject);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var panel = new RelatedPopulationTypesPreview(result, includesSubclasses, types -> {
            dialog.dispose();
            choose.accept(types);
        });
        dialog.setContentPane(panel);
        dialog.setSize(800, 470);
        dialog.setLocationRelativeTo(parent);
        try {
            dialog.setVisible(true);
        } finally {
            if (panel.view != null) panel.view.dispose();
            dialog.dispose();
        }
    }
}
