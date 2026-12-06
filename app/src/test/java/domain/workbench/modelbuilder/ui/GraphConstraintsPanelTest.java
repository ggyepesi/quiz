package domain.workbench.modelbuilder.ui;

import domain.workbench.execution.ui.GraphResultPresentation;
import domain.build.GraphResults;

import domain.build.GraphDiscoveryResultStore;

import org.junit.jupiter.api.Test;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.GraphTraversalStep;
import domain.datasource.graph.GraphExpansionPolicy;
import domain.datasource.graph.constraint.GraphEvidenceCondition;
import domain.datasource.graph.constraint.GraphEvidenceConditionResult;
import domain.datasource.graph.constraint.GraphPath;
import domain.datasource.graph.constraint.GraphRelationExists;
import domain.datasource.graph.execution.GraphDiscoveryExecutor;
import domain.datasource.graph.store.GraphEdge;
import graphview.GraphViewModel;
import objectview.render.Card;
import objectview.viewconfig.ViewConfig;
import process.swing.SwingProcessRunner;
import process.swing.workflow.ProcessWorkflowResults;
import domain.transform.DynamicViewable;
import domain.config.ConfigurationNode;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GraphClassSource;
import domain.config.GraphConfigurationProjection;
import domain.config.PopulationSelection;
import wikidata.explore.query.logical.ConfiguredGraphDiscoveryQuery;
import domain.runtime.WikidataDynamicObject;

import javax.swing.*;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphConstraintsPanelTest {

    @Test void treesEditsAncestorsInThePopulationAndLimitsInTheGraph() throws Exception {
        var model = new GeneratedProjectModelStore().load(Path.of("../data/wikidata/trees/trees.model.json").toFile());
        var graph = model.findClass("AncestorTaxonDiscovery");
        var saved = model.importedGraphInputs(graph.declarationId());
        var editor = new AtomicReference<HierarchyGraphInputEditor>();
        SwingUtilities.invokeAndWait(() -> wikidata.ui.WikidataLabels.withCachedLabels(() ->
                editor.set(new HierarchyGraphInputEditor(model, saved))));
        SwingUtilities.invokeAndWait(() -> wikidata.ui.WikidataLabels.withCachedLabels(() -> {
            var panel = editor.get();
            var population = new ClassSourcePanel();
            population.setProjectModel(model);
            population.edit(model.findClass("Tree"));
            var ancestors = named(population, "class.populationAncestors", WikidataIdListEditor.class);
            var limits = named(panel, "hierarchy.limitNodes", WikidataIdListEditor.class);
            assertEquals(List.of("Q27133"), ancestors.shownIds());
            assertEquals(List.of("Q7432"), limits.shownIds());
            assertEquals("Tree → taxonomicRanks",
                    named(panel, "hierarchy.limitField", JComboBox.class).getSelectedItem().toString());
            assertEquals(2, named(panel, "hierarchy.depth", JSpinner.class).getValue());
            limits.draftField().setText("Q68947");
            limits.addButton().doClick();
            var draft = panel.readInputs();
            assertEquals(List.of(EntityRef.wikidata("Q7432"), EntityRef.wikidata("Q68947")),
                    draft.hierarchy().limits());
            assertSame(saved, model.importedGraphInputs(graph.declarationId()), "adding to the list edits the draft");

            named(panel, "hierarchy.limitKind", JComboBox.class).setSelectedIndex(1);
            assertFalse(named(panel, "hierarchy.limitField", JComboBox.class).isVisible());
            named(panel, "hierarchy.unlimited", JCheckBox.class).setSelected(true);
            assertFalse(named(panel, "hierarchy.depth", JSpinner.class).isEnabled());
            var explicit = panel.readInputs().hierarchy();
            assertTrue(explicit.limitField().isEmpty());
            assertEquals(-1, explicit.depth());

            ancestors.draftField().setText("Q108");
            ancestors.addButton().doClick();
            population.applyEdits();
            assertEquals(List.of("Q27133", "Q108"), model.findClass("Tree").populationAncestorQids());
            assertEquals(List.of(EntityRef.wikidata("Q27133"), EntityRef.wikidata("Q108")),
                    graph.graphSource().configurationFor(model, graph.className()).hierarchyScope().roots());
        }));
    }

    @Test void matchQidsDepthAndOutputCanBeAuthoredAndReopened(
            @org.junit.jupiter.api.io.TempDir java.io.File directory) throws Exception {
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);
        text(panel, "graph.edgeProperty").setText("P171");
        named(panel, "graph.repeat", JCheckBox.class).setSelected(true);
        named(panel, "graph.matchEnabled", JCheckBox.class).setSelected(true);
        named(panel, "graph.matchBy", JComboBox.class).setSelectedIndex(1);
        text(panel, "graph.matchEntities").setText("Q10 Q20");
        named(panel, "graph.stepsAfterMatch", JSpinner.class).setValue(2);
        named(panel, "graph.matchOutput", JComboBox.class)
                .setSelectedItem(GraphDiscoveryConfiguration.MatchOutput.MATCHES_AND_DESCENDANTS);
        named(panel, "graph.matchKeepStart", JCheckBox.class).setSelected(true);
        button(panel, "Apply graph").doClick();

        var store = new GeneratedProjectModelStore();
        var file = new java.io.File(directory, "history.model.json");
        store.save(model, file);
        var reopened = store.load(file);
        var next = graph(reopened).nextNodes().getFirst();
        assertNull(next.repeatStop());
        assertEquals(new GraphDiscoveryConfiguration.MatchExpansion(List.of(EntityRef.wikidata("Q10"),
                EntityRef.wikidata("Q20")), 2, GraphDiscoveryConfiguration.MatchOutput.MATCHES_AND_DESCENDANTS,
                true), next.matchExpansion());
        GraphConstraintsPanel editor = graphPanel(reopened);
        editor.selectAppliedNode(0);
        assertTrue(named(editor, "graph.matchEnabled", JCheckBox.class).isSelected());
        assertEquals(1, named(editor, "graph.matchBy", JComboBox.class).getSelectedIndex());
        assertEquals("Q10 Q20", text(editor, "graph.matchEntities").getText());
        assertEquals(2, named(editor, "graph.stepsAfterMatch", JSpinner.class).getValue());
        assertTrue(named(editor, "graph.matchKeepStart", JCheckBox.class).isSelected());

        named(editor, "graph.unlimitedStepsAfterMatch", JCheckBox.class).setSelected(true);
        assertFalse(named(editor, "graph.stepsAfterMatch", JSpinner.class).isEnabled());
        button(editor, "Apply graph").doClick();
        store.save(reopened, file);
        var unlimited = store.load(file);
        assertTrue(graph(unlimited).nextNodes().getFirst().matchExpansion().unlimited());
        var unlimitedEditor = graphPanel(unlimited);
        unlimitedEditor.selectAppliedNode(0);
        assertTrue(named(unlimitedEditor, "graph.unlimitedStepsAfterMatch", JCheckBox.class).isSelected());
    }

    @Test void applyingAGraphResultRevealsInstancesOnlyInThePostApplyContinuation()
            throws Exception {
        GeneratedProjectModel model = model();
        GeneratedClassModel graph = graphClass(model, "PositionGraph");
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model);
        panel.edit(graph);
        GraphDiscoveryResultStore.Artifact artifact = GraphDiscoveryResultStore.artifact(
                model.name(), graph.className(), resultFor("Position"));
        AtomicBoolean installed = new AtomicBoolean();
        AtomicBoolean revealed = new AtomicBoolean();
        AtomicReference<GraphDiscoveryResultStore.Artifact> applied = new AtomicReference<>();
        panel.onGraphResult(value -> {
            installed.set(true);
            applied.set(value);
        });
        panel.afterGraphResultApplied(() -> revealed.set(true));

        panel.applyGraphResult(artifact);

        assertTrue(installed.get(), "Apply installs the graph result immediately");
        assertSame(artifact, applied.get(), "the result is handed to the project to apply");
        assertFalse(revealed.get(),
                "the instances window must not open while the workflow dialog is active");
        panel.revealAppliedGraphResult();
        assertTrue(revealed.get(), "the workflow reveals instances after its dialog closes");
    }

    @Test void onlyAppliedAdditiveMissingIdentitiesFeedTheNextGeneration() {
        GraphDiscoveryResultStore.Artifact raw = GraphDiscoveryResultStore.artifact(
                "History", "HolderExpansion", resultFor("Person"));
        GraphDiscoveryResultStore.Artifact additive = new GraphDiscoveryResultStore.Artifact(
                raw.projectName(), raw.type(), raw.outputClass(),
                domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation.ADD,
                raw.instances(), raw.candidates(), raw.model());
        WikidataDynamicObject alreadyGenerated = new WikidataDynamicObject("Q2", "Kept");
        alreadyGenerated.type("Person");

        assertTrue(GraphResults.pendingPopulationAdditions(
                List.of(additive), List.of()).isEmpty(),
                "closing a result without Apply must not change the next generation");

        GraphDiscoveryResultStore.Artifact applied =
                GraphDiscoveryResultStore.applied(additive);
        assertEquals(List.of("Q2"), GraphResults.pendingPopulationAdditions(
                List.of(applied), List.of()).get("Person"));
        assertTrue(GraphResults.pendingPopulationAdditions(
                List.of(applied), List.of(alreadyGenerated)).isEmpty(),
                "an identity stops being pending once that class has been generated");
    }

    @Test void transformationProducedGraphOutputAcquiresItsOrdinaryInputClass() {
        GeneratedProjectModel model = model();
        GeneratedClassModel position = model.rootClass();
        position.className("Position");
        GeneratedClassModel output = model.getOrCreateClass("PositionWithHolders");
        output.baseClassName("Position");
        output.populationMode(domain.config.ClassPopulationMode.MATERIALIZED_TRANSFORM);
        domain.config.TransformationClassSource source =
                new domain.config.TransformationClassSource();
        source.inputClassReference(position.declarationId(), position.className());
        source.addStep(domain.config.TransformationStep.filter(
                "holderCount", domain.transform.FilterOperator.GREATER_THAN, 0, null));
        output.transformationSource(source);
        GraphDiscoveryResultStore.Artifact raw = GraphDiscoveryResultStore.artifact(
                model.name(), "ReplacementExpansion", resultFor("PositionWithHolders"));
        GraphDiscoveryResultStore.Artifact additive = GraphDiscoveryResultStore.applied(
                new GraphDiscoveryResultStore.Artifact(
                        raw.projectName(), raw.type(), raw.outputClass(),
                        domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation.ADD,
                        raw.instances(), raw.candidates(), raw.model()));

        assertEquals(List.of("Q2"), GraphResults.pendingPopulationAcquisitions(
                model, List.of(additive), List.of()).get("Position"),
                "generation acquires the producer's carrier; graph apply adds the output");
        assertTrue(GraphResults.pendingPopulationAcquisitions(
                model, List.of(additive), List.of()).getOrDefault(
                        "PositionWithHolders", List.of()).isEmpty());
    }

    @Test void savingAndLoadingAnnotationsRetainsThatTheirOutputWasApplied(
            @org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        GraphDiscoveryResultStore.Artifact raw = GraphDiscoveryResultStore.artifact(
                "History", "HolderExpansion", resultFor("Person"));
        GraphDiscoveryResultStore.Artifact additive = new GraphDiscoveryResultStore.Artifact(
                raw.projectName(), raw.type(), raw.outputClass(),
                domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation.ADD,
                raw.instances(), raw.candidates(), raw.model());
        GraphDiscoveryResultStore.Artifact applied =
                GraphDiscoveryResultStore.applied(additive);

        GraphDiscoveryResultStore.save(applied,
                dataset.DomainStorage.in(root.toFile()));
        GraphDiscoveryResultStore.Artifact loaded = GraphDiscoveryResultStore.load(
                "History", "HolderExpansion", "Person",
                domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation.ADD,
                dataset.DomainStorage.in(root.toFile()));

        assertTrue(loaded.applied());
    }

    @Test void anAppliedResultSavesTheSameFieldGraphAsTheRunThatProducedIt(
            @org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        GraphDiscoveryResultStore.Artifact applied = GraphDiscoveryResultStore.applied(
                GraphDiscoveryResultStore.artifact(
                        "History", "HolderExpansion", resultFor("Person")));

        GraphDiscoveryResultStore.save(applied, dataset.DomainStorage.in(root.toFile()));
        var graph = new domain.runtime.WikidataDynamicObjectJsonStore()
                .loadAllWithFieldGraph(GraphDiscoveryResultStore.destination(
                        dataset.DomainStorage.in(root.toFile()), "History",
                        "HolderExpansion"))
                .fieldGraph();

        var annotation = graph.types.get(applied.type());
        assertTrue(annotation.fields.get(GraphDiscoveryResultStore.GRAPH_DECISION)
                .exhaustiveValues, "Apply keeps the decision facet");
        assertTrue(annotation.fields.get(GraphDiscoveryResultStore.ANNOTATED_INSTANCE)
                .reference, "Apply keeps the annotation's reference to its instance");
        assertFalse(graph.types.get("Person").member,
                "Apply must not turn the candidate class into a served member");
    }

    @Test void graphStartIsOneChoiceBetweenALoadedClassAndASavedPopulation() {
        GeneratedProjectModel model = model();
        PopulationSelection positions = new PopulationSelection("PositionsForHistory");
        positions.className("Position");
        positions.instanceQids(List.of("Q1", "Q2"));
        model.addSelection(positions);
        GraphConstraintsPanel panel = graphPanel(model);
        domain.runtime.WikidataDynamicObject loaded =
                new domain.runtime.WikidataDynamicObject("Q9", "Position 9");
        loaded.type("Position");
        panel.graphInstances(ignored -> List.of(loaded));
        JComboBox<?> inputs = named(panel, "graph.startInput", JComboBox.class);

        assertEquals(List.of("Class: Position · 1 loaded instances",
                        "Population: PositionsForHistory · Position · 2 instances"),
                java.util.stream.IntStream.range(0, inputs.getItemCount())
                        .mapToObj(i -> inputs.getItemAt(i).toString()).toList());
        inputs.setSelectedIndex(1);
        assertEquals("2 QIDs", named(panel, "graph.startQids", JLabel.class).getText());
    }

    /**
     * Selecting a graph class opens the graph editor, the way selecting any class opens
     * the editor for its kind.
     *
     * <p>It used to be a configuration section of the project's own, which is what held
     * the one graph a project could have.
     */
    @Test void aGraphClassOpensItsEditorLikeEveryOtherKind() {
        GeneratedProjectModel model = model();
        graphClass(model, "PositionGraph");
        ModelSourceWorkbenchPanel workbench = new ModelSourceWorkbenchPanel(model);

        workbench.edit(model.findClass("PositionGraph"));

        GraphConstraintsPanel panel = find(workbench, GraphConstraintsPanel.class);
        assertTrue(panel.isVisible());
        assertNotNull(button(panel, "Apply graph"));
        assertSame(model.findClass("PositionGraph"), panel.editing(),
                "the editor edits the selected class, not the project");
        assertNull(find(workbench, FieldSourcePanel.class)
                .getClientProperty("graph constraints"),
                "the graph editor is not encoded in field configuration");
    }

    /** Waiting for a decision is offered only on the output node, whose entities are the
     *  result; an intermediate node's are never shown to be decided (#312). */
    @Test void anIntermediateNodeChoosesToIncludeOrExcludeItsUndecidableEntities() {
        GraphConstraintsPanel panel = graphPanel(model());
        JComboBox<?> use = named(panel, "graph.targetUse", JComboBox.class);
        JComboBox<?> review = named(panel, "graph.reviewDisposition", JComboBox.class);
        assertEquals(3, review.getItemCount());
        assertEquals(GraphEvidenceCondition.ReviewDisposition.AWAIT_DECISION,
                review.getSelectedItem());

        use.setSelectedItem(GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY);

        assertEquals(2, review.getItemCount());
        assertEquals(GraphEvidenceCondition.ReviewDisposition.INCLUDE_AND_REPORT,
                review.getSelectedItem());
        use.setSelectedItem(GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION);
        assertEquals(3, review.getItemCount());
        assertEquals(GraphEvidenceCondition.ReviewDisposition.INCLUDE_AND_REPORT,
                review.getSelectedItem(), "a choice still on offer is kept");
    }

    @Test void eachGraphClassKeepsItsOwnCompletedResult() {
        GeneratedProjectModel model = model();
        GeneratedClassModel first = graphClass(model, "PositionGraph");
        GeneratedClassModel second = graphClass(model, "HolderGraph");
        GraphResults results = results(model);
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model, results);
        ConfiguredGraphDiscoveryQuery.Result result = resultFor("Position");

        panel.edit(first);
        panel.graphResults(result, "PositionGraph");
        panel.edit(second);
        assertNull(panel.lastGraphResult(),
                "selecting a graph with no result must not expose another graph's result");
        panel.graphResults(result, "HolderGraph");

        assertEquals(2, results.all().size(),
                "the project save boundary sees every completed graph result");
        assertEquals("HolderGraph", panel.lastGraphResult().type());
        panel.edit(first);
        assertEquals("PositionGraph", panel.lastGraphResult().type(),
                "Show instances follows the selected graph class");
    }

    /**
     * Starting a run is not a configuration change. It cleared the held result first, so
     * a run that failed or was cancelled lost the completed one, and the manual decisions
     * a new run should have carried over had nothing left to be copied from.
     */
    @Test void aRunThatDoesNotCompleteKeepsTheHeldResult() {
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);
        text(panel, "graph.edgeProperty").setText("P31");
        button(panel, "Apply graph").doClick();
        panel.graphResults(resultFor("Position"), "PositionGraph");
        GraphDiscoveryResultStore.Artifact completed = panel.lastGraphResult();
        panel.errorDialog((title, message) -> { });
        panel.setProcessRunner(new SwingProcessRunner(null, null, null));

        button(panel, "Run graph").doClick();

        assertSame(completed, panel.lastGraphResult());
    }

    @Test void aRerunCarriesTheManualDecisionsOfTheResultItReplaces() {
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);
        panel.graphResults(resultFor("Position"), "PositionGraph");
        WikidataDynamicObject decided = panel.lastGraphResult().instances().stream()
                .filter(value -> "Q2".equals(value.getIdentifier())).findFirst().orElseThrow();
        GraphDiscoveryResultStore.manualDecision(decided, "Rejected");

        panel.graphResults(resultFor("Position"), "PositionGraph");

        assertEquals("Rejected", panel.lastGraphResult().instances().stream()
                .filter(value -> "Q2".equals(value.getIdentifier())).findFirst().orElseThrow()
                .get(GraphDiscoveryResultStore.MANUAL_DECISION));
    }

    /**
     * Results belong to the project, not to the editor. Opening a graph's editor loaded
     * its saved file into what Save writes — an inspection that changed save state — and
     * detaching the editor emptied every result. Loading the project is the one place a
     * saved result is read, and it names the file.
     */
    @Test void theEditorNeitherLoadsNorDropsResults(@org.junit.jupiter.api.io.TempDir Path root)
            throws Exception {
        GeneratedProjectModel model = model();
        model.name("History");
        GeneratedClassModel graph = graphClass(model, "PositionGraph");
        graph.graphSource(new domain.config.GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode(
                        "Position", "", GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(outputNode("Position"))));
        dataset.DomainStorage storage = dataset.DomainStorage.in(root.toFile());
        GraphDiscoveryResultStore.save(GraphDiscoveryResultStore.artifact(
                "History", "PositionGraph", resultFor("Position")), storage);
        GraphResults results = new GraphResults(model, storage);
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model, results);

        panel.edit(graph);
        assertTrue(results.all().isEmpty(), "opening the editor reads nothing");

        List<String> said = new ArrayList<>();
        results.restore(List.of(), said::add);
        assertEquals(1, results.all().size());
        assertTrue(said.getFirst().contains(GraphDiscoveryResultStore.destination(
                storage, "History", "PositionGraph").getPath()), said.toString());

        panel.abandon();
        assertEquals(1, results.all().size(), "detaching the editor keeps the project's results");
    }

    @Test void savingUnchangedGraphConfigurationKeepsItsCompletedResult() {
        GeneratedProjectModel model = model();
        GeneratedClassModel graph = graphClass(model, "PositionGraph");
        graph.graphSource(new domain.config.GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode(
                        "Position", "",
                        GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(outputNode("Position"))));
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model);
        panel.edit(graph);
        panel.graphResults(resultFor("Position"), "PositionGraph");

        panel.applyPendingEdits();

        assertNotNull(panel.lastGraphResult(),
                "Save flushes unchanged controls; it must not invalidate the run");
    }

    @Test void loadedProjectPoolRestoresTheSavedGraphResultWithoutRerunning() {
        GeneratedProjectModel model = model();
        model.name("Historical Positions");
        GeneratedClassModel graphClass = graphClass(model, "GraphConstraint");
        graphClass.graphSource(new domain.config.GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode(
                        "Position", "", GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(outputNode("Position"))));
        GraphDiscoveryResultStore.Artifact saved = GraphDiscoveryResultStore.artifact(
                model.name(), graphClass.className(), resultFor("Position"));
        GraphResults results = results(model);
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model, results);

        results.restore(saved.instances(), ignored -> null, ignored -> { });
        panel.edit(graphClass);

        assertNotNull(panel.lastGraphResult());
        assertEquals("GraphConstraint", panel.lastGraphResult().type());
        assertEquals(saved.instances().size(), panel.lastGraphResult().instances().size());
    }

    @Test void loadingInstancesRestoresEveryNamedGraphIncludingSidecarOnlyResults() {
        GeneratedProjectModel model = model();
        model.name("Historical Positions");
        GeneratedClassModel embeddedClass = graphClass(model, "GraphConstraint");
        embeddedClass.graphSource(new domain.config.GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode(
                        "Position", "", GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(outputNode("Position"))));
        GeneratedClassModel sidecarClass = graphClass(model, "PositionReplacementExpansion");
        sidecarClass.graphSource(new domain.config.GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode(
                        "Position", "", GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(outputNode("Position"))));
        GraphDiscoveryResultStore.Artifact embedded = GraphDiscoveryResultStore.artifact(
                model.name(), embeddedClass.className(), resultFor("Position"));
        GraphDiscoveryResultStore.Artifact sidecar = GraphDiscoveryResultStore.artifact(
                model.name(), sidecarClass.className(), resultFor("Position"));
        GraphResults results = results(model);

        results.restore(embedded.instances(), graphClass ->
                graphClass == sidecarClass ? sidecar : null, ignored -> { });

        assertEquals(List.of("GraphConstraint", "PositionReplacementExpansion"),
                results.all().stream()
                        .map(GraphDiscoveryResultStore.Artifact::type).toList(),
                "one Instances window must restore every named annotation set");
    }

    /**
     * The editor must be able to say everything the declaration holds. It showed the
     * first alternative edge in one property field, and applying rebuilt the list from
     * that field — so opening a replacement expansion that follows both `replaces` and
     * `replaced by`, then applying any unrelated change, silently dropped the second.
     */
    @Test void everyAlternativeEdgeSurvivesBeingEditedAndAppliedAgain() {
        GeneratedProjectModel model = model();
        GeneratedClassModel graph = graphClass(model, "PositionReplacementExpansion");
        java.util.List<GraphDiscoveryConfiguration.Edge> alternatives = java.util.List.of(
                new GraphDiscoveryConfiguration.Edge(
                        new domain.datasource.graph.GraphRelation("wikidata", "P1366"),
                        domain.datasource.graph.GraphTraversalDirection.INCOMING),
                new GraphDiscoveryConfiguration.Edge(
                        new domain.datasource.graph.GraphRelation("wikidata", "P156"),
                        domain.datasource.graph.GraphTraversalDirection.OUTGOING));
        graph.graphSource(new domain.config.GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode("Position", "",
                        GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                java.util.List.of(new GraphDiscoveryConfiguration.NextNode(
                        new domain.datasource.graph.GraphRelation("wikidata", "P1365"),
                        domain.datasource.graph.GraphTraversalDirection.OUTGOING,
                        GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                        "Position", null, alternatives,
                        GraphDiscoveryConfiguration.PopulationOperation.ADD, true))));
        GraphConstraintsPanel panel = graphPanel(model);
        panel.edit(graph);

        assertEquals(2, named(panel, "graph.alternativeList", JList.class)
                .getModel().getSize(), "the editor shows every alternative it holds");

        button(panel, "Apply graph").doClick();

        assertEquals(alternatives,
                graph.graphSource().nextNodes().getFirst().alternativeEdges(),
                "and applying keeps them all");
    }

    @Test void graphConfigurationTreeSelectsTheOrderedNodeAndItsEvidenceEditor() {
        GeneratedProjectModel model = model();
        GeneratedClassModel graph = graphClass(model, "PositionGraph");
        GraphEvidenceCondition evidence = new GraphEvidenceCondition("Second evidence",
                List.of(GraphPath.direct(new GraphRelation("wikidata", "P31"),
                        GraphTraversalDirection.OUTGOING)),
                List.of(new GraphRelationExists(new GraphRelation("wikidata", "P279"),
                        GraphTraversalDirection.OUTGOING)),
                GraphEvidenceCondition.ReviewDisposition.EXCLUDE_AND_REPORT);
        graph.graphSource(new GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode("Position",
                        GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(new GraphDiscoveryConfiguration.NextNode(
                                new GraphRelation("wikidata", "P39"),
                                GraphTraversalDirection.OUTGOING,
                                GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY,
                                "", null),
                        new GraphDiscoveryConfiguration.NextNode(
                                new GraphRelation("wikidata", "P106"),
                                GraphTraversalDirection.OUTGOING,
                                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                                "Position", evidence))));
        GraphConstraintsPanel panel = graphPanel(model);

        var evidenceNode = panel.configurationTree().nodes().stream()
                .filter(node -> node.id().key().equals("path/node:1/evidence"))
                .findFirst().orElseThrow();
        panel.configurationTree().select(evidenceNode.id());

        assertEquals(evidenceNode.id(), panel.configurationTree().selectedNode().id(),
                "the selected evidence detail stays open");
        assertEquals(1, named(panel, "graph.nodes", JList.class).getSelectedIndex());
        assertEquals(1, named(panel, "graph.evidenceList", JList.class)
                .getModel().getSize());
        assertEquals(1, named(panel, "graph.testsList", JList.class)
                .getModel().getSize());
        assertEquals(2, graph.graphSource().nextNodes().size(),
                "selecting a configuration node only reveals the saved graph");
    }

    @Test void navigatingEverySectionOfTheEditedNodeKeepsTheUnappliedEdge() {
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);
        var edge = text(panel, "graph.edgeProperty");
        edge.setText("P31");
        button(panel, "Apply graph").doClick();

        edge.setText("P9999");
        for (ConfigurationNode node : panel.configurationTree().nodes()) {
            if (GraphConfigurationProjection.isAddNodeSlot(node.id())) continue;
            panel.configurationTree().select(node.id());
            assertEquals("P9999", edge.getText(), node.caption());
        }
        assertEquals("P31", graph(model).nextNodes().getFirst().property().relationId());

        button(panel, "Apply graph").doClick();
        assertEquals(1, graph(model).nextNodes().size());
        assertEquals("P9999", graph(model).nextNodes().getFirst().property().relationId());
    }

    @Test void everyAddSlotSectionOpensANewNodeAndApplyAppendsItOnce() {
        GeneratedProjectModel model = model();
        GeneratedClassModel graph = graphClass(model, "PositionGraph");
        var first = new GraphDiscoveryConfiguration.NextNode(
                new GraphRelation("wikidata", "P31"), GraphTraversalDirection.OUTGOING,
                GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY, "", null);
        graph.graphSource(new GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode("Position",
                        GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(first)));
        GraphConstraintsPanel panel = graphPanel(model);
        var tree = panel.configurationTree();
        var firstNode = tree.nodes().stream()
                .filter(node -> node.id().key().equals("path/node:0"))
                .findFirst().orElseThrow();
        var addSections = tree.nodes().stream()
                .filter(node -> GraphConfigurationProjection.isAddNodeSlot(node.id())).toList();
        assertEquals(4, addSections.size());
        var edge = text(panel, "graph.edgeProperty");
        for (ConfigurationNode node : addSections) {
            tree.select(firstNode.id());
            assertEquals("P31", edge.getText());
            tree.select(node.id());
            assertEquals("", edge.getText(), node.caption());
            assertEquals(-1, named(panel, "graph.nodes", JList.class).getSelectedIndex());
            assertEquals(List.of(first), graph.graphSource().nextNodes());
        }

        edge.setText("P39");
        tree.select(addSections.getFirst().id());
        assertEquals("P39", edge.getText(), "the new node's own draft survives navigation");
        button(panel, "Apply graph").doClick();
        assertEquals(1, named(panel, "graph.nodes", JList.class).getSelectedIndex(),
                "Apply stays on the node it appended");
        assertEquals("P39", edge.getText());
        button(panel, "Apply graph").doClick();
        assertEquals(1, named(panel, "graph.nodes", JList.class).getSelectedIndex(),
                "Apply stays on the edited node rather than returning to the first");
        var saved = graph.graphSource().nextNodes();
        assertEquals(2, saved.size());
        assertEquals(first, saved.getFirst());
        assertEquals("P39", saved.getLast().property().relationId());
    }

    @Test void applyingTheFirstEdgeOpensThatNodeForASecondEdit() {
        var model = model();
        var panel = graphPanel(model);
        panel.selectConfigurationPath("path/add/edge");
        var edge = text(panel, "graph.edgeProperty");
        edge.setText("P31");
        button(panel, "Apply graph").doClick();

        assertEquals(0, named(panel, "graph.nodes", JList.class).getSelectedIndex());
        assertEquals("path/node:0", panel.configurationTree().selectedNode().id().key());
        edge.setText("P279");
        button(panel, "Apply graph").doClick();
        var nodes = graph(model).nextNodes();
        assertEquals(1, nodes.size());
        assertEquals("P279", nodes.getFirst().property().relationId());
    }

    @Test void applyingTheFirstEdgeInUnifiedWorkbenchKeepsItSelected() throws Exception {
        var model = model();
        var graph = graphClass(model, "PositionGraph");
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new ModelSourceWorkbenchPanel(model)) {
                workbench.editWorkingConfiguration(null, ignored -> { });
                workbench.edit(graph);
                var panel = find(workbench, GraphConstraintsPanel.class);
                var start = named(panel, "graph.startInput", JComboBox.class);
                assertEquals(-1, start.getSelectedIndex());
                start.setSelectedIndex(0);
                panel.selectConfigurationPath("path/add/edge");
                text(panel, "graph.edgeProperty").setText("P31");

                assertTrue(workbench.applyUnappliedEdits());
                assertEquals("path/node:0", panel.configurationTree().selectedNode().id().key());
                assertEquals(0, named(panel, "graph.nodes", JList.class).getSelectedIndex());
                assertEquals("P31", graph.graphSource().nextNodes().getFirst().property().relationId());
            }
        });
    }

    @Test void graphReferencesNavigateOnlyOnTheSharedExplicitOpenCommand() {
        GeneratedProjectModel model = model();
        PopulationSelection population = new PopulationSelection("PositionPopulation");
        population.className("Position");
        population.instanceQids(List.of("Q1"));
        model.addSelection(population);
        GeneratedClassModel graph = graphClass(model, "PositionGraph");
        model.ensureDeclarationIdentities();
        graph.graphSource(new GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode("", population.name(),
                        GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY,
                        population.declarationId()),
                List.of(new GraphDiscoveryConfiguration.NextNode(
                        new GraphRelation("wikidata", "P39"),
                        GraphTraversalDirection.OUTGOING,
                        GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                        "Position", null))));
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model);
        AtomicReference<domain.config.ConfigurationReferenceInventory.Site> opened =
                new AtomicReference<>();
        panel.onNavigateConfiguration(opened::set);
        panel.edit(graph);

        var reference = panel.configurationTree().nodes().stream()
                .filter(node -> node.kind() == domain.config.ConfigurationNode.Kind.REFERENCE)
                .findFirst().orElseThrow();
        panel.configurationTree().select(reference.id());
        assertNull(opened.get(), "selection is inspection, not navigation");

        panel.configurationTree().openReferenceButton().doClick();
        assertEquals(population.declarationId(), opened.get().declarationId());
    }

    /**
     * A renamed graph class keeps its run, restamped, and the save dialog names the file
     * the save writes.
     *
     * <p>The declaration id keeps the annotation set owned by its class through a rename;
     * the names the run recorded — what its annotations are STAMPED with and its file is
     * keyed by — follow the class, so the set is never filed under one name while typed
     * another. It used to be dropped, losing the run and its manual decisions to a rename
     * (#309). Before that, the save dialog built its path from the live names while the
     * write took the recorded ones.
     */
    @Test void aRenamedGraphClassCarriesItsRunRestamped() {
        GeneratedProjectModel model = model();
        model.name("Historical Positions");
        GeneratedClassModel graphClass = graphClass(model, "PositionGraph");
        GraphResults results = results(model);
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model, results);
        panel.edit(graphClass);
        panel.graphResults(resultFor("Position"), "PositionGraph");

        GraphDiscoveryResultStore.Artifact ran = panel.lastGraphResult();
        assertEquals("data/wikidata/historicalpositions/positiongraph.graph.snapshot.json",
                GraphDiscoveryResultStore.destinationOf(ran).getPath(),
                "the one expression the save dialog and the write both take");

        model.renameClass("PositionGraph", "PositionRelevance");

        GraphDiscoveryResultStore.Artifact renamed = panel.lastGraphResult();
        assertEquals("PositionRelevance", renamed.type());
        assertEquals("data/wikidata/historicalpositions/positionrelevance.graph.snapshot.json",
                GraphDiscoveryResultStore.destinationOf(renamed).getPath());
        assertTrue(renamed.instances().stream().allMatch(value ->
                        value.typeName().equals("PositionRelevance")
                                && !value.directClassNames().contains("PositionGraph")),
                "the annotations are typed as the set is named");
        assertEquals(List.of(renamed), results.all(),
                "and the save boundary is offered the restamped set");
    }

    /** Renaming the project carries its graph runs the same way: the project's name is
     *  half of where the annotation set goes. */
    @Test void aRenamedProjectCarriesItsGraphRuns() {
        GeneratedProjectModel model = model();
        model.name("Historical Positions");
        GeneratedClassModel graphClass = graphClass(model, "PositionGraph");
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model);
        panel.edit(graphClass);
        panel.graphResults(resultFor("Position"), "PositionGraph");

        model.name("Offices");

        GraphDiscoveryResultStore.Artifact carried = panel.lastGraphResult();
        assertEquals("Offices", carried.projectName());
        assertEquals("data/wikidata/offices/positiongraph.graph.snapshot.json",
                GraphDiscoveryResultStore.destinationOf(carried).getPath());
    }

    /** The output class is renamed through the same restamp: candidates follow it, and the
     *  field graph still keeps it from being served as a member. */
    @Test void aRenamedOutputClassRestampsTheCandidates() {
        GraphDiscoveryResultStore.Artifact ran = GraphDiscoveryResultStore.artifact(
                "History", "PositionGraph", resultFor("Position"));

        GraphDiscoveryResultStore.Artifact renamed = GraphDiscoveryResultStore.renamed(
                ran, "History", "PositionGraph", "Office");

        assertEquals("Office", renamed.outputClass());
        assertTrue(renamed.candidates().stream().allMatch(value ->
                value.directClassNames().contains("Office")
                        && !value.directClassNames().contains("Position")));
        assertEquals(List.of("Q2"), List.copyOf(renamed.acceptedIdentities()));
        assertTrue(GraphDiscoveryResultStore.renamed(
                renamed, "History", "PositionGraph", "Office") == renamed,
                "nothing renamed is the same artifact");
    }

    /**
     * One editor serves every graph class, so selecting the next one must not show the
     * previous one's draft.
     *
     * <p>The controls are fields of the panel, not of the class, and nothing rebuilt
     * them on selection: the edge property, the evidence relations and the tests left
     * behind by the graph you were just looking at stayed on screen over the next one's
     * name — and Apply would have written them onto it. Nothing in the suite could see
     * this; the result isolation test next door covers what was RUN, not what is typed.
     */
    @Test void selectingAnotherGraphClassStartsFromItsOwnSavedGraph() {
        GeneratedProjectModel model = model();
        GeneratedClassModel first = graphClass(model, "PositionGraph");
        GeneratedClassModel second = graphClass(model, "HolderGraph");
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model);

        panel.edit(first);
        text(panel, "graph.edgeProperty").setText("P279");
        text(panel, "graph.evidenceProperty").setText("P1001");
        button(panel, "Add evidence relation").doClick();
        text(panel, "graph.testProperty").setText("P576");
        button(panel, "Add evidence test").doClick();
        assertEquals(1, named(panel, "graph.evidenceList", JList.class)
                .getModel().getSize());

        panel.edit(second);

        assertEquals("", text(panel, "graph.edgeProperty").getText(),
                "the next graph class starts from its own saved graph, not from the "
                        + "controls the previous one left");
        assertEquals(0, named(panel, "graph.evidenceList", JList.class)
                .getModel().getSize(),
                "evidence relations belong to the graph that declared them");
        assertEquals(0, named(panel, "graph.testsList", JList.class)
                .getModel().getSize(),
                "and so do its tests");
        assertNull(second.graphSource(),
                "leaving a draft behind must not write it onto the class selected next");
    }

    @Test void loadedClassInstancesAreShownButApplyingIsExplicit() {
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);
        domain.runtime.WikidataDynamicObject loaded =
                new domain.runtime.WikidataDynamicObject("Q4164871", "Position");
        loaded.type("Position");
        panel.graphInstances(ignored -> List.of(loaded));

        assertEquals("1 QID", named(panel, "graph.startQids", JLabel.class).getText());

        text(panel, "graph.edgeProperty").setText("P279");
        named(panel, "graph.edgeDirection", JComboBox.class).setSelectedIndex(1);
        text(panel, "graph.evidenceProperty").setText("P1001");
        button(panel, "Add evidence relation").doClick();
        text(panel, "graph.testProperty").setText("P576");
        button(panel, "Add evidence test").doClick();
        named(panel, "graph.reviewDisposition", JComboBox.class).setSelectedItem(
                GraphEvidenceCondition.ReviewDisposition.EXCLUDE_AND_REPORT);

        assertNull(graph(model),
                "editing the draft must not mutate the model");
        button(panel, "Apply graph").doClick();

        assertEquals("P279", graph(model).nextNodes()
                .getFirst().property().relationId());
        GraphEvidenceCondition evidence = graph(model).nextNodes()
                .getFirst().evidenceCondition();
        assertEquals("P1001", evidence.evidencePaths().getFirst().relation().relationId());
        assertEquals("P576", evidence.tests().getFirst().relation().relationId());
        assertEquals(GraphEvidenceCondition.ReviewDisposition.EXCLUDE_AND_REPORT,
                evidence.reviewDisposition());
    }

    @Test void aNextNodeCanAdmitAndExpandOnlyMembersOfASavedPopulation() {
        GeneratedProjectModel model = model();
        PopulationSelection positions = new PopulationSelection("PositionsForHistory");
        positions.className("Position");
        positions.instanceQids(List.of("Q1", "Q2"));
        model.addSelection(positions);
        GraphConstraintsPanel panel = graphPanel(model);

        text(panel, "graph.edgeProperty").setText("P39");
        named(panel, "graph.admissionPopulation", JComboBox.class)
                .setSelectedItem("PositionsForHistory");
        button(panel, "Apply graph").doClick();

        assertEquals("PositionsForHistory", graph(model).nextNodes().getFirst()
                .admissionPopulationSelection());
        panel.edit(model.findClass("PositionGraph"));
        assertEquals("PositionsForHistory",
                named(panel, "graph.admissionPopulation", JComboBox.class)
                        .getSelectedItem());
    }

    @Test void aRepeatStopConditionCanBeAuthoredSavedAndReopened(
            @org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        GeneratedProjectModel model = model();
        var panel = graphPanel(model);
        text(panel, "graph.edgeProperty").setText("P171");
        named(panel, "graph.repeat", JCheckBox.class).doClick();
        text(panel, "graph.repeatStopProperty").setText("P105");
        text(panel, "graph.repeatStopEntity").setText("Q36602");
        text(panel, "graph.repeatValueOrder").setText("Q37517 Q36602 Q35409");
        button(panel, "Apply graph").doClick();

        var boundary = graph(model).nextNodes().getFirst().repeatStop();
        assertNotNull(boundary);
        assertEquals("P105", boundary.relation().relationId());
        assertEquals(EntityRef.wikidata("Q36602"), boundary.entity());
        var store = new GeneratedProjectModelStore();
        var file = root.resolve("test.model.json").toFile();
        store.save(model, file);
        GeneratedProjectModel reopened = store.load(file);
        assertEquals(boundary, graph(reopened).nextNodes().getFirst().repeatStop());
        var reopenedPanel = graphPanel(reopened);
        assertTrue(named(reopenedPanel, "graph.repeat", JCheckBox.class).isSelected());
        assertEquals("P105", text(reopenedPanel, "graph.repeatStopProperty").getText());
        assertEquals("Q36602", text(reopenedPanel, "graph.repeatStopEntity").getText());
        assertEquals("Q37517 Q36602 Q35409", text(reopenedPanel, "graph.repeatValueOrder").getText());
    }

    @Test void theEditorAuthorsPositionHolderPositionHolderAsTwoGraphSteps() {
        GeneratedProjectModel model = model();
        model.addClass(new GeneratedClassModel("Person"));
        PopulationSelection positions = new PopulationSelection("PositionsForHistory");
        positions.className("Position");
        positions.instanceQids(List.of("Q1", "Q2"));
        model.addSelection(positions);
        GraphConstraintsPanel panel = graphPanel(model);

        text(panel, "graph.edgeProperty").setText("P39");
        named(panel, "graph.edgeDirection", JComboBox.class).setSelectedIndex(1);
        named(panel, "graph.targetUse", JComboBox.class).setSelectedItem(
                GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY);
        button(panel, "Add node to path").doClick();

        text(panel, "graph.edgeProperty").setText("P39");
        named(panel, "graph.edgeDirection", JComboBox.class).setSelectedIndex(0);
        named(panel, "graph.targetUse", JComboBox.class).setSelectedItem(
                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION);
        named(panel, "graph.admissionPopulation", JComboBox.class)
                .setSelectedItem("PositionsForHistory");
        button(panel, "Apply graph").doClick();

        assertEquals(2, graph(model).nextNodes().size());
        assertEquals(GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY,
                graph(model).nextNodes().getFirst().use());
        assertEquals(GraphTraversalDirection.INCOMING,
                graph(model).nextNodes().getFirst().directionFromPrevious());
        assertEquals(GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                graph(model).nextNodes().getLast().use());
        assertEquals(GraphTraversalDirection.OUTGOING,
                graph(model).nextNodes().getLast().directionFromPrevious());
        assertEquals("PositionsForHistory", graph(model).nextNodes().getLast()
                .admissionPopulationSelection());
        assertEquals(3, named(panel, "graph.evidenceList", JList.class).getVisibleRowCount());
        assertEquals(3, named(panel, "graph.testsList", JList.class).getVisibleRowCount());
    }

    /** Apply writes the drafted node into the path; the draft then IS that node. A second
     *  Apply — or the flush every Save performs — must rewrite it, not append a copy. */
    @Test void applyingTheSameDraftTwiceKeepsOneNode() {
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);

        text(panel, "graph.edgeProperty").setText("P39");
        button(panel, "Apply graph").doClick();
        button(panel, "Apply graph").doClick();
        panel.applyPendingEdits();

        assertEquals(1, graph(model).nextNodes().size());
        assertEquals(1, named(panel, "graph.nodes", JList.class).getModel().getSize(),
                "the draft path must not collect a copy that makes every later Apply fail");
    }

    /** History's boundary graph outputs Position, which History imports. The output list
     *  left imported classes out, so loading fell back to the first class (Person) and the
     *  flush every Save performs wrote Person over the authored Position. */
    @Test void aSavedImportedOutputClassSurvivesASaveFlush() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.rootClass(new GeneratedClassModel("Person"));
        GeneratedClassModel position = new GeneratedClassModel("Position");
        position.importedFrom("Historical Positions");
        model.addClass(position);
        GeneratedClassModel graphClass = savedGraph(model, "Position");
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model);
        panel.edit(graphClass);

        panel.applyPendingEdits();

        assertEquals("Position",
                graphClass.graphSource().nextNodes().getFirst().populationClass());
    }

    /** A saved output the editor cannot show is shown as missing and never replaced by
     *  whichever class happens to be first: the flush refuses rather than rewriting it. */
    @Test void aSavedOutputClassTheEditorCannotShowIsNeverReplaced() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.rootClass(new GeneratedClassModel("Person"));
        GeneratedClassModel graphClass = savedGraph(model, "Vanished");
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model);
        panel.edit(graphClass);

        panel.applyPendingEdits();

        assertEquals("Vanished",
                graphClass.graphSource().nextNodes().getFirst().populationClass());
        assertTrue(named(panel, "graph.status", JLabel.class).getText()
                .contains("Vanished"), named(panel, "graph.status", JLabel.class).getText());
    }

    private static GeneratedClassModel savedGraph(GeneratedProjectModel model, String output) {
        GeneratedClassModel graphClass = new GeneratedClassModel("Boundary");
        graphClass.classKind(domain.config.ClassKind.GRAPH);
        graphClass.graphSource(new domain.config.GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode("Person",
                        GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(new GraphDiscoveryConfiguration.NextNode(
                        new GraphRelation("wikidata", "P39"), GraphTraversalDirection.OUTGOING,
                        GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION, output, null))));
        model.addClass(graphClass);
        return graphClass;
    }

    @Test void graphPropertiesUseTheAlreadyLoadedCatalogueLabels() {
        GraphConstraintsPanel panel = graphPanel(model());
        panel.propertyCache(() -> java.util.Map.of("P279",
                new wikidata.explore.WikidataProperty(
                        "P279", "subclass of", "", "", "")));

        text(panel, "graph.edgeProperty").setText("P279");

        assertEquals("── subclass of (P279) out ──▶",
                named(panel, "graph.edgeLabel", JLabel.class).getText());
    }

    @Test void aStoredGraphHasAnExplicitExecutionSeparateFromGeneration() {
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);
        panel.refresh();

        assertNotNull(button(panel, "Run graph"));
        assertTrue(!button(panel, "Run graph").isEnabled(),
                "a graph cannot run before it is saved and a runner is available");

        text(panel, "graph.edgeProperty").setText("P279");
        button(panel, "Apply graph").doClick();

        assertNotNull(graph(model));
        JLabel applied = named(panel, "graph.status", JLabel.class);
        assertTrue(applied.getText().contains("Run graph previews the output class"),
                applied.getText());

        panel.refresh();

        assertTrue(named(panel, "graph.status", JLabel.class).getText()
                        .contains("Run graph previews the output class"),
                "a graph read back from the model says it too");
    }

    /**
     * The graph is named by the class that declares it, and nothing else names it.
     *
     * <p>It used to carry a name of its own, which was at once the identity of its
     * annotation set — the result file is keyed by it — and a free-text field an editor
     * rewrote, so a run saved as PositionFilter came to sit beside a model calling
     * itself GraphConstraint with nothing able to notice.
     */
    @Test void theGraphIsNamedByTheClassThatDeclaresIt() {
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);
        text(panel, "graph.edgeProperty").setText("P279");

        button(panel, "Apply graph").doClick();

        GeneratedClassModel declaring = model.findClass("PositionGraph");
        assertEquals("PositionGraph",
                declaring.graphSource().configurationFor(declaring.className()).name());
        assertNotNull(find(panel, ClassHeaderEditor.class),
                "the class's own name editor is where a graph is named");
    }

    @Test void aCompletedGraphProducesOneOutputClassForLaterApplication() {
        GeneratedProjectModel model = model();
        model.name("Historical Positions");
        GraphConstraintsPanel panel = graphPanel(model);
        EntityRef accepted = EntityRef.wikidata("Q1");
        EntityRef review = EntityRef.wikidata("Q2");
        EntityRef rejected = EntityRef.wikidata("Q3");
        GraphEvidenceCondition evidence = new GraphEvidenceCondition(
                "Position evidence",
                List.of(GraphPath.direct(new GraphRelation("wikidata", "P1001"),
                        GraphTraversalDirection.OUTGOING)),
                List.of(new GraphRelationExists(
                        new GraphRelation("wikidata", "P17"),
                        GraphTraversalDirection.OUTGOING)),
                GraphEvidenceCondition.ReviewDisposition.INCLUDE_AND_REPORT);
        GraphDiscoveryConfiguration.NextNode configuration =
                new GraphDiscoveryConfiguration.NextNode(
                        new GraphRelation("wikidata", "P31"),
                        GraphTraversalDirection.INCOMING,
                        GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                        "Position", evidence);
        List<GraphEvidenceConditionResult> classifications = List.of(
                classified(accepted, GraphEvidenceConditionResult.Decision.ACCEPTED),
                classified(review, GraphEvidenceConditionResult.Decision.REVIEW),
                classified(rejected, GraphEvidenceConditionResult.Decision.REJECTED));
        GraphDiscoveryExecutor.NodeResult node = new GraphDiscoveryExecutor.NodeResult(
                1, configuration, null, List.of(accepted, review, rejected),
                List.of(accepted), List.of(rejected), List.of(review), classifications,
                List.of(), List.of(), List.of());
        ConfiguredGraphDiscoveryQuery.Result result =
                new ConfiguredGraphDiscoveryQuery.Result(
                        new GraphDiscoveryExecutor.Result(List.of(), List.of(node)),
                        java.util.Map.of(), 0);

        ProcessWorkflowResults<GraphDiscoveryResultStore.Artifact> results =
                panel.graphResults(result, "PositionValidity");
        GraphDiscoveryResultStore.Artifact artifact = results.resultDecision().get();

        assertEquals("Position", artifact.outputClass());
        assertEquals(List.of("Q1", "Q2"), artifact.acceptedCandidates().stream()
                        .map(domain.runtime.WikidataDynamicObject::getIdentifier).toList(),
                "Review is included because the authored policy says INCLUDE_AND_REPORT");
        assertEquals("Apply result", results.applyVerb());
        assertNull(button(panel, "Create population selection…"));
        assertEquals("data/wikidata/historicalpositions/positionvalidity.graph.snapshot.json",
                GraphDiscoveryResultStore.destination(
                        "Historical Positions", "PositionValidity").getPath());
    }

    @Test void aRepeatingGraphWithAnUnavailableStartHasNoApplyAction() {
        var source = EntityRef.wikidata("Q1");
        var output = new GraphDiscoveryConfiguration.NextNode(
                new GraphRelation("wikidata", "P171"), GraphTraversalDirection.OUTGOING,
                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION, "Position", null,
                List.of(), GraphDiscoveryConfiguration.PopulationOperation.ADD, true);
        var node = new GraphDiscoveryExecutor.NodeResult(
                1, output, null, List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(source));
        var result = new ConfiguredGraphDiscoveryQuery.Result(
                new GraphDiscoveryExecutor.Result(List.of(source), List.of(node)),
                java.util.Map.of("Q1", "Unavailable start"), 1);

        var view = graphPanel(model()).graphResults(result, "Ancestors");

        assertTrue(view.summary().contains("Unavailable start (Q1)"));
        assertNull(view.resultDecision());
        assertTrue(view.tabs().stream().allMatch(tab -> tab.selectionActions().isEmpty()));
    }

    @Test void graphAnnotationsReferenceCandidatesAndManualDecisionsOverrideInclusion() {
        EntityRef accepted = EntityRef.wikidata("Q1");
        EntityRef rejected = EntityRef.wikidata("Q2");
        GraphDiscoveryConfiguration.NextNode output = new GraphDiscoveryConfiguration.NextNode(
                new GraphRelation("wikidata", "P31"), GraphTraversalDirection.OUTGOING,
                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION, "Position", null);
        GraphDiscoveryExecutor.NodeResult node = new GraphDiscoveryExecutor.NodeResult(
                1, output, null, List.of(accepted, rejected), List.of(accepted),
                List.of(rejected), List.of(), List.of(), List.of(), List.of(), List.of());
        ConfiguredGraphDiscoveryQuery.Result result = new ConfiguredGraphDiscoveryQuery.Result(
                new GraphDiscoveryExecutor.Result(List.of(), List.of(node)),
                java.util.Map.of("Q1", "One", "Q2", "Two"), 2);

        GraphDiscoveryResultStore.Artifact artifact =
                GraphDiscoveryResultStore.artifact("Project", "PositionValidity", result);
        var firstAnnotation = artifact.instances().getFirst();
        var firstCandidate = artifact.candidates().getFirst();
        assertTrue(firstAnnotation.get(GraphDiscoveryResultStore.ANNOTATED_INSTANCE)
                == firstCandidate);
        assertTrue(firstCandidate.get(GraphDiscoveryResultStore.GRAPH_ANNOTATION)
                == firstAnnotation);
        assertEquals(List.of("Q1"), artifact.acceptedCandidates().stream()
                .map(domain.runtime.WikidataDynamicObject::qid).toList());

        GraphDiscoveryResultStore.manualDecision(artifact.instances().get(1), "Accepted");
        GraphDiscoveryResultStore.manualDecision(firstAnnotation, "Rejected");
        assertEquals(List.of("Q2"), artifact.acceptedCandidates().stream()
                .map(domain.runtime.WikidataDynamicObject::qid).toList());

        ProcessWorkflowResults<GraphDiscoveryResultStore.Artifact> shown =
                graphPanel(model()).graphResults(result, "PositionValidity");
        assertEquals(List.of("All — 2 total", "Accepted — 1 total",
                        "Review — 0 total", "Rejected — 1 total"),
                shown.tabs().stream().map(ProcessWorkflowResults.Tab::title).toList());
        assertTrue(shown.tabs().stream().allMatch(tab -> tab.selectionActions().size() == 3));
    }

    @Test void aRejectedBoundaryAnnotationNamesItsPopulationWithoutInventingWitnessText() {
        EntityRef root = EntityRef.wikidata("Q1");
        EntityRef boundary = EntityRef.wikidata("Q2");
        GraphRelation relation = new GraphRelation("wikidata", "P39");
        GraphDiscoveryConfiguration.NextNode output = new GraphDiscoveryConfiguration.NextNode(
                relation, GraphTraversalDirection.OUTGOING,
                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Position", null, List.of(),
                GraphDiscoveryConfiguration.PopulationOperation.ADD, false,
                "PositionsForHistory");
        GraphEvidenceConditionResult classification = new GraphEvidenceConditionResult(
                GraphEvidenceConditionResult.Decision.REJECTED, boundary,
                "Population PositionsForHistory",
                GraphEvidenceCondition.ReviewDisposition.EXCLUDE_AND_REPORT,
                List.of(), List.of(), List.of(), List.of(),
                "Not in PositionsForHistory");
        GraphTraversalStep traversal = new GraphTraversalStep("step-1", "Position",
                "Position", "Position.P39", relation,
                GraphTraversalDirection.OUTGOING, GraphExpansionPolicy.NONE);
        GraphDiscoveryExecutor.NodeResult node = new GraphDiscoveryExecutor.NodeResult(
                1, output, traversal, List.of(boundary), List.of(), List.of(boundary),
                List.of(), List.of(classification),
                List.of(new GraphEdge(root, relation, boundary, "Q1$P39")),
                List.of(), List.of());
        ConfiguredGraphDiscoveryQuery.Result result = new ConfiguredGraphDiscoveryQuery.Result(
                new GraphDiscoveryExecutor.Result(List.of(root), List.of(node)),
                java.util.Map.of("Q1", "Starting position", "Q2", "Boundary position"), 2);

        var annotation = GraphDiscoveryResultStore
                .artifact("History", "PositionExpansion", result).instances().getFirst();

        assertEquals("Rejected", annotation.get(GraphDiscoveryResultStore.GRAPH_DECISION));
        assertEquals("Population PositionsForHistory", annotation.get("Condition"));
        assertEquals("Not in PositionsForHistory", annotation.get("Reason"));
        assertEquals(List.of("Q1"), annotation.get(GraphDiscoveryResultStore.REACHED_FROM));
        assertEquals(null, annotation.get("Traversal witnesses"),
                "the path is graph execution data, not evidence for this decision");
        JPanel decoration = (JPanel) GraphResultPresentation.decoration(annotation);
        assertEquals("● Rejected", ((JLabel) decoration.getComponent(0)).getText());
        assertEquals("Reason: Not in PositionsForHistory",
                ((JLabel) decoration.getComponent(1)).getText());
    }

    @Test void modelKindDoesNotDisableAReadyGraphConstraint() {
        GeneratedProjectModel model = model();
        model.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        graphClass(model, "PositionGraph").graphSource(source("P279"));
        GraphConstraintsPanel panel = graphPanel(model);
        domain.runtime.WikidataDynamicObject position =
                new domain.runtime.WikidataDynamicObject("Q4164871", "Position");
        position.type("Position");
        panel.graphInstances(ignored -> List.of(position));
        panel.setProcessRunner(new SwingProcessRunner(null, null, null));
        panel.refresh();

        assertTrue(button(panel, "Run graph").isEnabled(),
                "graph readiness is determined by the graph and its input, not project kind");
    }

    @Test void graphDiscoveryUsesTheSharedPlanRunningResultsWorkflow() throws Exception {
        Path workbench = Path.of("src/main/java/domain/workbench");
        assertTrue(Files.readString(workbench.resolve("modelbuilder/ui/GraphConstraintsPanel.java"))
                .contains("GraphRunWorkflow.action("));
        assertTrue(Files.readString(workbench.resolve("unified/ui/UnifiedWorkbenchPanel.java"))
                .contains("GraphRunWorkflow.action("));

        var project = model();
        var graph = savedGraph(project, "Position");
        project.addClass(new GeneratedClassModel("Person"));
        var person = new WikidataDynamicObject("Q1", "Person Q1");
        person.type("Person");
        var action = GraphRunWorkflow.action(project, graph, List.of(person),
                GraphDiscoveryResultStore.destination(project.name(), graph.className()),
                new GraphRunWorkflow.ResultHandling("Apply result", "Close", "",
                        () -> null, ignored -> { }, () -> { }));
        var plan = action.plan();
        assertEquals(List.of("Graph", "Scope"), plan.tabs().stream().map(tab -> tab.title()).toList());
        assertTrue(plan.tabs().getFirst().initiallySelected());
        assertNotNull(plan.tabs().getFirst().content());
        assertFalse(plan.pipelineVisible(), "the one-step pipeline repeats the graph plan");
        assertEquals("https://www.wikidata.org/wiki/Q1", action.valueLinker().apply("Q1"));
    }

    @Test void executionPlanDrawsTraversalEvidenceAndTestEdges() throws Exception {
        GeneratedProjectModel model = model();
        model.rootClass().seedQids().add("Q4164871");
        GraphConstraintsPanel panel = graphPanel(model);
        text(panel, "graph.edgeProperty").setText("P279");
        text(panel, "graph.evidenceProperty").setText("P1001");
        button(panel, "Add evidence relation").doClick();
        text(panel, "graph.testProperty").setText("P576");
        button(panel, "Add evidence test").doClick();
        button(panel, "Apply graph").doClick();

        GraphViewModel graph = GraphRunWorkflow.graphPlanModel(model, model.findClass("PositionGraph"));

        assertEquals(List.of("Position", "Position", "Evidence entity",
                        "Has a value"),
                graph.nodes().stream().map(GraphViewModel.Node::label).toList());
        assertEquals(List.of("P279 out", "P1001 out", "P576 out"),
                graph.edges().stream().map(GraphViewModel.Edge::label).toList());

        GraphDiscoveryPlanDiagram diagram = new GraphDiscoveryPlanDiagram(graph,
                "Undecidable nodes continue and are reported in Review.");
        diagram.setSize(diagram.getPreferredSize());
        BufferedImage image = new BufferedImage(diagram.getWidth(), diagram.getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        diagram.printAll(graphics);
        graphics.dispose();
        Path artifact = Path.of("target/ui-artifacts/graph-execution-plan.png");
        Files.createDirectories(artifact.getParent());
        ImageIO.write(image, "png", artifact.toFile());
    }

    @Test void theRunPlanSeparatesLoadedFactsFromRepeatedWork() throws Exception {
        GeneratedProjectModel model = model();
        model.name("Test");
        model.rootClass().seedQids().add("Q4164871");
        GraphConstraintsPanel panel = graphPanel(model);
        text(panel, "graph.edgeProperty").setText("P31");
        button(panel, "Apply graph").doClick();

        DynamicViewable summary = GraphRunWorkflow.graphSummary(model, model.findClass("PositionGraph"),
                List.of(), GraphDiscoveryResultStore.destination(model.name(), "PositionGraph"));

        assertEquals("Load saved answers from the persistent graph cache; download only missing answers",
                summary.get("Adjacency facts"));
        assertEquals("Repeat locally from the loaded graph facts",
                summary.get("Classification"));
        assertEquals("Fetch again; labels are not stored in the graph cache",
                summary.get("Labels"));
        assertEquals("Review the reached candidates. Save the kept annotations with the project.",
                summary.get("Results"));
        assertEquals("data/wikidata/test/positiongraph.graph.snapshot.json",
                summary.get("Results file"),
                "the annotation set is keyed by the class name, so a rename moves it");
        assertEquals("PositionGraph", summary.get("Annotation set"));
        renderArtifact(new Card(summary,
                        ViewConfig.of(DynamicViewable.class), false),
                "graph-run-loaded-and-repeated-work.png");
    }

    @Test void resultTabsGiveEveryEntityToObjectviewsVirtualizedRenderer() {
        List<EntityRef> entities = java.util.stream.IntStream.rangeClosed(1, 1_001)
                .mapToObj(value -> EntityRef.wikidata("Q" + value)).toList();
        ConfiguredGraphDiscoveryQuery.Result result =
                new ConfiguredGraphDiscoveryQuery.Result(
                        new GraphDiscoveryExecutor.Result(List.of(), List.of()),
                        java.util.Map.of(), 0);

        ProcessWorkflowResults.Tab<Void> tab = GraphConstraintsPanel.resultTab(
                "Accepted", entities, result, "Position");

        assertEquals("Accepted — 1001 total", tab.title());
        assertEquals(1_001, tab.cards().size(),
                "objectview virtualizes the complete result; this producer must not truncate it");
    }

    @Test void completeGraphResultUsesTheOrdinaryTransformappDomainWriter()
            throws Exception {
        EntityRef start = EntityRef.wikidata("Q1");
        EntityRef accepted = EntityRef.wikidata("Q2");
        EntityRef rejected = EntityRef.wikidata("Q3");
        GraphDiscoveryExecutor.NodeResult node = new GraphDiscoveryExecutor.NodeResult(
                1, outputNode("Position"), new domain.datasource.graph.GraphTraversalStep(
                        "step", "Start", "Position", "Graph",
                        new GraphRelation("wikidata", "P31"),
                        GraphTraversalDirection.OUTGOING,
                        domain.datasource.graph.GraphExpansionPolicy.CURATED),
                List.of(accepted, rejected), List.of(accepted), List.of(rejected),
                List.of(), List.of(rejected(rejected, "Kind", "No kind matched")),
                List.of(), List.of(), List.of());
        ConfiguredGraphDiscoveryQuery.Result result =
                new ConfiguredGraphDiscoveryQuery.Result(
                        new GraphDiscoveryExecutor.Result(List.of(start), List.of(node)),
                        java.util.Map.of("Q1", "Root", "Q2", "Kept", "Q3", "Dropped"), 3);
        java.util.concurrent.atomic.AtomicReference<String> savedName =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<java.util.Collection<? extends objectview.Viewable>>
                savedMembers = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<domain.DomainModel> savedDomain =
                new java.util.concurrent.atomic.AtomicReference<>();

        GraphDiscoveryResultStore.save("History", result, (name, members, schema) -> {
            savedName.set(name);
            savedMembers.set(members);
            savedDomain.set(schema);
            return "saved";
        });

        assertEquals("History", savedName.get());
        assertEquals(2, savedMembers.get().size(),
                "the output candidates are persisted as annotations");
        assertEquals(List.of("History"),
                savedDomain.get().servedTypes());
        assertEquals(List.of("Q2", "Q3"), savedMembers.get().stream()
                .map(domain.runtime.WikidataDynamicObject.class::cast)
                .map(domain.runtime.WikidataDynamicObject::getIdentifier).toList(),
                "saved graph members use their ordinary Wikidata identity");
        assertTrue(savedMembers.get().stream()
                .map(domain.runtime.WikidataDynamicObject.class::cast)
                .map(objectview.field.FieldSet::of)
                .allMatch(fields -> fields.read(domain.provenance.InstanceSources.FIELD)
                        instanceof java.util.List<?> sources && sources.size() == 1),
                "every saved graph member has the normal Wikidata source field");
        objectview.field.FieldRef savedSource = savedDomain.get()
                .fieldSchema("History").fields().stream()
                .filter(field -> domain.provenance.InstanceSources.FIELD.equals(field.name()))
                .findFirst().orElseThrow();
        assertEquals(objectview.field.FieldRole.PROVENANCE, savedSource.role(),
                "the artificial class model, not only its instances, declares the source");
        assertTrue(savedSource.reference());
        assertEquals(List.of("Accepted", "Review", "Rejected"),
                savedDomain.get().valueSelection("History",
                        objectview.field.FieldPath.parse("Graph decision")).values());
        List<String> decisions = savedMembers.get().stream()
                .map(domain.runtime.WikidataDynamicObject.class::cast)
                .map(value -> String.valueOf(value.get("Graph decision"))).toList();
        assertEquals(List.of("Accepted", "Rejected"), decisions);
    }

    @Test void graphResultsAreAppliedToTheProjectAndSavedOnlyWithTheProject()
            throws Exception {
        EntityRef start = EntityRef.wikidata("Q1");
        GraphDiscoveryConfiguration.NextNode output = new GraphDiscoveryConfiguration.NextNode(
                new GraphRelation("wikidata", "P31"), GraphTraversalDirection.OUTGOING,
                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION, "Position", null);
        GraphDiscoveryExecutor.NodeResult node = new GraphDiscoveryExecutor.NodeResult(
                1, output, null, List.of(start), List.of(start), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of());
        ConfiguredGraphDiscoveryQuery.Result result =
                new ConfiguredGraphDiscoveryQuery.Result(
                        new GraphDiscoveryExecutor.Result(List.of(), List.of(node)),
                        java.util.Map.of("Q1", "Root"), 1);
        GraphDiscoveryResultStore.Artifact artifact =
                GraphDiscoveryResultStore.artifact(
                        "Historical Positions", "History", result);

        assertEquals(List.of("History"), artifact.model().servedTypes());
        assertEquals("Root", artifact.instances().getFirst().getDisplayName());
        assertEquals("Q1", artifact.instances().getFirst().getIdentifier());
        assertNotNull(artifact.model().fieldSchema("History")
                .field(domain.provenance.InstanceSources.FIELD));
        ProcessWorkflowResults.Tab<GraphDiscoveryResultStore.Artifact> preview =
                GraphRunWorkflow.artifactTab("All", artifact, null);
        ProcessWorkflowResults.Card<GraphDiscoveryResultStore.Artifact> card =
                preview.cards().getFirst();
        assertTrue(card.view() == artifact.candidates().getFirst(),
                "the result is about the exact referenced Position candidate");
        JPanel decoration = (JPanel) card.decoration().get();
        assertEquals("● Accepted", ((JLabel) decoration.getComponent(0)).getText());
        preview.selectionActions().stream()
                .filter(action -> action.label().equals("Reject selection"))
                .findFirst().orElseThrow().apply().accept(List.of(card.view()));
        assertEquals("Rejected", artifact.instances().getFirst()
                .get(GraphDiscoveryResultStore.MANUAL_DECISION),
                "an action on the Position card edits its graph annotation");
        JPanel overridden = (JPanel) card.decoration().get();
        assertEquals("Manual decision: Rejected",
                ((JLabel) overridden.getComponent(1)).getText());
        assertNotNull(objectview.field.FieldSet.of(preview.shapeSample(),
                        artifact.model().fieldSchema("Position"))
                .field(domain.provenance.InstanceSources.FIELD),
                "the Position keeps the ordinary Wikidata source link");
        assertEquals("Save graph annotations \"History\" for \"Historical Positions\" "
                        + "with 1 instance and their field model to data/wikidata/"
                        + "historicalpositions/history.graph.snapshot.json.",
                GraphConstraintsPanel.saveDescription(artifact));
        GeneratedProjectModel owner = model();
        owner.name("Historical Positions");
        ProcessWorkflowResults<GraphDiscoveryResultStore.Artifact> results =
                graphPanel(owner).graphResults(result, "History");
        assertEquals("Apply result", results.applyVerb());
        assertTrue(results.resultConfirmation().isBlank(),
                "graph results have no separate persistence action");
    }

    @Test void rejectedNodesAreGroupedByTheirRecordedRejectionReason()
            throws Exception {
        EntityRef first = EntityRef.wikidata("Q1");
        EntityRef second = EntityRef.wikidata("Q2");
        EntityRef third = EntityRef.wikidata("Q3");
        List<GraphEvidenceConditionResult> classifications = List.of(
                rejected(first, "Jurisdiction kind", "No configured kind matched"),
                rejected(second, "Jurisdiction kind", "No configured kind matched"),
                rejected(third, "Entity kind", "The entity is a list"));
        GraphDiscoveryExecutor.NodeResult node = new GraphDiscoveryExecutor.NodeResult(
                1, outputNode("Position"), null, List.of(first, second, third), List.of(),
                List.of(first, second, third), List.of(), classifications,
                List.of(), List.of(), List.of());
        ConfiguredGraphDiscoveryQuery.Result result =
                new ConfiguredGraphDiscoveryQuery.Result(
                        new GraphDiscoveryExecutor.Result(List.of(), List.of(node)),
                        java.util.Map.of("Q1", "First", "Q2", "Second", "Q3", "Third"),
                        3);

        ProcessWorkflowResults.Tab<Void> tab =
                GraphConstraintsPanel.rejectedResultTab(node, result);

        assertEquals("Rejected — 3 total", tab.title());
        assertEquals(2, tab.cards().size());
        DynamicViewable unmatched = (DynamicViewable) tab.cards().getFirst().view();
        assertEquals("No configured kind matched", unmatched.getDisplayName());
        assertEquals("Jurisdiction kind", unmatched.get("Condition"));
        assertEquals(2, unmatched.get("Count"));
        @SuppressWarnings("unchecked")
        List<DynamicViewable> members =
                (List<DynamicViewable>) unmatched.get("Rejected nodes");
        assertEquals(List.of("First", "Second"),
                members.stream().map(DynamicViewable::getDisplayName).toList());

        renderArtifact(new Card(unmatched,
                        ViewConfig.of(DynamicViewable.class), false),
                "rejected-nodes-grouped-by-reason.png");
    }

    private static GraphEvidenceConditionResult rejected(
            EntityRef node, String condition, String reason) {
        return new GraphEvidenceConditionResult(
                GraphEvidenceConditionResult.Decision.REJECTED, node, condition,
                GraphEvidenceCondition.ReviewDisposition.INCLUDE_AND_REPORT,
                List.of(), List.of(), List.of(), List.of(), reason);
    }

    private static GraphEvidenceConditionResult classified(
            EntityRef node, GraphEvidenceConditionResult.Decision decision) {
        return new GraphEvidenceConditionResult(
                decision, node, "Position evidence",
                GraphEvidenceCondition.ReviewDisposition.INCLUDE_AND_REPORT,
                List.of(), List.of(), List.of(), List.of(), decision.name());
    }

    @Test void aGraphThatCannotStartExplainsTheConfigurationFailureInADialog() {
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);
        text(panel, "graph.edgeProperty").setText("P31");
        button(panel, "Apply graph").doClick();

        List<String> dialog = new ArrayList<>();
        panel.errorDialog((title, message) -> {
            dialog.add(title);
            dialog.add(message);
        });
        panel.setProcessRunner(new SwingProcessRunner(null, null, null));

        button(panel, "Run graph").doClick();

        assertEquals(List.of("Graph discovery failed",
                "No loaded Position instance has a Wikidata source QID"), dialog);
        assertTrue(named(panel, "graph.status", JLabel.class).getText()
                .contains("No loaded Position instance"));
    }

    @Test void evidenceRequiresBothTheRelationAndItsTest() {
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);
        panel.refresh();
        text(panel, "graph.edgeProperty").setText("P279");
        text(panel, "graph.evidenceProperty").setText("P1001");
        button(panel, "Add evidence relation").doClick();

        button(panel, "Apply graph").doClick();

        assertNull(graph(model));
        assertTrue(named(panel, "graph.status", JLabel.class).getText()
                .contains("both an evidence relation and an evidence test"));
    }

    @Test void clearingTheDraftNeverRemovesTheSavedGraph() {
        // Every other control here builds a draft, and the panel says so. Clearing the
        // draft touches the controls only; removing the graph is a separate, named act.
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);
        panel.refresh();
        text(panel, "graph.edgeProperty").setText("P279");
        button(panel, "Apply graph").doClick();
        assertNotNull(graph(model));

        button(panel, "Clear draft").doClick();
        button(panel, "Apply graph").doClick();

        assertNotNull(graph(model),
                "neither clearing the draft nor re-applying it may delete the graph");
    }

    /**
     * A graph constraint is removed where every class is removed.
     *
     * <p>This editor had a Remove of its own, because the graph was the project's single
     * configuration rather than a class. A second, kind-specific delete beside the one
     * that already exists is exactly the exception a general construct is meant to
     * retire.
     */
    @Test void removingAGraphClassIsRemovingAClass() {
        GeneratedProjectModel model = model();
        GraphConstraintsPanel panel = graphPanel(model);
        text(panel, "graph.edgeProperty").setText("P279");
        button(panel, "Apply graph").doClick();
        assertNotNull(graph(model));

        assertNull(button(panel, "Remove discovery graph"),
                "the graph editor offers no delete of its own");

        model.removeClass(model.findClass("PositionGraph"));

        assertNull(model.findClass("PositionGraph"));
        assertTrue(model.graphClasses().isEmpty());
    }

    @Test void graphConstraintsEditedAndThenLeftAreStillSavedWithTheDomain() {
        GeneratedProjectModel model = model();
        model.rootClass().seedQids().add("Q4164871");
        graphClass(model, "PositionGraph");
        ModelSourceWorkbenchPanel workbench = new ModelSourceWorkbenchPanel(model);
        workbench.edit(model.findClass("PositionGraph"));
        GraphConstraintsPanel panel = find(workbench, GraphConstraintsPanel.class);
        text(panel, "graph.edgeProperty").setText("P279");

        // Clicking any other node is what used to lose the draft: the graph editor was
        // flushed only while its own section was still selected.
        workbench.edit(model.rootClass());
        workbench.applyEdits();

        assertNotNull(graph(model),
                "constraints left by selecting another node must still reach the model");
        assertEquals("P279", graph(model).nextNodes()
                .getFirst().property().relationId());
    }

    @Test void choosingOnlyAStartClassSavesItAndSaysWhatIsStillMissing() {
        // Reported: the start class was changed to PositionDiscoveryStart, Apply was
        // pressed, the domain saved and ModelBuilder restarted — and the section still
        // showed Position. Apply had taken the emptied-draft branch, which is the REMOVE
        // gesture, and reported "No discovery graph configured" while throwing the choice
        // away. The combo always has a selection, so a start class can never be the blank
        // that makes a draft empty; the missing edge is.
        GeneratedProjectModel model = model();
        GeneratedClassModel start = new GeneratedClassModel("PositionDiscoveryStart");
        start.seedQids().add("Q4164871");
        model.addClass(start);
        GraphConstraintsPanel panel = graphPanel(model);
        panel.refresh();

        selectClass(panel, "PositionDiscoveryStart");
        button(panel, "Apply graph").doClick();

        assertNotNull(graph(model),
                "the start class is a decision of its own and must be kept");
        assertEquals("PositionDiscoveryStart", graph(model)
                .startNode().qidSourceClass());
        assertTrue(graph(model).nextNodes().isEmpty(),
                "no edge was given, so the graph has no traversal yet");
        assertTrue(status(panel).contains("Add the property connecting the two nodes"),
                "Apply must still say what the graph needs, was: " + status(panel));
        assertFalse(button(panel, "Run graph").isEnabled(),
                "a graph with no edge traverses nothing and cannot run");
    }

    @Test void anEmptiedDraftIsIncompleteRatherThanADeletion() {
        // The path list makes removal an explicit node action. Applying the resulting
        // empty path keeps the chosen start; removing the graph class remains the only
        // way to remove the graph construct itself.
        GeneratedProjectModel model = model();
        model.rootClass().seedQids().add("Q4164871");
        graphClass(model, "PositionGraph").graphSource(source("P279"));
        GraphConstraintsPanel panel = graphPanel(model);
        panel.refresh();

        button(panel, "Remove selected node").doClick();
        button(panel, "Apply graph").doClick();

        assertNotNull(graph(model),
                "an emptied draft must not delete the graph behind it");
        assertTrue(graph(model).nextNodes().isEmpty());
        assertTrue(status(panel).contains("Add the property"), status(panel));
    }

    @Test void loadingADomainInPlaceKeepsItsGraphThroughTheNextSave() {
        // Loading reuses the model INSTANCE: the frame detaches the editors, copies the
        // new domain's contents in, and the next save flushes whatever the panels hold.
        // An emptied draft is how a graph is REMOVED, so a graph editor still showing the
        // previous domain's blank draft would delete the graph the load just brought in.
        GeneratedProjectModel model = model();
        ModelSourceWorkbenchPanel workbench = new ModelSourceWorkbenchPanel(model);

        GeneratedProjectModel loaded = model();
        loaded.rootClass().seedQids().add("Q4164871");
        graphClass(loaded, "PositionGraph").graphSource(source("P279"));

        workbench.abandonEdits();
        model.copyContentsFrom(loaded);
        workbench.applyEdits();

        assertNotNull(graph(model),
                "the loaded domain's graph must survive the first save after loading");
        assertEquals("P279", graph(model).nextNodes()
                .getFirst().property().relationId());
    }

    @Test void savingADomainWithNoGraphDoesNotInventOne() {
        // The start-class combo always carries a selection, so a flush that applied the
        // panel's default state would store a start node naming whichever class is
        // first — configuration the modeller never authored, written by a save.
        GeneratedProjectModel model = model();
        model.addClass(new GeneratedClassModel("PositionType"));
        graphClass(model, "PositionGraph");
        ModelSourceWorkbenchPanel workbench = new ModelSourceWorkbenchPanel(model);
        workbench.edit(model.findClass("PositionGraph"));

        workbench.edit(model.rootClass());
        workbench.applyEdits();

        assertNull(graph(model),
                "a save must not author a discovery graph nobody asked for");
    }

    @Test void aStartClassSurvivesSavingTheDomainAndReopeningTheSection() throws Exception {
        // Reported twice: pick PositionDiscoveryStart, Apply, save the domain, restart —
        // and the section shows Position again, the first class in the list.
        GeneratedProjectModel model = model();
        model.name("historicalpositions");
        model.addClass(new GeneratedClassModel("PositionType"));
        GeneratedClassModel start = new GeneratedClassModel("PositionDiscoveryStart");
        start.seedQids().add("Q4164871");
        model.addClass(start);

        graphClass(model, "PositionGraph");
        ModelSourceWorkbenchPanel workbench = new ModelSourceWorkbenchPanel(model);
        workbench.edit(model.findClass("PositionGraph"));
        GraphConstraintsPanel panel = find(workbench, GraphConstraintsPanel.class);
        selectClass(panel, "PositionDiscoveryStart");
        button(panel, "Apply graph").doClick();
        // Leaving the section and saving is the flush that used to lose the draft.
        workbench.edit(model.rootClass());
        workbench.applyEdits();

        java.io.File file = java.io.File.createTempFile("graph-start", ".model.json");
        file.deleteOnExit();
        new domain.config.GeneratedProjectModelStore().save(
                domain.build.DomainSave.persistedModel(model), file);
        GeneratedProjectModel reloaded =
                new domain.config.GeneratedProjectModelStore().load(file);

        assertEquals("PositionDiscoveryStart",
                graph(reloaded).startNode().qidSourceClass(),
                "the saved file must carry the chosen start class");

        ModelSourceWorkbenchPanel reopenedWorkbench = new ModelSourceWorkbenchPanel(reloaded);
        reopenedWorkbench.edit(reloaded.findClass("PositionGraph"));
        GraphConstraintsPanel reopened =
                find(reopenedWorkbench, GraphConstraintsPanel.class);

        assertTrue(named(reopened, "graph.startInput", JComboBox.class).getSelectedItem()
                        .toString().startsWith("Class: PositionDiscoveryStart"),
                "reopening the section must show the saved start class, not the first one");
    }

    private static String status(Container root) {
        return named(root, "graph.status", JLabel.class).getText();
    }

    private static void selectClass(Container root, String className) {
        JComboBox<?> box = named(root, "graph.startInput", JComboBox.class);
        for (int i = 0; i < box.getItemCount(); i++) {
            if (box.getItemAt(i).toString().startsWith("Class: " + className + " ·")) {
                box.setSelectedIndex(i);
                return;
            }
        }
        throw new AssertionError(className + " is not offered as a start class");
    }

    private static domain.config.GraphClassSource source(String pid) {
        return new domain.config.GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode(
                        "Position", GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(new GraphDiscoveryConfiguration.NextNode(
                        new GraphRelation("wikidata", pid),
                        GraphTraversalDirection.OUTGOING,
                        GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY, "", null)));
    }

    @Test void abandoningEditsStopsAGraphFollowingIntoTheNextDomain() {
        // The project model INSTANCE is reused when a domain is loaded in place, so a
        // panel still holding the previous domain's graph would flush it into the new one.
        GeneratedProjectModel model = model();
        model.rootClass().seedQids().add("Q4164871");
        graphClass(model, "PositionGraph");
        ModelSourceWorkbenchPanel workbench = new ModelSourceWorkbenchPanel(model);
        workbench.edit(model.findClass("PositionGraph"));
        text(find(workbench, GraphConstraintsPanel.class), "graph.edgeProperty")
                .setText("P279");

        workbench.abandonEdits();
        model.findClass("PositionGraph").graphSource(null);
        workbench.applyEdits();

        assertNull(graph(model),
                "an abandoned draft belongs to the domain that was closed, not the next one");
    }

    @Test void theSavedDomainIsNamedByWhatTheInstancesAreStampedWith() throws Exception {
        // The artifact carries the graph constraint's name and stamps every instance
        // with it. Passing a name to the write as well let the two come apart: rows
        // typed one way inside a domain called another, with nothing to object.
        EntityRef start = EntityRef.wikidata("Q1");
        EntityRef accepted = EntityRef.wikidata("Q2");
        GraphDiscoveryExecutor.NodeResult node = new GraphDiscoveryExecutor.NodeResult(
                1, outputNode("Position"), new domain.datasource.graph.GraphTraversalStep(
                        "step", "Start", "Position", "Graph",
                        new GraphRelation("wikidata", "P31"),
                        GraphTraversalDirection.OUTGOING,
                        domain.datasource.graph.GraphExpansionPolicy.CURATED),
                List.of(accepted), List.of(accepted), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of());
        ConfiguredGraphDiscoveryQuery.Result result =
                new ConfiguredGraphDiscoveryQuery.Result(
                        new GraphDiscoveryExecutor.Result(List.of(start), List.of(node)),
                        java.util.Map.of("Q1", "Root", "Q2", "Kept"), 2);
        GraphDiscoveryResultStore.Artifact artifact =
                GraphDiscoveryResultStore.artifact("PositionLineage", result);
        java.util.concurrent.atomic.AtomicReference<String> savedName =
                new java.util.concurrent.atomic.AtomicReference<>();

        GraphDiscoveryResultStore.save(artifact, (name, members, schema) -> {
            savedName.set(name);
            return "saved";
        });

        assertEquals("PositionLineage", artifact.type());
        assertEquals(artifact.type(), savedName.get(),
                "the write asks the artifact rather than being told a second time");
        assertEquals(List.of("PositionLineage"),
                artifact.instances().stream().map(
                        domain.runtime.WikidataDynamicObject::typeName)
                        .distinct().toList(),
                "and the instances carry that same name");
    }

    @Test void theRealSaveWritesBesideTheProjectAndRegistersNothing(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        // The write and the registry entry are what this method exists to produce, and a
        // writer stand-in exercised neither. The annotations must land beside the project
        // that produced them, and be listed for TransformApp WITHOUT being served: the
        // quiz web app serves every registered dataset, and a record of a classification
        // run — Step, Decision, witnesses — is not quiz content.
        EntityRef start = EntityRef.wikidata("Q1");
        EntityRef accepted = EntityRef.wikidata("Q2");
        GraphDiscoveryExecutor.NodeResult node = new GraphDiscoveryExecutor.NodeResult(
                1, outputNode("Position"), new domain.datasource.graph.GraphTraversalStep(
                        "step", "Start", "Position", "Graph",
                        new GraphRelation("wikidata", "P31"),
                        GraphTraversalDirection.OUTGOING,
                        domain.datasource.graph.GraphExpansionPolicy.CURATED),
                List.of(accepted), List.of(accepted), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of());
        ConfiguredGraphDiscoveryQuery.Result result =
                new ConfiguredGraphDiscoveryQuery.Result(
                        new GraphDiscoveryExecutor.Result(List.of(start), List.of(node)),
                        java.util.Map.of("Q1", "Root", "Q2", "Kept"), 2);
        GraphDiscoveryResultStore.Artifact artifact = GraphDiscoveryResultStore.artifact(
                "Historical Positions", "PositionValidity", result);
        java.io.File registryFile = root.resolve("datasets.json").toFile();

        GraphDiscoveryResultStore.save(artifact, dataset.DomainStorage.in(root.toFile()));

        java.io.File written = root.resolve("historicalpositions")
                .resolve("positionvalidity.graph.snapshot.json").toFile();
        assertTrue(written.isFile(),
                "the annotations live beside the project that produced them");
        assertTrue(java.nio.file.Files.readString(written.toPath())
                .contains("PositionValidity"),
                "and the instances carry the graph constraint's name");

        assertFalse(registryFile.isFile(),
                "the annotations are part of the project that produced them, not a "
                        + "dataset of their own: a row would list a second copy of what "
                        + "the project's instances already carry, under a second name");
    }

    /** A node that says it produces a class population, which is what makes it the
     *  graph's output. Omitting it is what made the store guess from a label. */
    private static domain.datasource.graph.GraphDiscoveryConfiguration.NextNode outputNode(
            String populationClass) {
        return new domain.datasource.graph.GraphDiscoveryConfiguration.NextNode(
                new GraphRelation("wikidata", "P31"),
                GraphTraversalDirection.OUTGOING,
                domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                populationClass, null);
    }

    private static ConfiguredGraphDiscoveryQuery.Result resultFor(String outputClass) {
        EntityRef start = EntityRef.wikidata("Q1");
        EntityRef accepted = EntityRef.wikidata("Q2");
        GraphDiscoveryExecutor.NodeResult node = new GraphDiscoveryExecutor.NodeResult(
                1, outputNode(outputClass), new domain.datasource.graph.GraphTraversalStep(
                        "step", "Start", outputClass, "Graph",
                        new GraphRelation("wikidata", "P31"),
                        GraphTraversalDirection.OUTGOING,
                        domain.datasource.graph.GraphExpansionPolicy.CURATED),
                List.of(accepted), List.of(accepted), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of());
        return new ConfiguredGraphDiscoveryQuery.Result(
                new GraphDiscoveryExecutor.Result(List.of(start), List.of(node)),
                java.util.Map.of("Q1", "Root", "Q2", "Kept"), 2);
    }

    /** The editor opens on a GRAPH class, the way every other kind editor does. */
    private static GraphConstraintsPanel graphPanel(GeneratedProjectModel model) {
        GeneratedClassModel graphClass = model.findClass("PositionGraph") == null
                ? graphClass(model, "PositionGraph") : model.findClass("PositionGraph");
        GraphConstraintsPanel panel = new GraphConstraintsPanel(model);
        panel.edit(graphClass);
        return panel;
    }

    private static GeneratedClassModel graphClass(
            GeneratedProjectModel model, String name) {
        GeneratedClassModel graphClass = model.findClass(name);
        if (graphClass == null) {
            graphClass = new GeneratedClassModel(name);
            model.addClass(graphClass);
        }
        graphClass.classKind(domain.config.ClassKind.GRAPH);
        return graphClass;
    }

    /** The graph the project's one graph class declares. */
    private static domain.config.GraphClassSource graph(
            GeneratedProjectModel model) {
        GeneratedClassModel graphClass = model.findClass("PositionGraph");
        return graphClass == null ? null : graphClass.graphSource();
    }

    /** A holder whose saved-result reads cannot reach the real data directory. */
    private static GraphResults results(GeneratedProjectModel model) {
        return new GraphResults(model, dataset.DomainStorage.in(
                new java.io.File(System.getProperty("java.io.tmpdir"), "no-graph-results")));
    }

    private static GeneratedProjectModel model() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.rootClass(new GeneratedClassModel("Position"));
        return model;
    }

    private static JTextComponent text(Container root, String name) {
        return named(root, name, JTextComponent.class);
    }

    private static JButton button(Container root, String label) {
        for (Component child : root.getComponents()) {
            if (child instanceof JButton button && label.equals(button.getText())) return button;
            if (child instanceof Container nested) {
                JButton found = button(nested, label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static <T extends Component> T named(Container root, String name, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child) && name.equals(child.getName())) return type.cast(child);
            // An id editor holds its configuration in a text it does not paint (#404).
            if (child instanceof TextBackedEditor backed && type.isInstance(backed.storage())
                    && name.equals(backed.storage().getName())) {
                return type.cast(backed.storage());
            }
            if (child instanceof Container nested) {
                try { return named(nested, name, type); }
                catch (AssertionError ignored) { }
            }
        }
        throw new AssertionError("No " + type.getSimpleName() + " named " + name);
    }

    private static <T extends Component> T find(Container root, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof Container nested) {
                T found = findOrNull(nested, type);
                if (found != null) return found;
            }
        }
        throw new AssertionError("No " + type.getSimpleName());
    }

    private static <T extends Component> T findOrNull(Container root, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof Container nested) {
                T found = findOrNull(nested, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void layoutTree(Container root) {
        root.doLayout();
        for (Component child : root.getComponents()) {
            if (child instanceof Container nested) layoutTree(nested);
        }
    }

    private static void renderArtifact(Card card, String name) throws Exception {
        int height = Math.max(300, card.getPreferredSize().height);
        BufferedImage image = new BufferedImage(900, height,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        SwingUtilities.invokeAndWait(() -> {
            card.setSize(image.getWidth(), image.getHeight());
            layoutTree(card);
            card.printAll(graphics);
        });
        graphics.dispose();
        Path artifact = Path.of("target/ui-artifacts", name);
        Files.createDirectories(artifact.getParent());
        ImageIO.write(image, "png", artifact.toFile());
    }
}
