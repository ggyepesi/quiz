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
        var rows = BuildSources.rows(entries);
        // A shared row is compact without losing the separate effects of its inputs.
        var evidence = rows.stream().filter(row -> row.source().equals("Wikipedia")
                && row.className().equals("DeityGroup") && row.role().equals("Evidence")).toList();
        assertEquals(1, evidence.size(), rows.toString());
        var row = evidence.getFirst();
        assertEquals(2, row.items().size(), "retaining and applying the same binding do not duplicate it");

        var card = BuildInputsView.card(row, java.util.function.Function.identity(), false);
        // The evidence target is named once by the row, not on every item.
        assertTrue(card.getDisplayName().startsWith("Evidence for Members — "), card.getDisplayName());
        assertFalse(card.getDisplayName().contains("evidence for Members ←"), card.getDisplayName());
        // Saved instances are named wherever the reader sees an identifier, not only in captions.
        var named = BuildInputsView.card(row, qid -> "Q233458".equals(qid) ? "Ennead" : qid, false);
        assertTrue(named.get("When").toString().contains("only Ennead"), named.get("When").toString());
        assertFalse(named.get("When").toString().contains("Q233458"), named.get("When").toString());
        assertEquals("DeityGroup", card.get("Class"));
        assertTrue(card.get("How").toString().contains("Follows the Wikipedia article link"));
        var timing = card.get("When").toString();
        assertTrue(timing.contains("Generate: retains source evidence"), timing);
        assertTrue(timing.contains("Build, before Save or Publish:"), timing);
        var mappings = (List<?>) card.get("Settings");
        assertEquals(2, mappings.size());
        var infobox = mappings.stream().map(DynamicViewable.class::cast)
                .filter(mapping -> "1 · Generate project; 2 · Save project".equals(mapping.get("Build")))
                .findFirst().orElseThrow();
        assertTrue(infobox.get("When").toString().contains("replaces the list (only Q233458)"));
        assertTrue(infobox.get("How").toString().contains("Reads links from the configured infobox row"));
        var configuration = reference(infobox, "Configured at");
        assertTrue(configuration.getDisplayName().contains("Fields → members"));
        assertTrue(FieldSet.of(configuration).read("Settings") instanceof List<?> settings
                && settings.stream().map(Viewable.class::cast).anyMatch(setting ->
                        setting.getDisplayName().contains("Rendered.Members")));
        var reviewOnly = mappings.stream().map(DynamicViewable.class::cast)
                .filter(mapping -> "Enrich retains evidence; changes need review".equals(mapping.get("Build")))
                .findFirst().orElseThrow();
        assertFalse(reviewOnly.get("When").toString().contains("Build, before Save or Publish"));
        assertTrue(reviewOnly.get("When").toString().contains("Find data review: proposes changes for review"));

        SwingUtilities.invokeAndWait(() -> {
            var panel = BuildInputsView.grouped(entries, Map.of());
            var view = find(panel, GroupView.class);
            var root = view.getRootGroup();
            var children = root.getChildren().stream().map(Viewable::getDisplayName).toList();
            assertTrue(children.containsAll(List.of("Wikipedia", "Wikidata")), children.toString());
            assertEquals(1, root.getChild("Wikipedia")
                    .getChild("DeityGroup").getMembers().size());
            assertTrue(view.selectedGroup() != root, "open on one datasource, not all the inputs");

            var byClass = (javax.swing.JToggleButton) findNamed(panel, "build.inputs.by-class");
            byClass.doClick();
            var classes = find(panel, GroupView.class).getRootGroup();
            assertNotNull(classes.getChild("EgyptianDeity"));
            var byClassEvidence = classes.getChild("DeityGroup").getMembers().stream()
                    .map(DynamicViewable.class::cast)
                    .filter(item -> item.getDisplayName().startsWith("Evidence for Members — ")).findFirst().orElseThrow();
            assertEquals(timing, byClassEvidence.get("When"));
            assertEquals("Wikipedia", byClassEvidence.get("Datasource"));
        });
    }

    private static <T extends java.awt.Component> T find(java.awt.Container root, Class<T> type) {
        for (var child : root.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof java.awt.Container container) {
                var found = find(container, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static java.awt.Component findNamed(java.awt.Container root, String name) {
        for (var child : root.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof java.awt.Container container) {
                var found = findNamed(container, name);
                if (found != null) return found;
            }
        }
        return null;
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
