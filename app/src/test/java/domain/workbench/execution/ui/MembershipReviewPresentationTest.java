package domain.workbench.execution.ui;

import domain.build.MembershipBuild.Inspection;
import domain.config.CorroboratedMembershipInputs;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedProjectModel;
import domain.config.GroupClassSpec;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.schema.FieldType;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.membership.CorroboratedMembership;
import domain.membership.CorroboratedMembership.Evidence;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.Kind;
import domain.membership.CorroboratedMembership.Site;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MembershipReviewPresentationTest {
    private static final Identity NEPHTHYS = new Identity("deity", "Q169040");
    private static final Identity MUT = new Identity("deity", "Q29409");
    private static final String ARTICLE = "https://en.wikipedia.org/wiki/Special:PermanentLink/1386983355";

    @Test void enneadReviewNamesTheDisputedMemberWithoutChangingEitherDecision() {
        var row = inspection(Kind.MEMBER_CLAIM);
        var prompt = MembershipReviewPresentation.prompt(row);
        assertTrue(prompt.question().startsWith("Add Mut to Ennead?"), prompt::question);
        assertEquals(List.of("Keep the listed 1 member", "Add Mut (2 total)"), prompt.options());
        assertFalse(prompt.question().contains(MUT.id()));
        assertFalse(prompt.question().contains("https://"));
        assertEquals(List.of(NEPHTHYS), row.assessment().choose(0).members());
        assertEquals(List.of(NEPHTHYS, MUT), row.assessment().choose(1).members());

        var list = row.assessment().evidence().stream().filter(e -> e.kind() == Kind.GROUP_LIST).findFirst().orElseThrow();
        assertEquals("Nephthys", MembershipReviewPresentation.names(row, list.members()));
        var citations = MembershipReviewPresentation.citations(list);
        assertEquals("Source citation", citations.text());
        assertEquals(List.of(ARTICLE), citations.urls());
    }

    @Test void conflictingListsHaveNamedChoicesInTheActualDecisionOrder() {
        var row = inspection(Kind.GROUP_LIST);
        var prompt = MembershipReviewPresentation.prompt(row);
        assertTrue(prompt.question().startsWith("Which list should Ennead use?"));
        assertEquals(List.of("Use list 1 — Wikidata — Part of the group (1)",
                "Use list 2 — Wikipedia — Members (1)"), prompt.options());
        assertEquals(List.of(MUT), row.assessment().choose(0).members());
        assertEquals(List.of(NEPHTHYS), row.assessment().choose(1).members());
    }

    @Test void theConfigurationViewPointsToTheDeclaredFieldNotTheGroupInstance() {
        var model = new GeneratedProjectModel();
        model.name("Egyptian Gods Membership Pilot");
        var owner = model.getOrCreateClass("DeityGroup");
        model.getOrCreateClass("Deity");
        owner.groupSpec(new GroupClassSpec("members"));
        var field = owner.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName("Deity");
        field.corroboratedMembership(true);
        FieldSourceBindings.put(field, new SourceBinding(
                SourceBindingTarget.fieldValue("DeityGroup", "members", SourceBindingSlot.CANDIDATE_EVIDENCE),
                new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaDatasourceProvider.INFOBOX_ROW_LINKS,
                        Map.of("property", "Rendered.Members",
                                WikipediaDatasourceProvider.MEMBERSHIP_CLAIM_KIND, "GROUP_LIST"))));
        var configuration = MembershipReviewPresentation.configuration(model, inspection(Kind.MEMBER_CLAIM));
        assertEquals("DeityGroup → Fields → members", configuration.fieldPath());
        assertTrue(configuration.summary().contains("Egyptian Gods Membership Pilot"));
        assertTrue(configuration.summary().contains("Wikipedia — Members (infobox row): group-side list"));
        assertTrue(configuration.summary().endsWith(CorroboratedMembershipInputs.describe(model, owner, field)));
        assertFalse(configuration.summary().contains("Ennead"), "the field policy applies to the whole class");
        assertFalse(configuration.summary().contains("Rendered.Members"));
    }

    private static Inspection inspection(Kind wikidataKind) {
        var group = new WikidataDynamicObject("Q233458", "Ennead");
        var wiki = new Evidence("Wikipedia row: Rendered.Members", Kind.GROUP_LIST, "", "revision",
                List.of(NEPHTHYS), List.of(ARTICLE));
        var wd = new Evidence("Wikidata route: members-part-of-group", wikidataKind, "", "claims",
                List.of(MUT), List.of("https://example.test/claim"));
        var assessment = CorroboratedMembership.assess(new Site(new Identity("group", group.qid()), "members"),
                List.of(wiki, wd), null);
        return new Inspection(group, assessment, "DeityGroup", Map.of(NEPHTHYS, "Nephthys", MUT, "Mut"),
                Map.of(wiki.key(), "Wikipedia — Members", wd.key(), "Wikidata — Part of the group"));
    }
}
