package domain.provenance;

import dataset.DomainStorage;
import domain.build.GenerationPipeline;
import domain.config.DomainReference;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.api.acquisition.PopulationSource;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.field.FieldKind;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import objectview.field.FieldSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Entity identity and statement evidence use separate ordinary, inspectable fields. */
class WikidataSourceFieldsTest {

    @Test void aSourceEntityPublishesAReadOnlyCollectionWithoutChangingIdentity() {
        var entity = new domain.runtime.WikidataDynamicObject("Q42", "Douglas Adams");

        FieldSet fields = FieldSet.of(entity);
        FieldRef source = fields.field(InstanceSources.FIELD);
        assertEquals(FieldRole.PROVENANCE, source.role());
        assertEquals("Sources", source.label());
        assertEquals(FieldKind.COLLECTION, source.kind());
        assertNull(fields.field("wikidataSource"));
        assertNull(fields.read("wikidataSource"));

        List<?> rows = assertInstanceOf(List.class, fields.read(InstanceSources.FIELD));
        assertThrows(UnsupportedOperationException.class, rows::clear);
        assertThrows(UnsupportedOperationException.class, () -> fields.write(InstanceSources.FIELD, List.of()));
        Source value = assertInstanceOf(Source.class, rows.getFirst());
        assertEquals("Q42", value.id());
        assertEquals("wikidata", value.provenance());
        assertEquals("Q42", entity.getIdentifier());
        assertEquals("Q42", SourceIdentities.wikidata(entity).id());
        assertEquals("https://www.wikidata.org/wiki/Q42", SourceIdentities.wikidataUrl(entity));
    }

    @Test void aStatementRecordPublishesEvidenceUnderWikidataWithoutAcquiringAnEntitySource() {
        WikidataStatementSource statement = new WikidataStatementSource(
                "Q28$a", "Q28", "P1411", "Q103916", "Best Actor");
        var record = new domain.runtime.WikidataDynamicObject(
                "Q28$a", "modeled record");
        record.addWikidataStatementSource(statement);

        FieldSet fields = FieldSet.of(record);
        FieldRef source = fields.field(InstanceSources.FIELD);
        assertNull(fields.field("wikidataStatements"));
        FieldRef statements = InstanceSources.backing(fields).field("wikidataStatements");

        assertEquals(FieldKind.COLLECTION, source.kind());
        var entry = wikidataEntry(record);
        assertEquals("Wikidata", entry.getDisplayName());
        assertEquals(List.of(statement), FieldSet.of(entry).read("wikidataStatements"));
        assertNull(SourceIdentities.wikidata(record));
        assertEquals(FieldKind.COLLECTION, statements.kind());
        assertTrue(statements.annotatedReference());
        assertFalse(statements.structural());
        assertEquals(List.of(statement), fields.read("wikidataStatements"));
        FieldSet statementFields = FieldSet.of(statement);
        objectview.field.LinkedTextSequence caption = assertInstanceOf(
                objectview.field.LinkedTextSequence.class,
                statementFields.read("source"));
        assertEquals(statement.getDisplayName(), caption.text(),
                "the linked caption is the one statement display-name derivation");
        assertTrue(statementFields.field("statementSubject").link());
        assertTrue(statementFields.field("statementProperty").link());
        assertTrue(statementFields.field("statementObject").link());
        assertNull(statementFields.read("statementValue"),
                "a linked entity object has no duplicate literal-value row");
        assertTrue(statementFields.field("guid").link());
        assertEquals("Q28$a|https://www.wikidata.org/w/rest.php/"
                        + "wikibase/v1/statements/Q28%24a",
                statementFields.read("guid"));
        assertTrue(statementFields.field("statementJson").link());
    }

    @Test void aLiteralObjectUsesTheValueRowInsteadOfAnEmptyLinkRow() {
        WikidataStatementSource statement = new WikidataStatementSource(
                "Q28$a", "Q28", "P1476", "A literal title", "");
        FieldSet fields = FieldSet.of(statement);

        assertNull(fields.read("statementObject"));
        assertEquals("A literal title", fields.read("statementValue"));
    }

    @Test void anExpandedStatementSourceCarriesAllFiveDestinationsItNames()
            throws Exception {
        WikidataStatementSource statement = new WikidataStatementSource(
                "Q28$a", "Q28", "P1411", "Q103916", "Best Actor");
        objectview.render.Card[] card = new objectview.render.Card[1];

        javax.swing.SwingUtilities.invokeAndWait(() -> card[0] =
                new objectview.render.Card(statement,
                        objectview.viewconfig.ViewConfig.of(
                                WikidataStatementSource.class), false));

        assertEquals(5, count(card[0], objectview.render.LinkRow.class),
                "subject, property, object, GUID and exact JSON");
    }

    @Test void anAggregatedRecordKeepsEverySourceStatementInTheEvidenceField() {
        var record = new domain.runtime.WikidataDynamicObject(
                "modeled-key", "modeled record");
        record.wikidataStatementSources(List.of(
                new WikidataStatementSource("Q1$a", "Q1", "P166", "Q2", "Prize"),
                new WikidataStatementSource("Q3$b", "Q3", "P166", "Q2", "Prize")));

        FieldSet fields = FieldSet.of(record);
        FieldRef source = InstanceSources.backing(fields).field("wikidataStatements");

        assertEquals(FieldKind.COLLECTION, source.kind());
        assertTrue(source.collection());
        assertEquals(2, assertInstanceOf(
                List.class, fields.read("wikidataStatements")).size());
    }

    @Test void aQidEntityWithRouteEvidenceNeverLosesItsEntitySource() {
        var laocoon = new domain.runtime.WikidataDynamicObject(
                "Q22878", "Laocoön");
        var evidence = new WikidataStatementSource(
                "Q22878$child", "Q22878", "P40", "Q12748409",
                "Antiphantes");
        laocoon.addWikidataStatementSource(evidence);

        FieldSet fields = FieldSet.of(laocoon);

        assertEquals(List.of(new WikidataSource("Q22878")),
                InstanceSources.backing(fields).read("wikidataSource"));
        assertEquals(List.of(evidence), fields.read("wikidataStatements"));
    }

    @Test void wikidataEvidenceSharesTheSourceToggleAndItsStatementCaptionLinksToTheProperty()
            throws Exception {
        var statement = new WikidataStatementSource(
                "Q22878$child", "Q22878", "P40", "Q12748409",
                "Antiphantes");
        var entity = new domain.runtime.WikidataDynamicObject(
                "Q22878", "Laocoön");
        entity.addWikidataStatementSource(statement);
        var match = new WikidataRelationRouteMatch("Character", "children", "direct", "Direct child",
                new WikidataSource("Q12748409", "Antiphantes"),
                WikidataRelationRouteMatch.Status.RETAINED, List.of(statement.statement()));
        entity.addWikidataRelationRouteMatch(match);
        var model = new domain.config.GeneratedProjectModel();
        var character = new domain.config.GeneratedClassModel("Character");
        character.addField("children", domain.datasource.schema.FieldType.ENTITY,
                domain.config.FieldCardinality.COLLECTION)
                .linkPopulationBound(new domain.config.LinkPopulationBound("reviewed", "Reviewed characters"));
        model.rootClass(character);
        InstanceSources.prepareWikidataEvidence(List.of(entity), model);
        var entry = wikidataEntry(entity);
        var projected = (WikidataStatementSource) ((List<?>) FieldSet.of(entry).read("wikidataStatements")).getFirst();
        var route = (WikidataRelationRouteMatch) ((List<?>) FieldSet.of(entry).read("wikidataRelationRouteMatches")).getFirst();
        assertEquals("Direct child → Antiphantes", route.getDisplayName());
        assertTrue(route.hoverText().contains("P40"));
        assertTrue(route.hoverText().contains("Reviewed characters"));
        assertTrue(projected.getDisplayName().startsWith("Laocoön → "));
        assertTrue(projected.getDisplayName().endsWith(" → Antiphantes"));
        var label = statement.evidenceView(id -> java.util.Map.of("Q22878", "Laocoön", "P40", "child").get(id));
        assertEquals("Laocoön → child → Antiphantes", label.getDisplayName());
        var excluded = match.settled(false).evidenceView(id -> null, List.of(statement), "Reviewed characters");
        assertEquals("Direct child → Antiphantes (not kept)", excluded.getDisplayName());
        assertTrue(excluded.hoverText().endsWith("The final field does not contain this entity."));
        var unchecked = new WikidataRelationRouteMatch("Character", "children", "direct", "Direct child",
                match.terminal(), WikidataRelationRouteMatch.Status.MATCHED, match.statements())
                .evidenceView(id -> null, List.of(statement), "Reviewed characters");
        assertEquals("Direct child → Antiphantes (not checked yet)", unchecked.getDisplayName());
        assertEquals("Direct child", objectview.field.FieldAccess.getPath(entity, "wikidataRelationRouteMatches.route"));
        assertNull(FieldSet.of(entity).field("wikidataStatements"));
        assertNull(FieldSet.of(entity).field("wikidataRelationRouteMatches"));

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var context = new objectview.render.RenderContext();
            context.setExpanded(entry, true);
            var shown = new objectview.render.Card(entity, null, context, false);
            var links = new java.util.ArrayList<String>();
            collectLinks(shown, links);
            assertTrue(links.contains("https://www.wikidata.org/wiki/Q22878#P40"));
            assertTrue(hasTooltip(shown, route.hoverText()));
            context.showSourceFields(false);
            var hidden = new objectview.render.Card(entity, null, context, false);
            links.clear();
            collectLinks(hidden, links);
            assertTrue(links.isEmpty());
            assertFalse(hasTooltip(hidden, route.hoverText()));
        });
    }

    @Test void generatedAndReopenedCardsShowTheSameClaimAndRouteEvidence(@TempDir File directory) throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var modelFile = storage.modelFile("Geography");
        var model = new GeneratedProjectModelStore().load(modelFile);
        var range = new WikidataDynamicObject("Q156684", "Alaska Range");
        range.type("MountainRange");
        var country = WikidataDynamicObject.domainReference("Q30", "United States",
                new DomainReference("Countries", "Country"));
        range.put("countries", List.of(country));
        var statement = new WikidataStatementSource("Q156684$country", "Q156684", "P17", "Q30", "");
        range.addWikidataStatementSource(statement);
        range.addWikidataRelationRouteMatch(new WikidataRelationRouteMatch("MountainRange", "countries",
                "country", "Country", new WikidataSource("Q30"), WikidataRelationRouteMatch.Status.RETAINED,
                List.of(statement.statement())));

        var pipeline = new GenerationPipeline();
        try (var runtime = pipeline.buildRuntime(model)) {
            var preview = pipeline.materialize(runtime, List.of(range)).getFirst();
            var previewClaim = evidence(preview, "wikidataStatements", WikidataStatementSource.class);
            var previewRoute = evidence(preview, "wikidataRelationRouteMatches", WikidataRelationRouteMatch.class);
            assertTrue(List.of("Alaska Range → country → United States", "Alaska Range → P17 → United States")
                    .contains(previewClaim.getDisplayName()), previewClaim::getDisplayName);
            assertEquals("Country → United States", previewRoute.getDisplayName());
            assertTrue(previewRoute.hoverText().contains("“All countries”"));

            var snapshot = new File(directory, "geography.snapshot.json");
            new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(range), snapshot, model);
            var saved = DomainCatalog.openProject(snapshot, modelFile, storage).instancesOf("MountainRange").getFirst();
            var savedClaim = evidence(saved, "wikidataStatements", WikidataStatementSource.class);
            var savedRoute = evidence(saved, "wikidataRelationRouteMatches", WikidataRelationRouteMatch.class);
            assertEquals(previewClaim.getDisplayName(), savedClaim.getDisplayName());
            assertEquals(previewRoute.getDisplayName(), savedRoute.getDisplayName());
            assertEquals(previewRoute.hoverText(), savedRoute.hoverText());
        }
    }

    @Test void reopenedPeaksShowBothCountryCitationsAsClickableSources(@TempDir File directory) throws Exception {
        record PeakEvidence(String id, String name, List<String> countries) { }
        var examples = List.of(
                new PeakEvidence("Q912579", "Korab", List.of("Q221", "Q222")),
                new PeakEvidence("Q2114101", "Mawson Peak", List.of("Q408", "Q131198")));
        String wikidata = "https://www.wikidata.org/wiki/";
        var records = new ArrayList<WikidataDynamicObject>();
        for (var example : examples) {
            var peak = new WikidataDynamicObject(example.id(), example.name());
            peak.type("Peak");
            peak.addPopulationSources(example.countries().stream()
                    .map(country -> new PopulationSource("wikidata", country, "P610", wikidata + country + "#P610"))
                    .toList());
            peak.addPopulationSources(List.of(new PopulationSource("wikidata", example.id(),
                    "Instance of (P31)", wikidata + example.id() + "#P31")));
            records.add(peak);
        }

        var storage = DomainStorage.in(new File("../data/wikidata"));
        var modelFile = storage.modelFile("Geography");
        var model = new GeneratedProjectModelStore().load(modelFile);
        var snapshot = new File(directory, "geography.snapshot.json");
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(records, snapshot, model);
        var reopened = DomainCatalog.openProject(snapshot, modelFile, storage);
        for (var example : examples) {
            var card = reopened.instancesOf("Peak").stream()
                    .filter(peak -> peak.getIdentifier().equals(example.id())).findFirst().orElseThrow();
            var fields = FieldSet.of(card);
            Object sources = fields.read(InstanceSources.FIELD);
            assertSame(sources, fields.read(InstanceSources.FIELD));

            javax.swing.SwingUtilities.invokeAndWait(() -> {
                var context = new objectview.render.RenderContext();
                context.setCollectionExpanded(sources, true);
                var rendered = new objectview.render.Card(card, null, context, false);
                var links = new ArrayList<String>();
                collectLinks(rendered, links);
                for (String country : example.countries()) {
                    assertEquals(1, java.util.Collections.frequency(links, wikidata + country + "#P610"),
                            example.name() + " should display one highest-point citation for " + country);
                }
                assertTrue(links.contains(wikidata + example.id()));
                assertTrue(links.contains(wikidata + example.id() + "#P31"));
            });
        }
    }

    private static <T> T evidence(Viewable value, String field, Class<T> type) {
        List<?> rows = assertInstanceOf(List.class, FieldSet.of(wikidataEntry(value)).read(field));
        return assertInstanceOf(type, rows.getFirst());
    }

    private static InstanceSources.Entry wikidataEntry(objectview.Viewable entity) {
        return (InstanceSources.Entry) ((List<?>) FieldSet.of(entity).read(InstanceSources.FIELD)).getFirst();
    }

    private static boolean hasTooltip(java.awt.Component component, String expected) {
        if (component instanceof javax.swing.JComponent swing && expected.equals(swing.getToolTipText())) return true;
        if (!(component instanceof java.awt.Container container)) return false;
        return java.util.Arrays.stream(container.getComponents()).anyMatch(child -> hasTooltip(child, expected));
    }

    @Test void expandingTheSourcesInObjectViewShowsAllOriginLinksOnce() throws Exception {
        var entity = new domain.runtime.WikidataDynamicObject("Q42", "Douglas Adams");
        entity.acceptedRecord(new domain.curation.ValueSource("Wikisource (English)",
                "Record Q42", "", "https://en.wikisource.org/wiki/Example"));
        Object sources = FieldSet.of(entity).read(InstanceSources.FIELD);
        assertSame(sources, FieldSet.of(entity).read(InstanceSources.FIELD));
        objectview.render.RenderContext context = new objectview.render.RenderContext();
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var card = new objectview.render.Card(entity, null, context, false);
            var header = find(card, objectview.render.CollectionHeader.class);
            assertNotNull(header);
            header.dispatchEvent(new java.awt.event.MouseEvent(header,
                    java.awt.event.MouseEvent.MOUSE_CLICKED, 0, 0, 5, 5, 1,
                    false, java.awt.event.MouseEvent.BUTTON1));
            assertTrue(context.isCollectionExpanded(sources, false));
            var urls = new java.util.ArrayList<String>();
            collectLinks(card, urls);
            assertEquals(List.of("https://en.wikisource.org/wiki/Example",
                    "https://www.wikidata.org/wiki/Q42"), urls);
        });
    }

    private static void collectLinks(java.awt.Component component, List<String> urls) {
        if (component instanceof objectview.render.TextRow row) urls.addAll(row.linkedUrls());
        if (component instanceof java.awt.Container container) {
            for (var child : container.getComponents()) collectLinks(child, urls);
        }
    }

    @Test void aWikipediaSourceUsesItsArticleAsALinkedDisplayField() throws Exception {
        WikipediaSource source = new WikipediaSource("Douglas Adams");
        FieldSet fields = FieldSet.of(source);

        assertEquals("article", fields.displayField().name());
        assertEquals(FieldRole.DISPLAY, fields.field("article").role());
        assertTrue(fields.field("article").link());

        ArticleOwner owner = new ArticleOwner(source);
        objectview.viewconfig.ViewConfig article =
                objectview.viewconfig.ViewConfig.of(WikipediaSource.class);
        article.setAllFields(false);
        article.addField("article", objectview.viewconfig.ViewConfig.leaf());
        objectview.viewconfig.ViewConfig ownerView =
                objectview.viewconfig.ViewConfig.of(ArticleOwner.class);
        ownerView.setAllFields(false);
        ownerView.addField("wikipediaSource", article);

        objectview.render.Card[] rendered = new objectview.render.Card[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> rendered[0] =
                new objectview.render.Card(owner, ownerView, false));

        objectview.render.LinkRow link = find(
                rendered[0], objectview.render.LinkRow.class);
        assertNotNull(link);
        assertEquals("https://en.wikipedia.org/wiki/Douglas_Adams", link.url());
    }

    @Test void automaticReferenceDisplayKeepsTheWikipediaArticleLink() throws Exception {
        WikipediaSource source = new WikipediaSource("Douglas Adams");
        ArticleOwner owner = new ArticleOwner(source);
        objectview.viewconfig.ViewConfig display = objectview.viewconfig.ViewConfig.leaf();
        display.addField(objectview.field.ViewableContractFieldSet.DISPLAY_KEY,
                objectview.viewconfig.ViewConfig.leaf());
        objectview.viewconfig.ViewConfig ownerView = objectview.viewconfig.ViewConfig.leaf();
        ownerView.addField("wikipediaSource", display);

        objectview.render.Card[] rendered = new objectview.render.Card[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> rendered[0] =
                new objectview.render.Card(owner, ownerView, false));

        objectview.render.LinkRow link = find(
                rendered[0], objectview.render.LinkRow.class);
        assertNotNull(link, "the ordinary DISPLAY projection must retain its link metadata");
        assertEquals("https://en.wikipedia.org/wiki/Douglas_Adams", link.url());
    }

    /** Retaining article structure gives the source an expandable body. The linked
     * display remains a link; disclosure belongs to the separate triangle. */
    @Test void anExpandableWikipediaSourceKeepsItsLinkedCaption() throws Exception {
        var document = wikipedia.WikipediaArticleClient.sourceDocument(
                "Douglas Adams", "17", "Douglas Adams wrote novels.", List.of());
        var article = new domain.datasource.evidence.WikipediaArticle(document,
                "Douglas Adams wrote novels.", List.of(), List.of());
        WikipediaSource source = new WikipediaSource("Douglas Adams", article);
        ArticleOwner owner = new ArticleOwner(source);

        objectview.viewconfig.ViewConfig retained =
                objectview.viewconfig.ViewConfig.of(
                        domain.datasource.evidence.WikipediaArticle.class);
        retained.setAllFields(false);
        retained.addField("revision", objectview.viewconfig.ViewConfig.leaf());
        objectview.viewconfig.ViewConfig sourceView =
                objectview.viewconfig.ViewConfig.of(WikipediaSource.class);
        sourceView.setAllFields(false);
        sourceView.addField("article", objectview.viewconfig.ViewConfig.leaf());
        sourceView.addField("retainedArticle", retained);
        objectview.viewconfig.ViewConfig ownerView =
                objectview.viewconfig.ViewConfig.of(ArticleOwner.class);
        ownerView.setAllFields(false);
        ownerView.addField("wikipediaSource", sourceView);

        objectview.render.Card[] rendered = new objectview.render.Card[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> rendered[0] =
                new objectview.render.Card(owner, ownerView, false));

        objectview.render.ReferenceRow reference = find(
                rendered[0], objectview.render.ReferenceRow.class);
        assertNotNull(reference, "the retained article remains expandable");
        assertEquals("https://en.wikipedia.org/wiki/Douglas_Adams", reference.url(),
                "the configured linked DISPLAY remains the source caption's destination");
    }

    private static final class ArticleOwner extends objectview.ViewableAdapter {
        @objectview.annotations.DisplayField
        private final String name = "Book";
        // Saved datasource schemas deliberately declare this polymorphic reference as
        // Viewable. Rendering must resolve its DISPLAY metadata from the actual target.
        private final objectview.Viewable wikipediaSource;

        private ArticleOwner(WikipediaSource wikipediaSource) {
            this.wikipediaSource = wikipediaSource;
        }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static <T> T find(java.awt.Component root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                T found = find(child, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static objectview.render.LinkRow findLink(
            java.awt.Component root, String url) {
        if (root instanceof objectview.render.LinkRow link
                && url.equals(link.url())) return link;
        if (root instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                objectview.render.LinkRow found = findLink(child, url);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static int count(java.awt.Component root, Class<?> type) {
        int found = type.isInstance(root) ? 1 : 0;
        if (root instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                found += count(child, type);
            }
        }
        return found;
    }
}
