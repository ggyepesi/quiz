package domain.build;

import domain.config.BuildOperation;
import domain.config.CorroboratedMembershipInputs;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.api.SourceEffect;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static domain.build.ProjectBuild.State.AWAITING_DECISION;
import static domain.build.ProjectBuild.State.CURRENT;
import static domain.build.ProjectBuild.State.STALE;
import static domain.config.BuildOperation.Kind.APPLY_GRAPH_DECISIONS;
import static domain.config.BuildOperation.Kind.GENERATE_PROJECT;
import static domain.config.BuildOperation.Kind.PUBLISH_POPULATION;
import static domain.config.BuildOperation.Kind.RUN_TRANSFORMATION;
import static domain.config.BuildOperation.Kind.SAVE_PROJECT_RESULT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildSourcesTest {
    @Test void anUpToDateBuildStillExplainsTheSameConfiguredContributions() throws Exception {
        var model = egyptianGods();
        var current = model.buildOperations().stream().map(operation -> new ProjectBuild.Step(
                operation, operation.describe(model), CURRENT, List.of())).toList();
        var stale = current.stream().map(planned -> new ProjectBuild.Step(
                planned.operation(), planned.description(), STALE, List.of())).toList();

        var upToDate = BuildSources.of(model, current);
        var next = BuildSources.of(model, stale);
        assertEquals(overview(next), overview(upToDate), "the overview describes configuration, not this run");
        assertFalse(upToDate.stream().anyMatch(BuildSources.Source::scheduled));
        assertTrue(next.stream().anyMatch(BuildSources.Source::scheduled));
        assertTrue(mappings(upToDate).anyMatch(m -> m.buildPlacement().equals("Enrich retains evidence; changes need review")));
        assertTrue(mappings(upToDate).anyMatch(m -> m.buildPlacement().contains("(reused)")));
    }

    @Test void applyingTheRuleAtSaveDoesNotAppearAsAnotherDatasourceRead() throws Exception {
        var model = egyptianGods();
        var plan = List.of(step(GENERATE_PROJECT, CURRENT), step(SAVE_PROJECT_RESULT, CURRENT),
                step(PUBLISH_POPULATION, STALE), step(SAVE_PROJECT_RESULT, STALE),
                step(RUN_TRANSFORMATION, STALE), step(SAVE_PROJECT_RESULT, STALE),
                step(APPLY_GRAPH_DECISIONS, AWAITING_DECISION), step(SAVE_PROJECT_RESULT, STALE));
        assertEquals(List.of(plan.get(2), plan.get(5)), ProjectBuild.wikipediaLinkSteps(model, plan));
        var sources = BuildSources.of(model, plan);
        assertFalse(sources.stream().anyMatch(BuildSources.Source::scheduled));
        assertTrue(mappings(sources).filter(m -> m.target().equals("DeityGroup.members"))
                .flatMap(m -> m.placements().stream())
                .noneMatch(p -> p.stage() == SourceEffect.Stage.BUILD));
    }

    @Test void discoveryStatementFieldsAndArticleEvidenceExplainDifferentRolesAndMethods() throws Exception {
        var model = egyptianGods();
        var plan = model.buildOperations().stream().map(operation -> new ProjectBuild.Step(
                operation, operation.describe(model), STALE, List.of())).toList();
        var sources = BuildSources.of(model, plan);
        var wikidata = source(sources, "Wikidata");
        var wikipedia = source(sources, "Wikipedia");
        var population = find(wikidata, "EgyptianDeity", BuildSources.Role.DISCOVERY, "Statement rule");
        assertTrue(population.how().contains("instance of → Egyptian deity, including subclasses"));
        assertTrue(population.how().contains("requires a Wikipedia article"));
        var statements = find(wikidata, "EgyptianDeity", BuildSources.Role.VALUES, "Statements");
        assertTrue(statements.how().contains("by QID"), statements.how());
        assertTrue(statements.provides().contains("Image"));
        assertTrue(statements.mappings().stream().map(BuildSources.Mapping::summary).toList()
                .containsAll(List.of("P18 → Image", "P22 → Father", "P25 → Mother")));
        assertEquals(1, statements.mappings().stream().filter(m -> m.target().equals("EgyptianDeity.image")).count());
        var image = statements.mappings().stream().filter(m -> m.target().equals("EgyptianDeity.image"))
                .findFirst().orElseThrow();
        assertNotNull(image.site(), "this row addresses the exact existing configuration");
        assertEquals(image.source().binding(), image.site().binding());
        assertEquals("1 · Generate project; 6 · Generate project", image.buildPlacement());

        var article = find(wikipedia, "EgyptianDeity", BuildSources.Role.VALUES, "Article content");
        assertTrue(article.how().contains("Wikipedia article link supplied by Wikidata"));
        assertEquals("lead sentence → Summary; Infobox: Symbol → Symbol", article.provides());
        var animal = find(wikipedia, "EgyptianDeity", BuildSources.Role.EVIDENCE, "Wikipedia categories");
        assertTrue(animal.provides().contains("evidence for Associated Animal"));
        assertTrue(find(wikipedia, "DeityGroup", BuildSources.Role.DISCOVERY, "Wikipedia category")
                .how().contains("direct articles"));
        var membership = find(wikipedia, "DeityGroup", BuildSources.Role.EVIDENCE, "Infobox row links");
        assertEquals("DeityGroup.members", membership.target());
        assertTrue(membership.provides().contains("Members"));
    }

    @Test void membershipEvidenceAppearsOnlyUnderTheDatasourceThatSuppliesIt() throws Exception {
        var model = egyptianGods();
        var sources = BuildSources.of(model, List.of());
        assertEquals(List.of("Wikidata", "Wikipedia"), sources.stream().map(BuildSources.Source::name).toList());
        assertTrue(sources.stream().allMatch(source -> source.provider() != null));

        var wikidata = find(source(sources, "Wikidata"), "DeityGroup", BuildSources.Role.LINKS, "Relation routes");
        assertTrue(wikidata.provides().contains("Listed members (group-side list)"), wikidata.provides());
        assertTrue(wikidata.provides().contains("Members with part of group (member-side claims)"), wikidata.provides());
        assertTrue(wikidata.provides().contains("Members of group (member-side claims)"), wikidata.provides());
        assertEquals("DeityGroup.members", wikidata.target());

        var wikipedia = find(source(sources, "Wikipedia"), "DeityGroup", BuildSources.Role.EVIDENCE, "Infobox row links");
        assertTrue(wikipedia.provides().contains("Infobox row: Members (group-side list)"), wikipedia.provides());
        assertEquals("DeityGroup.members", wikipedia.target());
        assertFalse(BuildSources.describe(sources).contains("reuse a saved choice for the same evidence"));

        var owner = model.findClass("DeityGroup");
        var field = owner.fields().stream().filter(candidate -> candidate.name().equals("members"))
                .findFirst().orElseThrow();
        String explanation = CorroboratedMembershipInputs.describe(model, owner, field);
        assertTrue(explanation.contains("Wikidata — Listed members: group-side list"));
        assertTrue(explanation.contains("Wikipedia — Members (infobox row): group-side list"));
        assertTrue(explanation.contains("reuse a saved choice for the same evidence or ask for review"));
    }

    @Test void compactEvidenceKeepsItsDestinationAndHowTheArticleIsMatched() throws Exception {
        var row = BuildSources.rows(BuildSources.of(egyptianGods(), List.of())).stream()
                .filter(value -> value.source().equals("Wikipedia") && value.className().equals("EgyptianDeity")
                        && value.role().equals("Evidence"))
                .findFirst().orElseThrow();
        var item = row.items().getFirst();
        assertEquals("EgyptianDeity.associatedAnimal", item.mapping().target());
        // The destination is named once, by the row, rather than repeated on each item.
        assertEquals("Evidence for Associated Animal", row.label());
        assertFalse(item.caption(java.util.function.Function.identity()).contains("evidence for"));
        assertTrue(row.how().contains("Wikipedia article link supplied by Wikidata"));
        assertEquals(row.how(), item.how());
    }

    @Test void theSchemaOnlyGroupMemberBaseIsNotShownAsASeparateDatasourceTarget() throws Exception {
        var model = egyptianGods();
        assertEquals("DeityGroupMember", model.findClass("EgyptianDeity").baseClassName());
        var wikidata = source(BuildSources.of(model, List.of()), "Wikidata");
        assertTrue(wikidata.contributions().stream().noneMatch(c -> c.className().equals("DeityGroupMember")));
        assertTrue(wikidata.contributions().stream()
                .anyMatch(c -> c.role() == BuildSources.Role.IDENTITY && c.className().equals("EgyptianDeity")));
    }

    private static BuildSources.Source source(List<BuildSources.Source> sources, String name) {
        return sources.stream().filter(source -> source.name().equals(name)).findFirst().orElseThrow();
    }

    private static BuildSources.Contribution find(BuildSources.Source source, String clazz,
                                                   BuildSources.Role role, String method) {
        var matches = source.contributions().stream().filter(contribution ->
                contribution.className().equals(clazz) && contribution.role() == role
                        && contribution.method().name().equals(method)).toList();
        assertEquals(1, matches.size(), source.name() + " · " + clazz + " · " + method);
        return matches.getFirst();
    }

    static java.util.stream.Stream<BuildSources.Mapping> mappings(List<BuildSources.Source> sources) {
        return sources.stream().flatMap(source -> source.contributions().stream())
                .flatMap(contribution -> contribution.mappings().stream());
    }

    private static List<String> overview(List<BuildSources.Source> sources) {
        return sources.stream().flatMap(source -> source.contributions().stream().map(contribution ->
                source.name() + " " + contribution.caption() + " " + contribution.how() + " " + contribution.provides()))
                .toList();
    }

    private static ProjectBuild.Step step(BuildOperation.Kind kind, ProjectBuild.State state) {
        var operation = new BuildOperation(kind, "");
        return new ProjectBuild.Step(operation, kind.label(), state, List.of());
    }

    private static GeneratedProjectModel egyptianGods() throws Exception {
        return new GeneratedProjectModelStore().load(
                new File("../data/wikidata/egyptiangods/egyptiangods.model.json"));
    }
}
