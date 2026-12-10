package domain.config;

import domain.build.MembershipBuild;
import domain.curation.ManualCuration;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.schema.FieldType;
import domain.datasource.discovery.MembershipSourceDiscovery;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import work.QueryContext;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Apply, Save and Build must reject the same invalid membership inputs. */
class CorroboratedMembershipInputsTest {
    @TempDir Path temp;

    @Test void aRouteWithoutAClaimKindIsRefusedBeforeBuild() {
        var fixture = fixture();
        bind(fixture, SourceBindingSlot.PRIMARY_FIELD_VALUE, WikidataDatasourceProvider.ID,
                WikidataDatasourceProvider.RELATION_ROUTES, Map.of(WikidataDatasourceProvider.ROUTES_PARAMETER, """
                        [{"id":"has-parts","label":"Has parts","steps":[
                          {"relation":"P527","direction":"OUTGOING"}]}]
                        """));
        assertRefused(fixture, "Missing: Has parts");
    }

    @Test void anotherPrimaryOperationIsNotTreatedAsARoute() {
        var fixture = fixture();
        bind(fixture, SourceBindingSlot.PRIMARY_FIELD_VALUE, WikidataDatasourceProvider.ID,
                WikidataDatasourceProvider.PROPERTY_VALUE, Map.of("property", "P527"));
        assertRefused(fixture, "requires Wikidata relation routes as the primary source");
    }

    @Test void aLegacyPropertyMappingIsNotAcceptedBeforeSaveProjectsItToAPrimaryOperation() {
        var fixture = fixture();
        fixture.field().mapping().propertyPid("P527");
        bind(fixture, SourceBindingSlot.CANDIDATE_EVIDENCE, WikipediaDatasourceProvider.ID,
                WikipediaDatasourceProvider.INFOBOX_ROW_LINKS, Map.of("property", "Rendered.Members",
                        WikipediaDatasourceProvider.MEMBERSHIP_CLAIM_KIND, "GROUP_LIST"));
        assertRefused(fixture, "requires Wikidata relation routes as the primary source");
    }

    @Test void anUndeclaredOrLegacyInfoboxRowIsNotAGroupList() {
        for (var parameters : List.of(Map.of("property", "Rendered.Members"),
                Map.of("property", "Rendered.Members", WikipediaDatasourceProvider.MEMBERSHIP_CLAIM_KIND, "GROUP_LIST",
                        WikipediaDatasourceProvider.APPLY_INFOBOX_LINKS_DURING_BUILD, "true"),
                Map.of("property", "Rendered.Members", WikipediaDatasourceProvider.MEMBERSHIP_CLAIM_KIND, "GROUP_LIST",
                        WikipediaDatasourceProvider.AUTHORITATIVE_INFOBOX_OWNER_QID, "Q1"))) {
            var fixture = fixture();
            bind(fixture, SourceBindingSlot.CANDIDATE_EVIDENCE, WikipediaDatasourceProvider.ID,
                    WikipediaDatasourceProvider.INFOBOX_ROW_LINKS, parameters);
            assertRefused(fixture, "declare it a group-side list");
        }
    }

    @Test void discoveryAndBuildUseTheTemplatesNarrowerMemberClass() {
        var fixture = fixture();
        var model = fixture.model();
        var narrower = model.getOrCreateClass("SelectedMember");
        narrower.baseClassName("Member");
        var template = model.groupTemplates().getFirst();
        model.putGroupTemplate(template.withMemberClass(narrower.declarationId(), narrower.className()));
        bind(fixture, SourceBindingSlot.CANDIDATE_EVIDENCE, WikipediaDatasourceProvider.ID,
                WikipediaDatasourceProvider.INFOBOX_ROW_LINKS, Map.of("property", "Rendered.Members",
                        WikipediaDatasourceProvider.MEMBERSHIP_CLAIM_KIND, "GROUP_LIST"));

        assertEquals(List.of(), model.groupTemplates().getFirst().problems(model));
        assertEquals(narrower, CorroboratedMembershipInputs.resolve(model, model.rootClass(), fixture.field()).memberClass());
        assertEquals(narrower.className(), MembershipSourceDiscovery.scopes(model).getFirst().memberClass());
    }

    private void assertRefused(Fixture fixture, String fragment) {
        var problems = GeneratedProjectModelValidator.validate(fixture.model()).errors();
        var problem = problems.stream().filter(value -> value.location().equals("Group.members")
                && value.message().contains(fragment)).findFirst().orElseThrow(() -> new AssertionError(problems));
        var path = temp.resolve("test.snapshot.json").toFile();
        var execution = assertThrows(IOException.class, () -> MembershipBuild.inspect(
                fixture.model(), List.of(), ManualCuration.forSnapshot(path), new QueryContext()));
        assertEquals(problem.location() + ": " + problem.message(), execution.getMessage());
        var file = temp.resolve("test.model.json").toFile();
        var save = assertThrows(IOException.class, () -> new GeneratedProjectModelStore().save(fixture.model(), file));
        assertTrue(save.getMessage().contains(problem.message()), save::getMessage);
    }

    private static Fixture fixture() {
        var model = new GeneratedProjectModel();
        var owner = model.getOrCreateClass("Group");
        model.rootClass(owner);
        model.getOrCreateClass("Member");
        var field = owner.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName("Member");
        model.putGroupTemplate(new domain.config.GroupTemplate(owner.className() + " groups", owner, "", "members", ""));
        field.corroboratedMembership(true);
        return new Fixture(model, field);
    }

    private static void bind(Fixture fixture, SourceBindingSlot slot, String provider,
            String operation, Map<String, String> parameters) {
        FieldSourceBindings.put(fixture.field(), new SourceBinding(
                SourceBindingTarget.fieldValue("Group", "members", slot),
                new SourceRecipe(provider, operation, parameters)));
    }

    private record Fixture(GeneratedProjectModel model, GeneratedFieldModel field) { }
}
