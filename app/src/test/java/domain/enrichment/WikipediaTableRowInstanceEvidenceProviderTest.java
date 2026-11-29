package domain.enrichment;

import domain.enrichment.EnrichmentProposal;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import objectview.field.FieldKind;
import objectview.field.FieldRef;
import org.junit.jupiter.api.Test;
import domain.runtime.WikidataDynamicObject;
import work.QueryContext;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A configured table row reuses one compatible loaded member and creates a typed row
 * instance only when the source does not identify such a member. */
class WikipediaTableRowInstanceEvidenceProviderTest {

    @Test void aResolvedCompatibleMemberIsReusedAndAnUnresolvedRowGetsItsOwnInstance()
            throws Exception {
        WikidataDynamicObject ra = new WikidataDynamicObject("Q2831", "Ra");
        ra.type("EgyptianDeity");
        ra.enwikiTitle("Ra");
        var spec = new WikipediaDatasourceProvider.ArticleTableRowInstanceSpec(
                "Description > List of names", "Assessors", "Name of the deity",
                "AssessorOfMaat", "rowDetails", "groups", "deities");
        var provider = new WikipediaTableRowInstanceEvidenceProvider(
                spec, List.of(ra), "EgyptianDeity", domain(), uri -> """
                        {"query":{"pages":[{"title":"Unknown deity","missing":true}]}}
                        """);

        EnrichmentProposal result = provider.discover(request(article()))
                .execute(new QueryContext());

        assertEquals(1, result.instances().size());
        assertEquals(2, result.fields().size(),
                "each source row enters the owner field exactly once");
        EnrichmentProposal.InstanceCandidate first = result.instances().stream()
                .filter(candidate -> candidate.displayName().equals("Unknown deity"))
                .findFirst().orElseThrow();
        assertEquals("AssessorOfMaat", first.type());
        assertTrue(first.bulkSafe(), "the exact configured rows can be staged together");
        assertEquals(List.of("Name of the deity: Unknown deity", "Task: judgement"),
                first.fields().get(0).value());
        assertEquals(new EnrichmentProposal.TypedReference("DeityGroup", "Q9133532"),
                first.fields().get(1).references().getFirst());
        assertEquals(2, first.fields().size(),
                "an unresolved display-cell link creates no deity reference");
        assertTrue(result.fields().stream().anyMatch(field -> field.proposedValue() == ra),
                "the loaded compatible deity is the member, not a duplicate row object");
        assertTrue(result.instances().stream().map(EnrichmentProposal.InstanceCandidate::id)
                .allMatch(id -> id.startsWith("wikipedia-table-row:")));
    }

    /** The row's authored links travel on its evidence fragment, so a review can show
     *  the unresolved "Unknown deity" link the page shows instead of plain text. */
    @Test void aRowsAuthoredLinksStayOnItsEvidence() throws Exception {
        var spec = new WikipediaDatasourceProvider.ArticleTableRowInstanceSpec(
                "Description > List of names", "Assessors", "Name of the deity",
                "AssessorOfMaat", "rowDetails", "groups", "");
        var provider = new WikipediaTableRowInstanceEvidenceProvider(
                spec, List.of(), "", domain(), uri -> "{\"query\":{\"pages\":[]}}");

        EnrichmentProposal result = provider.discover(request(article()))
                .execute(new QueryContext());

        EnrichmentProposal.FieldCandidate unknown = result.fields().stream()
                .filter(field -> ((objectview.Viewable) field.proposedValue())
                        .getDisplayName().equals("Unknown deity"))
                .findFirst().orElseThrow();
        var links = unknown.evidence().getFirst().evidence().getFirst().links();
        assertEquals(List.of(new domain.datasource.evidence.EvidenceFragment.Link(
                        "Unknown deity", "https://en.wikipedia.org/wiki/Unknown_deity",
                        true)),
                links);
    }

    @Test void aLinkedDeityAlreadyInTheGroupIsNotProposedAgain()
            throws Exception {
        WikidataDynamicObject ra = new WikidataDynamicObject("Q2831", "Ra");
        ra.type("EgyptianDeity");
        ra.enwikiTitle("Ra");
        var spec = new WikipediaDatasourceProvider.ArticleTableRowInstanceSpec(
                "Description > List of names", "Assessors", "Name of the deity",
                "AssessorOfMaat", "rowDetails", "groups", "deities");
        var provider = new WikipediaTableRowInstanceEvidenceProvider(
                spec, List.of(ra), "EgyptianDeity", domain(), uri -> """
                        {"query":{"pages":[{"title":"Unknown deity","missing":true}]}}
                        """);

        EnrichmentProposal result = provider.discover(request(article(), List.of(ra)))
                .execute(new QueryContext());

        assertEquals(1, result.instances().size(),
                "the unresolved row still needs its configured row instance");
        assertEquals(1, result.fields().size());
        assertTrue(result.fields().stream().noneMatch(field -> field.proposedValue() == ra));
    }

    @Test void anIncompatibleStaleRowDoesNotSuppressTheTypedProposal()
            throws Exception {
        var spec = new WikipediaDatasourceProvider.ArticleTableRowInstanceSpec(
                "Description > List of names", "Assessors", "Name of the deity",
                "AssessorOfMaat", "rowDetails", "groups", "");
        var provider = new WikipediaTableRowInstanceEvidenceProvider(
                spec, List.of(), "", domain(),
                uri -> "{\"query\":{\"pages\":[]}}");
        EnrichmentProposal first = provider.discover(request(article()))
                .execute(new QueryContext());
        String rowId = first.instances().getFirst().id();
        domain.transform.DynamicViewable stale =
                new domain.transform.DynamicViewable(rowId, rowId);

        EnrichmentProposal repeated = provider.discover(request(article(), List.of(stale)))
                .execute(new QueryContext());

        assertTrue(repeated.instances().stream().anyMatch(row -> row.id().equals(rowId)),
                "a generic same-ID snapshot remnant is not an AssessorOfMaat member");
    }

    @Test void aLinkedInstanceIncompatibleWithTheOwnerFieldKeepsTheRowWrapper()
            throws Exception {
        WikidataDynamicObject ra = new WikidataDynamicObject("Q2831", "Ra");
        ra.type("EgyptianDeity");
        ra.enwikiTitle("Ra");
        var spec = new WikipediaDatasourceProvider.ArticleTableRowInstanceSpec(
                "Description > List of names", "Assessors", "Name of the deity",
                "AssessorOfMaat", "rowDetails", "groups", "deities");
        var provider = new WikipediaTableRowInstanceEvidenceProvider(
                spec, List.of(ra), "EgyptianDeity", unrelatedTypesDomain(),
                uri -> "{\"query\":{\"pages\":[]}}");

        EnrichmentProposal result = provider.discover(request(linkedArticle("Ra")))
                .execute(new QueryContext());

        assertEquals(1, result.instances().size());
        assertTrue(((objectview.Viewable) result.fields().getFirst().proposedValue())
                .getIdentifier().startsWith("wikipedia-table-row:"));
    }

    @Test void aRetainedArticleTitleResolvesLikeAStoredSitelink() throws Exception {
        WikidataDynamicObject ra = new WikidataDynamicObject("Q2831", "Ra");
        ra.type("EgyptianDeity");
        ra.wikipediaArticleEvidence(retainedArticle("Ra"), true);
        var spec = new WikipediaDatasourceProvider.ArticleTableRowInstanceSpec(
                "Description > List of names", "Assessors", "Name of the deity",
                "AssessorOfMaat", "rowDetails", "groups", "deities");
        var provider = new WikipediaTableRowInstanceEvidenceProvider(
                spec, List.of(ra), "EgyptianDeity", domain(),
                uri -> "{\"query\":{\"pages\":[{\"title\":\"Ra\",\"missing\":true}]}}");

        EnrichmentProposal result = provider.discover(request(linkedArticle("Ra")))
                .execute(new QueryContext());

        assertEquals(0, result.instances().size());
        assertEquals(ra, result.fields().getFirst().proposedValue());
    }

    /** An edit to another cell of an accepted row once proposed a second instance beside
     *  it, because the identity hashed the whole row. The display cell and its occurrence
     *  are the identity; two rows sharing a display label still stay apart. */
    @Test void editingAnotherCellKeepsTheRowIdentityAndEqualLabelsStayApart()
            throws Exception {
        var spec = new WikipediaDatasourceProvider.ArticleTableRowInstanceSpec(
                "Description > List of names", "Assessors", "Name of the deity",
                "AssessorOfMaat", "rowDetails", "groups", "");
        var provider = new WikipediaTableRowInstanceEvidenceProvider(
                spec, List.of(), "", domain(),
                uri -> "{\"query\":{\"pages\":[]}}");

        List<String> before = ids(provider.discover(request(article(
                "truth", "judgement", "Unknown deity"))).execute(new QueryContext()));
        List<String> afterEdit = ids(provider.discover(request(article(
                "truthfulness", "judgement", "Unknown deity"))).execute(new QueryContext()));
        List<String> sharedLabel = ids(provider.discover(request(article(
                "truth", "judgement", "Ra"))).execute(new QueryContext()));

        assertEquals(before, afterEdit, "a Task edit is the same row");
        assertEquals(2, sharedLabel.stream().distinct().count(),
                "two rows labelled Ra are two instances");
        assertEquals(before.getFirst(), sharedLabel.getFirst(),
                "the first Ra keeps its identity when a second Ra row appears");
    }

    @Test void pairedColumnsKeepTheRightContextAndOnlyWholeEntryLinksCanIdentifyADeity()
            throws Exception {
        var parsed = wikipedia.WikipediaArticleClient.parseArticleText("""
                <h2>Description</h2><h3>Early caverns</h3><table>
                  <tr><th>Cavern</th><th>Deities</th><th></th><th>Cavern</th><th>Deities</th></tr>
                  <tr><td>3</td><td>a) <a href='/wiki/Nehebkau'>Nehebkau</a><br>
                            b) gods led by <a href='/wiki/Osiris'>Osiris</a></td>
                      <td></td><td>11</td><td><a href='/wiki/Ammit'>Ammit</a></td></tr>
                  <tr><td>7</td><td>/</td><td></td><td>8</td><td></td></tr>
                </table>
                """);
        var article = new WikipediaArticle(wikipedia.WikipediaArticleClient.sourceDocument(
                "Cavern deities", "7", parsed.text(), List.of(), parsed.links()),
                parsed.text(), List.of(), parsed.structuredSections());
        var scope = new WikipediaDatasourceProvider.ArticleTableRowInstanceSpec(
                "Description > Early caverns", "", "Deities", "CavernDeityEntry",
                "rowDetails", "groups", "deities", "Q48803719", "Cavern");
        var loaded = new java.util.ArrayList<WikidataDynamicObject>();
        for (var label : List.of("Nehebkau", "Osiris", "Ammit")) {
            var item = new WikidataDynamicObject("Q" + (100 + loaded.size()), label);
            item.type("EgyptianDeity");
            item.enwikiTitle(label);
            loaded.add(item);
        }
        var reader = new WikipediaTableRowInstanceEvidenceProvider(
                scope, loaded, "EgyptianDeity", domain(),
                uri -> { throw new AssertionError("No unresolved identity should be looked up: " + uri); });
        assertTrue(!reader.supports(request(article)), "the recipe must not fetch a different owner");
        var schema = FieldRef.described("members", FieldKind.COLLECTION, FieldKind.REFERENCE,
                "List<DeityGroupMember>", true, true, "DeityGroupMember",
                false, false, false, false, "", false);
        var request = new EnrichmentRequest(
                new EnrichmentProposal.Subject("DeityGroup", "Q48803719", "Q48803719", "Cavern deities"),
                "members", true, List.of(), schema, List.of(), List.of(), null, article, null);
        var result = reader.discover(request).execute(new QueryContext());
        assertEquals(List.of("Nehebkau", "gods led by Osiris", "Ammit"),
                result.instances().stream().map(EnrichmentProposal.InstanceCandidate::displayName).toList());
        assertEquals(List.of(true, false, true),
                result.instances().stream().map(EnrichmentProposal.InstanceCandidate::bulkSafe).toList());
        var clear = result.instances().getFirst();
        var unclear = result.instances().get(1);
        var right = result.instances().getLast();
        assertEquals(List.of("Deities: Nehebkau", "Cavern: 3"), clear.fields().getFirst().value());
        assertEquals(List.of("Deities: Ammit", "Cavern: 11"), right.fields().getFirst().value());
        assertEquals("https://en.wikipedia.org/wiki/Special:PermanentLink/7", clear.source().recordUrl());
        assertEquals("Q100", clear.fields().getLast().references().getFirst().id());
        assertEquals("Q102", right.fields().getLast().references().getFirst().id());
        assertEquals(2, unclear.fields().size(), "no deity reference for a linked word in a description");
        assertTrue(unclear.evidence().getFirst().evidence().getFirst().links().stream()
                .anyMatch(link -> link.text().equals("Osiris") && !link.identifying()),
                "the original link remains visible but is not an identity");
    }

    @Test void eachRightHandEntryKeepsItsDeedRatherThanTheLeftHandDeed() {
        var parsed = wikipedia.WikipediaArticleClient.parseArticleText("""
                <h2>Context</h2><table>
                  <tr><th>Deities</th><th>Deeds</th><th></th><th>Deities</th><th>Deeds</th></tr>
                  <tr><td>One group</td><td>Gives light</td><td></td>
                      <td>Those who follow <a href='/wiki/Ra'>Ra</a></td>
                      <td><a href='/wiki/Food'>Provides food</a></td></tr>
                </table>
                """);
        var article = new WikipediaArticle(wikipedia.WikipediaArticleClient.sourceDocument(
                "A cave", "7", parsed.text(), List.of(), parsed.links()),
                parsed.text(), List.of(), parsed.structuredSections());
        var spec = new WikipediaDatasourceProvider.ArticleTableRowInstanceSpec("Context", "",
                "Deities", "Entry", "details", "groups", "deities", "", "Deeds");
        var rows = domain.datasource.wikipedia.WikipediaTableRows.select(article, spec).rows();
        assertEquals(List.of("One group", "Those who follow Ra"), rows.stream()
                .map(domain.datasource.wikipedia.WikipediaTableRows.SelectedRow::displayText).toList());
        assertEquals("Gives light", rows.getFirst().cells().getLast().text());
        assertEquals("Provides food", rows.getLast().cells().getLast().text());
        assertTrue(rows.getLast().displayLinks().isEmpty(),
                "neither a deity mentioned inside the name nor a deed link identifies a member");
    }

    private static List<String> ids(EnrichmentProposal result) {
        return result.instances().stream()
                .map(EnrichmentProposal.InstanceCandidate::id).toList();
    }

    private static WikipediaArticle article(
            String firstTask, String secondTask, String secondName) {
        var parsed = wikipedia.WikipediaArticleClient.parseArticleText("""
                <h2>Description</h2><h3>List of names</h3>
                <table><caption>Assessors</caption>
                  <tr><th>Name of the deity</th><th>Task</th></tr>
                  <tr><td>Ra</td><td>%s</td></tr>
                  <tr><td>%s</td><td>%s</td></tr>
                </table>
                """.formatted(firstTask, secondName, secondTask));
        return new WikipediaArticle(
                wikipedia.WikipediaArticleClient.sourceDocument(
                        "Assessors of Maat", "1", parsed.text(), List.of(), parsed.links()),
                parsed.text(), List.of(), parsed.structuredSections());
    }

    private static EnrichmentRequest request(WikipediaArticle article) {
        return request(article, List.of());
    }

    private static EnrichmentRequest request(
            WikipediaArticle article, List<? extends objectview.Viewable> current) {
        FieldRef schema = FieldRef.described("members", FieldKind.COLLECTION,
                FieldKind.REFERENCE, "List<DeityGroupMember>", true, true,
                "DeityGroupMember", false, false, false, false, "", false);
        return new EnrichmentRequest(
                new EnrichmentProposal.Subject("DeityGroup", "Q9133532", "Q9133532",
                        "Assessors of Maat"),
                "members", true, List.of(), schema, current, List.of(), null, article,
                null);
    }

    private static WikipediaArticle article() {
        var parsed = wikipedia.WikipediaArticleClient.parseArticleText("""
                <h2>Description</h2><h3>List of names</h3>
                <table><caption>Assessors</caption>
                  <tr><th>Name of the deity</th><th>Task</th></tr>
                  <tr><td><a href='/wiki/Ra'>Ra</a></td><td>truth</td></tr>
                  <tr><td><a href='/wiki/Unknown_deity'>Unknown deity</a></td>
                      <td>judgement</td></tr>
                </table>
                """);
        return new WikipediaArticle(
                wikipedia.WikipediaArticleClient.sourceDocument(
                        "Assessors of Maat", "1", parsed.text(), List.of(), parsed.links()),
                parsed.text(), List.of(), parsed.structuredSections());
    }

    private static WikipediaArticle linkedArticle(String name) {
        var parsed = wikipedia.WikipediaArticleClient.parseArticleText("""
                <h2>Description</h2><h3>List of names</h3>
                <table><caption>Assessors</caption>
                  <tr><th>Name of the deity</th></tr>
                  <tr><td><a href='/wiki/%s'>%s</a></td></tr>
                </table>
                """.formatted(name, name));
        return new WikipediaArticle(
                wikipedia.WikipediaArticleClient.sourceDocument(
                        "Assessors of Maat", "1", parsed.text(), List.of(), parsed.links()),
                parsed.text(), List.of(), parsed.structuredSections());
    }

    private static WikipediaArticle retainedArticle(String title) {
        var parsed = wikipedia.WikipediaArticleClient.parseArticleText("<p>" + title + "</p>");
        return new WikipediaArticle(
                wikipedia.WikipediaArticleClient.sourceDocument(
                        title, "1", parsed.text(), List.of(), parsed.links()),
                parsed.text(), List.of(), parsed.structuredSections());
    }

    private static domain.DomainModel domain() {
        return new domain.DomainModel() {
            @Override public List<String> types() {
                return List.of("DeityGroupMember", "EgyptianDeity", "AssessorOfMaat");
            }
            @Override public String baseType(String type) {
                return "EgyptianDeity".equals(type) || "AssessorOfMaat".equals(type)
                        ? "DeityGroupMember" : null;
            }
            @Override public objectview.field.FieldSchema fieldSchema(String type) {
                return null;
            }
            @Override public java.util.Collection<? extends objectview.Viewable> instances() {
                return List.of();
            }
            @Override public Class<? extends objectview.Viewable> universe() {
                return WikidataDynamicObject.class;
            }
        };
    }

    private static domain.DomainModel unrelatedTypesDomain() {
        return new domain.DomainModel() {
            @Override public List<String> types() {
                return List.of("DeityGroupMember", "EgyptianDeity", "AssessorOfMaat");
            }
            @Override public objectview.field.FieldSchema fieldSchema(String type) {
                return null;
            }
            @Override public java.util.Collection<? extends objectview.Viewable> instances() {
                return List.of();
            }
            @Override public Class<? extends objectview.Viewable> universe() {
                return WikidataDynamicObject.class;
            }
        };
    }
}
