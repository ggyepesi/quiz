package domain.datasource.discovery;

import domain.config.GeneratedProjectModelStore;
import domain.datasource.discovery.FindGaps.Finding;
import domain.provenance.WikidataRelationRouteMatch;
import domain.provenance.WikidataRelationRouteMatch.Status;
import domain.provenance.WikidataSource;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;
import wikidata.api.FakeWikidataApiClient;
import wikidata.api.WikidataApiClient;
import work.QueryContext;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FindGapsTest {
    @Test void theSavedKekesRouteShowsTheMissingMatraCardAndRetainsTheCarpathiansLink() throws Exception {
        var model = load("geography");
        var peak = card("Peak", "Q747618", "Kékes");
        var carpathians = card("MountainRange", "Q1288", "Carpathians");
        var matra = card("MountainRange", "Q756096", "Mátra");
        peak.put("mountainRanges", List.of(carpathians));
        String statement = "Q747618$94C95A79-C5F4-41EF-9F32-5A08FA55D6B3";
        peak.wikidataRelationRouteMatches(List.of(route(matra, Status.NOT_RETAINED, statement),
                route(carpathians, Status.RETAINED, "Q747618$690AC395-016D-40FE-BA65-1AB5A664DD62")));
        var absent = new FindGaps(new SnapshotDomain(List.of(peak, carpathians)), model, "Peak", List.of(peak), null, null)
                .execute(new QueryContext());

        assertEquals(2, absent.examined());
        assertEquals(1, absent.present());
        var gap = absent.gaps().getFirst();
        assertEquals(Finding.MISSING_CARD, gap.finding());
        assertEquals("Mátra", gap.targetLabel());
        assertEquals("MountainRange", gap.targetClass());
        assertTrue(gap.reason().contains("only links to existing cards"));
        assertEquals(List.of("https://www.wikidata.org/wiki/Q747618#" + statement), gap.evidence().urls());

        var presentButUnlinked = new FindGaps(new SnapshotDomain(List.of(peak, carpathians, matra)), model,
                "Peak", List.of(peak), null, null).execute(new QueryContext());
        assertEquals(Finding.MISSING_LINK, presentButUnlinked.gaps().getFirst().finding());
        assertTrue(presentButUnlinked.gaps().getFirst().reason().contains("mountainRanges has no link"));
        assertEquals(List.of(carpathians), peak.get("mountainRanges"));
    }

    @Test void allTwelveLaboursShowTheirOrderAndDifferentReasonsForTheGaps() throws Exception {
        var model = load("mythology");
        var collective = card("Episode", "Q1233460", "Labours of Heracles");
        var apples = card("Episode", "Q1140197", "Apples of the Hesperides");
        var hind = card("Character", "Q466882", "Ceryneian Hind");
        var heracles = card("Character", "Q122248", "Heracles");
        apples.put("characters", List.of(heracles));
        var domain = new SnapshotDomain(List.of(collective, apples, hind, heracles));
        var api = labours();
        var report = new FindGaps(domain, model, "Episode", List.of(collective),
                new FindGaps.StatementScope("P527", "Episode", ""), null)
                .execute(new QueryContext().with(WikidataApiClient.class, api));

        assertEquals(12, report.examined());
        assertEquals(0, report.present());
        assertEquals(List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12"),
                report.gaps().stream().map(FindGaps.Gap::position).toList());
        assertEquals(7, report.gaps().stream().filter(gap -> gap.finding() == Finding.MISSING_CARD
                && gap.reason().contains("no English article link")).count());
        assertEquals(List.of("3", "6", "7", "8"), report.gaps().stream()
                .filter(gap -> gap.finding() == Finding.NEEDS_REVIEW)
                .map(FindGaps.Gap::position).toList());
        assertTrue(report.gaps().get(2).reason().contains("mythical creature"));
        assertEquals(Finding.MISSING_LINK, report.gaps().get(10).finding());
        assertTrue(report.gaps().get(10).reason().contains("has no field for links to Episode"));
        assertTrue(report.gaps().stream().allMatch(gap -> gap.evidence().urls().getFirst()
                .startsWith("https://www.wikidata.org/wiki/Q1233460#Q1233460$")));
        assertEquals(List.of(heracles), apples.get("characters"));
        assertNull(collective.get("parts"));
    }

    @Test void anUnavailableLinkedDomainIsNotEvidenceThatItsCardIsMissing() throws Exception {
        var owner = card("Place", "Q1", "Place");
        var linkedCard = card("Neighbouring domain:Country", "Q2", "Country");
        owner.put("country", List.of(linkedCard));
        owner.wikidataRelationRouteMatches(List.of(new WikidataRelationRouteMatch("Place", "country", "country", "Country",
                new WikidataSource("Q2", "Country"), Status.RETAINED, List.of("Q1$country"))));
        var domain = new SnapshotDomain(List.of(owner, linkedCard));

        var report = new FindGaps(domain, null, "Place", List.of(owner), null, null).execute(new QueryContext());

        assertEquals(1, report.examined());
        assertEquals(Finding.NEEDS_REVIEW, report.gaps().getFirst().finding());
        assertTrue(report.gaps().getFirst().reason().contains("Could not check the saved cards in Neighbouring domain"));
    }

    private static WikidataRelationRouteMatch route(WikidataDynamicObject target, Status status, String guid) {
        return new WikidataRelationRouteMatch("Peak", "mountainRanges", "mountain-range", "Mountain range",
                new WikidataSource(target.qid(), target.getDisplayName()), status, List.of(guid));
    }

    private static WikidataDynamicObject card(String type, String qid, String label) {
        var card = new WikidataDynamicObject(qid, label);
        card.type(type);
        return card;
    }

    private static domain.config.GeneratedProjectModel load(String project) throws Exception {
        return new GeneratedProjectModelStore().load(Path.of("..", "data", "wikidata", project, project + ".model.json").toFile());
    }

    private static FakeWikidataApiClient labours() {
        // The twelve P527 entries, their series ordinals and P31 values as of the saved run.
        record SourceItem(String qid, String label, String type) { }
        String episode = "Q63143903";
        var entries = List.of(
                new SourceItem("Q123241556", "Heracles and the Nemean Lion", episode),
                new SourceItem("Q123419429", "Heracles and Lernaean Hydra", episode),
                new SourceItem("Q466882", "Ceryneian Hind", "Q2239243"),
                new SourceItem("Q124486153", "Erymanthian boar hunt", episode),
                new SourceItem("Q3088950", "Cleaning the Augean stables", episode),
                new SourceItem("Q236429", "Stymphalian birds", "Q24337101"),
                new SourceItem("Q746198", "Cretan Bull", "Q1427313"),
                new SourceItem("Q1048023", "Mares of Diomedes", "Q28061975"),
                new SourceItem("Q11813175", "Girdle of Hippolyta", episode),
                new SourceItem("Q123443980", "Heracles and the cattle of Geryon", episode),
                new SourceItem("Q1140197", "Apples of the Hesperides", episode),
                new SourceItem("Q2937680", "Capture of Cerberus", episode));
        var api = new FakeWikidataApiClient().entity(episode, "episode in Greek mythology")
                .entity("Q2239243", "mythical creature").entity("Q24337101", "group of mythical creatures")
                .entity("Q1427313", "mythological bull").entity("Q28061975", "group of Greek mythical characters");
        for (int i = entries.size() - 1; i >= 0; i--) {
            var item = entries.get(i);
            api.entity(item.qid(), item.label(), Map.of("P31", List.of(item.type())))
                    .statement("Q1233460", "P527", "Q1233460$00000000-0000-0000-0000-" + "%012d".formatted(i + 1),
                            item.qid(), Map.of("P1545", List.of(Integer.toString(i + 1))));
        }
        return api;
    }
}
