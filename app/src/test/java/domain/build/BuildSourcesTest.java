package domain.build;

import domain.config.BuildOperation;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildSourcesTest {
    @Test void aCurrentBuildListsNoAutomaticSourceReads() throws Exception {
        var model = egyptianGods();
        var plan = model.buildOperations().stream().map(operation -> new ProjectBuild.Step(
                operation, operation.describe(model), CURRENT, List.of())).toList();

        var entries = BuildSources.of(model, plan);

        assertFalse(entries.isEmpty(), "review-only recipes remain visible");
        assertTrue(entries.stream().allMatch(entry -> BuildSources.REVIEW_ONLY.equals(entry.step())));
    }

    @Test void linksSkipReusedSaveAndRunOncePerWorkingRunAtTheNextSaveOrPublish() throws Exception {
        var model = egyptianGods();
        var plan = List.of(step(GENERATE_PROJECT, CURRENT), step(SAVE_PROJECT_RESULT, CURRENT),
                step(PUBLISH_POPULATION, STALE), step(SAVE_PROJECT_RESULT, STALE),
                step(RUN_TRANSFORMATION, STALE), step(SAVE_PROJECT_RESULT, STALE),
                step(APPLY_GRAPH_DECISIONS, AWAITING_DECISION), step(SAVE_PROJECT_RESULT, STALE));

        assertEquals(List.of(plan.get(2), plan.get(5)), ProjectBuild.wikipediaLinkSteps(model, plan));
        var entries = BuildSources.of(model, plan);

        assertEquals(List.of("3 · Publish population", "6 · Save project"),
                entries.stream().filter(entry ->
                        entry.effect().runsDuring().equals(List.of(SourceEffect.Stage.BUILD)))
                        .map(BuildSources.Entry::step).distinct().toList());
        assertFalse(entries.stream().anyMatch(entry ->
                entry.effect().runsDuring().contains(SourceEffect.Stage.GENERATE)));
        assertTrue(entries.stream().filter(entry -> entry.step().equals("3 · Publish population"))
                .anyMatch(entry -> entry.effect().changesText().contains("replaces the list (only Q233458)")));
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
