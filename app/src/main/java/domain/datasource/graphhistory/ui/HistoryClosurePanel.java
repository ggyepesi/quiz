package domain.datasource.graphhistory.ui;

import domain.datasource.EntityRef;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.execution.QualifiedGraphClosure.Candidate;
import domain.datasource.graph.execution.QualifiedGraphClosure.Decision;
import domain.datasource.graph.execution.QualifiedGraphClosure.Result;
import domain.datasource.graphhistory.HistoryClosureProject;
import domain.provenance.SourceIdentities;
import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.annotations.Hidden;
import objectview.annotations.Label;
import objectview.render.RenderingMode;
import objectview.view.SearchableView;
import domain.workbench.modelbuilder.ui.WikidataIdLines;
import wikidata.ui.WikidataLinks;
import wikidata.ui.WikidataLabels;

import javax.swing.*;
import java.awt.BorderLayout;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;

/** Read-only Model and Results tabs over the configured Java graph. */
public final class HistoryClosurePanel extends JPanel {
    private final HistoryClosureProject project;
    private final JTabbedPane tabs = new JTabbedPane();
    private final JPanel results = new JPanel(new BorderLayout(8, 8));
    private final JEditorPane proof = WikidataLinks.pane("");
    private final JButton run = new JButton("Run closure");
    private final JLabel status = new JLabel(" ");
    private final JTextField excluded = new JTextField();
    private final JPanel list = new JPanel(new BorderLayout());
    private SearchableView resultView;

    public HistoryClosurePanel(HistoryClosureProject project) {
        super(new BorderLayout(8, 8));
        this.project = project;
        WikidataLabels.seed(project.evidence().knownLabels());
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        var types = project.graph().qualifiedClosure().types();
        excluded.setText(types.excludedHeadTypes().stream().map(EntityRef::id).collect(Collectors.joining(", ")));
        excluded.getAccessibleContext().setAccessibleName("Excluded head-of-state types");
        excluded.setColumns(28);
        add(tabs, BorderLayout.CENTER);
        tabs.addTab("Configuration", configurationPanel());
        tabs.addTab("Results", results);
        tabs.setEnabledAt(1, false);
        var actions = new JPanel(new BorderLayout(10, 0));
        actions.add(run, BorderLayout.WEST);
        actions.add(status, BorderLayout.CENTER);
        add(actions, BorderLayout.SOUTH);
        run.addActionListener(event -> runClosure());
    }

    private JPanel configurationPanel() {
        var panel = new JPanel(new BorderLayout(8, 8));
        var scope = project.graph().qualifiedClosure();
        var types = scope.types();
        var r = scope.relations();
        var text = new StringBuilder("<h2>").append(html(project.graph().name())).append("</h2><dl>");
        row(text, "Model file", html(project.modelFile().toString()));
        row(text, "Evidence file", html(project.evidenceFile().toString()));
        row(text, "Starting pair", entity(scope.startRealm()) + " → " + entities(project.seedOffices()));
        row(text, "Traversal", relation("Find holders", project.graph().nextNodes().getFirst().property())
                + " → " + relation("Find their other offices", project.graph().nextNodes().getLast().property()));
        row(text, "Find candidate realms", relation("Jurisdiction", r.jurisdiction()) + " or "
                + relation("Country", r.country()) + ", plus realms naming the "
                + relation("head-of-state office", r.headOfState()));
        row(text, "Type matching", relation("Instance of", r.type()) + " or " + relation("Subclass of", r.superclass())
                + " and up to " + types.superclassDepth() + " further superclass steps");
        row(text, "Set aside municipal realms", entities(types.municipalRealms()));
        row(text, "Set aside municipal offices", entities(types.municipalOffices()));
        row(text, "Set aside heirs", entities(types.heirs()));
        row(text, "Set aside heads of dynasties", relation("Directs", r.directs()) + " a "
                + entities(types.dynasties()) + "; a " + entities(types.governingBodies())
                + " can also be " + relation("part of", r.partOf()) + " a dynasty");
        row(text, "Required realm classification", entity(types.sovereign()));
        row(text, "Compare periods", relation("Start of holding", r.startDate()) + " and "
                + relation("end of holding", r.endDate()) + " must overlap the sovereign period and any recorded "
                + relation("inception", r.inception()) + " and " + relation("dissolution", r.dissolution())
                + " of the office and realm, and the dated head-of-state designation");
        row(text, "Missing realm or head-of-state office", types.deferUnidentifiedPairs() ? "Deferred" : "Review");
        panel.add(new JScrollPane(WikidataLinks.pane(text.append("</dl>").toString())), BorderLayout.CENTER);
        var edit = new JPanel(new BorderLayout(12, 4));
        var label = new JLabel("Excluded head-of-state types");
        label.setLabelFor(excluded);
        edit.add(label, BorderLayout.WEST);
        edit.add(WikidataIdLines.qidList(excluded), BorderLayout.CENTER);
        edit.add(new JLabel("Enter Wikidata item IDs separated by commas. This setting applies to this run."), BorderLayout.SOUTH);
        panel.add(edit, BorderLayout.SOUTH);
        return panel;
    }

    private void runClosure() {
        List<EntityRef> chosen;
        try {
            chosen = java.util.Arrays.stream(excluded.getText().split("[,\\s]+")).filter(value -> !value.isBlank())
                    .map(EntityRef::wikidata).distinct().toList();
        } catch (IllegalArgumentException ex) {
            status.setText(ex.getMessage());
            return;
        }
        run.setEnabled(false);
        excluded.setEnabled(false);
        status.setText("Reading holdings and evaluating realm–position pairs…");
        new SwingWorker<Result, Void>() {
            @Override protected Result doInBackground() { return project.run(chosen); }

            @Override protected void done() {
                try {
                    showResults(get());
                    status.setText("Closure complete");
                } catch (ExecutionException ex) {
                    status.setText(ex.getCause().getMessage());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    status.setText("Closure interrupted");
                } finally {
                    run.setEnabled(true);
                    excluded.setEnabled(true);
                }
            }
        }.execute();
    }

    private void showResults(Result result) {
        results.removeAll();
        list.removeAll();
        var rows = result.candidates().values().stream().map(CandidateRow::new).toList();
        var filters = new JPanel(new BorderLayout(8, 8));
        int review = count(rows, Decision.REVIEW);
        int deferred = count(rows, Decision.DEFERRED);
        int stopped = count(rows, Decision.SET_ASIDE);
        filters.add(new JLabel(result.rulers().size() + " rulers · " + result.expanded().size()
                + " pairs expanded · " + review + " need review · " + deferred + " deferred · "
                + stopped + " set aside"), BorderLayout.NORTH);
        var decision = new JComboBox<>(new String[]{"All decisions", "Eligible", "Review", "Deferred", "Set aside"});
        decision.getAccessibleContext().setAccessibleName("Decision");
        filters.add(decision, BorderLayout.WEST);
        results.add(filters, BorderLayout.NORTH);
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, list, new JScrollPane(proof));
        split.setResizeWeight(.65);
        results.add(split, BorderLayout.CENTER);
        decision.addActionListener(event -> {
            int index = decision.getSelectedIndex();
            displayRows(index == 0 ? rows : rows.stream()
                    .filter(row -> row.candidate.decision().ordinal() == index - 1).toList(), result);
        });
        displayRows(rows, result);
        tabs.setEnabledAt(1, true);
        tabs.setSelectedComponent(results);
    }

    private void displayRows(List<CandidateRow> rows, Result result) {
        if (resultView != null) resultView.dispose();
        list.removeAll();
        resultView = SearchableView.builder(rows).type(CandidateRow.class).sectionName("Realm–position pairs")
                .mode(RenderingMode.TABLE).selectionListener(row -> showEvidence(
                        row instanceof CandidateRow entry ? entry.candidate : null, result)).build();
        list.add(resultView);
        list.revalidate();
        list.repaint();
        if (rows.isEmpty()) showEvidence(null, result);
        else resultView.renderContext().select(rows.getFirst());
    }

    private void showEvidence(Candidate candidate, Result result) {
        if (candidate == null) {
            WikidataLinks.setHtml(proof, "");
            return;
        }
        var text = new StringBuilder("<h2>").append(html(project.evidence().label(candidate.pair().realm())))
                .append(" → ").append(html(project.evidence().label(candidate.pair().office())))
                .append("</h2><p>").append(html(candidate.reason())).append("</p><h3>Path from the seed</h3><ol>");
        var path = new java.util.ArrayDeque<Candidate>();
        for (Candidate item = candidate; item != null; item = result.candidates().get(item.reachedFrom())) {
            path.addFirst(item);
        }
        for (Candidate item : path) {
            text.append("<li>").append(entity(item.pair().realm())).append(" → ").append(entity(item.pair().office())).append("</li>");
        }
        text.append("</ol><h3>Evidence</h3><ul>");
        for (var edge : candidate.evidence()) {
            String url = SourceIdentities.wikidataStatementPermalink(edge.provenanceId());
            text.append("<li>").append(link(project.evidence().evidenceLabel(edge), url)).append("</li>");
        }
        WikidataLinks.setHtml(proof, text.append("</ul>").toString());
    }

    private static int count(List<CandidateRow> rows, Decision decision) {
        return (int) rows.stream().filter(row -> row.candidate.decision() == decision).count();
    }

    private String entity(EntityRef item) {
        return link(project.evidence().label(item), item == null ? "" : WikidataLinks.url(item.id()));
    }

    private String entities(List<EntityRef> items) {
        return items.stream().map(this::entity).collect(Collectors.joining(", "));
    }

    private static String relation(String caption, GraphRelation relation) {
        return link(caption, WikidataLinks.url(relation.relationId()));
    }

    private static void row(StringBuilder text, String caption, String value) {
        text.append("<dt><b>").append(html(caption)).append("</b></dt><dd>").append(value).append("</dd>");
    }

    private static String link(String label, String url) {
        return url == null || url.isBlank() ? html(label) : "<a href=\"" + html(url) + "\">" + html(label) + "</a>";
    }

    private static String html(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private final class CandidateRow extends ViewableAdapter {
        @Hidden private final Candidate candidate;
        @DisplayField @Label("Realm") private final String realm;
        @Label("Position") private final String office;
        @Label("Decision") private final String decision;
        @Label("Reason") private final String reason;

        private CandidateRow(Candidate candidate) {
            this.candidate = candidate;
            realm = project.evidence().label(candidate.pair().realm());
            office = project.evidence().label(candidate.pair().office());
            decision = candidate.decision().toString();
            reason = candidate.reason();
        }

        @Override public String getIdentifier() { return candidate.pair().toString(); }
        @Override public String getDisplayName() { return realm; }
    }
}
