package domain.datasource.discovery.ui;

import domain.datasource.EntityRef;
import domain.datasource.api.acquisition.PopulationSource;
import domain.datasource.wikidata.CollectionCandidateDiscovery.Candidate;
import domain.datasource.wikidata.CollectionCandidateDiscovery.Item;
import domain.datasource.wikidata.CollectionCreatorsDiscovery.Creator;
import domain.transform.DynamicViewable;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CollectionDiscoveryResultsTest {
    @Test void onlySelectedCollectionCardsSupplyTheNextPreviewAndTheirEvidenceIsVisible() {
        var selected = new Candidate(new Item("Q1", "Gallery"), 280, 35L,
                List.of(new Item("Q5", "Art museum")), List.of("https://gallery.example/"));
        var unselected = new Candidate(new Item("Q2", "Repository"), 300, 10L, List.of(), List.of());
        var card = CollectionDiscoveryResults.collectionCard(selected);
        assertEquals(List.of(selected), CollectionDiscoveryResults.selected(
                List.of(card, new DynamicViewable("Q3", "Other result"), card),
                Map.of("Q1", selected, "Q2", unselected)));
        var fields = FieldSet.of(card);
        assertEquals(280L, fields.read("Works recorded in Wikidata"));
        assertEquals(35L, fields.read("Wikidata statements"));
        assertEquals(List.of("https://www.wikidata.org/wiki/Q5"),
                ((LinkedTextSequence) fields.read("Wikidata types")).urls());
        assertEquals(List.of("https://gallery.example/"),
                ((LinkedTextSequence) fields.read("Official websites")).urls());
    }

    @Test void creatorCardsExposeStatementCountsBesideTheirHoldingsEvidence() {
        var source = new PopulationSource("collection-holdings", "Q1", "Gallery · 3 works",
                "https://www.wikidata.org/wiki/Q1");
        var fields = FieldSet.of(CollectionDiscoveryResults.creatorCard(
                new Creator(EntityRef.wikidata("Q12"), "Painter", 27L, List.of(source))));
        assertEquals(27L, fields.read("Wikidata statements"));
        assertEquals(List.of(source.url()), ((LinkedTextSequence) fields.read("Holdings evidence")).urls());
    }
}
