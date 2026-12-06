package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.BuildSources;
import domain.build.ConfigurationPaths;
import domain.build.ProjectBuild;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.config.BuildOperation;
import domain.config.ClassPopulationMode;
import domain.config.ClassSourceBindings;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.runtime.WikidataDynamicObject;
import domain.transform.DynamicViewable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import process.ProcessOutcome;
import process.swing.workflow.ProcessWorkflowPlan;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;

import javax.swing.JButton;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildProjectWorkflowTest {
    @TempDir Path directory;

    @Test void theTreesHierarchyHasOneStepInThePlanAndReportWithAllOriginalPasses() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var modelFile = Path.of("../data/wikidata/trees/trees.model.json").toFile();
        var project = new GeneratedProjectModelStore().load(modelFile);
        var action = BuildProjectWorkflow.action(null, project, modelFile, storage, null,
                "Reload", ignored -> new BuildProjectWorkflow.Loaded<>(null, ""), ignored -> {}, "");
        var operations = project.buildOperations();
        String title = "Apply the Trees hierarchy scope";
        var group = action.pipelineGroups().getFirst();
        assertEquals(title, group.title());
        var passIds = operations.subList(1, 6).stream().map(BuildOperation::declarationId).toList();
        assertEquals(passIds, group.passes().stream().map(pass -> pass.phaseId()).toList());
        assertEquals(operations.stream().map(BuildOperation::declarationId).toList(),
                action.pipeline().snapshot().stream().limit(operations.size())
                        .map(state -> state.phase().id()).toList(), "the running pipeline keeps each operation");

        var planCards = action.plan().tabs().getFirst().cards();
        assertEquals(List.of("Generate project", title, "Save project"),
                planCards.stream().map(objectview.Viewable::getDisplayName).toList());
        var planScope = (DynamicViewable) planCards.get(1);
        assertEquals(5, ((List<?>) planScope.get("Passes")).size());

        var completed = new ArrayList<ProjectBuild.Done>();
        for (int i = 0; i < operations.size(); i++) {
            var operation = operations.get(i);
            var step = new ProjectBuild.Step(operation, operation.describe(project), ProjectBuild.State.READY, List.of());
            var verdict = i == 3 ? ProjectBuild.Action.STOPPED
                    : i > 3 ? ProjectBuild.Action.NOT_REACHED : ProjectBuild.Action.RAN;
            completed.add(new ProjectBuild.Done(step, verdict, i == 3 ? "A taxon could not be read." : ""));
        }
        var report = new ProjectBuild.Report(completed, ProjectBuild.State.INCOMPLETE, List.of(),
                storage.buildManifestFile(project.name()));
        var results = action.results(ProcessOutcome.partial(report, null, ""));
        assertTrue(results.summary().contains(title + " · Load the selected ancestors"), results.summary());
        var resultCards = results.tabs().getFirst().cards();
        assertEquals(List.of("Generate project", title, "Save project"),
                resultCards.stream().map(card -> card.view().getDisplayName()).toList());
        var scope = (DynamicViewable) resultCards.get(1).view();
        assertEquals("STOPPED", scope.get("Done"));
        var passes = ((List<?>) scope.get("Passes")).stream().map(DynamicViewable.class::cast).toList();
        assertEquals(passIds, passes.stream().map(DynamicViewable::getIdentifier).toList());
        assertEquals("Load the selected ancestors", passes.get(2).getDisplayName());
        assertEquals("A taxon could not be read.", passes.get(2).get("Detail"));
        assertEquals("NOT_REACHED", passes.getLast().get("Done"));
        assertEquals(7, report.steps().size(), "the saved report keeps each operation");
    }

    @Test void aMissingSavedClassRequiresAChoiceBeforeReplacingTheSnapshot() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var project = new GeneratedProjectModel();
        project.name("Mammals");
        project.rootClass().className("Mammal");
        project.rootClass().seedQids().add("Q1");
        project.getOrCreateClass("Person");
        var generate = new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, "");
        var save = new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "");
        project.buildOperations(List.of(generate, save));
        var mammal = new WikidataDynamicObject("Q1", "Mammal");
        mammal.type("Mammal");
        var person = new WikidataDynamicObject("Q2", "Person");
        person.type("Person");
        var savedRun = new ProjectSave.Run(List.of(mammal, person), List.of(), null, project);
        ProjectSave.plan(new ProjectSave.Input(project, savedRun, null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(project.name()).toPath();
        String original = Files.readString(snapshot);
        try (var source = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String sparql) {
                assertTrue(sparql.contains("wd:Q1"), sparql);
                return List.of(new WikidataBinding(Map.of(
                        "value", "http://www.wikidata.org/entity/Q1", "valueLabel", "Mammal")));
            }
        }) {
            var queries = WikidataAccess.of(source, null).with(Datasource.DBPEDIA, source).bind();
            var report = ProjectBuild.run(project, storage, queries, null);
            assertEquals(ProjectBuild.State.AWAITING_DECISION, report.outcome(), report.toString());
            assertEquals(original, Files.readString(snapshot));
            var stopped = report.steps().getLast();
            assertEquals(List.of(ProjectSave.Warning.Kind.TYPES_DROPPED),
                    stopped.saveWarnings().stream().map(ProjectSave.Warning::kind).toList());

            var action = BuildProjectWorkflow.action(null, project, storage.modelFile(project.name()),
                    storage, null, "Reload", ignored -> new BuildProjectWorkflow.Loaded<>(null, ""),
                    ignored -> {}, "Inspect instances");
            var outcome = ProcessOutcome.partial(report, null, "");
            assertNull(action.completionError(outcome));
            assertTrue(action.results(outcome).summary().contains("no top-level instances of Person"));

            ProjectBuild.SaveReview keep = (name, warnings) -> {
                assertEquals("Mammals", name);
                assertEquals(stopped.saveWarnings(), warnings);
                assertTrue(warnings.getFirst().message().contains(snapshot.toString()));
                return false;
            };
            var kept = ProjectBuild.run(project, storage,
                    queries.with(ProjectBuild.SaveReview.class, keep), null);
            assertEquals(ProjectBuild.State.INCOMPLETE, kept.outcome());
            assertTrue(kept.steps().getLast().detail().startsWith("Kept the previously saved instances."));
            assertEquals(original, Files.readString(snapshot));
            assertNull(action.completionError(ProcessOutcome.partial(kept, null, "")));

            ProjectBuild.SaveReview replace = (name, warnings) -> {
                assertEquals(stopped.saveWarnings(), warnings);
                return true;
            };
            var saved = ProjectBuild.run(project, storage,
                    queries.with(ProjectBuild.SaveReview.class, replace), null);
            assertEquals(ProjectBuild.State.CURRENT, saved.outcome(), saved.toString());
            assertEquals(List.of(ProjectBuild.Action.RAN, ProjectBuild.Action.RAN),
                    saved.steps().stream().map(ProjectBuild.Done::action).toList());
            assertEquals(List.of("Mammal"), ProjectLoad.read(snapshot.toFile()).memberRoots().stream()
                    .map(WikidataDynamicObject::typeName).toList());
            assertNull(action.completionError(ProcessOutcome.succeeded(saved, "")));
        }
    }

    @Test void aStaleSaveStillReportsAnErrorWithCopyableDetails() {
        var storage = DomainStorage.in(directory.toFile());
        var project = new GeneratedProjectModel();
        project.name("Mammals");
        var save = new ProjectBuild.Step(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, ""),
                "Save project", ProjectBuild.State.READY, List.of());
        var warning = new ProjectSave.Warning(ProjectSave.Warning.Kind.STALE_INSTANCES,
                "The saved snapshot would not match the model.");
        var report = new ProjectBuild.Report(
                List.of(new ProjectBuild.Done(save, ProjectBuild.Action.STOPPED, warning.message(), List.of(warning))),
                ProjectBuild.State.FAILED, List.of(), storage.buildManifestFile(project.name()));
        var action = BuildProjectWorkflow.action(null, project, storage.modelFile(project.name()),
                storage, null, "Reload", ignored -> new BuildProjectWorkflow.Loaded<>(null, ""),
                ignored -> {}, "Inspect instances");
        var outcome = ProcessOutcome.partial(report, null, "");
        var error = action.completionError(outcome);
        assertNotNull(error);
        assertEquals("Could not save Mammals", error.title());
        assertTrue(error.message().contains(warning.message()));
        assertEquals(error.message(), action.results(outcome).summary());
    }

    @Test void aCompletedBuildReportsItsSave() {
        var project = new GeneratedProjectModel();
        project.name("Groups");
        var save = new ProjectBuild.Step(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, ""),
                "Save project", ProjectBuild.State.READY, List.of());
        var report = new ProjectBuild.Report(List.of(new ProjectBuild.Done(save, ProjectBuild.Action.RAN,
                "161 instances saved")), ProjectBuild.State.CURRENT, List.of("groups.snapshot.json"),
                directory.resolve("groups.build.json").toFile());

        var result = BuildProjectWorkflow.results(project, ProcessOutcome.succeeded(report, ""), "Inspect instances");

        assertEquals("Saved Groups. Inspect instances", result.summary());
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

    @Test void theGraphSharesACompactPlanHeadingWhileStepsExplainWhenBuildStops() {
        var project = new GeneratedProjectModel();
        project.name("Nobel");
        var storage = DomainStorage.in(directory.toFile());
        var plan = plan(project);
        assertEquals("Run the saved build of " + storage.modelFile(project.name()).getPath() + ".", plan.description());
        var steps = plan.tabs().stream().filter(tab -> tab.title().equals("Steps")).findFirst().orElseThrow();
        assertTrue(steps.summary().contains("asks before saving a result that leaves "
                + "a previously populated class without top-level instances"));
        var files = plan.tabs().stream().filter(tab -> tab.title().equals("Files it may read or write")).findFirst().orElseThrow();
        assertTrue(files.cards().stream().map(DynamicViewable.class::cast)
                .anyMatch(card -> storage.buildManifestFile(project.name()).getPath().equals(card.get("Path"))));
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

        var sourceTab = plan(project).tabs().stream().filter(tab -> tab.title().equals(ConfigurationGraphView.TITLE))
                .findFirst().orElseThrow();
        assertEquals("Configuration graph", sourceTab.title());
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

        var paths = ConfigurationPaths.of(project, entries);
        var infobox = paths.rules().stream().filter(rule -> rule.item().mapping().buildPlacement()
                .equals("1 · Generate project; 2 · Save project")).findFirst().orElseThrow();
        var named = infobox.description(qid -> "Q233458".equals(qid) ? "Ennead" : qid);
        assertTrue(named.contains("replaces the list (only Ennead)"), named);
        assertFalse(named.contains("Q233458"), named);
        assertTrue(named.contains("Reads links from the configured infobox row"), named);
        assertTrue(named.contains("Fields → members"), named);
        assertTrue(named.contains("Rendered.Members"), named);
        var reviewOnly = paths.rules().stream().filter(rule -> rule.item().mapping().buildPlacement()
                .equals("Enrich retains evidence; changes need review")).findFirst().orElseThrow();
        var reviewDescription = reviewOnly.description(java.util.function.Function.identity());
        assertTrue(reviewDescription.contains("Datasource: Wikipedia"), reviewDescription);
        assertFalse(reviewDescription.contains("Build, before Save or Publish"), reviewDescription);
        assertTrue(reviewDescription.contains("Find data review: proposes changes for review"), reviewDescription);

        SwingUtilities.invokeAndWait(() -> {
            var overview = new ConfigurationGraphOverview(project, paths, id -> id, id -> id);
            var panel = new BuildInputsView(overview, paths, Map.of(), Map.of());
            var index = (JButton) findNamed(panel, "configuration.graph.datasource-index");
            assertTrue(panel.getComponent(0).isVisible(), "the Build plan opens on the diagram");
            index.doClick();
            var tree = (JTree) findNamed(panel, "build.inputs.links");
            var graph = (JTree) findNamed(panel, "configuration.paths.tree");
            var open = (JButton) findNamed(panel, "build.inputs.open-path");
            var back = (JButton) findNamed(panel, "configuration.paths.back");
            var wikipedia = child((DefaultMutableTreeNode) tree.getModel().getRoot(), "Wikipedia");
            var groups = child(wikipedia, "DeityGroup");
            tree.setSelectionPath(new TreePath(groups.getPath()));
            assertFalse(open.isEnabled(), "the class branch only organizes links");
            var caption = infobox.caption(java.util.function.Function.identity());
            var membersLinks = child(groups, "Members");
            tree.setSelectionPath(new TreePath(membersLinks.getPath()));
            assertFalse(open.isEnabled(), "the destination branch only organizes links");
            tree.setSelectionPath(new TreePath(child(membersLinks, caption).getPath()));
            assertTrue(open.isEnabled());
            var graphSelection = graph.getSelectionPath();
            assertNotNull(graphSelection);
            assertFalse(graphSelection.toString().contains(caption), "selection alone stays in the index");

            open.doClick();
            assertTrue(panel.getComponent(2).isVisible(), "the exact rule replaces the link index");
            assertTrue(graph.getSelectionPath().toString().contains("DeityGroup, Fields, Members, Wikipedia — " + caption),
                    graph.getSelectionPath().toString());
            back.doClick();
            assertTrue(panel.getComponent(1).isVisible());
            assertEquals(caption, tree.getLastSelectedPathComponent().toString());
        });
    }

    private static DefaultMutableTreeNode child(DefaultMutableTreeNode node, String label) {
        for (int index = 0; index < node.getChildCount(); index++) {
            var child = (DefaultMutableTreeNode) node.getChildAt(index);
            if (label.equals(child.toString())) return child;
        }
        throw new AssertionError("Missing " + label + " under " + node);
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
