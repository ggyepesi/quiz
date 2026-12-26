package domain.workbench.unified.ui;

import domain.workbench.ui.FieldReadingMenus;

import dataset.DomainStorage;
import domain.build.GraphDiscoveryResultStore;
import domain.build.GraphResults;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.compile.transform.SelfReferenceLedger;
import domain.config.BuildOperation;
import domain.config.ClassConfigurationProjection;
import domain.config.ClassKind;
import domain.config.GraphClassSource;
import domain.config.ClassPopulationMode;
import domain.transform.pipeline.ui.FilterGroupsPanel;
import objectview.field.FieldPath;
import objectview.render.GroupMembersView;
import objectview.viewconfig.ViewConfigEditor;
import domain.config.FieldCardinality;
import domain.config.FieldConfigurationProjection;
import domain.config.FieldSourceType;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.DatasourceModelFixture;
import domain.config.GeneratedProjectModelStore;
import domain.config.ImportedGraphInputs;
import domain.config.ModelImport;
import domain.config.ModelImportResolver;
import domain.config.PopulationSelection;
import domain.config.TransformationClassSource;
import domain.config.TransformationStep;
import domain.curation.CorrectionsSidecar;
import domain.curation.CurationStaging;
import domain.curation.Curatable;
import domain.curation.IdentityLinks;
import domain.curation.ManualCuration;
import domain.datasource.schema.FieldType;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryState;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.constraint.GraphRelationReaches;
import domain.persistence.DatasetRegistry;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.FilterOperator;
import domain.transform.app.DomainCatalog;
import domain.transform.pipeline.ui.TransformationConfigurationEditor;
import domain.transform.ui.ProjectBacking;
import domain.workbench.modelbuilder.ui.SingleRootClassModelPanel;
import domain.workbench.execution.ui.QueryObjectResultPanel;
import domain.workbench.execution.ui.RunSection;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.ConfigurationTreePanel;
import domain.workbench.ui.WorkbenchActionResultNavigator;
import domain.workbench.ui.WorkbenchResultViews;
import objectview.view.SearchableView;
import process.swing.DetachablePanel;
import wikidata.FakeWikidataSparqlClient;
import wikidata.api.FakeWikidataApiClient;
import wikidata.api.WikidataApiClient;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import work.QueryContext;
import work.WorkflowRecorder;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JSplitPane;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTree;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import domain.config.OnDemandFields;
import domain.workbench.ui.DatasourceOperationForm;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnifiedWorkbenchPanelTest {
    @TempDir Path root;

    @Test void partOfPreviewIsAvailableFromTheLoadedMythologyCharacterScope() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModelStore().load(
                Path.of("../data/wikidata/mythology/mythology.model.json").toFile());
        var character = new WikidataDynamicObject("Q23034982", "Philemon");
        character.type("Character");
        var episode = new WikidataDynamicObject("Q1", "Episode");
        episode.type("Episode");
        var run = new ProjectSave.Run(List.of(character, episode), List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, run, null, List.of()), storage).write();
        var domain = DomainCatalog.modelBacked(storage).getFirst().opener().open();

        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(domain)) {
                selectAction(workbench, "Classes");
                var classes = find(workbench.transformView(), JPanel.class,
                        panel -> "transform.classes".equals(panel.getName()));
                var types = find(classes, JComboBox.class, combo -> "view.class".equals(combo.getName()));
                var preview = find(classes, JButton.class,
                        button -> "transform.previewPartOfGroups".equals(button.getName()));
                types.setSelectedItem("Character");
                assertTrue(preview.isVisible());
                assertTrue(preview.isEnabled());
                types.setSelectedItem("Episode");
                assertFalse(preview.isVisible());
            }
        });
    }

    @Test void runsTheSelectedGraphAndKeepsAnnotationsOnlyWhenAsked() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = positionGraphProject();
        var graph = model.findClass("PositionGraph");
        var member = new WikidataDynamicObject("Q1", "Position Q1");
        member.type("Position");
        var run = new ProjectSave.Run(List.of(member), List.of(), null, model);
        var previousCandidate = new WikidataDynamicObject("Q2", "Previous position Q2");
        previousCandidate.type("Position");
        var previous = new WikidataDynamicObject("Q2", "Previous position Q2");
        previous.type(graph.className());
        previous.put(GraphDiscoveryResultStore.ANNOTATED_INSTANCE, previousCandidate);
        previous.put(GraphDiscoveryResultStore.GRAPH_DECISION, "Accepted");
        GraphDiscoveryResultStore.manualDecision(previous, "Accepted");
        var graphResults = new GraphResults(model, storage);
        graphResults.record(graph, new GraphDiscoveryResultStore.Artifact(model.name(), graph.className(),
                "Position", List.of(previous), List.of(previousCandidate), new SnapshotDomain(List.of(previous),
                        GraphDiscoveryResultStore.fieldGraph(graph.className(), "Position", List.of(previous)))));
        ProjectSave.plan(new ProjectSave.Input(model, run, null, graphResults.all()), storage).write();
        var snapshot = storage.snapshotFile(model.name()).toPath();
        var before = Files.readString(snapshot);
        var graphFile = GraphDiscoveryResultStore.destination(storage, model.name(), graph.className());
        var beforeGraph = Files.readString(graphFile.toPath());
        var opened = DomainCatalog.modelBacked(storage).getFirst().opener().open();
        var backing = opened.capability(ProjectBacking.class);
        var requests = new AtomicInteger();
        var api = new WikidataApiClient("test") {
            @Override public PartialStatements getStatementsByPropertyPartial(
                    List<String> qids, List<String> pids, BatchLog log,
                    StatementBatchCommitter committer) throws Exception {
                assertEquals(List.of("Q1"), qids, "the graph starts from the open project's loaded instances");
                var statements = Map.of("P31", Map.of("Q1", List.of(
                        new ApiStatement("Q1$P31", "Q2", Map.of()))));
                requests.incrementAndGet();
                committer.commit(qids, statements);
                return new PartialStatements(statements, 0, List.of());
            }
            @Override public PartialEntities getEntitiesBestEffort(
                    List<String> qids, List<String> pids,
                    java.util.Collection<wikidata.api.FactDemand.EntityMetadata> metadata, BatchLog log) {
                return new PartialEntities(Map.of(), 0, List.of());
            }
            @Override public Map<String, ApiEntity> getEntities(
                    List<String> qids, List<String> pids,
                    java.util.Collection<wikidata.api.FactDemand.EntityMetadata> metadata, BatchLog log) {
                return Map.of();
            }
        };
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        var previousCard = new AtomicReference<objectview.Viewable>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(opened,
                    new SwingQuerySession(WikidataAccess.of(new FakeWikidataSparqlClient(), api).bind()));
            panel.set(workbench);
            workbench.showSaveSuccess(false);
            workbench.persistenceConfirmation(message -> message.contains(graphFile.getPath()));
            selectAction(workbench, "Run graph");
            var plan = find(workbench, JButton.class, b -> "Plan graph run".equals(b.getText()));
            assertFalse(plan.isEnabled(), "ordinary classes do not run as graphs");
            find(workbench, SingleRootClassModelPanel.class, unused -> true)
                    .selectClass(backing.projectModel().findClass(graph.className()));
            plan.doClick();
            assertEquals(0, requests.get(), "the shared plan only inspects the inputs");
            find(workbench, JButton.class, b -> "Execute".equals(b.getText())).doClick();
        });
        try {
            var workbench = panel.get();
            await(() -> hasButton(workbench, "Keep annotations"), "the graph did not finish");
            SwingUtilities.invokeAndWait(() -> {
                find(workbench, JButton.class, b -> "Close without keeping annotations".equals(b.getText())).doClick();
                assertTrue(backing.unsavedModelChanges().isEmpty());
                selectAction(workbench, "Review graph decisions");
                find(workbench, JButton.class, b -> "Load graph annotations".equals(b.getText())).doClick();
            });
            await(() -> descendants(workbench).filter(QueryObjectResultPanel.class::isInstance)
                    .map(QueryObjectResultPanel.class::cast)
                    .anyMatch(view -> view.displayedObjectsByType().containsKey(graph.className())),
                    "closing the run left the previous saved graph available");
            assertEquals(beforeGraph, Files.readString(graphFile.toPath()));
            SwingUtilities.invokeAndWait(() -> {
                workbench.onInstancesShown(ignored -> { });
                startLoadingInstances(workbench);
            });
            await(() -> workbench.instancesView().displayedObjectsByType().containsKey("Position"),
                    "the saved instances window did not load");
            SwingUtilities.invokeAndWait(() -> {
                assertFalse(workbench.instancesView().displayedObjectsByType().containsKey(graph.className()));
                selectAction(workbench, "Review graph decisions");
                previousCard.set(find(workbench, QueryObjectResultPanel.class,
                        view -> view.displayedObjectsByType().containsKey(graph.className()))
                        .displayedObjectsByType().get(graph.className()).getFirst());
                selectAction(workbench, "Run graph");
                find(workbench, JButton.class, b -> "Plan graph run".equals(b.getText())).doClick();
                find(workbench, JButton.class, b -> "Execute".equals(b.getText())).doClick();
            });
            await(() -> hasButton(workbench, "Keep annotations"), "the second graph run did not finish");
            SwingUtilities.invokeAndWait(() -> {
                assertTrue(actionNode(workbench, "Accepted — 1 total (1)") != null);
                find(workbench, JButton.class, b -> "Keep annotations".equals(b.getText())).doClick();
            });
            await(() -> descendants(workbench).filter(QueryObjectResultPanel.class::isInstance)
                            .map(QueryObjectResultPanel.class::cast)
                            .flatMap(view -> view.displayedObjectsByType()
                                    .getOrDefault(graph.className(), List.of()).stream())
                            .anyMatch(card -> card != previousCard.get()),
                    "keeping a new graph must replace the old cards in Build review");
            SwingUtilities.invokeAndWait(() -> find(workbench, JLabel.class,
                    label -> "Graph annotations have unsaved changes".equals(label.getText())));
            assertEquals(beforeGraph, Files.readString(graphFile.toPath()),
                    "keeping the annotations changes only the open project");
            SwingUtilities.invokeAndWait(() ->
                    find(workbench, JButton.class, b -> "Save domain…".equals(b.getText())).doClick());
            awaitSaved(workbench);
            assertEquals(2, requests.get());
            var saved = new GraphResults(backing.projectModel(), storage)
                    .restore(backing.projectModel().findClass(graph.className()), ignored -> { });
            assertEquals(java.util.Set.of("Q2"), saved.acceptedIdentities());
            assertEquals("Accepted", saved.instances().getFirst().get(GraphDiscoveryResultStore.MANUAL_DECISION));
            assertFalse(saved.applied(), "the kept annotation result is ready for the build's Apply step");
            assertEquals(before, Files.readString(snapshot));
        } finally {
            SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    private static boolean hasButton(Component panel, String caption) {
        return descendants(panel).filter(JButton.class::isInstance).map(JButton.class::cast)
                .anyMatch(button -> caption.equals(button.getText()));
    }

    @Test void aNewProjectCanChooseASharedDatasourceMethodBeforeItsFirstSave() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        DatasourceModelFixture.copyTo(storage);
        var draft = new GeneratedProjectModel();
        draft.name("New river project");
        draft.rootClass().className("River");
        var map = draft.rootClass().addField("openMap", domain.datasource.schema.FieldType.MAP_VIEW,
                domain.config.FieldCardinality.SINGLE);
        map.mapping().productionKind(domain.config.FieldProductionKind.ON_DEMAND);

        var domain = DomainCatalog.newWorkingProject(draft, storage);
        var model = domain.capability(ProjectBacking.class).projectModel();
        assertTrue(model.imports().isEmpty());
        assertEquals("Datasources", model.datasourceMethod("natural-earth", "river").owner().importedFrom());
        assertFalse(storage.modelFile(draft.name()).exists());
        assertFalse(storage.snapshotFile(draft.name()).exists());
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(domain)) {
                var configuration = find(workbench, domain.workbench.configuration.ui.ProjectConfigurationPanel.class,
                        ignored -> true);
                configuration.selectConstruct(OnDemandFields.declared(model, model.rootClass()).getFirst());
                var form = find(workbench, JComponent.class,
                        panel -> "modelbuilder.field.on-demand".equals(panel.getName()));
                var methods = find(form, JComboBox.class, combo -> "domain.datasource.operation".equals(combo.getName()));
                assertTrue(methods.isEnabled());
                var choices = IntStream.range(0, methods.getItemCount()).mapToObj(methods::getItemAt)
                        .map(DatasourceOperationForm.Choice.class::cast).toList();
                var river = choices.stream().filter(choice -> "natural-earth".equals(choice.provider().id())
                        && "river".equals(choice.operation().id())).findFirst().orElseThrow();
                assertTrue(choices.stream().anyMatch(choice -> "constellation".equals(choice.operation().id())));
                methods.setSelectedItem(river);
                assertNotNull(find(form, JComboBox.class,
                        combo -> "domain.datasource.parameter.countryLinksField".equals(combo.getName())));
                assertNotNull(find(form, JComboBox.class,
                        combo -> "domain.datasource.parameter.background".equals(combo.getName())));
                assertNotNull(find(form, JCheckBox.class,
                        checkbox -> "domain.datasource.parameter.placeNames".equals(checkbox.getName())));
            }
        });
    }

    @Test void datasourceModelOpensItsDeclarationsWithoutAnInstanceSnapshot() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        DatasourceModelFixture.copyTo(storage);

        var entry = DomainCatalog.runBacked(storage).stream()
                .filter(item -> item.name().equals("Datasources")).findFirst().orElseThrow();
        var domain = entry.opener().open();
        var model = domain.capability(ProjectBacking.class).projectModel();
        assertTrue(model.isModel());
        assertTrue(model.classes().isEmpty());
        assertTrue(domain.instances().isEmpty());
        assertFalse(storage.snapshotFile("Datasources").exists());
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(domain)) {
                var tree = find(workbench, JTree.class,
                        candidate -> candidate.getModel().getRoot().toString().equals("Datasources"));
                assertTrue(tree.getSelectionPath().toString().contains("Datasource classes"));
                var configuration = find(workbench, domain.workbench.configuration.ui.ProjectConfigurationPanel.class,
                        ignored -> true);
                configuration.selectConstruct(model.datasourceMethod("natural-earth", "country"));
                var declaration = find(workbench, JComponent.class,
                        panel -> "datasource.declaration".equals(panel.getName()));
                assertNotNull(find(declaration, JLabel.class,
                        label -> "NaturalEarth.country(Text isoCode, …)".equals(label.getText())));
                assertNotNull(find(declaration, JLabel.class,
                        label -> "ISO country code".equals(label.getText())));
                for (String option : List.of("Default extent", "Background", "Place names")) {
                    assertNotNull(find(declaration, JLabel.class, label -> option.equals(label.getText())));
                }
            }
        });
    }

    @Test void openingAnExecutionProjectMakesItsInstancesAvailableWithoutAnotherLoad() throws Exception {
        var saved = open();
        var storage = DomainStorage.in(root.toFile());
        var domain = DomainCatalog.runBacked(storage).getFirst().opener().open();
        var holder = new AtomicReference<UnifiedWorkbenchPanel>();
        var shown = new AtomicReference<UnifiedWorkbenchPanel.InstancesShown>();
        SwingUtilities.invokeAndWait(() -> holder.set(new UnifiedWorkbenchPanel(domain)));
        var workbench = holder.get();
        try {
            SwingUtilities.invokeAndWait(() -> {
                workbench.onInstancesShown(shown::set);
                selectAction(workbench, "Saved instances");
                var show = find(workbench, JButton.class, button -> "load.instances.show".equals(button.getName()));
                assertTrue(show.isEnabled(), "the navigator already loaded the saved run");
                show.doClick(0);
            });
            await(() -> workbench.instancesView().displayedObjectsByType().containsKey("EgyptianDeity"),
                    "Show instances did not render the run that opened with the project");
            assertEquals(new UnifiedWorkbenchPanel.InstancesShown(
                    "Saved instances (1) — " + storage.snapshotFile(saved.working().name()).getName(), true),
                    shown.get());
        } finally {
            SwingUtilities.invokeAndWait(workbench::close);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void aSavedConfigurationCanBeOpenedAndPlannedWithoutAnInstanceSnapshot(boolean registered)
            throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Egyptian Gods");
        model.rootClass().className("EgyptianDeity");
        model.rootClass().seedQids().add("Q47534");
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var modelFile = storage.modelFile(model.name());
        var snapshot = storage.snapshotFile(model.name());
        new GeneratedProjectModelStore().save(model, modelFile);
        if (registered) {
            var registry = new DatasetRegistry();
            var row = new DatasetRegistry.Dataset();
            row.name(model.name());
            row.key(DomainStorage.key(model.name()));
            row.modelPath(modelFile.getAbsolutePath());
            row.snapshotPath(snapshot.getAbsolutePath());
            registry.upsert(row);
            registry.save(storage.registryFile());
        }

        var entries = DomainCatalog.runBacked(storage);
        assertEquals(1, entries.size());
        assertEquals(model.name(), entries.getFirst().name());
        assertTrue(entries.getFirst().loadDescription().contains("No saved instances"));
        var domain = entries.getFirst().opener().open();
        assertTrue(domain.instances().isEmpty());
        assertEquals(model.name(), domain.capability(ProjectBacking.class).projectName());
        assertNull(domain.capability(DomainCatalog.SavedRun.class));
        assertTrue(DomainCatalog.modelBacked(storage).isEmpty(),
                "snapshot consumers still require instances");
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(domain)) {
                selectAction(workbench, "Build project");
                var plan = find(workbench, JButton.class, button -> "Plan build".equals(button.getText()));
                assertTrue(plan.isEnabled());
                plan.doClick(0);
                assertTrue(hasButton(workbench, "Execute"), "the first Build can be planned");
                var tabs = find(workbench, JTabbedPane.class, pane -> pane.indexOfTab("Configuration graph") >= 0);
                var steps = java.util.stream.IntStream.range(0, tabs.getTabCount())
                        .filter(index -> tabs.getTitleAt(index).startsWith("Steps"))
                        .mapToObj(tabs::getComponentAt).findFirst().orElseThrow();
                assertTrue(descendants(steps).filter(JTextArea.class::isInstance).map(JTextArea.class::cast)
                        .anyMatch(text -> text.getText().contains("It stops for an unresolved review conflict")),
                        "the Steps tab contains the build stop conditions");
            }
        });
        assertFalse(snapshot.exists(), "opening and planning must not build or save anything");
    }

    private static GeneratedProjectModel positionGraphProject() {
        var model = new GeneratedProjectModel();
        model.name("Offices");
        var positions = model.getOrCreateClass("Position");
        model.rootClass(positions);
        var graph = model.getOrCreateClass("PositionGraph");
        graph.classKind(ClassKind.GRAPH);
        graph.graphSource(new GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode("Position", "",
                        GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(new GraphDiscoveryConfiguration.NextNode(new GraphRelation("wikidata", "P31"),
                        GraphTraversalDirection.OUTGOING, GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                        "Position", null))));
        return model;
    }

    private static GeneratedProjectModel projectImportingGraph(DomainStorage storage,
            GeneratedProjectModel shared) throws Exception {
        shared.name("Shared Graph");
        shared.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        new GeneratedProjectModelStore().save(shared, storage.modelFile(shared.name()));
        var project = new GeneratedProjectModel();
        project.name("Offices");
        project.rootClass().className("ProjectScope");
        project.addImport(new ModelImport(shared.name(), List.of("PositionGraph")));
        return ModelImportResolver.resolve(project, name -> shared);
    }

    @Test void applyingLocalGraphInputsInvalidatesThePlanAndSavesTheInputs() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var shared = positionGraphProject();
        var graph = shared.findClass("PositionGraph");
        var old = graph.graphSource().nextNodes().getFirst();
        var rank = new GraphRelation("wikidata", "P105");
        var species = EntityRef.wikidata("Q7432");
        var subspecies = EntityRef.wikidata("Q68947");
        graph.graphSource().nextNodes(List.of(new GraphDiscoveryConfiguration.NextNode(
                old.property(), old.directionFromPrevious(), old.use(), old.populationClass(), null,
                List.of(), old.populationOperation(), true, "", "",
                new GraphRelationReaches(rank, GraphTraversalDirection.OUTGOING, subspecies),
                List.of(species, subspecies))));
        var model = projectImportingGraph(storage, shared);
        var initial = new ImportedGraphInputs(graph.declarationId(), graph.graphSource().startNode(),
                model.findClass("Position").declarationId(), subspecies);
        model.bindImportedGraphInputs(initial);
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.RUN_GRAPH_CONSTRAINT,
                graph.declarationId()), new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var modelFile = storage.modelFile(model.name());
        var store = new GeneratedProjectModelStore();
        store.save(model, modelFile);

        var open = DomainCatalog.runBacked(storage).stream()
                .filter(entry -> model.name().equals(entry.name())).findFirst().orElseThrow().opener();
        var domain = open.open();
        var backing = domain.capability(ProjectBacking.class);
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                var workbench = new UnifiedWorkbenchPanel(domain);
                panel.set(workbench);
                workbench.showSaveSuccess(false);
                workbench.persistenceConfirmation(message -> true);
                selectAction(workbench, "Build project");
                find(workbench, JButton.class, b -> "Plan build".equals(b.getText())).doClick();
                find(workbench, JButton.class, b -> "Execute".equals(b.getText()));
                find(workbench, SingleRootClassModelPanel.class, unused -> true)
                        .selectClass(backing.projectModel().findClass(graph.className()));
                var settings = find(workbench, ConfigurationTreePanel.class,
                        tree -> "modelbuilder.graph.configuration.tree".equals(tree.tree().getName()));
                selectGraphSection(settings, "start");
                assertTrue(find(settings, JButton.class, b -> "Edit local graph inputs…".equals(b.getText()))
                        .isEnabled());
                var editor = descendants(workbench)
                        .filter(c -> c.getClass().getSimpleName().equals("GraphConstraintsPanel"))
                        .findFirst().orElseThrow();
                try {
                    // This is the Apply handler after the modal input form returns.
                    var apply = editor.getClass().getDeclaredMethod("applyImportedInputs", ImportedGraphInputs.class);
                    apply.setAccessible(true);
                    apply.invoke(editor, new ImportedGraphInputs(graph.declarationId(),
                            initial.start(), initial.startClassId(), species));
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
                assertEquals(List.of("Local graph inputs for PositionGraph"), backing.unsavedModelChanges());
                assertFalse(hasButton(workbench, "Execute"), "the open plan used the old inputs");
                find(workbench, JButton.class, b -> "Save domain…".equals(b.getText())).doClick();
            });
            awaitSaved(panel.get());
            var reopened = open.open().capability(ProjectBacking.class).projectModel();
            assertEquals(species, reopened.findClass(graph.className())
                    .graphSource().nextNodes().getFirst().repeatStop().entity());
            var source = store.load(storage.modelFile(shared.name()));
            assertEquals(subspecies, source.findClass(graph.className())
                    .graphSource().nextNodes().getFirst().repeatStop().entity());
        } finally {
            if (panel.get() != null) SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void reviewSavesGraphDecisionsAndTheNextBuildAppliesThemInTheSameWindow(boolean imported) throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = imported ? projectImportingGraph(storage, positionGraphProject()) : positionGraphProject();
        var positions = model.findClass("Position");
        var graph = model.findClass("PositionGraph");
        assertEquals(imported, graph.isImported());
        var sourceGraphFile = GraphDiscoveryResultStore.destination(storage, "Shared Graph", graph.className());
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.APPLY_GRAPH_DECISIONS,
                graph.declarationId()), new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var members = List.of("Q1", "Q2").stream().map(qid -> {
            var member = new WikidataDynamicObject(qid, "Position " + qid);
            member.type("Position");
            return member;
        }).toList();
        var annotations = members.stream().map(member -> {
            var annotation = new WikidataDynamicObject(member.getIdentifier(), member.getDisplayName());
            annotation.type(graph.className());
            annotation.put(GraphDiscoveryResultStore.ANNOTATED_INSTANCE, member);
            annotation.put(GraphDiscoveryResultStore.GRAPH_DECISION, "Review");
            annotation.put(GraphDiscoveryResultStore.REVIEW_DISPOSITION, GraphDiscoveryResultStore.AWAIT_DECISION);
            annotation.put("Reason", "The graph needs stronger evidence");
            return annotation;
        }).toList();
        var graphs = new GraphResults(model, storage);
        graphs.record(graph, new GraphDiscoveryResultStore.Artifact(model.name(), graph.className(),
                positions.className(), annotations, members, new SnapshotDomain(annotations,
                        GraphDiscoveryResultStore.fieldGraph(graph.className(), positions.className(), annotations))));
        var run = new ProjectSave.Run(members, List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, run, null, graphs.all()), storage).write();

        var snapshot = storage.snapshotFile(model.name()).toPath();
        var graphFile = graphs.destination(graph).toPath();
        var before = Files.readString(snapshot);
        var beforeDecisions = Files.readString(graphFile);
        var open = DomainCatalog.modelBacked(storage).stream()
                .filter(entry -> model.name().equals(entry.name())).findFirst().orElseThrow().opener();
        var opened = open.open();
        var backing = opened.capability(ProjectBacking.class);
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(opened);
            panel.set(workbench);
            workbench.showSaveSuccess(false);
            workbench.persistenceConfirmation(message -> message.contains(graphFile.toString()));
            selectAction(workbench, "Build project");
            find(workbench, JButton.class, b -> "Plan build".equals(b.getText())).doClick();
            find(workbench, JButton.class, b -> "Execute".equals(b.getText())).doClick();
        });
        try {
            var workbench = panel.get();
            await(() -> actionNode(workbench, "Graph decisions") != null,
                    "the stopped build did not offer review");
            assertEquals(before, Files.readString(snapshot));
            SwingUtilities.invokeAndWait(() -> startLoadingInstances(workbench));
            await(() -> loadStatus(workbench).startsWith("2 saved instances loaded"),
                    "the project did not reload after the stopped build");
            await(() -> workbench.instancesView().displayedObjectsByType().containsKey("Position"),
                    "the standalone instances viewer did not load the saved positions");
            assertFalse(workbench.instancesView().displayedObjectsByType().containsKey(graph.className()));
            SwingUtilities.invokeAndWait(() -> {
                selectAction(workbench, "Graph decisions");
                find(workbench, JLabel.class, label -> ("Load " + graphFile).equals(label.getText()));
                find(workbench, JButton.class, b -> "Review PositionGraph".equals(b.getText())).doClick();
                var selected = find(workbench, SingleRootClassModelPanel.class, unused -> true)
                        .selectedUserObject();
                assertTrue(selected instanceof GeneratedClassModel current
                        && current.declarationId().equals(graph.declarationId())
                        && current != backing.projectModel().findClass(graph.className()));
            });
            await(() -> descendants(workbench).filter(QueryObjectResultPanel.class::isInstance)
                    .map(QueryObjectResultPanel.class::cast)
                    .anyMatch(view -> view.displayedObjectsByType().containsKey(graph.className())),
                    "the saved graph did not render");
            SwingUtilities.invokeAndWait(() -> {
                var view = find(workbench, QueryObjectResultPanel.class,
                        cards -> cards.displayedObjectsByType().containsKey(graph.className()));
                var tabs = find(view, JTabbedPane.class, t -> t.getTabCount() == 4);
                assertEquals(List.of("All (2)", "Accepted (0)", "Review (2)", "Rejected (0)"),
                        java.util.stream.IntStream.range(0, 4).mapToObj(tabs::getTitleAt).toList());
                var cards = view.displayedObjectsByType().get(graph.className());
                view.activeRenderContext().select(cards.stream().filter(c -> c.getIdentifier().equals("Q1"))
                        .findFirst().orElseThrow());
                find(view, JButton.class, b -> "Accept selection".equals(b.getText())).doClick();
                view.activeRenderContext().select(cards.stream().filter(c -> c.getIdentifier().equals("Q2"))
                        .findFirst().orElseThrow());
                find(view, JButton.class, b -> "Reject selection".equals(b.getText())).doClick();
                assertEquals("Review (2)", tabs.getTitleAt(2));
                find(workbench, JLabel.class, label -> "Graph annotations have unsaved changes".equals(label.getText()));
            });
            assertEquals(beforeDecisions, Files.readString(graphFile));
            SwingUtilities.invokeAndWait(() ->
                    find(workbench, JButton.class, b -> "Save domain…".equals(b.getText())).doClick());
            awaitSaved(workbench);
            assertEquals(before, Files.readString(snapshot));
            var savedModel = new GeneratedProjectModelStore().load(storage.modelFile(model.name()));
            var savedGraphs = new GraphResults(savedModel, storage);
            var saved = savedGraphs.restore(savedModel.findClass(graph.className()), ignored -> { });
            assertEquals(java.util.Set.of("Q1"), saved.acceptedIdentities());
            assertTrue(saved.awaitingDecision().isEmpty());
            SwingUtilities.invokeAndWait(() -> {
                selectAction(workbench, "Build project");
                find(workbench, JButton.class, b -> "Plan build".equals(b.getText())).doClick();
                find(workbench, JButton.class, b -> "Execute".equals(b.getText())).doClick();
            });
            await(() -> actionNode(workbench, "Instances (1)") != null,
                    "the build did not publish the accepted instance");
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("Build project", actionNode(workbench, graph.className()).getParent().toString());
                selectAction(workbench, graph.className());
                // The review opened before Save stays in the workbench's hidden result deck; the
                // Build's own result is the one on display.
                var view = find(workbench, QueryObjectResultPanel.class,
                        cards -> displayed(cards, workbench) && cards.displayedObjectsByType().containsKey(graph.className()));
                var tabs = find(view, JTabbedPane.class, t -> t.getTabCount() == 4);
                assertEquals(List.of("All (2)", "Accepted (1)", "Review (0)", "Rejected (1)"),
                        java.util.stream.IntStream.range(0, 4).mapToObj(tabs::getTitleAt).toList());
                var rejected = (objectview.view.SearchableView) tabs.getComponentAt(3);
                var rejectedCards = rejected.cardList().getVirtualList();
                var rejectedCard = rejectedCards.buildIfNeeded(rejectedCards.items().getFirst());
                find(rejectedCard, JLabel.class,
                        label -> "Reason: The graph needs stronger evidence".equals(label.getText()));
                find(rejectedCard, JLabel.class,
                        label -> "Manual decision: Rejected".equals(label.getText()));
            });
            assertEquals(List.of("Q1"), open.open().instancesOf("Position").stream()
                    .map(objectview.Viewable::getIdentifier).toList());
            if (imported) assertFalse(sourceGraphFile.exists(), "decisions belong to the importing project");
        } finally {
            SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    @Test void applyUpdatesThePlanInTheSameWindowBeforeSaveAndReopen() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Egyptian Gods");
        var deity = new GeneratedClassModel("EgyptianDeity");
        deity.seedQids().add("Q47534");
        var field = deity.addField("symbol", FieldType.TEXT, FieldCardinality.SINGLE);
        field.mapping().sourceType(FieldSourceType.WIKIPEDIA_INFOBOX);
        field.mapping().propertyPid("Rendered.Symbol");
        model.rootClass(deity);
        var anubis = new WikidataDynamicObject("Q47534", "Anubis");
        anubis.type("EgyptianDeity");
        anubis.enwikiTitle("Anubis");
        var run = new ProjectSave.Run(List.of(anubis), List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, run, null, List.of()), storage).write();

        Path modelPath = storage.modelFile(model.name()).toPath();
        Path snapshotPath = storage.snapshotFile(model.name()).toPath();
        String savedModel = Files.readString(modelPath);
        String savedSnapshot = Files.readString(snapshotPath);
        var choice = DomainCatalog.modelBacked(storage).getFirst();
        var opened = choice.opener().open();
        var working = opened.capability(ProjectBacking.class).projectModel();
        assertSame(working.findClass("EgyptianDeity"), working.rootClass());
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(opened);
            panel.set(workbench);
            find(workbench, SingleRootClassModelPanel.class, unused -> true).selectField(symbol(working));
            var plan = find(workbench, JTextArea.class, area -> "field.acquisition.plan".equals(area.getName()));
            var save = find(workbench, JButton.class, button -> "Save domain…".equals(button.getText()));
            assertTrue(save.isEnabled(), "Save is a complete action and is offered whenever idle");
            assertTrue(plan.getText().contains("Rendered.Symbol"), plan.getText());

            var tree = find(workbench, ConfigurationTreePanel.class,
                    candidate -> candidate.nodes().stream().anyMatch(
                            node -> FieldConfigurationProjection.PRIMARY.equals(node.detailKey())));
            assertSharedSourceDescription(tree, plan, "Rendered.Symbol");
            assertTrue(tree.selectDetail(FieldConfigurationProjection.PRIMARY));
            FieldReadingMenus.infoboxKeys(workbench).append("Rendered.Consort");
            assertTrue(plan.getText().contains("Rendered.Symbol"), plan.getText());
            assertTrue(workbench.hasUnappliedEdits());
            var apply = find(workbench, JButton.class, button -> "Apply field source".equals(button.getText()));
            assertTrue(apply.isEnabled());
            apply.doClick();
            assertTrue(plan.getText().contains("Rendered.Consort"), plan.getText());
            assertFalse(plan.getText().contains("Rendered.Symbol"), plan.getText());
            assertSharedSourceDescription(tree, plan, "Rendered.Consort");
            assertTrue(save.isEnabled());
        });
        try {
            assertEquals(savedModel, Files.readString(modelPath));
            panel.get().saveProject();
            assertTrue(Files.readString(modelPath).contains("Rendered.Consort"));
            assertEquals(savedSnapshot, Files.readString(snapshotPath));

            var reopened = choice.opener().open();
            assertEquals(1, reopened.memberRoots().size());
            var persisted = symbol(reopened.capability(ProjectBacking.class).projectModel());
            assertEquals("Rendered.Consort", persisted.mapping().propertyPid());
            SwingUtilities.invokeAndWait(() -> {
                try (var workbench = new UnifiedWorkbenchPanel(reopened)) {
                    find(workbench, SingleRootClassModelPanel.class, unused -> true).selectField(persisted);
                    var plan = find(workbench, JTextArea.class,
                            area -> "field.acquisition.plan".equals(area.getName()));
                    assertTrue(plan.getText().contains("Rendered.Consort"), plan.getText());
                }
            });
        } finally {
            SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    private static void assertSharedSourceDescription(
            ConfigurationTreePanel tree, JTextArea plan, String parameter) {
        var rows = List.of("Reads: English Wikipedia infobox value " + parameter,
                "Runs during: Generate, Enrich", "May change: fills the field");
        var captions = tree.nodes().stream().map(node -> node.caption()).toList();
        assertTrue(captions.containsAll(rows), captions.toString());
        assertTrue(plan.getText().lines().map(String::strip).toList().containsAll(rows), plan.getText());
    }

    /** #535: a construct is dirty when Apply would change the model. A transformation draft
     *  that was edited and then put back as it was asks nothing on leaving, saving or closing. */
    @Test void aRecipeEditThatIsReversedLeavesTheTransformationClean() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Positions");
        var input = new GeneratedClassModel("Position");
        input.seedQids().add("Q1");
        input.addField("holderCount", FieldType.NUMBER, FieldCardinality.SINGLE);
        input.addField("siteCount", FieldType.NUMBER, FieldCardinality.SINGLE);
        model.rootClass(input);
        var output = new GeneratedClassModel("SelectedPosition");
        output.baseClassName(input.className());
        output.populationMode(ClassPopulationMode.MATERIALIZED_TRANSFORM);
        var recipe = new TransformationClassSource();
        recipe.inputClassReference(input.declarationId(), input.className());
        recipe.addStep(TransformationStep.filter("holderCount", FilterOperator.GREATER_THAN, 0, null));
        recipe.addStep(TransformationStep.filter("siteCount", FilterOperator.GREATER_THAN, 2, null));
        output.transformationSource(recipe);
        model.addClass(output);
        var first = new WikidataDynamicObject("Q1", "First position");
        first.type(input.className());
        var run = new ProjectSave.Run(List.of(first), List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, run, null, List.of()), storage).write();
        var domain = DomainCatalog.modelBacked(storage).getFirst().opener().open();
        var working = domain.capability(ProjectBacking.class).projectModel().findClass(output.className());
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(domain)) {
                find(workbench, SingleRootClassModelPanel.class, unused -> true).selectClass(working);
                var recipeTree = find(workbench, ConfigurationTreePanel.class, tree -> tree.nodes().stream()
                        .anyMatch(node -> ClassConfigurationProjection.transformationStepIndex(node) == 1));
                var editor = find(workbench, TransformationConfigurationEditor.class, unused -> true);
                var up = find(editor, JButton.class, button -> "Move up".equals(button.getText()));
                Runnable selectSecond = () -> recipeTree.select(recipeTree.nodes().stream()
                        .filter(node -> ClassConfigurationProjection.transformationStepIndex(node) == 1)
                        .findFirst().orElseThrow().id());

                selectSecond.run();
                up.doClick();
                assertTrue(workbench.hasUnappliedEdits(), "a reordered recipe is a draft");
                selectSecond.run();
                up.doClick();
                assertFalse(workbench.hasUnappliedEdits(), "the original order is the applied recipe");
                workbench.unappliedDecision((construct, action) -> {
                    throw new AssertionError("a clean transformation asked: " + action);
                });
                boolean[] closed = {false};
                workbench.requestClose(confirmed -> closed[0] = confirmed);
                assertTrue(closed[0]);
            }
        });
        assertEquals(2, working.transformationSource().steps().size());
    }

    @Test void sizeFilterArrowsChangeTheThresholdAndCloseNamesTheUnsavedGroup() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Taxa");
        model.rootClass().className("Taxon");
        model.rootClass().seedQids().addAll(List.of("Q1", "Q2", "Q4"));
        model.rootClass().addField("ranks", FieldType.STRING, FieldCardinality.COLLECTION);
        var locality = new GeneratedClassModel("Locality");
        locality.seedQids().add("Q3");
        model.addClass(locality);
        var oneRank = new WikidataDynamicObject("Q1", "One rank");
        oneRank.type("Taxon");
        oneRank.put("ranks", List.of("species"));
        var twoRanks = new WikidataDynamicObject("Q2", "Two ranks");
        twoRanks.type("Taxon");
        twoRanks.put("ranks", List.of("division", "superclass"));
        var place = new WikidataDynamicObject("Q3", "Locality");
        place.type("Locality");
        var noRank = new WikidataDynamicObject("Q4", "No rank");
        noRank.type("Taxon");
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(oneRank, twoRanks, place, noRank), List.of(), null, model),
                null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name()).toPath();
        String originalSnapshot = Files.readString(snapshot);
        var domain = DomainCatalog.modelBacked(storage).getFirst().opener().open();

        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(domain)) {
                selectAction(workbench, "Classes");
                var classes = find(workbench.transformView(), JPanel.class,
                        panel -> "transform.classes".equals(panel.getName()));
                var classList = find(classes, JComboBox.class, combo -> "view.class".equals(combo.getName()));
                classList.setSelectedItem("Taxon");
                var fieldPicker = find(classes, ViewConfigEditor.class, unused -> true);
                var editField = find(classes, JButton.class, button -> "Edit field…".equals(button.getText()));
                // Edit field… is offered only for a field it can open, and says why otherwise.
                assertFalse(editField.isEnabled());
                assertEquals("Choose a field to edit its values.", editField.getToolTipText());
                fieldPicker.setSelectedPath(FieldPath.of("ranks"));
                assertTrue(editField.isEnabled(), editField.getToolTipText());
                assertEquals("Open Taxon.ranks in Curate field.", editField.getToolTipText());
                find(classes, JToggleButton.class, button -> "Present 2".equals(button.getText()));
                find(classes, JToggleButton.class, button -> "Missing 1".equals(button.getText())).doClick();
                assertEquals(List.of("Q4"), find(classes, SearchableView.class, unused -> true)
                        .cardList().getVirtualList().items().stream().map(objectview.Viewable::getIdentifier).toList());
                find(classes, JToggleButton.class, button -> "All 3".equals(button.getText())).doClick();
                assertFalse(descendants(classes).anyMatch(GroupMembersView.class::isInstance));
                selectAction(workbench, "Groups");
                var filters = find(workbench.transformView(), FilterGroupsPanel.class, unused -> true);
                find(filters, JLabel.class, label -> "Class: Taxon".equals(label.getText()));
                assertFalse(descendants(filters).anyMatch(ViewConfigEditor.class::isInstance));
                var groupView = find(filters, GroupMembersView.class, unused -> true);
                assertEquals(JSplitPane.VERTICAL_SPLIT,
                        find(groupView, JSplitPane.class, unused -> true).getOrientation());
                find(filters, JComboBox.class, combo -> "filter.operator".equals(combo.getName()))
                        .setSelectedItem(FilterOperator.SIZE_GREATER_THAN);
                var spinner = find(filters, JSpinner.class, value -> "filter.size".equals(value.getName()));
                assertNotNull(spinner);
                assertTrue(spinner.isVisible());
                assertFalse(find(filters, JComboBox.class, combo -> "filter.value".equals(combo.getName()))
                        .isVisible(), "the choices are ranks, while the threshold counts them");
                var increment = spinner.getActionMap().get("increment");
                var decrement = spinner.getActionMap().get("decrement");
                var event = new ActionEvent(spinner, ActionEvent.ACTION_PERFORMED, "");
                increment.actionPerformed(event);
                increment.actionPerformed(event);
                assertEquals(2, spinner.getValue());
                decrement.actionPerformed(event);
                assertEquals(1, spinner.getValue());

                filters.filterGroupNamePrompt(() -> "Multiple ranks");
                find(filters, JButton.class, button -> "Add filter group".equals(button.getText())).doClick();
                var group = find(filters, GroupMembersView.class, unused -> true).groups().selectedGroup();
                assertEquals("Multiple ranks", group.getDisplayName());
                assertEquals(List.of("Q2"), group.getMembers().stream()
                        .map(objectview.Viewable::getIdentifier).toList());
                find(filters, JButton.class, button -> "Choose field…".equals(button.getText())).doClick();
                assertTrue(visibleWithin(classes, (Container) workbench.transformView()));
                assertEquals("Taxon", classList.getSelectedItem());
                assertEquals(FieldPath.of("ranks"), fieldPicker.selectedPath());
                find(classes, JToggleButton.class, button -> "Present 1".equals(button.getText()));
                find(classes, JButton.class, button -> "Use all instances".equals(button.getText())).doClick();
                find(classes, JToggleButton.class, button -> "Present 2".equals(button.getText()));

                var close = new AtomicReference<Boolean>();
                workbench.choice((title, message, options, defaultOption) -> {
                    assertTrue(message.contains("Added filter group “Multiple ranks”"), message);
                    assertTrue(message.contains(snapshot.toString()), message);
                    assertEquals("Stay", options[defaultOption]);
                    return defaultOption;
                });
                workbench.requestClose(close::set);
                assertEquals(false, close.get());
            }
        });
        assertEquals(originalSnapshot, Files.readString(snapshot));
    }

    @Test void createsAFilterProducedClassPreviewsAndBuildsItInTheSameWindow() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Positions");
        var input = new GeneratedClassModel("Position");
        input.seedQids().addAll(List.of("Q1", "Q2"));
        configurePositionCount(input, "holderCount", "P39");
        model.rootClass(input);
        var first = new WikidataDynamicObject("Q1", "Held position");
        first.type(input.className());
        first.put("holderCount", 5);
        var second = new WikidataDynamicObject("Q2", "Empty position");
        second.type(input.className());
        second.put("holderCount", 0);
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(first, second), List.of(), null, model),
                null, List.of()), storage).write();
        var modelFile = storage.modelFile(model.name()).toPath();
        var snapshot = storage.snapshotFile(model.name()).toPath();
        String originalModel = Files.readString(modelFile);
        String originalSnapshot = Files.readString(snapshot);
        var domain = DomainCatalog.modelBacked(storage).getFirst().opener().open();
        var working = domain.capability(ProjectBacking.class).projectModel();
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        try (var session = positionBuildSession(Map.of("Q1", 5, "Q2", 0))) {
            SwingUtilities.invokeAndWait(() -> {
                var workbench = new UnifiedWorkbenchPanel(domain, session);
                panel.set(workbench);
                selectAction(workbench, "Classes");
                var classes = find(workbench.transformView(), JPanel.class,
                        candidate -> "transform.classes".equals(candidate.getName()));
                find(classes, ViewConfigEditor.class, unused -> true)
                        .setSelectedPath(FieldPath.of("holderCount"));
                selectAction(workbench, "Groups");
                var filters = find(workbench.transformView(), FilterGroupsPanel.class, unused -> true);
                var oldOutline = find(filters, GroupMembersView.class, unused -> true);
                for (String action : List.of("Add facet group", "Add relation closure group…",
                        "Add type-spec group", "Add manual group", "Remove")) {
                    assertTrue(find(filters, JButton.class, button -> action.equals(button.getText())).isEnabled(),
                            action);
                }
                find(filters, JComboBox.class, combo -> "filter.operator".equals(combo.getName()))
                        .setSelectedItem(FilterOperator.GREATER_THAN);
                find(filters, JComboBox.class, combo -> "filter.value".equals(combo.getName()))
                        .getEditor().setItem("0");
                filters.filterGroupNamePrompt(() -> "Has holders");
                find(filters, JButton.class, button -> "Add filter group".equals(button.getText())).doClick();
                assertFalse(oldOutline.selectGroup(oldOutline.groups().getRootGroup(), true),
                        "rebuilding the outline must dispose the old one");
                var newOutline = find(filters, GroupMembersView.class, unused -> true);
                assertEquals("Has holders", newOutline.groups().selectedGroup().getDisplayName());
                assertNull(working.findClass("PositionsWithHolders"),
                        "making a group does not declare a class");
                find(filters, JTextField.class, field -> "transform.outputClass".equals(field.getName()))
                        .setText("PositionsWithHolders");
                find(filters, JButton.class, button -> "Create transformed class".equals(button.getText()))
                        .doClick();
                var output = working.findClass("PositionsWithHolders");
                assertTrue(output.materializedByTransformation());
                assertEquals("Position", output.baseClassName());
                assertEquals("holderCount", output.transformationSource().steps().getFirst().fieldPath());
                assertTrue(working.buildOperations().isEmpty(), "never edit the build order implicitly");
                var publication = (PopulationSelection) working.findSelection("PositionsWithHoldersPopulation");
                assertEquals(output.className(), publication.className());
                assertTrue(publication.instanceQids().isEmpty(), "the build publishes the members");
                var tree = find(workbench, SingleRootClassModelPanel.class, unused -> true);
                assertSame(output, tree.selectedUserObject());
                selectAction(workbench, "Preview population");
                find(workbench.transformView(), JButton.class, button -> "Preview population".equals(button.getText())).doClick();
            });
            var workbench = panel.get();
            await(() -> actionNode(workbench, "Matching instances (1)") != null,
                    "the new class's transformation did not preview");
            assertEquals(originalModel, Files.readString(modelFile));
            assertEquals(originalSnapshot, Files.readString(snapshot));
            assertTrue(domain.instancesOf("PositionsWithHolders").isEmpty());
            SwingUtilities.invokeAndWait(() -> {
                selectAction(workbench, "Build project");
                find(workbench, JButton.class, button -> "Edit build steps".equals(button.getText())).doClick();
                var build = find(workbench, JPanel.class, candidate -> "project.build".equals(candidate.getName()));
                var options = find(build, JComboBox.class, unused -> true);
                for (var operation : List.of(BuildOperation.Kind.GENERATE_PROJECT,
                        BuildOperation.Kind.RUN_TRANSFORMATION,
                        BuildOperation.Kind.PUBLISH_POPULATION, BuildOperation.Kind.SAVE_PROJECT_RESULT)) {
                    int index = java.util.stream.IntStream.range(0, options.getItemCount())
                            .filter(i -> options.getItemAt(i) instanceof BuildOperation step
                                    && step.kind() == operation).findFirst().orElseThrow();
                    options.setSelectedIndex(index);
                    find(build, JButton.class, button -> "Add".equals(button.getText())).doClick();
                }
                workbench.persistenceConfirmation(message -> message.contains(modelFile.toString()));
                workbench.showSaveSuccess(false);
                find(workbench, JButton.class, button -> "Save domain…".equals(button.getText())).doClick();
            });
            awaitSaved(workbench);
            var reopened = DomainCatalog.openProject(snapshot.toFile(), modelFile.toFile(), storage);
            var savedGroup = reopened.groupRoot("Position").getChildren().stream()
                    .filter(group -> "Has holders".equals(group.getDisplayName())).findFirst().orElseThrow();
            assertEquals(List.of("Q1"), savedGroup.getMembers().stream()
                    .map(objectview.Viewable::getIdentifier).toList());
            SwingUtilities.invokeAndWait(() -> {
                find(workbench, JButton.class, button -> "Plan build".equals(button.getText())).doClick();
                find(workbench, JButton.class, button -> "Execute".equals(button.getText())).doClick();
            });
            await(() -> find(workbench, JButton.class, button -> "Save domain…".equals(button.getText()))
                    .isEnabled(), "build did not finish");
            var manifest = storage.buildManifestFile(model.name()).toPath();
            var report = Files.isRegularFile(manifest) ? Files.readString(manifest) : "No build manifest";
            assertTrue(actionNode(workbench, "Instances (2)") != null, report);
            await(() -> workbench.instancesView().displayedObjectsByType().containsKey("PositionsWithHolders"),
                    "the built class is not in the open instances viewer");
            assertEquals(List.of("Q1"), workbench.instancesView().displayedObjectsByType()
                    .get("PositionsWithHolders").stream().map(objectview.Viewable::getIdentifier).toList());
            var saved = new GeneratedProjectModelStore().load(modelFile.toFile());
            assertEquals(List.of("Q1"), ((PopulationSelection) saved.findSelection(
                    "PositionsWithHoldersPopulation")).instanceQids());
        } finally {
            if (panel.get() != null) SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    @Test void editPreviewSaveAndBuildUpdateTheSameOpenProject() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Positions");
        var input = new GeneratedClassModel("Position");
        input.seedQids().addAll(List.of("Q1", "Q2", "Q3"));
        configurePositionCount(input, "holderCount", "P39");
        configurePositionCount(input, "siteCount", "P518");
        model.rootClass(input);
        var output = new GeneratedClassModel("SelectedPosition");
        output.baseClassName(input.className());
        output.populationMode(ClassPopulationMode.MATERIALIZED_TRANSFORM);
        var recipe = new TransformationClassSource();
        recipe.inputClassReference(input.declarationId(), input.className());
        recipe.addStep(TransformationStep.filter("holderCount", FilterOperator.GREATER_THAN, 0, null));
        recipe.addStep(TransformationStep.filter("siteCount", FilterOperator.GREATER_THAN, 2, null));
        output.transformationSource(recipe);
        model.addClass(output);
        var population = new PopulationSelection("Positions to publish");
        population.className(output.className());
        model.addSelection(population);
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.RUN_TRANSFORMATION, output.declarationId()),
                new BuildOperation(BuildOperation.Kind.PUBLISH_POPULATION, population.declarationId()),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var first = new WikidataDynamicObject("Q1", "First position");
        first.type(output.className());
        first.put("holderCount", 5);
        first.put("siteCount", 3);
        var second = new WikidataDynamicObject("Q2", "Second position");
        second.type(input.className());
        second.put("holderCount", 8);
        second.put("siteCount", 1);
        var third = new WikidataDynamicObject("Q3", "Third position");
        third.type(input.className());
        third.put("holderCount", 0);
        var run = new ProjectSave.Run(List.of(first, second, third), List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, run, null, List.of()), storage).write();
        Path modelFile = storage.modelFile(model.name()).toPath();
        Path snapshot = storage.snapshotFile(model.name()).toPath();
        String savedRecipe = Files.readString(modelFile);
        String savedInstances = Files.readString(snapshot);
        var choice = DomainCatalog.modelBacked(storage).getFirst();
        var domain = choice.opener().open();
        var working = domain.capability(ProjectBacking.class).projectModel().findClass(output.className());
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        var results = new AtomicReference<WorkbenchResultViews>();
        var session = positionBuildSession(Map.of("Q1", 5, "Q2", 8, "Q3", 0));
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(domain, session);
            panel.set(workbench);
            var constructs = find(workbench, SingleRootClassModelPanel.class, unused -> true);
            constructs.selectClass(working);
            var recipeTree = find(workbench, ConfigurationTreePanel.class, tree -> tree.nodes().stream()
                    .anyMatch(node -> ClassConfigurationProjection.transformationStepIndex(node) == 1));
            recipeTree.select(recipeTree.nodes().stream()
                    .filter(node -> ClassConfigurationProjection.transformationStepIndex(node) == 1)
                    .findFirst().orElseThrow().id());
            var editor = find(workbench, TransformationConfigurationEditor.class, unused -> true);
            find(editor, JButton.class, button -> "Remove filter".equals(button.getText())).doClick();

            selectAction(workbench, "Preview population");
            var preview = find(workbench.transformView(), JButton.class, button -> "Preview population".equals(button.getText()));
            results.set(find(workbench.transformView(), WorkbenchResultViews.class,
                    tabs -> "transform.preview.results".equals(tabs.getName())));
            workbench.unappliedDecision((construct, action) -> process.swing.Dialogs.UnappliedEdits.STAY);
            preview.doClick();
            assertEquals(0, results.get().getTabCount());
            assertEquals(2, working.transformationSource().steps().size());
            assertTrue(workbench.hasUnappliedEdits());
            workbench.unappliedDecision((construct, action) -> process.swing.Dialogs.UnappliedEdits.APPLY);
            preview.doClick();
            assertEquals(1, working.transformationSource().steps().size());
            assertFalse(preview.isEnabled());
            assertFalse(workbench.hasUnappliedEdits());
        });
        try (session) {
            var workbench = panel.get();
            await(() -> results.get().getTabCount() == 1
                    && find(workbench, JButton.class, button -> "Save domain…".equals(button.getText()))
                            .isEnabled(), "population preview did not finish");
            assertEquals(savedRecipe, Files.readString(modelFile));
            assertEquals(savedInstances, Files.readString(snapshot));
            assertEquals(1, domain.instancesOf(output.className()).size());
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("Matching instances (2)", results.get().getTitleAt(0));
                assertTrue(results.get().getComponentAt(0) instanceof SearchableView);
                selectAction(workbench, "Build project");
                find(workbench, JButton.class, button -> "Plan build".equals(button.getText())).doClick();
                find(workbench, JLabel.class, label -> label.getText().contains("before building.")
                        && label.getText().contains(modelFile.toString()));
                workbench.persistenceConfirmation(message -> message.contains(modelFile.toString()));
                workbench.showSaveSuccess(false);
                find(workbench, JButton.class, button -> "Save domain…".equals(button.getText())).doClick();
            });
            awaitSaved(workbench);
            assertEquals(savedInstances, Files.readString(snapshot));
            var reopened = choice.opener().open();
            var persisted = reopened.capability(ProjectBacking.class).projectModel().findClass(output.className());
            assertEquals(List.of("holderCount"), persisted.transformationSource().steps().stream()
                    .map(TransformationStep::fieldPath).toList());

            var shown = new java.util.concurrent.CopyOnWriteArrayList<UnifiedWorkbenchPanel.InstancesShown>();
            SwingUtilities.invokeAndWait(() -> {
                workbench.onInstancesShown(shown::add);
                find(workbench, JButton.class, button -> "Plan build".equals(button.getText())).doClick();
                find(workbench, JLabel.class, label -> label.getText().contains("Run the saved build of")
                        && label.getText().contains(modelFile.toString()));
                find(workbench, JButton.class, button -> "Execute".equals(button.getText())).doClick();
                assertFalse(find(workbench, JButton.class, button -> "Save domain…".equals(button.getText()))
                        .isEnabled());
                var tabs = actionTabs(workbench);
                tabs.setSelectedIndex(tabs.indexOfTab("Discovery"));
            });
            await(() -> find(workbench, JButton.class, button -> "Save domain…".equals(button.getText()))
                    .isEnabled(), "build did not finish");
            var manifest = storage.buildManifestFile(model.name()).toPath();
            String report = Files.isRegularFile(manifest) ? Files.readString(manifest) : "No build manifest was written";
            SwingUtilities.invokeAndWait(() -> {
                var messages = descendants(workbench).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                        .map(JLabel::getText).filter(java.util.Objects::nonNull)
                        .filter(message -> message.contains("Results") || message.contains("Process failed"))
                        .toList();
                assertTrue(actionNode(workbench, "Instances (3)") != null, () -> report + "\n" + messages);
                var tabs = actionTabs(workbench);
                assertEquals("Discovery", tabs.getTitleAt(tabs.getSelectedIndex()),
                        "a completed build must not switch the active action tab");
                // A build refreshes the one instances view without opening its window, as
                // ModelBuilder does; its result offers Show instances instead of a copy.
                assertEquals(List.of(false), shown.stream().map(UnifiedWorkbenchPanel.InstancesShown::reveal).toList());
                selectAction(workbench, "Instances (3)");
                assertFalse(descendants(workbench).anyMatch(QueryObjectResultPanel.class::isInstance));
                find(workbench, JButton.class, button -> "Show instances".equals(button.getText())).doClick();
                assertEquals(List.of(false, true), shown.stream().map(UnifiedWorkbenchPanel.InstancesShown::reveal).toList());
            });
            var built = workbench.instancesView();
            await(() -> built.displayedObjectsByType().containsKey(output.className()),
                    "built instance cards did not render");
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(List.of("Q1", "Q2"), built.displayedObjectsByType().get(output.className()).stream()
                        .map(objectview.Viewable::getIdentifier).sorted().toList());
                var selection = find(workbench, SingleRootClassModelPanel.class, unused -> true).selectedUserObject();
                assertEquals(output.className(), ((GeneratedClassModel) selection).className());
                assertFalse(selection == working, "the navigator is over the refreshed working model");
                assertFalse(descendants(workbench).filter(Component::isVisible)
                        .filter(JButton.class::isInstance).map(JButton.class::cast)
                        .anyMatch(button -> button.getText().startsWith("Build already saved selected")));
            });
            // Saving again uses the re-opened version and cannot overwrite the publication.
            workbench.saveProject();
            var builtModel = new GeneratedProjectModelStore().load(modelFile.toFile());
            assertEquals(List.of("Q1", "Q2"), ((PopulationSelection) builtModel.findSelection(population.name()))
                    .instanceQids().stream().sorted().toList());
        } finally {
            SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    private static void configurePositionCount(GeneratedClassModel position, String name, String property) {
        var field = position.addField(name, FieldType.NUMBER, FieldCardinality.SINGLE);
        FieldSourceBindings.put(field, new SourceBinding(SourceBindingTarget.fieldValue(
                position.className(), field.name(), SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe("wikidata", "incoming-relation-count", Map.of("property", property))));
    }

    private static SwingQuerySession positionBuildSession(Map<String, Integer> counts) {
        var sparql = new FakeWikidataSparqlClient();
        var api = new FakeWikidataApiClient();
        counts.keySet().stream().sorted().forEach(qid -> {
            String uri = "http://www.wikidata.org/entity/" + qid;
            String label = "Position " + qid;
            sparql.row(Map.of("value", uri, "valueLabel", label, "entity", uri,
                    "count", counts.get(qid).toString()));
            api.entity(qid, label);
        });
        return new SwingQuerySession(WikidataAccess.of(sparql, api).with(Datasource.DBPEDIA, sparql).bind());
    }

    /**
     * Load instances reads the saved snapshot again through the saved model and curation:
     * the reading opening and a build's last step make, without the build. A field saved
     * since the last build then belongs to the open project, so its recipes can run.
     */
    @Test void loadInstancesReadsTheSavedInstancesThroughTheSavedModelWithoutABuild() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Positions");
        var position = new GeneratedClassModel("Position");
        position.seedQids().addAll(List.of("Q1", "Q2"));
        position.addField("holderCount", FieldType.NUMBER, FieldCardinality.SINGLE);
        model.rootClass(position);
        var first = new WikidataDynamicObject("Q1", "First position");
        first.type(position.className());
        first.put("holderCount", 5);
        var second = new WikidataDynamicObject("Q2", "Second position");
        second.type(position.className());
        var run = new ProjectSave.Run(List.of(first, second), List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, run, null, List.of()), storage).write();
        Path modelFile = storage.modelFile(model.name()).toPath();
        Path snapshot = storage.snapshotFile(model.name()).toPath();
        String savedInstances = Files.readString(snapshot);
        var domain = DomainCatalog.modelBacked(storage).getFirst().opener().open();

        // The model gains a field after the instances were built, as a Save elsewhere does.
        var saved = new GeneratedProjectModelStore().load(modelFile.toFile());
        saved.findClass(position.className()).addField("rank", FieldType.TEXT, FieldCardinality.SINGLE);
        new GeneratedProjectModelStore().save(saved, modelFile.toFile());

        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        var shown = new java.util.concurrent.CopyOnWriteArrayList<UnifiedWorkbenchPanel.InstancesShown>();
        var idsAtReveal = new AtomicReference<List<String>>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(domain);
            panel.set(workbench);
            workbench.onInstancesShown(event -> {
                shown.add(event);
                if (event.reveal()) {
                    idsAtReveal.set(workbench.instancesView().displayedObjectsByType()
                            .getOrDefault("Position", List.of()).stream()
                            .map(objectview.Viewable::getIdentifier).sorted().toList());
                }
            });
            assertFalse(hasField(workbench, "rank"), "the open project predates the field");
            selectAction(workbench, "Saved instances");
            var curation = ManualCuration.fileForSnapshot(snapshot.toFile());
            var autofix = CorrectionsSidecar.beside(snapshot.toFile(), ".autofix.json");
            String readiness = loadStatus(workbench);
            assertTrue(readiness.startsWith("Reads " + modelFile), readiness);
            assertTrue(readiness.contains(snapshot.toString()), readiness);
            assertTrue(readiness.contains(curation.getPath()), readiness);
            assertTrue(readiness.contains(autofix.getPath()), readiness);
            find(workbench, JButton.class, button -> "Load instances".equals(button.getText())).doClick();
            find(workbench, JLabel.class, label -> "Loading instances…".equals(label.getText()));
            assertTrue(loadStatus(workbench).startsWith("Loading " + modelFile));
            assertTrue(loadStatus(workbench).contains(curation.getPath()));
            assertFalse(find(workbench.transformView(), JButton.class, b -> "Cancel preview".equals(b.getText())).isEnabled());
        });
        try {
            var workbench = panel.get();
            await(() -> loadStatus(workbench).startsWith("2 saved instances loaded"), "instances were not loaded");
            var cards = workbench.instancesView();
            var previousContent = new AtomicReference<Component>();
            await(() -> cards.displayedObjectsByType().containsKey("Position"),
                    "the only result tab did not render the instances");
            SwingUtilities.invokeAndWait(() -> {
                assertNull(actionNode(workbench, "Instances (2)"));
                assertFalse(SwingUtilities.isDescendingFrom(cards, workbench));
                assertEquals(List.of(new UnifiedWorkbenchPanel.InstancesShown(
                        "Saved instances (2) — " + snapshot.getFileName(), true)), shown,
                        "Load instances opens the instances window, titled with what it holds");
                assertEquals(List.of("Q1", "Q2"), idsAtReveal.get(),
                        "the first Load instances click opens a window with the cards ready");
                assertEquals("Project", actionNode(workbench, "Saved instances").getParent().toString());
                assertEquals("Build project", actionNode(workbench, "Review graph decisions").getParent().toString());
                assertEquals(List.of("Q1", "Q2"), cards.displayedObjectsByType().get("Position").stream()
                        .map(objectview.Viewable::getIdentifier).sorted().toList());
                assertTrue(hasField(workbench, "rank"), "the loaded project is read through the saved model");
                var tabs = actionTabs(workbench);
                assertEquals("Build", tabs.getTitleAt(tabs.getSelectedIndex()),
                        "replacing the Configuration editor keeps the action tab open");
                assertEquals(5, tabs.getTabCount());
                var runControls = find(workbench, RunSection.class, unused -> true);
                assertTrue(find(runControls, JButton.class, b -> "Remap (no download)".equals(b.getText())).isEnabled());
                assertTrue(find(runControls, JButton.class, b -> "Enrich (declared fields)".equals(b.getText())).isEnabled());
                assertTrue(find(runControls, JButton.class, b -> "Run report".equals(b.getText())).isEnabled());
                assertEquals("2 saved instances loaded from " + snapshot + ".", loadStatus(workbench));

                // Leaving and reselecting Saved instances used to show the pre-load text, as
                // if nothing were loaded; the loaded state stays, and the window reopens.
                selectAction(workbench, "Build project");
                selectAction(workbench, "Saved instances");
                assertTrue(loadStatus(workbench).startsWith("2 saved instances loaded from "
                        + snapshot + ". Show instances opens them"), loadStatus(workbench));
                shown.clear();
                previousContent.set(((java.awt.Container) cards.getComponent(0)).getComponent(0));
                find(workbench, JButton.class, b -> "load.instances.show".equals(b.getName())).doClick();
                assertEquals(List.of(new UnifiedWorkbenchPanel.InstancesShown(
                        "Saved instances (2) — " + snapshot.getFileName(), true)), shown);
            });
            SwingUtilities.invokeAndWait(() -> assertSame(previousContent.get(),
                    ((java.awt.Container) cards.getComponent(0)).getComponent(0)));
            assertEquals(savedInstances, Files.readString(snapshot), "loading writes nothing");
        } finally {
            SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    @Test void cancellingLoadInstancesUnlocksTheOpenProjectAndAllowsRetry() throws Exception {
        var opened = open();
        var readStarted = new CountDownLatch(1);
        var readAllowed = new CountDownLatch(1);
        var session = new SwingQuerySession(new QueryContext() {
            @Override public QueryContext withRecorder(WorkflowRecorder recorder) {
                readStarted.countDown();
                try {
                    readAllowed.await();
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                }
                return super.withRecorder(recorder);
            }
        });
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(opened.domain(), session);
            panel.set(workbench);
            startLoadingInstances(workbench);
            assertTrue(find(workbench, JButton.class, button -> "Cancel load".equals(button.getText())).isEnabled());
        });
        try {
            var workbench = panel.get();
            assertTrue(readStarted.await(5, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(session.runner()::cancel);
            await(() -> find(workbench, JButton.class, b -> "Load instances".equals(b.getText())).isEnabled(),
                    "cancellation did not unlock the workbench");
            SwingUtilities.invokeAndWait(() -> {
                assertTrue(loadStatus(workbench).startsWith("Cancelled loading "));
                assertTrue(find(workbench, JButton.class, b -> "Save domain…".equals(b.getText())).isEnabled());
                assertFalse(find(workbench, JButton.class, b -> "Cancel load".equals(b.getText())).isEnabled());
                assertTrue(actionNode(workbench, "Instances (1)") == null, "the cancelled read published no result");
                assertTrue(hasField(workbench, "symbol"));
            });
            readAllowed.countDown();
            SwingUtilities.invokeAndWait(() -> startLoadingInstances(workbench));
            await(() -> loadStatus(workbench).startsWith("1 saved instances loaded"), "the retry did not load instances");
        } finally {
            readAllowed.countDown();
            SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    @Test void aMissingOrUnreadableModelKeepsTheOpenProjectAndReportsTheFile() throws Exception {
        var opened = open();
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        var originalTree = new AtomicReference<SingleRootClassModelPanel>();
        Files.delete(opened.modelPath());
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(opened.domain());
            panel.set(workbench);
            originalTree.set(find(workbench, SingleRootClassModelPanel.class, unused -> true));
            startLoadingInstances(workbench);
            assertEquals("No saved model at " + opened.modelPath() + ".", loadStatus(workbench));
            assertTrue(find(workbench, JButton.class, b -> "Load instances".equals(b.getText())).isEnabled());
        });
        try {
            var workbench = panel.get();
            Files.writeString(opened.modelPath(), "{invalid");
            SwingUtilities.invokeAndWait(() -> startLoadingInstances(workbench));
            await(() -> loadStatus(workbench).startsWith("Could not load "), "the unreadable model was not reported");
            SwingUtilities.invokeAndWait(() -> {
                assertSame(originalTree.get(), find(workbench, SingleRootClassModelPanel.class, unused -> true));
                assertTrue(hasField(workbench, "symbol"));
                assertTrue(find(workbench, JButton.class, b -> "Save domain…".equals(b.getText())).isEnabled());
            });
            Files.writeString(opened.modelPath(), opened.savedModel());
            SwingUtilities.invokeAndWait(() -> startLoadingInstances(workbench));
            await(() -> loadStatus(workbench).startsWith("1 saved instances loaded"), "load did not recover after restoring the model");
        } finally {
            SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void loadingWithoutSavedInstancesReportsWhyAndKeepsTheViewerClosed(boolean hasSnapshot)
            throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Positions");
        model.rootClass().className("Position");
        var snapshot = storage.snapshotFile(model.name());
        new GeneratedProjectModelStore().save(model, storage.modelFile(model.name()));
        if (hasSnapshot) new WikidataDynamicObjectJsonStore().save(List.of(), snapshot);
        var domain = DomainCatalog.runBacked(storage).getFirst().opener().open();
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        var reveals = new AtomicInteger();
        String message = hasSnapshot ? "No instances to load from the saved snapshot."
                : "No saved instances to load.";
        try {
            SwingUtilities.invokeAndWait(() -> {
                var workbench = new UnifiedWorkbenchPanel(domain);
                panel.set(workbench);
                workbench.onInstancesShown(instances -> {
                    if (instances.reveal()) reveals.incrementAndGet();
                });
                workbench.setSize(1000, 750);
                startLoadingInstances(workbench);
            });
            await(() -> loadStatus(panel.get()).startsWith(message), "the empty load did not report its outcome");
            SwingUtilities.invokeAndWait(() -> {
                var workbench = panel.get();
                layoutTree(workbench);
                var status = find(workbench, JTextArea.class,
                        area -> "load.instances.status".equals(area.getName()));
                assertTrue(status.getText().contains(snapshot.getPath()));
                try {
                    var end = status.modelToView2D(status.getDocument().getLength() - 1);
                    assertTrue(end != null && end.getMaxY() <= status.getHeight(), "the load report is clipped");
                } catch (javax.swing.text.BadLocationException e) {
                    throw new AssertionError(e);
                }
                assertEquals(0, reveals.get());
                assertFalse(find(workbench, JButton.class, b -> "Show instances".equals(b.getText())).isEnabled());
                assertTrue(find(workbench, JButton.class, b -> "Load instances".equals(b.getText())).isEnabled());
            });
        } finally {
            if (panel.get() != null) SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    @Test void reloadingAnExternallySavedProjectInvalidatesItsOpenBuildPlan() throws Exception {
        var opened = open();
        var storage = DomainStorage.in(root.toFile());
        var model = opened.modelPath().toFile();
        var snapshot = opened.domain().capability(ProjectBacking.class).snapshotFile();
        var store = new GeneratedProjectModelStore();
        var saved = store.load(model);
        saved.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        store.save(saved, model);
        var current = DomainCatalog.open(snapshot, model, storage);
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(current);
            panel.set(workbench);
            selectAction(workbench, "Build project");
            find(workbench, JButton.class, b -> "Plan build".equals(b.getText())).doClick();
            find(workbench, JButton.class, b -> "Execute".equals(b.getText()));
        });
        try {
            var workbench = panel.get();
            saved.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                    new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
            store.save(saved, model);
            SwingUtilities.invokeAndWait(() -> startLoadingInstances(workbench));
            await(() -> loadStatus(workbench).startsWith("1 saved instances loaded"), "the saved version was not reloaded");
            SwingUtilities.invokeAndWait(() -> {
                selectAction(workbench, "Build project");
                assertFalse(descendants(workbench).filter(JButton.class::isInstance).map(JButton.class::cast)
                        .anyMatch(button -> "Execute".equals(button.getText())));
                find(workbench, JButton.class, b -> "Plan build".equals(b.getText())).doClick();
                find(workbench, JButton.class, b -> b.getText().contains("1 · Generate project"));
            });
            assertFalse(storage.buildManifestFile(saved.name()).isFile(), "reloading and replanning do not build");
        } finally {
            SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    private static void startLoadingInstances(UnifiedWorkbenchPanel workbench) {
        selectAction(workbench, "Saved instances");
        find(workbench, JButton.class, button -> "Load instances".equals(button.getText())).doClick();
    }

    private static String loadStatus(UnifiedWorkbenchPanel workbench) {
        return find(workbench, JTextArea.class, status -> "load.instances.status".equals(status.getName())).getText();
    }

    @Test void theActionTabsSeparateInspectionFromConfiguredAcquisitionAndBuild() throws Exception {
        var opened = open();
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(opened.domain())) {
                var tabs = actionTabs(workbench);
                assertEquals(List.of("Configuration", "Discovery", "Build", "Datasource", "Transform"),
                        java.util.stream.IntStream.range(0, tabs.getTabCount())
                                .mapToObj(tabs::getTitleAt).toList());
                assertEquals("Configuration", tabs.getTitleAt(tabs.getSelectedIndex()));
                var discovery = navigatorIn(tabs, "Discovery");
                Map.of(
                        "Analyze retained articles", "Wikipedia",
                        "Fetch selected articles", "Wikipedia",
                        "Fetch structured depictions", "Commons",
                        "Read article views", "Wikipedia pageviews",
                        "Fetch statements and qualifiers", "Wikidata",
                        "Find membership types", "Wikidata")
                        .forEach((action, source) -> {
                            assertEquals(source, actionNode(discovery, action).getParent().toString());
                            selectAction(workbench, action);
                        });
                var datasource = navigatorIn(tabs, "Datasource");
                for (String child : List.of("Field acquisition plan", "Configured field evidence")) {
                    assertEquals("Selected field", actionNode(datasource, child).getParent().toString());
                }
                assertNull(actionNode(datasource, "Wikidata"), "field plans are not owned by a provider");
                assertNull(actionNode(datasource, "Fetch statements and qualifiers"));
                assertNull(actionNode(discovery, "Field values"));
                assertNull(actionNode(datasource, "Field values"));
                var build = navigatorIn(tabs, "Build");
                assertEquals("Project", actionNode(build, "Build project").getParent().toString());
                assertEquals("Project", actionNode(build, "Membership review").getParent().toString());
                selectAction(workbench, "Membership review");
                var review = find(workbench, JButton.class, b -> "Review saved membership…".equals(b.getText()));
                assertTrue(visibleWithin(review, build), "membership review is available without planning a build");
                assertFalse(review.isEnabled(), "this fixture has no membership policy");
                var tableReview = find(workbench, JButton.class,
                        b -> "Review retained table rows…".equals(b.getText()));
                assertTrue(visibleWithin(tableReview, build));
                assertFalse(tableReview.isEnabled(), "this fixture has no saved curation to review");
                assertNull(actionNode(build, "Preview population"));

                selectAction(workbench, "Find membership types");
                selectAction(workbench, "Field acquisition plan");
                tabs.setSelectedComponent(discovery);
                assertEquals("Find membership types", discovery.tree().getLastSelectedPathComponent().toString());
                assertTrue(opened.domain().capability(ProjectBacking.class).unsavedModelChanges().isEmpty());
            }
        });
    }

    @Test void buildProjectIsPrimaryAndStandaloneGenerationIsShownOnlyWhenRequested() throws Exception {
        var opened = open();
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(opened.domain())) {
                var tabs = actionTabs(workbench);
                var build = navigatorIn(tabs, "Build");
                tabs.setSelectedComponent(build);
                assertEquals("Build project", build.tree().getLastSelectedPathComponent().toString());
                var project = (DefaultMutableTreeNode) actionNode(build, "Build project").getParent();
                assertEquals("Build project", project.getFirstChild().toString());
                assertSame(project, actionNode(build, "Run a single step").getParent());
                var plan = find(build, JButton.class, button -> "Plan build".equals(button.getText()));
                var generate = find(build, JButton.class, button -> "Generate domain".equals(button.getText()));
                assertTrue(visibleWithin(plan, build));
                assertFalse(visibleWithin(generate, build));

                selectAction(workbench, "Run a single step");
                assertFalse(visibleWithin(plan, build));
                assertTrue(visibleWithin(generate, build));
                assertTrue(opened.working().buildOperations().isEmpty());
                assertTrue(generate.isEnabled(), "standalone generation does not require a build plan");
                assertTrue(opened.domain().capability(ProjectBacking.class).unsavedModelChanges().isEmpty());

                selectAction(workbench, "Build project");
                assertTrue(visibleWithin(plan, build));
                assertFalse(visibleWithin(generate, build));
            }
        });
        assertEquals(opened.savedModel(), Files.readString(opened.modelPath()));
    }

    @Test void standaloneClassGenerationUsesItsOwnClassAndDepth() throws Exception {
        open();
        var domain = DomainCatalog.runBacked(DomainStorage.in(root.toFile())).getFirst().opener().open();
        var model = domain.capability(ProjectBacking.class).projectModel();
        var harbour = model.getOrCreateClass("Harbour");
        harbour.seedQids().add("Q1567857");
        harbour.generationDepth(2);
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(domain)) {
                var config = find(workbench, SingleRootClassModelPanel.class, unused -> true);
                config.selectClass(model.rootClass());
                selectAction(workbench, "Run a single step");
                var controls = find(workbench, RunSection.class, unused -> true);
                var classes = find(workbench, JComboBox.class, box -> "build.single-step.class".equals(box.getName()));
                var generate = find(controls, JButton.class, button -> "Generate class".equals(button.getText()));
                var append = find(controls, JButton.class, button -> "Generate class to add".equals(button.getText()));
                var depth = find(controls, JSpinner.class, unused -> true);
                assertNull(classes.getSelectedItem());
                assertFalse(generate.isEnabled());
                assertFalse(append.isEnabled());

                classes.setSelectedItem(harbour);
                config.selectField(named(model, "symbol"));
                assertSame(harbour, classes.getSelectedItem());
                assertEquals(2, depth.getValue());
                assertTrue(generate.isEnabled());
                assertTrue(append.isEnabled());
                for (var button : List.of(generate, append)) {
                    button.doClick(0);
                    var plan = Arrays.stream(java.awt.Window.getWindows()).filter(JFrame.class::isInstance)
                            .map(JFrame.class::cast).filter(JFrame::isShowing)
                            .filter(frame -> frame.getTitle().equals(button.getText() + " — Harbour"))
                            .findFirst().orElseThrow();
                    plan.dispose();
                }
            }
        });
    }

    private static boolean visibleWithin(Component component, Container root) {
        for (Component parent = component; parent != root; parent = parent.getParent()) {
            if (parent == null || !parent.isVisible()) return false;
        }
        return true;
    }

    @Test void theWholeTransformNavigatorMovesWithItsSelectionAndEditor() throws Exception {
        var opened = open();
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(opened.domain())) {
                var owner = new JFrame("Project");
                owner.setContentPane(workbench);
                var tabs = actionTabs(workbench);
                var navigator = (WorkbenchActionResultNavigator) workbench.transformView();
                var detachable = (DetachablePanel) tabs.getComponentAt(tabs.indexOfTab("Transform"));
                try {
                    tabs.setSelectedComponent(detachable);
                    assertTrue(SwingUtilities.isDescendingFrom(navigator, detachable));
                    var groups = actionNode(navigator, "Groups");
                    var groupsPath = new TreePath(groups.getPath());
                    navigator.tree().setSelectionPath(groupsPath);
                    var editor = find(navigator, FilterGroupsPanel.class, unused -> true);
                    assertEquals(1L, descendants(detachable).filter(component ->
                            "detachable.toWindow".equals(component.getName())).count());

                    find(detachable, JButton.class, button ->
                            "detachable.toWindow".equals(button.getName())).doClick(0);
                    var window = (JDialog) SwingUtilities.getWindowAncestor(navigator.tree());
                    assertSame(owner, window.getOwner());
                    assertSame(window, SwingUtilities.getWindowAncestor(editor));
                    assertEquals(groupsPath, navigator.tree().getSelectionPath());

                    var preview = actionNode(navigator, "Preview population");
                    var previewPath = new TreePath(preview.getPath());
                    navigator.tree().setSelectionPath(previewPath);
                    find(window, JButton.class, button ->
                            "detachable.window.back".equals(button.getName())).doClick(0);
                    assertFalse(detachable.isDetached());
                    assertTrue(SwingUtilities.isDescendingFrom(navigator.tree(), detachable));
                    assertEquals(previewPath, navigator.tree().getSelectionPath());
                    navigator.tree().setSelectionPath(groupsPath);
                    assertSame(editor, find(navigator, FilterGroupsPanel.class, unused -> true));
                } finally {
                    detachable.backToPanel();
                    owner.dispose();
                }
            }
        });
    }

    @Test void eachTabGetsTheWorkAreaAndSwitchingPreservesUnappliedConfiguration() throws Exception {
        var opened = open();
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(opened.domain())) {
                workbench.setSize(900, 600);
                layoutTree(workbench);
                var tabs = actionTabs(workbench);
                var configuration = tabs.getSelectedComponent();
                assertSame(workbench, tabs.getParent());
                assertTrue(configuration.getHeight() >= workbench.getHeight() - 100);

                var field = named(opened.working(), "symbol");
                String applied = field.mapping().propertyPid();
                edit(workbench, field, "Rendered.Parents");
                assertTrue(workbench.hasUnappliedEdits());
                workbench.unappliedDecision((construct, action) -> {
                    throw new AssertionError("Switching tabs must leave the draft alone.");
                });

                for (String section : List.of("Discovery", "Build", "Datasource", "Transform")) {
                    tabs.setSelectedIndex(tabs.indexOfTab(section));
                    layoutTree(workbench);
                    assertFalse(configuration.isVisible());
                    assertEquals(configuration.getHeight(), tabs.getSelectedComponent().getHeight());
                }
                tabs.setSelectedComponent(configuration);
                layoutTree(workbench);
                assertTrue(configuration.isVisible());
                assertEquals("Rendered.Parents", property(workbench));
                assertEquals(applied, field.mapping().propertyPid());
                assertTrue(workbench.hasUnappliedEdits());
            }
        });
    }

    @Test void projectTreeDividerStartsWideAndMovesThePanelsWhileDragging() throws Exception {
        var opened = open();
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(opened.domain())) {
                workbench.setSize(1050, 720);
                layoutTree(workbench);
                var split = find(workbench, JSplitPane.class,
                        pane -> "project.configuration.split".equals(pane.getName()));
                assertTrue(split.getLeftComponent().getWidth() >= 320);
                assertTrue(split.isContinuousLayout());
                assertTrue(split.getMaximumDividerLocation() >= 450);
                split.setDividerLocation(450);
                layoutTree(workbench);
                assertTrue(split.getLeftComponent().getWidth() >= 445);
            }
        });
    }

    @Test void narrowingTheWorkbenchKeepsEveryWrappedFooterButtonInsideItsBounds() throws Exception {
        var opened = open();
        opened.domain().capability(ProjectBacking.class).recordModelChange("Build steps");
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(opened.domain())) {
                var logs = find(workbench, JButton.class, button -> "Query logs…".equals(button.getText()));
                var footer = logs.getParent();
                var save = find(footer, JButton.class, button -> "Save domain…".equals(button.getText()));
                int singleRowWidth = footer.getPreferredSize().width;

                workbench.setSize(singleRowWidth + 40, 600);
                layoutTree(workbench);
                int singleRowHeight = footer.getHeight();

                // Make room for only half of Save, well beyond the layout's inter-button gap.
                workbench.setSize(singleRowWidth - save.getWidth() / 2, 600);
                layoutTree(workbench);

                assertTrue(save.getY() >= logs.getY() + logs.getHeight(), "the Save button must wrap");
                assertTrue(footer.getHeight() > singleRowHeight, "the footer must grow for the second row");
                var visible = new Rectangle(0, 0, footer.getWidth(), footer.getHeight());
                for (JButton button : List.of(logs, save)) {
                    assertTrue(visible.contains(button.getBounds()), button.getText() + " is clipped");
                }
            }
        });
    }

    private static void layoutTree(Container container) {
        container.doLayout();
        for (Component child : container.getComponents()) {
            if (child instanceof Container nested) layoutTree(nested);
        }
    }

    @Test void loadInstancesIsRefusedWhileChangesAreUnsaved() throws Exception {
        var opened = open();
        var project = opened.domain().capability(ProjectBacking.class);
        project.recordModelChange("Field configuration Person.birthDate");
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(opened.domain());
            panel.set(workbench);
            selectAction(workbench, "Saved instances");
            find(workbench, JButton.class, button -> "Load instances".equals(button.getText())).doClick();
            assertTrue(loadStatus(workbench).contains("before loading instances."));
            assertTrue(loadStatus(workbench).contains(project.modelFile().getPath()));
            assertTrue(actionNode(workbench, "Instances (" + opened.domain().memberRoots().size() + ")") == null,
                    "an unsaved change is never replaced by the files");
        });
        SwingUtilities.invokeAndWait(panel.get()::close);
    }

    @Test void acceptingAndSavingAWorkingRunWritesRawValuesButShowsCuration() throws Exception {
        var original = open();
        var storage = DomainStorage.in(root.toFile());
        var snapshot = storage.snapshotFile(original.working().name());
        var curation = ManualCuration.forSnapshot(snapshot);
        curation.put("Q47534", "symbol", "Accepted symbol");
        curation.save();
        var domain = DomainCatalog.openProject(snapshot, original.modelPath().toFile(), storage);
        var generated = ProjectLoad.load(original.working(), storage, snapshot, ignored -> { }).run();
        generated.dynamicObjects().getFirst().put("symbol", "Generated symbol");
        var holder = new AtomicReference<UnifiedWorkbenchPanel>();
        var confirmation = new AtomicReference<String>();
        var failure = new AtomicReference<String>();
        SwingUtilities.invokeAndWait(() -> {
            var panel = new UnifiedWorkbenchPanel(domain);
            holder.set(panel);
            panel.showSaveSuccess(false);
            panel.saveFailure(failure::set);
            panel.persistenceConfirmation(message -> { confirmation.set(message); return true; });
            panel.installAcceptedRun(generated, false);
        });
        var panel = holder.get();
        try {
            await(() -> panel.instancesView().displayedObjectsByType().containsKey("EgyptianDeity"),
                    "the accepted run did not appear");
            SwingUtilities.invokeAndWait(() -> {
                var deity = panel.instancesView().displayedObjectsByType().get("EgyptianDeity").getFirst();
                assertEquals("Accepted symbol", objectview.field.FieldSet.of(deity).read("symbol"));
                find(panel, JButton.class, button -> "Save domain…".equals(button.getText())).doClick(0);
            });
            awaitSaved(panel);
            assertNull(failure.get());
            assertNotNull(confirmation.get());
            assertTrue(confirmation.get().contains(snapshot.getPath()));
            assertEquals("Generated symbol", new domain.runtime.WikidataDynamicObjectJsonStore()
                    .load(snapshot).getFirst().get("symbol"));
            assertEquals("Accepted symbol", ManualCuration.forSnapshot(snapshot).corrections().getFirst().value());
        } finally {
            SwingUtilities.invokeAndWait(panel::close);
        }
    }

    @Test void stayingOnADraftKeepsClassesOpenAndReportsThatTheEditsWereKept() throws Exception {
        var opened = open();
        var symbol = named(opened.working(), "symbol");
        var consort = named(opened.working(), "consort");
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(opened.domain())) {
                edit(workbench, symbol, "Rendered.Parents");
                assertTrue(workbench.hasUnappliedEdits());
                selectAction(workbench, "Classes");
                var classes = find(workbench.transformView(), JPanel.class,
                        panel -> "transform.classes".equals(panel.getName()));
                find(classes, ViewConfigEditor.class, unused -> true).setSelectedPath(FieldPath.of("consort"));
                var editField = find(classes, JButton.class, button -> "Edit field…".equals(button.getText()));
                var status = find(classes, JLabel.class, label -> "transform.editFieldStatus".equals(label.getName()));
                var projectTree = find(workbench, SingleRootClassModelPanel.class, unused -> true);
                var decisions = new AtomicInteger();
                workbench.unappliedDecision((construct, action) -> {
                    assertEquals("opening Curate field", action);
                    decisions.incrementAndGet();
                    return process.swing.Dialogs.UnappliedEdits.STAY;
                });

                assertTrue(editField.isEnabled());
                editField.doClick(0);
                assertEquals(1, decisions.get());
                assertSame(symbol, projectTree.selectedUserObject());
                assertTrue(visibleWithin(classes, (Container) workbench.transformView()));
                assertTrue(workbench.hasUnappliedEdits());
                assertEquals("Rendered.Parents", property(workbench));
                assertEquals("Your unapplied edits are still open.", status.getText());

                workbench.unappliedDecision((construct, action) -> {
                    decisions.incrementAndGet();
                    return process.swing.Dialogs.UnappliedEdits.DISCARD;
                });
                editField.doClick(0);
                assertEquals(2, decisions.get());
                assertSame(consort, projectTree.selectedUserObject());
                assertFalse(workbench.hasUnappliedEdits());
                assertFalse(visibleWithin(classes, (Container) workbench.transformView()));
                assertEquals("", status.getText());
            }
        });
        assertEquals(opened.savedModel(), Files.readString(opened.modelPath()));
    }

    @Test void fieldCorrectionsAndReviewedIdentityLinksSurviveSaveReopenAndBuild() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Places");
        var place = new GeneratedClassModel("Place");
        place.seedQids().add("Q1");
        model.rootClass(place);
        place.addField("description", FieldType.TEXT, FieldCardinality.SINGLE);
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var known = new WikidataDynamicObject("Q1", "Known place");
        known.type("Place");
        known.put("description", "Acquired description");
        var local = new WikidataDynamicObject("local:avenue", "Test avenue");
        local.type("Place");
        var raw = List.of(known, local);
        var run = new ProjectSave.Run(raw, List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, run, null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        var curationFile = ManualCuration.fileForSnapshot(snapshot);
        var opener = DomainCatalog.runBacked(storage).getFirst().opener();
        var loaded = opener.open();
        var working = loaded.capability(ProjectBacking.class).projectModel();
        var curation = loaded.capability(Curatable.class).curation();
        var confirmation = new AtomicReference<String>();
        var searchCount = new AtomicInteger();
        var api = new WikidataApiClient("Test") {
            @Override public List<SearchResult> searchEntities(String query, int limit) {
                assertEquals("Test avenue", query, "native QIDs are already identified");
                searchCount.incrementAndGet();
                return List.of(new SearchResult("Q424242", "Test avenue", "Place", ""));
            }
        };
        var holder = new AtomicReference<UnifiedWorkbenchPanel>();
        var identityWindow = new AtomicReference<JFrame>();
        try (var session = new SwingQuerySession(WikidataAccess.of(null, api).bind())) {
            SwingUtilities.invokeAndWait(() -> {
                var panel = new UnifiedWorkbenchPanel(loaded, session);
                holder.set(panel);
                panel.showSaveSuccess(false);
                panel.saveFailure(message -> { throw new AssertionError(message); });
                panel.persistenceConfirmation(message -> { confirmation.set(message); return true; });
                var tree = find(panel, SingleRootClassModelPanel.class, unused -> true);
                selectAction(panel, "Classes");
                var classes = find(panel.transformView(), JPanel.class,
                        candidate -> "transform.classes".equals(candidate.getName()));
                find(classes, ViewConfigEditor.class, unused -> true).setSelectedPath(FieldPath.of("description"));
                find(classes, JButton.class, button -> "Edit field…".equals(button.getText())).doClick();
                assertSame(named(working, "description"), tree.selectedUserObject());
                var view = find(panel.transformView(), SearchableView.class,
                        candidate -> visibleWithin(candidate, (Container) panel.transformView()));
                view.renderContext().select(loaded.instancesOf("Place").stream()
                        .filter(value -> "Q1".equals(value.getIdentifier())).findFirst().orElseThrow());
                find(panel.transformView(), JTextField.class, field -> "curation.manualValue".equals(field.getName()))
                        .setText("Corrected description");
                find(panel.transformView(), JButton.class, button -> "Set / replace".equals(button.getText()))
                        .doClick(0);
                assertEquals(1, CurationStaging.pendingCount(curation));
                tree.selectClass(working.rootClass());
                selectAction(panel, "Wikidata identities");
                find(panel.transformView(), JButton.class, button -> "Find Wikidata identities…".equals(button.getText()))
                        .doClick(0);
                var workflow = Arrays.stream(java.awt.Window.getWindows()).filter(JFrame.class::isInstance)
                        .map(JFrame.class::cast).filter(JFrame::isShowing)
                        .filter(frame -> frame.getTitle().equals("Wikidata identities — Place"))
                        .findFirst().orElseThrow();
                identityWindow.set(workflow);
                assertTrue(descendants(workflow).anyMatch(component ->
                                component instanceof JLabel label && label.getText() != null
                                        && label.getText().contains("one request each")
                                || component instanceof javax.swing.text.JTextComponent text
                                        && text.getText().contains("one request each")),
                        "the plan says how many requests the search sends");
                find(workflow, JButton.class, button -> "Execute".equals(button.getText())).doClick(0);
            });
            await(() -> descendants(identityWindow.get()).filter(JButton.class::isInstance)
                    .map(JButton.class::cast).anyMatch(button -> "Stage all safe results (1)".equals(button.getText())),
                    "identity search did not return a review card");
            SwingUtilities.invokeAndWait(() -> {
                // The shared windowed workflow acknowledges staging in a modal message.
                SwingUtilities.invokeLater(() -> Arrays.stream(java.awt.Window.getWindows())
                        .filter(JDialog.class::isInstance).map(JDialog.class::cast).filter(JDialog::isShowing)
                        .filter(dialog -> "Message".equals(dialog.getTitle())).findFirst().orElseThrow().dispose());
                find(identityWindow.get(), JButton.class, button -> "Stage all safe results (1)".equals(button.getText()))
                        .doClick(0);
                var panel = holder.get();
                assertEquals(2, CurationStaging.pendingCount(curation));
                assertFalse(curationFile.exists(), "staging does not write the sidecar");
                panel.choice((title, message, options, defaultOption) -> {
                    assertTrue(message.contains(curationFile.getPath()));
                    return defaultOption;
                });
                var close = new AtomicReference<Boolean>();
                panel.requestClose(close::set);
                assertEquals(false, close.get(), "Stay preserves both pending curation edits");
                assertEquals(2, CurationStaging.pendingCount(curation));
                selectAction(panel, "Build project");
                find(panel, JButton.class, button -> "Plan build".equals(button.getText())).doClick(0);
                find(panel, JLabel.class, label -> label.getText().contains("before building.")
                        && label.getText().contains(curationFile.getPath()));
                find(panel, JButton.class, button -> "Save domain…".equals(button.getText())).doClick(0);
            });
            awaitSaved(holder.get());
            assertEquals(1, searchCount.get());
            assertTrue(confirmation.get().contains(curationFile.getPath()));
            assertFalse(confirmation.get().contains(storage.modelFile(model.name()).getPath()));
            assertCurationSurvives(opener.open());
            var built = new AtomicReference<UnifiedWorkbenchPanel.InstancesShown>();
            SwingUtilities.invokeAndWait(() -> {
                var panel = holder.get();
                panel.onInstancesShown(built::set);
                find(panel, JButton.class, button -> "Plan build".equals(button.getText())).doClick(0);
                find(panel, JButton.class, button -> "Execute".equals(button.getText())).doClick(0);
            });
            await(() -> built.get() != null, "Build did not reload the curated project");
            SwingUtilities.invokeAndWait(() -> {
                var panel = holder.get();
                var members = panel.instancesView().displayedObjectsByType().get("Place");
                var corrected = members.stream().filter(value -> "Q1".equals(value.getIdentifier()))
                        .findFirst().orElseThrow();
                assertEquals("Corrected description", objectview.field.FieldSet.of(corrected).read("description"));
                var resolved = members.stream().filter(value -> "local:avenue".equals(value.getIdentifier()))
                        .findFirst().orElseThrow();
                selectAction(panel, "Wikidata identities");
                find(panel.transformView(), SearchableView.class,
                        candidate -> visibleWithin(candidate, (Container) panel.transformView()))
                        .renderContext().select(resolved);
                assertTrue(find(panel.transformView(), JButton.class,
                        button -> "Change Wikidata identity (Q424242)…".equals(button.getText())).isEnabled());
            });
            assertCurationSurvives(opener.open());
            assertEquals("Acquired description", new domain.runtime.WikidataDynamicObjectJsonStore().load(snapshot)
                    .stream().filter(member -> "Q1".equals(member.getIdentifier())).findFirst().orElseThrow()
                    .get("description"), "the snapshot remains the output of acquisition");
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (identityWindow.get() != null) identityWindow.get().dispose();
                if (holder.get() != null) holder.get().close();
            });
        }
    }

    @Test void mergingDuplicatesUpdatesTheOpenProjectAndSurvivesReopenAndBuild() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Places");
        var place = new GeneratedClassModel("Place");
        place.seedQids().add("Q1");
        model.rootClass(place);
        place.addField("description", FieldType.TEXT, FieldCardinality.SINGLE);
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var primary = new WikidataDynamicObject("local:avenue", "Test avenue");
        primary.type("Place");
        var duplicate = new WikidataDynamicObject("local:duplicate", "Avenue duplicate");
        duplicate.type("Place");
        duplicate.put("description", "Taken from duplicate");
        var raw = List.of(primary, duplicate);
        var run = new ProjectSave.Run(raw, List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, run, null, List.of()), storage).write();
        var curation = ManualCuration.forSnapshot(storage.snapshotFile(model.name()));
        curation.putIdentityLink(new domain.curation.IdentityLink("Place", "local:duplicate",
                "Wikidata", "Q424242", "https://www.wikidata.org/wiki/Q424242", "Test avenue", "test"));
        curation.save();

        var opener = DomainCatalog.runBacked(storage).getFirst().opener();
        var loaded = opener.open();
        var window = new AtomicReference<UnifiedWorkbenchPanel>();
        var built = new AtomicReference<UnifiedWorkbenchPanel.InstancesShown>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                var workbench = new UnifiedWorkbenchPanel(loaded);
                window.set(workbench);
                selectAction(workbench, "Merge duplicate instances");
                var panel = find(workbench.transformView(), domain.curation.ui.MergePanel.class, unused -> true);
                var view = find(panel, SearchableView.class, unused -> true);
                var preview = find(panel, JButton.class, button -> "Preview & merge ▶".equals(button.getText()));
                var keep = find(panel, JButton.class, button -> "Set primary".equals(button.getText()));
                var fold = find(panel, JButton.class, button -> "Set duplicate".equals(button.getText()));
                var members = loaded.instancesOf("Place");
                view.renderContext().select(members.stream()
                        .filter(value -> primary.getIdentifier().equals(value.getIdentifier())).findFirst().orElseThrow());
                keep.doClick(0);
                assertFalse(preview.isEnabled());
                view.renderContext().select(members.stream()
                        .filter(value -> duplicate.getIdentifier().equals(value.getIdentifier())).findFirst().orElseThrow());
                fold.doClick(0);
                assertTrue(preview.isEnabled());
                SwingUtilities.invokeLater(() -> {
                    var dialog = visibleDialog("Merge preview");
                    find(dialog, javax.swing.JOptionPane.class, unused -> true).setValue(javax.swing.JOptionPane.OK_OPTION);
                });
                preview.doClick(0);
                // Applied to the loaded instances now, written by Save like every curation edit.
                assertEquals(List.of("local:avenue"), loaded.memberRoots().stream()
                        .map(objectview.Viewable::getIdentifier).toList());
                assertEquals(1, CurationStaging.pendingCount(curationOf(loaded)));
                assertTrue(curationOf(loaded).merges().isEmpty(), "merging writes nothing before Save");
                workbench.showSaveSuccess(false);
                workbench.saveFailure(message -> { throw new AssertionError(message); });
                workbench.persistenceConfirmation(message -> message.contains(
                        curationOf(loaded).file().getPath()));
                find(workbench, JButton.class, button -> button.getText() != null
                        && button.getText().startsWith("Save ") && button.getText().endsWith("…")).doClick(0);
            });
            awaitSaved(window.get());
            SwingUtilities.invokeAndWait(() -> {
                var workbench = window.get();
                assertEquals(0, CurationStaging.pendingCount(curationOf(loaded)));
                assertMergedPlace(loaded);
                workbench.onInstancesShown(ignored -> {});
                selectAction(workbench, "Saved instances");
                find(workbench, JButton.class, button -> "load.instances.show".equals(button.getName())).doClick(0);
            });
            var workbench = window.get();
            await(() -> workbench.instancesView().displayedObjectsByType().containsKey("Place"),
                    "the merged instance did not render");
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(1, workbench.instancesView().displayedObjectsByType().get("Place").size());
                workbench.onInstancesShown(built::set);
                selectAction(workbench, "Build project");
                find(workbench, JButton.class, button -> "Plan build".equals(button.getText())).doClick(0);
                find(workbench, JButton.class, button -> "Execute".equals(button.getText())).doClick(0);
            });
            await(() -> built.get() != null, "Build did not reload the merged project");
            assertMergedPlace(opener.open());
            assertEquals(2, new domain.runtime.WikidataDynamicObjectJsonStore().load(
                    storage.snapshotFile(model.name())).size(), "the merge is a durable curation decision");
        } finally {
            if (window.get() != null) SwingUtilities.invokeAndWait(window.get()::close);
        }
    }

    private static ManualCuration curationOf(domain.DomainModel domain) {
        return domain.capability(Curatable.class).curation();
    }

    private static void assertMergedPlace(domain.DomainModel domain) {
        assertEquals(1, domain.memberRoots().size());
        var member = domain.memberRoots().iterator().next();
        assertEquals("local:avenue", member.getIdentifier());
        assertEquals("Taken from duplicate", objectview.field.FieldSet.of(member).read("description"));
        assertEquals("Q424242", IdentityLinks.wikidataQid(domain.capability(Curatable.class).curation(), member));
    }

    @Test void opensASavedRunFromTheProjectDirectoryAndClosesItWithTheWorkbench() throws Exception {
        var opened = open();
        var directory = opened.modelPath().getParent();
        var log = directory.resolve("saved.run.json");
        var artifact = process.SavedRunArtifact.fromLegacyText("Provider answered for Q1");
        artifact.write(log);
        var inspector = new AtomicReference<domain.workbench.execution.ui.RunInspectorFrame>();
        var chooserDirectory = new AtomicReference<Path>();
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(opened.domain())) {
                SwingUtilities.invokeLater(() -> {
                    var dialog = visibleDialog("Open saved query log");
                    var chooser = find(dialog, javax.swing.JFileChooser.class, unused -> true);
                    chooserDirectory.set(chooser.getCurrentDirectory().toPath());
                    chooser.setSelectedFile(log.toFile());
                    chooser.approveSelection();
                });
                find(workbench, JButton.class, button -> "Open saved query log…".equals(button.getText())).doClick(0);
                var frame = Arrays.stream(java.awt.Window.getWindows())
                        .filter(domain.workbench.execution.ui.RunInspectorFrame.class::isInstance)
                        .map(domain.workbench.execution.ui.RunInspectorFrame.class::cast)
                        .filter(JFrame::isShowing).findFirst().orElseThrow();
                inspector.set(frame);
                assertEquals(directory.toRealPath(), chooserDirectory.get().toRealPath());
                assertTrue(frame.getTitle().contains(log.getFileName().toString()));
                find(frame, JTextArea.class, area -> area.getText().equals(artifact.logText()));
                find(frame, JComboBox.class, combo -> artifact.pipelines().getFirst().title().equals(combo.getSelectedItem()));
            } catch (java.io.IOException failure) {
                throw new AssertionError(failure);
            }
            assertFalse(inspector.get().isDisplayable());
        });
    }

    private static JDialog visibleDialog(String titlePrefix) {
        return Arrays.stream(java.awt.Window.getWindows()).filter(JDialog.class::isInstance)
                .map(JDialog.class::cast).filter(JDialog::isShowing)
                .filter(dialog -> dialog.getTitle().startsWith(titlePrefix)).findFirst().orElseThrow();
    }

    private static void assertCurationSurvives(domain.DomainModel domain) {
        var members = domain.instancesOf("Place");
        var corrected = members.stream().filter(value -> "Q1".equals(value.getIdentifier()))
                .findFirst().orElseThrow();
        assertEquals("Corrected description", objectview.field.FieldSet.of(corrected).read("description"));
        var local = members.stream().filter(value -> "local:avenue".equals(value.getIdentifier()))
                .findFirst().orElseThrow();
        var curation = domain.capability(Curatable.class).curation();
        assertEquals("Q424242", IdentityLinks.wikidataQid(curation, local));
        assertEquals("Place", curation.identityLinks().getFirst().type());
    }

    private static boolean hasField(UnifiedWorkbenchPanel workbench, String field) {
        var tree = find(workbench, SingleRootClassModelPanel.class, unused -> true);
        var nodes = descendants(tree).filter(javax.swing.JTree.class::isInstance)
                .map(javax.swing.JTree.class::cast).findFirst().orElseThrow();
        var rootNode = (DefaultMutableTreeNode) nodes.getModel().getRoot();
        return java.util.Collections.list(rootNode.depthFirstEnumeration()).stream()
                .map(node -> ((DefaultMutableTreeNode) node).getUserObject())
                .anyMatch(value -> value instanceof GeneratedFieldModel f && field.equals(f.name()));
    }

    private static JTabbedPane actionTabs(UnifiedWorkbenchPanel workbench) {
        return find(workbench, JTabbedPane.class, tabs -> "unified.action-tabs".equals(tabs.getName()));
    }

    private static WorkbenchActionResultNavigator navigatorIn(JTabbedPane tabs, String title) {
        return (WorkbenchActionResultNavigator) tabs.getComponentAt(tabs.indexOfTab(title));
    }

    private static Stream<WorkbenchActionResultNavigator> actionNavigators(UnifiedWorkbenchPanel workbench) {
        return Stream.concat(Arrays.stream(actionTabs(workbench).getComponents())
                .filter(WorkbenchActionResultNavigator.class::isInstance)
                .map(WorkbenchActionResultNavigator.class::cast),
                Stream.of((WorkbenchActionResultNavigator) workbench.transformView()));
    }

    private static DefaultMutableTreeNode actionNode(UnifiedWorkbenchPanel workbench, String caption) {
        return actionNavigators(workbench).map(navigator -> actionNode(navigator, caption))
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    private static DefaultMutableTreeNode actionNode(WorkbenchActionResultNavigator navigator, String caption) {
        var rootNode = (DefaultMutableTreeNode) navigator.tree().getModel().getRoot();
        return java.util.Collections.list(rootNode.depthFirstEnumeration()).stream()
                .map(DefaultMutableTreeNode.class::cast)
                .filter(node -> caption.equals(node.toString())).findFirst().orElse(null);
    }

    private static void selectAction(UnifiedWorkbenchPanel workbench, String caption) {
        var navigator = actionNavigators(workbench)
                .filter(candidate -> actionNode(candidate, caption) != null)
                .findFirst().orElseThrow(() -> new AssertionError("missing action or result " + caption));
        var tabs = actionTabs(workbench);
        tabs.setSelectedComponent(navigator == workbench.transformView()
                ? tabs.getComponentAt(tabs.indexOfTab("Transform")) : navigator);
        navigator.tree().setSelectionPath(new TreePath(actionNode(navigator, caption).getPath()));
    }

    @Test void theSharedBuildEditorSavesTheOrderUsedByTheNextPlan() throws Exception {
        var opened = open();
        var project = opened.domain().capability(ProjectBacking.class);
        var storage = DomainStorage.in(root.toFile());
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        var savedOrder = new AtomicReference<List<String>>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(opened.domain());
            panel.set(workbench);
            selectAction(workbench, "Build project");
            find(workbench, JButton.class, button -> "Plan build".equals(button.getText())).doClick();
            find(workbench, JLabel.class, label -> label.getText().contains("No build steps")
                    && label.getText().contains("Edit build steps"));
            var field = named(opened.working(), "symbol");
            edit(workbench, field, "Rendered.Parents");
            workbench.unappliedDecision((construct, action) -> {
                throw new AssertionError("Opening the Build editor must leave the field draft alone");
            });
            find(workbench, JButton.class, button -> "Edit build steps".equals(button.getText())).doClick();

            var constructs = find(workbench, SingleRootClassModelPanel.class, unused -> true);
            assertSame(field, constructs.selectedUserObject());
            assertEquals("Rendered.Parents", property(workbench));
            assertTrue(workbench.hasUnappliedEdits());
            FieldReadingMenus.infoboxKeys(workbench).append("Rendered.Symbol");
            var build = find(workbench, JPanel.class, candidate -> "project.build".equals(candidate.getName()));
            var buildTab = navigatorIn(actionTabs(workbench), "Build");
            assertTrue(visibleWithin(build, buildTab));
            assertTrue(visibleWithin(find(workbench, JButton.class, button -> "Plan build".equals(button.getText())),
                    buildTab));
            var options = find(build, JComboBox.class, unused -> true);
            assertTrue(options.isEnabled());
            for (var operation : List.of(BuildOperation.Kind.SAVE_PROJECT_RESULT,
                    BuildOperation.Kind.GENERATE_PROJECT)) {
                for (int i = 0; i < options.getItemCount(); i++) {
                    if (options.getItemAt(i) instanceof BuildOperation step && step.kind() == operation) {
                        options.setSelectedIndex(i);
                        break;
                    }
                }
                find(build, JButton.class, button -> "Add".equals(button.getText())).doClick();
            }
            var rows = find(build, JList.class, unused -> true);
            var beforeMove = opened.working().buildOperations().stream().map(BuildOperation::declarationId).toList();
            var changes = project.unsavedModelChanges();
            rows.setSelectedIndex(1);
            assertEquals(changes, project.unsavedModelChanges(), "selecting a build row is inspection");
            find(build, JButton.class, button -> "Up".equals(button.getText())).doClick();
            savedOrder.set(beforeMove.reversed());
            assertEquals(savedOrder.get(), opened.working().buildOperations().stream()
                    .map(BuildOperation::declarationId).toList());
            assertEquals(List.of("Build steps"), project.unsavedModelChanges());
            assertFalse(workbench.hasUnappliedEdits(), "build row commands update the working model");
            find(workbench, JButton.class, button -> "Plan build".equals(button.getText())).doClick();
            find(workbench, JLabel.class, label -> label.getText().contains("before building."));
            assertFalse(workbench.saving());
        });
        try {
            assertEquals(opened.savedModel(), Files.readString(opened.modelPath()));
            var workbench = panel.get();
            SwingUtilities.invokeAndWait(() -> {
                workbench.persistenceConfirmation(message -> message.contains(opened.modelPath().toString()));
                workbench.showSaveSuccess(false);
                find(workbench, JButton.class, button -> "Save domain…".equals(button.getText())).doClick();
            });
            awaitSaved(workbench);
            var saved = new GeneratedProjectModelStore().load(opened.modelPath().toFile());
            assertEquals(savedOrder.get(), saved.buildOperations().stream().map(BuildOperation::declarationId).toList());
            SwingUtilities.invokeAndWait(() -> {
                find(workbench, JLabel.class, label -> label.getText().contains("Plan the saved build of")
                        && label.getText().contains(opened.modelPath().toString()));
                find(workbench, JButton.class, button -> "Plan build".equals(button.getText())).doClick();
                find(workbench, JButton.class, button -> button.getText().contains("1 · Generate project"));
                find(workbench, JButton.class, button -> button.getText().contains("2 · Save project"));
            });
            assertFalse(storage.buildManifestFile(saved.name()).exists(), "planning executes no build steps");
        } finally {
            SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    @Test void aSaveOutsideTheWorkbenchAfterPlanningRefusesTheBuild() throws Exception {
        var opened = open();
        var storage = DomainStorage.in(root.toFile());
        var modelFile = opened.modelPath().toFile();
        var snapshot = storage.snapshotFile(opened.working().name());
        var store = new GeneratedProjectModelStore();
        var saved = store.load(modelFile);
        saved.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        store.save(saved, modelFile);
        var domain = DomainCatalog.open(snapshot, modelFile, storage);
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(domain);
            panel.set(workbench);
            selectAction(workbench, "Build project");
            find(workbench, JButton.class, button -> "Plan build".equals(button.getText())).doClick();
        });
        try {
            String previousSnapshot = Files.readString(snapshot.toPath());
            named(saved, "symbol").mapping().propertyPid("Rendered.External");
            store.save(saved, modelFile);
            String externalSave = Files.readString(modelFile.toPath());

            SwingUtilities.invokeAndWait(() -> find(panel.get(), JButton.class,
                    button -> "Execute".equals(button.getText())).doClick());
            await(() -> descendants(panel.get()).map(component -> component instanceof JLabel label ? label.getText()
                    : component instanceof javax.swing.text.JTextComponent text ? text.getText() : null)
                    .anyMatch(text -> text != null && text.contains("since this copy")),
                    "the stale build did not report the external save");
            assertFalse(storage.buildManifestFile(saved.name()).isFile());
            assertEquals(externalSave, Files.readString(modelFile.toPath()));
            assertEquals(previousSnapshot, Files.readString(snapshot.toPath()));
        } finally {
            SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    /** An opened two-field project, with its saved model text for comparison. */
    private record Opened(domain.DomainModel domain, GeneratedProjectModel working,
            Path modelPath, String savedModel) { }

    private Opened open() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Egyptian Gods");
        var deity = new GeneratedClassModel("EgyptianDeity");
        deity.seedQids().add("Q47534");
        var symbol = deity.addField("symbol", FieldType.TEXT, FieldCardinality.SINGLE);
        symbol.mapping().sourceType(FieldSourceType.WIKIPEDIA_INFOBOX);
        symbol.mapping().propertyPid("Rendered.Symbol");
        var consort = deity.addField("consort", FieldType.TEXT, FieldCardinality.SINGLE);
        consort.mapping().sourceType(FieldSourceType.WIKIPEDIA_INFOBOX);
        consort.mapping().propertyPid("Rendered.Consort");
        model.rootClass(deity);
        var anubis = new WikidataDynamicObject("Q47534", "Anubis");
        anubis.type("EgyptianDeity");
        var run = new ProjectSave.Run(List.of(anubis), List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, run, null, List.of()), storage).write();
        Path modelPath = storage.modelFile(model.name()).toPath();
        var opened = DomainCatalog.modelBacked(storage).getFirst().opener().open();
        return new Opened(opened, opened.capability(ProjectBacking.class).projectModel(),
                modelPath, Files.readString(modelPath));
    }

    private static GeneratedFieldModel named(GeneratedProjectModel model, String name) {
        return model.rootClass().fields().stream().filter(field -> field.name().equals(name))
                .findFirst().orElseThrow();
    }

    /** Selects the field and chooses a new infobox key. */
    private static void edit(UnifiedWorkbenchPanel workbench, GeneratedFieldModel field, String pid) {
        find(workbench, SingleRootClassModelPanel.class, unused -> true).selectField(field);
        FieldReadingMenus.infoboxKeys(workbench).append(pid);
    }

    private static String property(UnifiedWorkbenchPanel workbench) {
        return FieldReadingMenus.infoboxKeys(workbench).chosen().stream().findFirst().orElse("");
    }

    @Test void leavingAFieldWithUnappliedEditsAsksApplyDiscardOrStay() throws Exception {
        for (var answer : process.swing.Dialogs.UnappliedEdits.values()) {
            var opened = open();
            var symbol = named(opened.working(), "symbol");
            var consort = named(opened.working(), "consort");
            SwingUtilities.invokeAndWait(() -> {
                try (var workbench = new UnifiedWorkbenchPanel(opened.domain())) {
                    List<String> asked = new java.util.ArrayList<>();
                    workbench.unappliedDecision((construct, action) -> {
                        asked.add(construct + " / " + action);
                        return answer;
                    });
                    edit(workbench, symbol, "Rendered.Parents");
                    find(workbench, SingleRootClassModelPanel.class, unused -> true).selectField(consort);

                    assertEquals(List.of("Field EgyptianDeity.symbol / opening another construct"),
                            asked, answer.name());
                    switch (answer) {
                        case STAY -> {
                            assertEquals("Rendered.Parents", property(workbench), "Stay keeps the edit");
                            assertEquals("Rendered.Symbol", symbol.mapping().propertyPid());
                        }
                        case DISCARD -> {
                            assertEquals("Rendered.Consort", property(workbench));
                            assertEquals("Rendered.Symbol", symbol.mapping().propertyPid());
                        }
                        case APPLY -> {
                            assertEquals("Rendered.Consort", property(workbench));
                            assertEquals("Rendered.Parents", symbol.mapping().propertyPid());
                        }
                    }
                }
            });
        }
    }

    @Test void saveWithOnlyUnappliedEditsResolvesTheDraftOnlyAfterTheFileIsConfirmed()
            throws Exception {
        var opened = open();
        var symbol = named(opened.working(), "symbol");
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(opened.domain());
            panel.set(workbench);
            workbench.showSaveSuccess(false);
            edit(workbench, symbol, "Rendered.Parents");
            var save = find(workbench, JButton.class, button -> "Save domain…".equals(button.getText()));
            assertTrue(save.isEnabled(), "a draft alone is a change Save can resolve");

            workbench.choice((title, message, options, defaultOption) -> {
                assertEquals(List.of("Apply and save", "Discard draft and save applied changes",
                        "Stay"), List.of(options));
                assertEquals(2, defaultOption);
                return defaultOption;
            });
            save.doClick();
            assertEquals("Rendered.Parents", property(workbench), "Stay keeps the draft");
            assertEquals("Rendered.Symbol", symbol.mapping().propertyPid());

            workbench.choice((title, message, options, defaultOption) -> 0);
            workbench.persistenceConfirmation(message -> false);
            save.doClick();
            assertEquals("Rendered.Parents", property(workbench),
                    "cancelling the file confirmation keeps the draft");
            assertEquals("Rendered.Symbol", symbol.mapping().propertyPid(), "and applies nothing");

            workbench.persistenceConfirmation(message -> {
                assertTrue(message.contains(opened.modelPath().toString()), message);
                return true;
            });
            save.doClick();
            assertEquals("Rendered.Parents", symbol.mapping().propertyPid());
        });
        awaitSaved(panel.get());
        assertTrue(Files.readString(opened.modelPath()).contains("Rendered.Parents"));
        SwingUtilities.invokeAndWait(panel.get()::close);

        var reopened = DomainCatalog.modelBacked(DomainStorage.in(root.toFile())).getFirst()
                .opener().open();
        assertEquals("Rendered.Parents", named(reopened.capability(ProjectBacking.class)
                .projectModel(), "symbol").mapping().propertyPid(), "reopening shows the edit");
    }

    @Test void discardingTheDraftSavesOnlyTheAppliedChanges() throws Exception {
        var opened = open();
        var symbol = named(opened.working(), "symbol");
        var consort = named(opened.working(), "consort");
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(opened.domain());
            panel.set(workbench);
            workbench.showSaveSuccess(false);
            workbench.persistenceConfirmation(message -> true);
            edit(workbench, consort, "Rendered.Spouse");
            find(workbench, JButton.class, button -> "Apply field source".equals(button.getText()))
                    .doClick();
            workbench.unappliedDecision((construct, action) -> process.swing.Dialogs.UnappliedEdits.STAY);
            edit(workbench, consort, "Rendered.Children");
            workbench.choice((title, message, options, defaultOption) -> 1);
            find(workbench, JButton.class, button -> "Save domain…".equals(button.getText())).doClick();
            assertEquals("Rendered.Spouse", property(workbench), "the draft is discarded");
        });
        awaitSaved(panel.get());
        String saved = Files.readString(opened.modelPath());
        assertTrue(saved.contains("Rendered.Spouse"), "the applied change is saved");
        assertFalse(saved.contains("Rendered.Children"));
        assertEquals("Rendered.Symbol", symbol.mapping().propertyPid());
        SwingUtilities.invokeAndWait(panel.get()::close);
    }

    @Test void closeOffersCompleteActionsAndStayIsTheDefault() throws Exception {
        // Stay: nothing applied, nothing closed.
        var stay = open();
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(stay.domain())) {
                edit(workbench, named(stay.working(), "symbol"), "Rendered.Parents");
                var result = new AtomicReference<Boolean>();
                workbench.choice((title, message, options, defaultOption) -> {
                    assertEquals(List.of("Apply, save and close", "Discard changes and close", "Stay"),
                            List.of(options));
                    assertEquals(2, defaultOption);
                    return defaultOption;
                });
                workbench.requestClose(result::set);
                assertEquals(false, result.get(), "Stay reports that the picker must remain open");
                assertEquals("Rendered.Parents", property(workbench));
            }
        });
        assertEquals(stay.savedModel(), Files.readString(stay.modelPath()));

        // Discard: closes once, writes nothing.
        var discard = open();
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(discard.domain())) {
                edit(workbench, named(discard.working(), "symbol"), "Rendered.Parents");
                int[] asked = {0};
                boolean[] closed = {false};
                workbench.choice((title, message, options, defaultOption) -> {
                    asked[0]++;
                    return 1;
                });
                workbench.requestClose(confirmed -> closed[0] = confirmed);
                assertTrue(closed[0]);
                assertEquals(1, asked[0], "one decision, not Apply and then discard");
            }
        });
        assertEquals(discard.savedModel(), Files.readString(discard.modelPath()));

        // Apply, save and close.
        var apply = open();
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        boolean[] closed = {false};
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(apply.domain());
            panel.set(workbench);
            edit(workbench, named(apply.working(), "symbol"), "Rendered.Parents");
            workbench.choice((title, message, options, defaultOption) -> 0);
            workbench.requestClose(confirmed -> closed[0] = confirmed);
        });
        awaitSaved(panel.get());
        assertTrue(closed[0]);
        assertTrue(Files.readString(apply.modelPath()).contains("Rendered.Parents"));
        SwingUtilities.invokeAndWait(panel.get()::close);

        // Only applied, unsaved changes: the same shape of question.
        var applied = open();
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(applied.domain())) {
                edit(workbench, named(applied.working(), "symbol"), "Rendered.Parents");
                find(workbench, JButton.class, button -> "Apply field source".equals(button.getText()))
                        .doClick();
                workbench.choice((title, message, options, defaultOption) -> {
                    assertEquals(List.of("Save and close", "Discard changes and close", "Stay"),
                            List.of(options));
                    return 2;
                });
                workbench.requestClose(confirmed -> assertFalse(confirmed, "Stay closed the window"));
            }
        });
    }

    /** Close resolves a draft and applied unsaved changes together; when the write
     *  fails (here: another writer changed the file), the workbench stays open and the
     *  applied changes stay in memory. */
    @Test void aFailedSaveDuringCloseKeepsTheWorkbenchOpen() throws Exception {
        var opened = open();
        var symbol = named(opened.working(), "symbol");
        var consort = named(opened.working(), "consort");
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        List<String> failures = new java.util.concurrent.CopyOnWriteArrayList<>();
        var result = new AtomicReference<Boolean>();
        SwingUtilities.invokeAndWait(() -> {
            var workbench = new UnifiedWorkbenchPanel(opened.domain());
            panel.set(workbench);
            workbench.saveFailure(failures::add);
            edit(workbench, consort, "Rendered.Spouse");
            find(workbench, JButton.class, button -> "Apply field source".equals(button.getText()))
                    .doClick();
            workbench.unappliedDecision((construct, action) -> process.swing.Dialogs.UnappliedEdits.STAY);
            edit(workbench, consort, "Rendered.Children");
        });
        Files.writeString(opened.modelPath(), opened.savedModel() + " ");
        SwingUtilities.invokeAndWait(() -> {
            panel.get().choice((title, message, options, defaultOption) -> {
                assertTrue(message.contains("has unapplied edits"), message);
                assertTrue(message.contains("Field configuration EgyptianDeity.consort"), message);
                return 0;
            });
            panel.get().requestClose(result::set);
        });
        awaitSaved(panel.get());
        assertEquals(false, result.get(), "a failed save keeps the project and picker open");
        assertEquals(1, failures.size(), failures.toString());
        assertEquals("Rendered.Children", consort.mapping().propertyPid(),
                "the draft was applied and stays in memory");
        assertEquals("Rendered.Symbol", symbol.mapping().propertyPid());
        SwingUtilities.invokeAndWait(panel.get()::close);
    }

    @Test void aRefusedApplyKeepsTheWindowAndTheEdits() throws Exception {
        var opened = open();
        var symbol = named(opened.working(), "symbol");
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(opened.domain())) {
                find(workbench, SingleRootClassModelPanel.class, unused -> true).selectField(symbol);
                // Text from a selected section requires at least one path.
                var from = FieldReadingMenus.select(workbench, "Wikipedia", "Text from a selected section");
                String draft = from.getText();
                assertTrue(workbench.hasUnappliedEdits());
                boolean[] closed = {false};
                workbench.unappliedDecision((construct, action) ->
                        process.swing.Dialogs.UnappliedEdits.APPLY);
                find(workbench, SingleRootClassModelPanel.class, unused -> true)
                        .selectField(named(opened.working(), "consort"));
                assertEquals(draft, from.getText(),
                        "a refused Apply keeps the selection and the draft");

                workbench.choice((title, message, options, defaultOption) -> 0);
                workbench.persistenceConfirmation(message -> true);
                find(workbench, JButton.class, button -> "Save domain…".equals(button.getText()))
                        .doClick();
                assertFalse(workbench.saving(), "a refused Apply saves nothing");
                assertEquals(draft, from.getText());

                workbench.requestClose(confirmed -> closed[0] = confirmed);
                assertFalse(closed[0], "a refused Apply keeps the window open");
                assertEquals(draft, from.getText(), "and the edit");
                assertEquals(FieldSourceType.WIKIPEDIA_INFOBOX, symbol.mapping().sourceType());
            }
        });
        assertEquals(opened.savedModel(), Files.readString(opened.modelPath()));
    }

    @Test void classDraftStaysDiscardsAndSavesThroughTheSharedWorkflow() throws Exception {
        var opened = open();
        var clazz = opened.working().rootClass();
        var field = named(opened.working(), "symbol");
        var panel = new AtomicReference<UnifiedWorkbenchPanel>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                var workbench = new UnifiedWorkbenchPanel(opened.domain());
                panel.set(workbench);
                workbench.showSaveSuccess(false);
                var navigator = find(workbench, SingleRootClassModelPanel.class, unused -> true);
                navigator.selectClass(clazz);
                var settings = find(workbench, ConfigurationTreePanel.class,
                        tree -> "modelbuilder.source.configuration.tree".equals(tree.tree().getName()));
                var alias = find(settings, JTextField.class, input -> "class.alias".equals(input.getName()));
                String original = alias.getText();
                assertTrue(alias.isEditable());
                alias.setText("Deity cards");
                assertTrue(workbench.hasUnappliedEdits());
                alias.setText(original);
                assertFalse(workbench.hasUnappliedEdits());

                alias.setText("Deity cards");
                workbench.unappliedDecision((construct, action) -> {
                    assertEquals("Class EgyptianDeity", construct);
                    return process.swing.Dialogs.UnappliedEdits.STAY;
                });
                navigator.selectField(field);
                assertSame(clazz, navigator.selectedUserObject());
                assertEquals("Deity cards", alias.getText());
                assertEquals(original, clazz.alias());

                workbench.unappliedDecision((construct, action) -> process.swing.Dialogs.UnappliedEdits.DISCARD);
                navigator.selectField(field);
                assertSame(field, navigator.selectedUserObject());
                navigator.selectClass(clazz);
                assertEquals(original, alias.getText());

                alias.setText("Deity cards");
                workbench.unappliedDecision((construct, action) -> process.swing.Dialogs.UnappliedEdits.APPLY);
                navigator.selectField(field);
                assertSame(field, navigator.selectedUserObject());
                assertEquals("Deity cards", clazz.alias());
                assertFalse(workbench.hasUnappliedEdits());

                navigator.selectClass(clazz);
                alias.setText("Egyptian deities");
                workbench.choice((title, message, options, defaultOption) -> {
                    assertEquals("Apply and save", options[0]);
                    return 0;
                });
                workbench.persistenceConfirmation(message -> true);
                find(workbench, JButton.class, button -> "Save domain…".equals(button.getText())).doClick();
            });
            awaitSaved(panel.get());
            assertEquals("Egyptian deities",
                    new GeneratedProjectModelStore().load(opened.modelPath().toFile()).rootClass().alias());
        } finally {
            if (panel.get() != null) SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    @Test void graphDraftPreservesPathEditsAndRefusesAnInvalidApplyAtomically() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = positionGraphProject();
        var graph = model.findClass("PositionGraph");
        var start = graph.graphSource().startNode();
        var output = graph.graphSource().nextNodes().getFirst();
        var intermediate = new GraphDiscoveryConfiguration.NextNode(new GraphRelation("wikidata", "P279"),
                GraphTraversalDirection.OUTGOING, GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY,
                "", null);
        graph.graphSource(new GraphClassSource(start, List.of(intermediate, output)));
        var member = new WikidataDynamicObject("Q1", "Position");
        member.type("Position");
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(member), List.of(), null, model), null, List.of()),
                storage).write();
        var domain = DomainCatalog.modelBacked(storage).getFirst().opener().open();
        var working = domain.capability(ProjectBacking.class).projectModel();
        var activeGraph = working.findClass("PositionGraph");
        var modelFile = storage.modelFile(model.name());
        String saved = Files.readString(modelFile.toPath());
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = new UnifiedWorkbenchPanel(domain)) {
                var navigator = find(workbench, SingleRootClassModelPanel.class, unused -> true);
                navigator.selectClass(activeGraph);
                var settings = find(workbench, ConfigurationTreePanel.class,
                        tree -> "modelbuilder.graph.configuration.tree".equals(tree.tree().getName()));
                assertFalse(workbench.hasUnappliedEdits());
                selectGraphSection(settings, "path/node:0/edge");
                var change = find(settings, JButton.class, button -> "Change".equals(button.getText())
                        && button.isEnabled() && button.getParent().isVisible());
                var edge = change.getParent().getParent();
                var pid = find(edge, wikidata.ui.WikidataIdText.class, unused -> true);
                setGraphProperty(edge, "P361");
                selectGraphSection(settings, "path/node:1/edge");
                assertEquals("P31", pid.plainText());
                selectGraphSection(settings, "path/node:0/edge");
                assertEquals("P361", pid.plainText());
                assertEquals("P279", activeGraph.graphSource().nextNodes().getFirst().property().relationId());

                selectGraphSection(settings, "path/node:1/edge");
                find(edge, JButton.class, button -> "Remove".equals(button.getText())).doClick();
                selectGraphSection(settings, "path/add/edge");
                assertEquals("path/node:1/edge", settings.selectedNode().id().key());
                assertEquals("", pid.plainText());
                var alias = find(settings, JTextField.class, input -> "class.alias".equals(input.getName()));
                String originalAlias = alias.getText();
                alias.setText("Related positions");
                workbench.unappliedDecision((construct, action) -> {
                    assertEquals("Graph PositionGraph", construct);
                    return process.swing.Dialogs.UnappliedEdits.APPLY;
                });
                navigator.selectClass(working.rootClass());
                assertSame(activeGraph, navigator.selectedUserObject());
                assertEquals("", pid.plainText());
                assertEquals(originalAlias, activeGraph.alias());
                assertEquals("P279", activeGraph.graphSource().nextNodes().getFirst().property().relationId());

                workbench.choice((title, message, options, defaultOption) -> 0);
                workbench.persistenceConfirmation(message -> true);
                find(workbench, JButton.class, button -> "Save domain…".equals(button.getText())).doClick();
                assertFalse(workbench.saving());
                workbench.requestClose(confirmed -> assertFalse(confirmed, "an invalid draft closed the window"));
                assertTrue(workbench.hasUnappliedEdits());

                setGraphProperty(edge, "P527");
                find(workbench, JButton.class, button -> "Apply class settings".equals(button.getText())).doClick();
                assertEquals("Related positions", activeGraph.alias());
                assertEquals(List.of("P361", "P527"), activeGraph.graphSource().nextNodes().stream()
                        .map(node -> node.property().relationId()).toList());
                assertFalse(workbench.hasUnappliedEdits());
            }
        });
        assertEquals(saved, Files.readString(modelFile.toPath()), "Apply changes the working model only");
    }

    private static void setGraphProperty(Component editor, String property) {
        var change = find(editor, JButton.class, button -> "Change".equals(button.getText()));
        if (change.getParent().isVisible()) change.doClick();
        var input = find(editor, JTextField.class, unused -> true);
        assertTrue(input.isEditable());
        input.setText(property);
        find(editor, JButton.class, button -> "Set".equals(button.getText())).doClick();
    }

    private static void selectGraphSection(ConfigurationTreePanel settings, String key) {
        settings.select(settings.nodes().stream().filter(node -> key.equals(node.id().key()))
                .findFirst().orElseThrow().id());
    }

    private static void awaitSaved(UnifiedWorkbenchPanel workbench) throws Exception {
        await(() -> !workbench.saving(), "save did not finish");
    }

    private static void await(BooleanSupplier condition, String message) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (true) {
            boolean[] done = {false};
            SwingUtilities.invokeAndWait(() -> done[0] = condition.getAsBoolean());
            if (done[0]) return;
            if (System.currentTimeMillis() > deadline) throw new AssertionError(message);
            Thread.sleep(50);
        }
    }

    private static GeneratedFieldModel symbol(GeneratedProjectModel model) {
        return model.rootClass().fields().stream().filter(field -> field.name().equals("symbol"))
                .findFirst().orElseThrow();
    }

    private static <T extends Component> T find(Component root, Class<T> type, Predicate<T> match) {
        return descendants(root).filter(type::isInstance).map(type::cast).filter(match)
                .findFirst().orElseThrow(() -> new AssertionError("Missing " + type.getSimpleName()));
    }

    /** Whether {@code component} and every container up to {@code root} is visible. */
    private static boolean displayed(Component component, Component root) {
        for (Component current = component; current != null && current != root; current = current.getParent()) {
            if (!current.isVisible()) return false;
        }
        return true;
    }

    private static Stream<Component> descendants(Component component) {
        return component instanceof Container container
                ? Stream.concat(Stream.of(component),
                        Arrays.stream(container.getComponents()).flatMap(UnifiedWorkbenchPanelTest::descendants))
                : Stream.of(component);
    }
}
