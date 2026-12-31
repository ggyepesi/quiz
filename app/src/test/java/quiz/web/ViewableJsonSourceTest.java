package quiz.web;

import org.junit.jupiter.api.Test;
import domain.provenance.InstanceSources;
import domain.provenance.WikidataRelationRouteMatch;
import domain.provenance.WikidataSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ViewableJsonSourceTest {

    @Test void syntheticDisplayFieldIsReadableWhereTheFieldApiOffersIt() {
        var person = new domain.runtime.WikidataDynamicObject(
                "Q71231", "Charles the Bald");

        ViewableView.Field display = ViewableJson.fieldOf(
                person, objectview.field.ViewableContractFieldSet.DISPLAY_KEY);

        assertEquals("Charles the Bald", display.value());
        assertEquals("Charles the Bald", ViewableJson.stringValue(
                person, objectview.field.ViewableContractFieldSet.DISPLAY_KEY));
    }

    @Test void statementTripleIsAnExpandableSourceField() {
        var nomination = new domain.runtime.WikidataDynamicObject(
                "modeled-key", "Nomination");
        nomination.wikidataStatementSources(List.of(
                new domain.provenance.WikidataStatementSource(
                        "Q28$a", "Q28", "P1411", "Q103916", "Best Actor")));
        var subject = new domain.runtime.WikidataDynamicObject("Q28", "Nominee");
        InstanceSources.prepareWikidataEvidence(List.of(nomination, subject), null);

        var root = ViewableJson.of(nomination, statementTicks("@view:display", "statementJson", "guid"));
        ViewableView.Field source = statements(root);

        assertEquals("wikidataStatements", source.name());
        assertEquals("ref", source.kind());
        assertNull(source.size(), "the collection adds no disclosure of its own");
        assertTrue(List.of("Nominee → nominated for → Best Actor", "Nominee → P1411 → Best Actor")
                .contains(source.ref().name()), source.ref()::name);
        assertEquals(List.of("https://www.wikidata.org/wiki/Q28#P1411"),
                source.ref().links().stream()
                        .map(ViewableView.LinkPart::url).toList());
        assertEquals(Boolean.TRUE, source(root).sourceField());
        ViewableView.Field exact = source.ref().inline().fields().stream()
                .filter(field -> "statementJson".equals(field.name()))
                .findFirst().orElseThrow();
        assertEquals("https://www.wikidata.org/w/rest.php/wikibase/v1/statements/Q28%24a",
                exact.url());
        ViewableView.Field guid = source.ref().inline().fields().stream()
                .filter(field -> "guid".equals(field.name()))
                .findFirst().orElseThrow();
        assertEquals("Q28$a", guid.label());
        assertEquals(exact.url(), guid.url());
    }

    @Test void entitySourceDisplayIsAQidLinkWithoutADuplicateBodyRow() {
        var person = new domain.runtime.WikidataDynamicObject(
                "Q42", "Douglas Adams");

        ViewableView.Field source = source(ViewableJson.of(person,
                sourceTicks("caption")));

        assertEquals("linked-text", source.kind());
        assertEquals("Sources", source.heading());
        assertNull(source.size());
        assertEquals("Wikidata: Q42", source.value());
        assertEquals("https://www.wikidata.org/wiki/Q42", source.links().getFirst().url());
        assertNull(source.ref(), "a caption-only member has no disclosure");
    }

    @Test void defaultEntitySourceCaptionIsTheSameQidLink() {
        var person = new domain.runtime.WikidataDynamicObject(
                "Q42", "Douglas Adams");

        ViewableView.Field source = source(ViewableJson.of(person));

        assertEquals("Wikidata: Q42", source.value());
        assertEquals("https://www.wikidata.org/wiki/Q42", source.links().getFirst().url());
    }

    @Test void multipleStatementsShareOneExpandableWebSourceField() {
        var award = new domain.runtime.WikidataDynamicObject(
                "modeled-key", "Le Duc Tho — Nobel Peace Prize");
        award.wikidataStatementSources(List.of(
                new domain.provenance.WikidataStatementSource(
                        "Q66107$a", "Q66107", "P166", "Q35637",
                        "Nobel Peace Prize"),
                new domain.provenance.WikidataStatementSource(
                        "Q233969$b", "Q233969", "P166", "Q35637",
                        "Nobel Peace Prize")));
        var match = new WikidataRelationRouteMatch("Award", "prizes", "award", "Award received",
                new WikidataSource("Q35637", "Nobel Peace Prize"), WikidataRelationRouteMatch.Status.RETAINED,
                List.of("Q66107$a"));
        award.addWikidataRelationRouteMatch(match);

        // The default ticks each statement's DISPLAY: captions, nothing to open.
        ViewableView view = ViewableJson.of(award);
        ViewableView.Field source = statements(view);

        assertEquals("Le Duc Tho — Nobel Peace Prize", view.name());
        assertEquals("wikidataStatements", source.name());
        assertEquals("refs", source.kind());
        assertEquals(2, source.size());
        assertEquals(false, source.open());
        assertEquals(List.of("https://www.wikidata.org/wiki/Q66107#P166", "https://www.wikidata.org/wiki/Q233969#P166"),
                source.refs().stream().map(ref -> ref.links().getFirst().url()).toList());
        assertEquals(0, source.refs().stream()
                .filter(ref -> ref.inline() != null).count());
        var route = source(view).ref().inline().fields().stream()
                .filter(field -> "wikidataRelationRouteMatches".equals(field.name()))
                .findFirst().orElseThrow();
        assertEquals("text", route.kind());
        assertEquals("Award received → Nobel Peace Prize", route.value());
        assertTrue(route.hoverText().contains("P166"));
        assertNull(route.ref(), "hover text keeps the singleton's ordinary text layout");
        assertEquals(List.of(InstanceSources.FIELD), view.fields().stream().map(ViewableView.Field::name).toList());

        // Ticking a field under the statement makes each one expandable.
        ViewableView.Field ticked = statements(ViewableJson.of(award,
                statementTicks("@view:display", "guid")));
        assertEquals(2, ticked.refs().stream()
                .filter(ref -> ref.inline() != null).count());
    }

    @Test void aSchemaBackedCardOnlyShowsRetainedWikidataEvidenceInsideSources() {
        var country = new domain.runtime.WikidataDynamicObject("Q28", "Hungary");
        country.type("Country");
        var claim = new domain.provenance.WikidataStatementSource(
                "Q28$a", "Q28", "P47", "Q40", "Austria");
        country.addWikidataStatementSource(claim);
        country.addWikidataRelationRouteMatch(new WikidataRelationRouteMatch(
                "Country", "landNeighbours", "borders", "Land neighbours",
                new WikidataSource("Q40", "Austria"), WikidataRelationRouteMatch.Status.RETAINED,
                List.of(claim.statement())));
        var backing = InstanceSources.backing(country);
        country.dynamicFieldSchema(backing::fields);

        var view = new ViewableJson(type -> "Country".equals(type) ? country.dynamicFieldSchema() : null)
                .servedCard(country, "Country");

        assertEquals(List.of(InstanceSources.FIELD), view.fields().stream().map(ViewableView.Field::name).toList());
        assertEquals(Boolean.TRUE, source(view).sourceField());
        assertEquals("https://www.wikidata.org/wiki/Q28#P47", statements(view).links().getFirst().url());
        var sources = source(view).ref().inline();
        assertTrue(sources.fields().stream().anyMatch(field -> "wikidataRelationRouteMatches".equals(field.name())));
        assertEquals(List.of(claim), InstanceSources.backing(country).read("wikidataStatements"));
        assertEquals("Land neighbours",
                objectview.field.FieldAccess.getPath(country, "wikidataRelationRouteMatches.route"));
    }

    private static objectview.viewconfig.ViewConfig sourceTicks(String... fields) {
        return ticks(InstanceSources.FIELD, fields);
    }

    private static objectview.viewconfig.ViewConfig statementTicks(String... fields) {
        var source = ticks("wikidataStatements", fields);
        source.addField("caption", objectview.viewconfig.ViewConfig.leaf());
        var root = objectview.viewconfig.ViewConfig.leaf();
        root.addField(InstanceSources.FIELD, source);
        return root;
    }

    private static objectview.viewconfig.ViewConfig ticks(
            String fieldName, String... fields) {
        objectview.viewconfig.ViewConfig statement = objectview.viewconfig.ViewConfig.leaf();
        for (String field : fields) {
            statement.addField(field, objectview.viewconfig.ViewConfig.leaf());
        }
        objectview.viewconfig.ViewConfig root = objectview.viewconfig.ViewConfig.leaf();
        root.addField(fieldName, statement);
        return root;
    }

    private static ViewableView.Field source(ViewableView view) {
        return view.fields().stream().filter(f -> InstanceSources.FIELD.equals(f.name()))
                .findFirst().orElseThrow(() -> new AssertionError(view.fields()));
    }

    private static ViewableView.Field statements(ViewableView view) {
        return source(view).ref().inline().fields().stream()
                .filter(f -> "wikidataStatements".equals(f.name()))
                .findFirst().orElseThrow(() -> new AssertionError(view.fields()));
    }
}
