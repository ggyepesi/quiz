package domain.datasource.discovery;

import dataset.DomainStorage;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaFragment;
import domain.datasource.schema.FieldType;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.provenance.WikidataRelationRouteMatch;
import domain.provenance.WikidataSource;
import domain.provenance.WikidataStatementSource;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.DomainCatalog;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class MembershipSourceDiscoveryTest {
    @Test void measuresTheRetainedEvidenceWithoutChangingMembersOrInferringUnknownIdentities() {
        var model = new GeneratedProjectModel();
        var group = model.getOrCreateClass("DeityGroup");
        model.rootClass(group);
        var field = group.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName("EgyptianDeity");
        model.putGroupTemplate(new domain.config.GroupTemplate(group.className() + " groups", group, "", "members", ""));
        model.getOrCreateClass("EgyptianDeity");
        FieldSourceBindings.put(field, new SourceBinding(SourceBindingTarget.fieldValue(
                "DeityGroup", "members", SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe(WikidataDatasourceProvider.ID, WikidataDatasourceProvider.RELATION_ROUTES,
                        Map.of(WikidataDatasourceProvider.ROUTES_PARAMETER,
                                "[{\"id\":\"direct\",\"label\":\"Has part\",\"steps\":["
                                        + "{\"relation\":\"P527\",\"direction\":\"OUTGOING\"}]}]"))));

        var ennead = entity("Q233458", "Ennead", "DeityGroup");
        var ogdoad = entity("Q265177", "Ogdoad", "DeityGroup");
        var unread = entity("Q48803719", "Cavern deities", "DeityGroup");
        var nepth = entity("Q169040", "Nephthys", "EgyptianDeity");
        var mut = entity("Q29409", "Mut", "EgyptianDeity");
        var outside = entity("Q111", "Mars", "Planet");
        outside.addWikidataStatementSource(new WikidataStatementSource(
                "Q111$kind", "Q111", "P31", "Q3504248", "inner planet"));
        var startingMembers = List.of(mut);
        ennead.put("members", startingMembers);
        ennead.addWikidataRelationRouteMatch(new WikidataRelationRouteMatch(
                "DeityGroup", "members", "direct", "Has part", new WikidataSource("Q169040", "Nephthys"),
                WikidataRelationRouteMatch.Status.NOT_RETAINED, List.of("Q233458$nephthys")));
        ennead.addWikidataRelationRouteMatch(new WikidataRelationRouteMatch(
                "DeityGroup", "members", "direct", "Has part", new WikidataSource("Q29409", "Mut"),
                WikidataRelationRouteMatch.Status.RETAINED, List.of("Q233458$mut")));
        // This is evidence of an unrelated field; it must never count for membership.
        ogdoad.addWikidataRelationRouteMatch(new WikidataRelationRouteMatch(
                "DeityGroup", "differentField", "direct", "Has part", new WikidataSource("Q29409", "Mut"),
                WikidataRelationRouteMatch.Status.RETAINED, List.of()));
        ogdoad.infoboxEvidence(null, true, true);
        ogdoad.wikipediaArticleEvidence(null, true);

        var n = new WikipediaArticle.ArticleLink("Nephthys", "Nephthys", 0, 8);
        var m = new WikipediaArticle.ArticleLink("Mars", "Mars", 10, 14);
        var unknown = new WikipediaArticle.ArticleLink("Mut", "Unretained redirect", 16, 19);
        var infobox = InfoboxParameters.fromEnglishWikipediaStructured("", Map.of(),
                Map.of("Members", new WikipediaFragment("Nephthys, Mars, Mut", List.of(n, m, unknown), List.of())),
                "Ennead", "42");
        ennead.infoboxEvidence(infobox, true, true);
        var paragraph = new WikipediaArticle.Block("Paragraph 1", WikipediaArticle.Block.Kind.PARAGRAPH,
                "Nephthys was a member. Some other prose.", List.of(n), 0, 39);
        var item = new WikipediaArticle.ListItem("Item 1", "Nephthys", List.of(n), List.of(), 0, 8);
        var list = new WikipediaArticle.ArticleList("List 1", false, List.of(item), 0, 8);
        var listBlock = new WikipediaArticle.Block("List 1", WikipediaArticle.Block.Kind.LIST, "ul",
                "Nephthys", List.of(n), list, null, 0, 8);
        var header = new WikipediaArticle.TableCell("Head", true, "col", 1, 1, "Member", List.of(), 0, 6);
        var cell = new WikipediaArticle.TableCell("Cell", false, "", 1, 1, "Nephthys", List.of(n), 0, 8);
        var table = new WikipediaArticle.ArticleTable("Table 1", "Name list", List.of(), List.of(
                new WikipediaArticle.TableRow("Head", List.of(header), 0, 6),
                new WikipediaArticle.TableRow("Data", List.of(cell), 0, 8)), 0, 8);
        var tableBlock = new WikipediaArticle.Block("Table 1", WikipediaArticle.Block.Kind.TABLE, "table",
                "Nephthys", List.of(n), null, table, 0, 8);
        var article = new WikipediaArticle(infobox.document(), paragraph.value(), List.of(),
                List.of(new WikipediaArticle.Section("Members", 2,
                        List.of(paragraph, listBlock, tableBlock), List.of(), 0, 39)));
        ennead.wikipediaArticleEvidence(article, true);

        var domain = new SnapshotDomain(List.of(ennead, ogdoad, unread, nepth, mut, outside));
        var scope = MembershipSourceDiscovery.scopes(model).getFirst();
        assertEquals("DeityGroup.members", scope.toString());
        var report = MembershipSourceDiscovery.inspect(domain, model, scope);
        assertEquals(List.of(MembershipSourceDiscovery.Retention.RETAINED,
                        MembershipSourceDiscovery.Retention.EMPTY, MembershipSourceDiscovery.Retention.UNREAD),
                report.owners().stream().map(MembershipSourceDiscovery.Owner::article).toList());
        assertEquals(List.of(MembershipSourceDiscovery.Retention.RETAINED,
                        MembershipSourceDiscovery.Retention.EMPTY, MembershipSourceDiscovery.Retention.UNREAD),
                report.owners().stream().map(MembershipSourceDiscovery.Owner::infobox).toList());
        assertEquals(1, report.routes().getFirst().reachedOwners());
        assertEquals(2, report.routes().getFirst().owners().get(ennead).size());
        assertEquals(List.of(), report.routes().getFirst().owners().get(ogdoad));
        var row = report.infobox().getFirst();
        assertEquals("Members", row.location());
        assertEquals("https://en.wikipedia.org/wiki/Special:PermanentLink/42", row.sourceUrl());
        assertSame(nepth, row.links().matches().getFirst().candidate());
        assertEquals(Set.of("Q3504248"), row.outsidePopulation().get("Mars").instanceOf());
        assertTrue(row.links().unresolvedLinks().stream().anyMatch(link ->
                link.targetTitle().equals("Unretained redirect") && !row.outsidePopulation().containsKey(link.targetTitle())));
        assertEquals(Set.of(MembershipSourceDiscovery.Location.SECTION, MembershipSourceDiscovery.Location.SENTENCE,
                        MembershipSourceDiscovery.Location.LIST, MembershipSourceDiscovery.Location.TABLE_COLUMN),
                report.structures().stream().map(MembershipSourceDiscovery.Occurrence::kind)
                        .collect(java.util.stream.Collectors.toSet()));
        var sentence = report.structures().stream().filter(value -> value.sentenceList() != null)
                .findFirst().orElseThrow();
        assertEquals(MembershipSourceDiscovery.Location.SENTENCE, sentence.kind());
        assertEquals(group.declarationId(), sentence.sentenceList().site().owner().declaration());
        assertEquals(ennead.getIdentifier(), sentence.sentenceList().site().owner().id());
        assertEquals("members", sentence.sentenceList().site().field());
        assertEquals(article.document().documentId(), sentence.sentenceList().documentId());
        assertEquals(1, report.structures().stream().filter(value -> value.sentenceList() != null).count());
        var overlap = report.comparisons().getFirst();
        assertEquals(List.of(nepth), overlap.inBoth());
        assertEquals(List.of("Q29409"), overlap.routeOnly().stream().map(WikidataSource::qid).toList());
        assertEquals(startingMembers, ennead.get("members"));
        assertSame(article, ennead.wikipediaArticle());
    }

    @Test void savedEgyptianGodsCanBeInspectedWithoutWritingItsFiles() throws Exception {
        var directory = Path.of("../data/wikidata/egyptiangods");
        var snapshot = directory.resolve("egyptiangods.snapshot.json");
        var modelFile = directory.resolve("egyptiangods.model.json");
        var curation = directory.resolve("egyptiangods.curation.json");
        assumeTrue(Files.isRegularFile(snapshot) && Files.isRegularFile(curation), "only local runs have the saved Egyptian Gods snapshot");
        var savedFiles = List.of(snapshot, modelFile, curation);
        var before = savedFiles.stream().map(path -> {
            try { return Files.readAllBytes(path); }
            catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
        }).toList();
        var model = new GeneratedProjectModelStore().load(modelFile.toFile());
        var domain = DomainCatalog.open(snapshot.toFile(), modelFile.toFile(),
                DomainStorage.in(directory.getParent().toFile()));
        var scope = MembershipSourceDiscovery.scopes(model).stream()
                .filter(value -> value.toString().equals("EgyptianDeityGroup.members")).findFirst().orElseThrow();
        var result = MembershipSourceDiscovery.inspect(domain, model, scope);
        assertTrue(result.owners().stream().anyMatch(value -> value.instance().getIdentifier().equals("Q233458")));
        assertTrue(result.owners().stream().anyMatch(value -> value.instance().getIdentifier().equals("Q265177")));
        for (int i = 0; i < savedFiles.size(); i++) assertArrayEquals(before.get(i), Files.readAllBytes(savedFiles.get(i)));
        System.out.println("Saved Egyptian Gods: " + result.owners().size() + " groups; "
                + result.routes().size() + " routes; " + result.infobox().size() + " retained infobox rows; "
                + result.structures().size() + " compatible/ambiguous/known-outside article structures; "
                + result.comparisons().size() + " route/row comparisons; "
                + result.owners().stream().filter(owner -> owner.article() == MembershipSourceDiscovery.Retention.UNREAD)
                        .count() + " without a checked structured article.");
    }

    private static WikidataDynamicObject entity(String qid, String name, String type) {
        var value = new WikidataDynamicObject(qid, name);
        value.type(type);
        value.enwikiTitle(name);
        return value;
    }
}
