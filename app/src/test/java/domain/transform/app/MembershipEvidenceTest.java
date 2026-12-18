package domain.transform.app;

import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaFragment;
import domain.datasource.schema.FieldType;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.provenance.WikidataRelationRouteMatch;
import domain.provenance.WikidataSource;
import domain.provenance.WikidataStatementSource;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MembershipEvidenceTest {
    private final GeneratedFieldModel field = new GeneratedClassModel("Group")
            .addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);

    @Test void wikipediaIsLinkedOnceAndOnlyWhenItsRetainedRowSupportsTheWholeMembership() {
        var owner = entity("Q1", "Example group");
        var member = entity("Q2", "Loaded name");
        var other = entity("Q3", "Other");
        bind(WikipediaDatasourceProvider.ID, WikipediaDatasourceProvider.INFOBOX_ROW_LINKS,
                SourceBindingSlot.CANDIDATE_EVIDENCE, Map.of("property", "Rendered.Members",
                        WikipediaDatasourceProvider.APPLY_INFOBOX_LINKS_DURING_BUILD, "true",
                        WikipediaDatasourceProvider.AUTHORITATIVE_INFOBOX_OWNER_QID, owner.qid()));
        owner.infoboxEvidence(InfoboxParameters.fromEnglishWikipediaStructured("", Map.of(),
                Map.of("Members", new WikipediaFragment("Source name",
                        List.of(new WikipediaArticle.ArticleLink("Source name", "Loaded name", 0, 11)),
                        List.of())), "Example group", "12345"), true, true);

        var evidence = MembershipEvidence.of(owner, "Group", field, List.of(member));
        assertEquals(1, evidence.size());
        assertEquals(List.of("https://en.wikipedia.org/wiki/Special:PermanentLink/12345"),
                caption(evidence.getFirst()).urls());
        var row = row(evidence.getFirst());
        assertEquals("Loaded name — “Source name”", row.text());
        assertSame(member, row.parts().getFirst().reference());
        assertTrue(row.urls().isEmpty(), "do not repeat the article link per member");
        assertTrue(MembershipEvidence.of(owner, "Group", field, List.of(member, other)).isEmpty());
        assertTrue(MembershipEvidence.of(owner, "Group", field, List.of(other)).isEmpty());
    }

    @Test void wikidataLinksTheExactRetainedClaimAndIgnoresUnretainedAndUnrelatedClaims() {
        var owner = entity("Q1", "Example group");
        var member = entity("Q2", "Member");
        var other = entity("Q3", "Other");
        bind(WikidataDatasourceProvider.ID, WikidataDatasourceProvider.RELATION_ROUTES,
                SourceBindingSlot.PRIMARY_FIELD_VALUE, Map.of(WikidataDatasourceProvider.ROUTES_PARAMETER,
                        """
                        [{"id":"parts","label":"Has part","steps":[{"relation":"P527","direction":"OUTGOING"}]}]
                        """));
        String exact = "Q1$10ee0b7c-4158-d5d2-5cb3-4cbe2aa6e82d";
        owner.wikidataRelationRouteMatches(List.of(match("parts", member, true, exact),
                match("parts", other, false, "Q1$30ee0b7c-4158-d5d2-5cb3-4cbe2aa6e82d")));
        // An unrelated claim on the owner is not evidence: only the executor's record is.
        owner.wikidataStatementSources(List.of(statement(
                "Q1$20ee0b7c-4158-d5d2-5cb3-4cbe2aa6e82d", "P361", member.qid())));

        var evidence = MembershipEvidence.of(owner, "Group", field, List.of(member, other));
        assertEquals(1, evidence.size());
        assertEquals(List.of("https://www.wikidata.org/wiki/Q1#P527"),
                caption(evidence.getFirst()).urls());
        var row = row(evidence.getFirst());
        assertSame(member, row.parts().getFirst().reference());
        assertEquals(List.of("https://www.wikidata.org/wiki/Q1#" + exact), row.urls());
    }

    /** #590: a multi-step path links the statements the executor recorded for it,
     *  rather than showing nothing because no single property names it. */
    @Test void aTwoStepRouteLinksTheStatementsItsMatchRecorded() {
        var owner = entity("Q1", "Example group");
        var member = entity("Q2", "Member");
        bind(WikidataDatasourceProvider.ID, WikidataDatasourceProvider.RELATION_ROUTES,
                SourceBindingSlot.PRIMARY_FIELD_VALUE, Map.of(WikidataDatasourceProvider.ROUTES_PARAMETER,
                        """
                        [{"id":"via-family","label":"Via family","steps":[
                          {"relation":"P527","direction":"OUTGOING"},
                          {"relation":"P40","direction":"OUTGOING"}]}]
                        """));
        String first = "Q1$40ee0b7c-4158-d5d2-5cb3-4cbe2aa6e82d";
        String second = "Q9$50ee0b7c-4158-d5d2-5cb3-4cbe2aa6e82d";
        owner.wikidataRelationRouteMatches(List.of(match("via-family", member, true, first, second)));

        var evidence = MembershipEvidence.of(owner, "Group", field, List.of(member));
        assertEquals(1, evidence.size());
        assertEquals(List.of("https://www.wikidata.org/wiki/Q1"), caption(evidence.getFirst()).urls());
        assertEquals(List.of("https://www.wikidata.org/wiki/Q1#" + first,
                "https://www.wikidata.org/wiki/Q9#" + second), row(evidence.getFirst()).urls());
    }

    @Test void aSavedInfoboxWithoutAMembersRowIsDifferentFromAnUnrecordedCheck() {
        var owner = entity("Q1", "Example group");
        bind(WikipediaDatasourceProvider.ID, WikipediaDatasourceProvider.INFOBOX_ROW_LINKS,
                SourceBindingSlot.CANDIDATE_EVIDENCE, Map.of("property", "Rendered.Members"));
        bind(WikidataDatasourceProvider.ID, WikidataDatasourceProvider.RELATION_ROUTES,
                SourceBindingSlot.PRIMARY_FIELD_VALUE, Map.of());
        String notChecked = MembershipEvidence.describeSources(owner, "Group", field, List.of(), List.of());
        assertTrue(notChecked.contains("no completed check of the “Members” infobox row is recorded"));
        assertTrue(notChecked.contains("no member links are recorded for the configured relation routes"));

        owner.infoboxEvidence(null, false, true);
        String checked = MembershipEvidence.describeSources(owner, "Group", field, List.of(), List.of());
        assertTrue(checked.startsWith("No members in the saved group."));
        assertTrue(checked.contains("saved infobox check found no “Members” row"));
        assertTrue(checked.contains("does not cover article text or tables"));
    }

    private void bind(String provider, String operation, SourceBindingSlot slot,
            Map<String, String> parameters) {
        FieldSourceBindings.put(field, new SourceBinding(
                SourceBindingTarget.fieldValue("Group", "members", slot),
                new SourceRecipe(provider, operation, parameters)));
    }

    private static WikidataDynamicObject entity(String qid, String title) {
        var entity = new WikidataDynamicObject(qid, title);
        entity.enwikiTitle(title);
        return entity;
    }

    private static WikidataRelationRouteMatch match(String route, WikidataDynamicObject member,
            boolean retained, String... statements) {
        return new WikidataRelationRouteMatch("Group", "members", route, route,
                new WikidataSource(member.qid()), WikidataRelationRouteMatch.Status.MATCHED,
                List.of(statements)).settled(retained);
    }

    private static WikidataStatementSource statement(String guid, String property, String member) {
        return new WikidataStatementSource(guid, "Q1", property, member, "", "", Map.of(), List.of());
    }

    private static LinkedTextSequence row(Viewable bucket) {
        var rows = (List<?>) FieldSet.of(bucket).read("members");
        assertEquals(1, rows.size());
        return caption((Viewable) rows.getFirst());
    }

    private static LinkedTextSequence caption(Viewable viewable) {
        var fields = FieldSet.of(viewable);
        return (LinkedTextSequence) fields.read(fields.displayField().name());
    }
}
