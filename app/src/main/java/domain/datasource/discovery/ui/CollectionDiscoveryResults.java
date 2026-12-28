package domain.datasource.discovery.ui;

import domain.datasource.wikidata.CollectionCandidateDiscovery.Candidate;
import domain.datasource.wikidata.CollectionCreatorsDiscovery.Creator;
import domain.transform.DynamicViewable;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.view.SearchableView;
import wikidata.query.core.Datasource;
import wikidata.ui.WikidataLinks;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Source candidates and the temporary selection passed to the next Discovery action. */
final class CollectionDiscoveryResults extends JPanel implements AutoCloseable {
    private static final String COLLECTION = "Collection source candidate";
    static final String CREATOR = "Collection creator candidate";

    static {
        RecordTypes.declare(COLLECTION, RecordTypes.display("Collection"), RecordTypes.value("Wikidata"),
                RecordTypes.number("Works recorded in Wikidata"), RecordTypes.number("Wikidata statements"),
                RecordTypes.value("Wikidata types"), RecordTypes.value("Official websites"));
        RecordTypes.declare(CREATOR, RecordTypes.display("Creator"), RecordTypes.value("Wikidata"),
                RecordTypes.number("Wikidata statements"), RecordTypes.value("Holdings evidence"));
    }

    private final Map<String, Candidate> candidates = new LinkedHashMap<>();
    private final List<DynamicViewable> cards;
    private final SearchableView view;
    private final JLabel selection = new JLabel("Select collections for the next preview.");
    private final JButton painters = new JButton("Preview creators in selected collections…");
    private final JButton groups = new JButton("Read member lists for selected institutions…");
    private boolean ready;

    CollectionDiscoveryResults(List<Candidate> found, String query, Consumer<List<Candidate>> previewPainters,
                               Consumer<List<Candidate>> previewGroups) {
        super(new BorderLayout(4, 4));
        cards = found.stream().map(candidate -> {
            candidates.put(candidate.collection().qid(), candidate);
            return collectionCard(candidate);
        }).toList();
        view = SearchableView.builder(cards).sample(DynamicViewable.recordSample(
                        "collection-candidate-sample", COLLECTION, cards)).columns(1)
                .emptyMessage("Wikidata returned no named collections for these work types.")
                .selectionSetListener(this::updateSelection).build();
        var actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var openQuery = new JButton("Open holdings query");
        openQuery.addActionListener(event -> objectview.utils.BrowserLauncher.open(Datasource.WIKIDATA.browseUrl(query)));
        actions.add(openQuery);
        actions.add(painters);
        actions.add(groups);
        var top = new JPanel(new BorderLayout(4, 4));
        top.add(actions, BorderLayout.NORTH);
        top.add(selection, BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);
        add(view, BorderLayout.CENTER);
        painters.addActionListener(event -> previewPainters.accept(selected(view.renderContext().selectedObjects(), candidates)));
        groups.addActionListener(event -> previewGroups.accept(selected(view.renderContext().selectedObjects(), candidates)));
        updateSelection(List.of());
    }

    List<DynamicViewable> cards() { return cards; }

    void ready(boolean available) {
        ready = available;
        updateSelection(view.renderContext().selectedObjects());
    }

    private void updateSelection(List<Object> values) {
        int count = selected(values, candidates).size();
        selection.setText(count == 0 ? cards.size() + " candidates · Select collections for the next preview."
                : count + " of " + cards.size() + " collections selected");
        painters.setEnabled(ready && count > 0);
        groups.setEnabled(ready && count > 0);
    }

    static List<Candidate> selected(List<?> values, Map<String, Candidate> candidates) {
        return values.stream().filter(Viewable.class::isInstance).map(Viewable.class::cast)
                .map(card -> candidates.get(card.getIdentifier())).filter(java.util.Objects::nonNull).distinct().toList();
    }

    @Override public void close() { view.dispose(); }

    static DynamicViewable collectionCard(Candidate value) {
        var institution = value.collection();
        var card = new DynamicViewable(institution.qid(), institution.label());
        card.type(COLLECTION);
        card.put("Wikidata", itemLink(institution.qid()));
        card.put("Works recorded in Wikidata", value.works());
        card.put("Wikidata statements", value.statements());
        var types = value.types().stream().map(type ->
                LinkedTextSequence.link(type.label(), WikidataLinks.url(type.qid()))).toList();
        var sites = value.websites().stream().map(url ->
                LinkedTextSequence.link(java.net.URI.create(url).getHost(), url)).toList();
        if (!types.isEmpty()) card.put("Wikidata types", links(types));
        if (!sites.isEmpty()) card.put("Official websites", links(sites));
        return card;
    }

    static DynamicViewable creatorCard(Creator value) {
        var card = new DynamicViewable(value.identity().id(), value.label());
        card.type(CREATOR);
        card.put("Wikidata", itemLink(value.identity().id()));
        card.put("Wikidata statements", value.statements());
        card.put("Holdings evidence", links(value.holdings().stream()
                .map(source -> LinkedTextSequence.link(source.label(), source.url())).toList()));
        return card;
    }

    private static LinkedTextSequence itemLink(String qid) {
        return LinkedTextSequence.of(LinkedTextSequence.link(qid, WikidataLinks.url(qid)));
    }

    private static LinkedTextSequence links(List<LinkedTextSequence.Part> links) {
        var parts = new ArrayList<LinkedTextSequence.Part>();
        for (var link : links) {
            if (!parts.isEmpty()) parts.add(LinkedTextSequence.text(" · "));
            parts.add(link);
        }
        return LinkedTextSequence.of(parts.toArray(LinkedTextSequence.Part[]::new));
    }
}
