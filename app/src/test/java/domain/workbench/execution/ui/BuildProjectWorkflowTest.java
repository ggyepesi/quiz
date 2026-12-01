package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.BuildSources;
import domain.build.ProjectBuild;
import domain.config.BuildOperation;
import domain.config.ClassPopulationMode;
import domain.config.ClassSourceBindings;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.transform.DynamicViewable;
import objectview.Viewable;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import objectview.render.GroupView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import process.ProcessOutcome;
import process.swing.workflow.ProcessWorkflowPlan;

import javax.swing.SwingUtilities;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildProjectWorkflowTest {
    @TempDir Path directory;

    @Test void reusingAllStepsSaysNothingChangedButRunningAStepStillReportsTheSave() {
        var project = new GeneratedProjectModel();
        project.name("Groups");
        var manifest = directory.resolve("groups.build.json").toFile();
        var save = new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "");
        var current = new ProjectBuild.Step(save, "Save project", ProjectBuild.State.CURRENT, List.of());
        var reused = new ProjectBuild.Done(current, ProjectBuild.Action.REUSED, "current");
        var report = new ProjectBuild.Report(List.of(reused), ProjectBuild.State.CURRENT, List.of(), manifest);
        var result = BuildProjectWorkflow.results(project, ProcessOutcome.succeeded(report, ""), "Inspect instances");
        assertTrue(result.summary().startsWith("Already up to date — nothing changed"));
        assertEquals("Close", result.closeVerb());

        var generate = new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, "");
        var reusedGenerate = new ProjectBuild.Done(
                new ProjectBuild.Step(generate, "Generate project", ProjectBuild.State.CURRENT, List.of()),
                ProjectBuild.Action.REUSED, "current");
        var saveAgain = new ProjectBuild.Step(save, "Save project", ProjectBuild.State.STALE,
                List.of("membership evidence changed"));
        var saved = new ProjectBuild.Done(saveAgain, ProjectBuild.Action.RAN, "161 instances saved");
        var changed = new ProjectBuild.Report(List.of(reusedGenerate, saved), ProjectBuild.State.CURRENT,
                List.of("groups.snapshot.json"), manifest);
        result = BuildProjectWorkflow.results(project, ProcessOutcome.succeeded(changed, ""), "Inspect instances");
        assertTrue(result.summary().startsWith("Build completed and saved."));
        assertTrue(result.summary().contains("Inspect instances"));
        assertEquals("Close — build already saved", result.closeVerb());
    }

    @Test void aBuildPlanShowsTheMissingTransformationBeforeExecution() {
        var project = new GeneratedProjectModel();
        project.name("Positions");
        var input = new GeneratedClassModel("Position");
        project.rootClass(input);
        var output = new GeneratedClassModel("ActivePosition");
        output.baseClassName(input.className());
        output.populationMode(ClassPopulationMode.MATERIALIZED_TRANSFORM);
        project.addClass(output);
        var save = new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "");

        assertTrue(BuildProjectWorkflow.missingBuildWarnings(project)
                .contains("Run transformation ActivePosition"),
                "even a project with no steps says which transformation step is missing");
        project.buildOperations(List.of(save));

        var plan = plan(project);
        var warnings = plan.tabs().stream().filter(tab -> tab.title().startsWith("Warnings"))
                .findFirst().orElseThrow();
        assertTrue(warnings.initiallySelected(), "show the problem without a tab switch");
        var card = (DynamicViewable) warnings.cards().getFirst();
        assertTrue(card.get("Detail").toString().contains("Run transformation ActivePosition"));
        assertTrue(plan.executable(), "a missing transformation is a warning, not a refusal");
        assertEquals(List.of(save.declarationId()), project.buildOperations().stream()
                .map(BuildOperation::declarationId).toList(), "planning does not add the step");

        project.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.RUN_TRANSFORMATION,
                output.declarationId()), save));
        assertFalse(plan(project).tabs().stream().anyMatch(tab -> tab.title().startsWith("Warnings")));
    }

    /** #596: the plan names every source binding with the step that runs it, what it reads
     *  and what it may change; Build-time links are not hidden inside Save. */
    @Test void theBuildPlanShowsWhichStepRunsEachSourceAndWhatItMayChange() throws Exception {
        var project = new GeneratedProjectModel();
        project.name("Groups");
        var group = project.rootClass();
        group.className("DeityGroup");
        group.seedQids().add("Q233458");
        var deity = project.getOrCreateClass("EgyptianDeity");
        deity.seedQids().add("Q170569");
        group.groupSpec(new domain.config.GroupClassSpec("members"));
        var members = group.addField("members", domain.datasource.schema.FieldType.ENTITY,
                domain.config.FieldCardinality.COLLECTION);
        members.entityClassName(deity.className());
        domain.config.FieldSourceBindings.put(members, evidence(
                domain.datasource.wikipedia.WikipediaDatasourceProvider.INFOBOX_ROW_LINKS,
                Map.of("property", "Rendered.Members",
                        domain.datasource.wikipedia.WikipediaDatasourceProvider.APPLY_INFOBOX_LINKS_DURING_BUILD, "true",
                        domain.datasource.wikipedia.WikipediaDatasourceProvider.AUTHORITATIVE_INFOBOX_OWNER_QID, "Q233458")));
        domain.config.FieldSourceBindings.put(members, evidence(
                domain.datasource.wikipedia.WikipediaDatasourceProvider.ARTICLE_TABLE_COLUMN_LINKS,
                Map.of(domain.datasource.wikipedia.WikipediaDatasourceProvider.TABLE_SECTION, "Members",
                        domain.datasource.wikipedia.WikipediaDatasourceProvider.TABLE_COLUMN, "Name")));
        project.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        ClassSourceBindings.synchronize(project);

        var sourceTab = plan(project).tabs().stream().filter(tab -> tab.title().equals(BuildSources.TITLE))
                .findFirst().orElseThrow();
        assertNotNull(sourceTab.content(), "loading saved build state belongs off the Swing thread");
        var steps = ProjectBuild.plan(project, DomainStorage.in(directory.toFile()));
        var entries = BuildSources.of(project, steps);
        var grouped = BuildInputsView.cards(entries);
        var sources = grouped.get("Wikipedia");
        var infobox = sources.stream()
                .filter(card -> card.getDisplayName().contains("Infobox row links"))
                .toList();
        assertEquals(1, infobox.size(), "retaining and applying the same binding do not duplicate it");
        var card = infobox.getFirst();
        assertTrue(card.getDisplayName().startsWith("Supplies evidence for DeityGroup.members"));
        assertTrue(card.get("How").toString().contains("Follows the Wikipedia article link"));
        assertTrue(card.get("Provides").toString().contains("replaces the list (only Q233458)"));
        var mappings = (List<?>) card.get("Mappings");
        assertEquals(1, mappings.size());
        var mapping = (DynamicViewable) mappings.getFirst();
        assertEquals("1 · Generate project; 2 · Save project", mapping.get("Build"));
        var configuration = reference(mapping, "Configured at");
        assertTrue(configuration.getDisplayName().contains("Fields → members"));
        assertTrue(FieldSet.of(configuration).read("Settings") instanceof List<?> settings
                && settings.stream().map(Viewable.class::cast).anyMatch(setting ->
                        setting.getDisplayName().contains("Rendered.Members")));

        var reviewOnly = sources.stream().filter(row -> row.getDisplayName().contains("table-column links"))
                .findFirst().orElseThrow();
        assertTrue(reviewOnly.get("Provides").toString().endsWith("(changes need review)"));
        var reviewMapping = (DynamicViewable) ((List<?>) reviewOnly.get("Mappings")).getFirst();
        assertEquals("Enrich retains evidence; changes need review", reviewMapping.get("Build"));

        SwingUtilities.invokeAndWait(() -> {
            var view = assertInstanceOf(GroupView.class, BuildInputsView.grouped(entries));
            var root = view.getRootGroup();
            var children = root.getChildren().stream().map(Viewable::getDisplayName).toList();
            assertTrue(children.containsAll(List.of("Wikipedia", "Wikidata")), children.toString());
            assertEquals(sources.size(), root.getChild("Wikipedia").getMembers().size());
            assertTrue(view.selectedGroup() != root, "open on one datasource, not all the contributions");
        });
    }

    private static Viewable reference(DynamicViewable card, String field) {
        var text = assertInstanceOf(LinkedTextSequence.class, card.get(field));
        var target = text.parts().getFirst().reference();
        assertNotNull(target, field + " must link to the read-only ObjectView record");
        return target;
    }

    /** #587: the plan lists the saved Build choices by class name, so a skip can be found
     *  and forgotten instead of edited in the curation JSON. */
    @Test void theBuildPlanListsSavedDecisionsByClassName() {
        var project = new GeneratedProjectModel();
        project.name("Groups");
        var group = project.rootClass();
        group.className("DeityGroup");
        var deity = project.getOrCreateClass("EgyptianDeity");
        var owner = new domain.curation.InfoboxLinkDecision.Instance(group.declarationId(), "Q233458");
        var member = new domain.curation.InfoboxLinkDecision.Instance(deity.declarationId(), "Q29409");
        var site = new domain.curation.InfoboxLinkDecision.Site(owner, "members", "Rendered.Members", "Atum");
        var evidence = new domain.curation.InfoboxLinkDecision.Evidence("wikipedia:enwiki:Ennead", "digest",
                List.of(member), List.of(member));
        var cards = BuildProjectWorkflow.decisions(project, List.of(
                new domain.curation.InfoboxLinkDecision(site, evidence, "https://en.wikipedia.org/wiki/Ennead",
                        domain.curation.InfoboxLinkDecision.Action.USE_TARGET, member),
                new domain.curation.InfoboxLinkDecision(site, evidence, "",
                        domain.curation.InfoboxLinkDecision.Action.SKIP_LINK, null)))
                .stream().map(DynamicViewable.class::cast).toList();

        assertEquals("DeityGroup Q233458.members — Atum", cards.getFirst().getDisplayName());
        assertEquals("Use EgyptianDeity Q29409", cards.getFirst().get("Decision"));
        assertEquals("Rendered.Members", cards.getFirst().get("Row"));
        assertEquals("Skip this link", cards.getLast().get("Decision"));
        assertTrue(plan(project).tabs().stream().anyMatch(tab -> tab.title().equals("Saved decisions")));
    }

    private static domain.datasource.api.SourceBinding evidence(String operation, Map<String, String> parameters) {
        return new domain.datasource.api.SourceBinding(domain.datasource.api.SourceBindingTarget.fieldValue(
                "DeityGroup", "members", domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE),
                new domain.datasource.api.SourceRecipe(domain.datasource.wikipedia.WikipediaDatasourceProvider.ID,
                        operation, parameters));
    }

    private ProcessWorkflowPlan plan(GeneratedProjectModel project) {
        var storage = DomainStorage.in(directory.toFile());
        return BuildProjectWorkflow.action(null, project, storage.modelFile(project.name()), storage, null,
                "Reload", ignored -> new BuildProjectWorkflow.Loaded<>(null, ""), ignored -> {},
                "Inspect instances").plan();
    }
}
