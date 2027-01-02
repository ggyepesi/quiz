package domain.workbench.unified.ui;

import domain.curation.Corrections;
import domain.curation.CorrectionSource;
import domain.curation.Correction;
import domain.build.RelationChoices;
import dataset.DomainStorage;
import domain.DomainField;
import domain.DomainModel;
import domain.DomainSchemas;
import domain.build.DomainSave;
import domain.build.GenerationRun;
import domain.build.GraphApplication;
import domain.build.GraphDiscoveryResultStore;
import domain.build.ProjectBuild;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.compile.transform.PoolCopy;
import domain.workbench.execution.GenerationRunState;
import domain.workbench.execution.ui.GenerationWorkflows;
import domain.workbench.execution.ui.GraphResultPresentation;
import domain.workbench.execution.ui.InstancesWindow;
import domain.workbench.execution.ui.RunSection;
import domain.build.GraphResults;
import domain.runtime.WikidataDynamicObjectJsonStore.LoadedGroupRoot;
import domain.compile.transform.TransformationExecution;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.FieldSourceBindings;
import domain.config.FieldDefinition;
import domain.config.BuildOperation;
import domain.config.ModelSourceExecutionPlan;
import domain.config.OwnedFieldSources;
import domain.curation.CorrectionsSidecar;
import domain.curation.Curatable;
import domain.curation.CurationStaging;
import domain.curation.IdentitySubjects;
import domain.curation.ManualCuration;
import domain.curation.TableMembershipReview;
import domain.curation.ui.MergePanel;
import domain.curation.ui.TableMembershipReviewPanel;
import domain.datasource.Datasources;
import domain.datasource.EntityRef;
import domain.datasource.discovery.ui.DiscoveryWorkbench;
import domain.transform.ui.BoundedInstanceSelection;
import domain.transform.pipeline.ui.FilterGroupsPanel;
import domain.datasource.api.ConfigurationElement;
import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceExecutionPlan;
import domain.transform.ui.ConfiguredFieldEvidenceActions;
import domain.transform.ui.IdentityResolutionWorkflow;
import domain.transform.ui.ProjectBacking;
import domain.config.FieldDefinitions;
import domain.transform.ui.TransformController;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.ValidationPanel;
import domain.transform.ui.WorkbenchPurpose;
import domain.workbench.configuration.ui.ProjectConfigurationPanel;
import domain.workbench.modelbuilder.ui.SubclassDiscoveryPanel;
import domain.workbench.execution.ui.BuildProjectWorkflow;
import domain.workbench.execution.ui.QueryObjectResultPanel;
import domain.workbench.execution.ui.RunInspectorFrame;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.modelbuilder.ui.GraphRunWorkflow;
import domain.workbench.ui.ProjectManagement;
import domain.workbench.ui.WorkbenchActionResultNavigator;
import domain.workbench.ui.WorkbenchResultViews;
import objectview.utils.swing.WrapLayout;
import process.swing.DetachablePanel;
import process.swing.Dialogs;
import process.swing.SwingCancellationConfirmation;
import process.swing.SwingProcessInputHandler;
import process.swing.SwingProcessRunner;
import process.swing.workflow.SwingProcessWorkflow;
import work.QueryContext;
import work.Query;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.SwingConstants;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.event.ActionEvent;
import javax.swing.JRootPane;
import java.awt.FlowLayout;
import java.util.List;
import java.io.File;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/** One opened project for field acquisition, local transformations and builds. */
public final class UnifiedWorkbenchPanel extends JPanel implements AutoCloseable {
    private DomainModel domain;
    private ProjectBacking project;
    private final SwingQuerySession queries;
    private ProjectConfigurationPanel configuration;
    private TransformController transform;
    private final WorkbenchActionResultNavigator buildActions = new WorkbenchActionResultNavigator();
    private final JTabbedPane actionTabs = new JTabbedPane();
    private final WorkbenchActionResultNavigator transformActions =
            WorkbenchActionResultNavigator.withDockedDetail();
    private final DiscoveryWorkbench discovery;
    private final SubclassDiscoveryPanel membershipDiscovery = new SubclassDiscoveryPanel(false);
    private final WorkbenchActionResultNavigator.Action previewAction;
    private final WorkbenchActionResultNavigator.Action transformClassesAction;
    private final WorkbenchActionResultNavigator.Action filterGroupsAction;
    private final WorkbenchActionResultNavigator.Action curateFieldAction;
    private final JPanel transformClassesDetail = new JPanel(new BorderLayout());
    private final JPanel filterGroupsDetail = new JPanel(new BorderLayout());
    private FilterGroupsPanel filterGroups;
    private final JPanel mergeDetail = new JPanel(new BorderLayout());
    private MergePanel mergePanel;
    private boolean mergeSelected;
    private RunInspectorFrame savedLogInspector;
    private final JPanel fieldCurationDetail = new JPanel(new BorderLayout());
    private final JPanel identityCurationDetail = new JPanel(new BorderLayout());
    private ValidationPanel curationPanel;
    private boolean fieldCurationSelected;
    private boolean identityCurationSelected;
    private final SwingProcessRunner identityRunner;
    private final java.util.Set<String> editedGroupTypes = new java.util.LinkedHashSet<>();
    private boolean filterGroupsSelected;
    private boolean transformClassesSelected;
    private final WorkbenchActionResultNavigator.Action buildAction;
    private final WorkbenchActionResultNavigator.Action loadInstancesAction;
    private final JPanel loadInstancesDetail = new JPanel(new BorderLayout());
    private final JButton loadInstances = new JButton("Load instances");
    private final JButton showLoadedInstances = new JButton("Show instances");
    /** The domain available to Show instances, including the run loaded when opening a project. */
    private DomainModel shownInstances;
    private boolean instancesReady;
    private final JButton cancelLoadInstances = new JButton("Cancel load");
    private final JTextArea loadInstancesStatus = new JTextArea();
    /** The one instances view: Load instances and a completed build both fill it. The
     *  application hosts it in its own window, as ModelBuilder does. */
    private final GenerationRunState runState = new GenerationRunState();
    private final InstancesWindow instancesWindow;
    private final RunSection runSection;
    private final GenerationWorkflows generationWorkflows;
    private final SwingProcessRunner generationRunner;
    private Consumer<InstancesShown> instancesShown;
    private boolean installingRun;
    private boolean generating;
    private String generationStatus = "Running generation";
    private boolean loadingInstances;
    private boolean loadInstancesActionSelected;
    private final WorkbenchActionResultNavigator.Action graphRunAction;
    private final WorkbenchActionResultNavigator.Action graphReviewAction;
    private final GraphDecisionReviewPanel graphReview;
    private final ConfiguredFieldEvidenceActions evidenceActions;
    private final SwingProcessRunner buildRunner;
    private final SwingProcessRunner graphRunner;
    private final JPanel graphRunDetail = new JPanel(new BorderLayout());
    private final JButton planGraph = new JButton("Plan graph run");
    private final JLabel graphRunStatus = new JLabel();
    private final JPanel buildDetail = new JPanel(new BorderLayout());
    private final JPanel buildStart = new JPanel(new BorderLayout());
    private final JScrollPane buildEditorScroll = new JScrollPane();
    private final JLabel buildStatus = new JLabel();
    private final JButton planBuild = new JButton("Plan build");
    private final AbstractAction retryBuildLookups = new AbstractAction(BuildProjectWorkflow.RETRY_FAILED_LOOKUPS) {
        @Override public void actionPerformed(ActionEvent event) { planBuild(true); }
    };
    private final JButton editBuild = new JButton("Edit build steps");
    private javax.swing.JDialog membershipReviewWindow;
    private final JButton inspectMembership = new JButton("Review saved membership…");
    private final JButton inspectTableMembership = new JButton("Review retained table rows…");
    private final JLabel membershipReviewStatus = new JLabel();
    private final WorkbenchResultViews previewResults = new WorkbenchResultViews();
    private final JButton preview = new JButton("Preview population");
    private final JButton cancelPreview = new JButton("Cancel preview");
    private final JLabel previewStatus = new JLabel();
    private final DatasourceRegistry datasources = Datasources.standard();
    private final JTextArea planText = new JTextArea(8, 34);
    private final JButton save;
    private final JLabel saveStatus = new JLabel();
    private final String saveVerb;
    private SourceExecutionPlan plan;
    private String planProblem;
    private boolean saving;
    private boolean previewing;
    private boolean building;
    private boolean runningGraph;
    private boolean graphPlanOpen;
    private boolean graphRunActionSelected;
    private boolean buildPlanOpen;
    private boolean retryBuildAvailable;
    private boolean buildActionSelected;
    private DomainModel builtDomain;
    private GeneratedClassModel graphAwaitingReview;
    private boolean previewCompleted;
    private boolean previewActionSelected;
    private GeneratedFieldModel selectedField;
    private GeneratedClassModel selectedClass;
    private final JComboBox<GeneratedClassModel> generationClass = new JComboBox<>();
    private GeneratedClassModel previewInput;
    private EvidenceTarget evidenceTarget;
    private ValidationPanel runningEvidence;

    private record EvidenceTarget(GeneratedFieldModel field, FieldDefinition definition,
            List<SourceBinding> recipes) { }

    public UnifiedWorkbenchPanel(DomainModel domain) {
        this(domain, new SwingQuerySession(new QueryContext()));
    }

    public UnifiedWorkbenchPanel(DomainModel domain, SwingQuerySession queries) {
        super(new BorderLayout(4, 4));
        this.domain = domain;
        this.queries = queries;
        buildRunner = new SwingProcessRunner(queries.runner().context(), queries.logs(),
                new SwingProcessInputHandler(this));
        graphRunner = new SwingProcessRunner(queries.runner().context(), queries.logs(),
                new SwingProcessInputHandler(this));
        generationRunner = new SwingProcessRunner(queries.runner().context(), queries.logs(),
                new SwingProcessInputHandler(this));
        identityRunner = new SwingProcessRunner(queries.runner().context(), queries.logs(),
                process.ProcessInputHandler.unsupported());
        transform = new TransformController(domain, null);
        project = Objects.requireNonNull(domain.capability(ProjectBacking.class),
                "Open a model-backed project to edit field configuration");
        queries.logs().saveContext(project.projectName(),
                project.modelFile().getAbsoluteFile().getParentFile().toPath());
        saveVerb = ProjectManagement.saveAction(project.projectKind());
        save = new JButton(saveVerb + "…");
        save.addActionListener(event -> confirmSave());
        planText.setName("field.acquisition.plan");
        planText.setEditable(false);
        planText.setLineWrap(true);
        planText.setWrapStyleWord(true);

        var discoveryActions = new WorkbenchActionResultNavigator();
        discovery = new DiscoveryWorkbench(transform, discoveryActions, queries);
        membershipDiscovery.setQueryRunner(queries.runner());
        discoveryActions.addAction(discovery.contextSource(DiscoveryWorkbench.Source.WIKIDATA),
                "membership-types", "Find membership types", membershipDiscovery, null);

        var datasourceActions = new WorkbenchActionResultNavigator();
        var selectedFieldSource = datasourceActions.addSource("selected-field", "Selected field", null);
        var acquisition = datasourceActions.addAction(selectedFieldSource,
                "field-acquisition-plan", "Field acquisition plan", new JScrollPane(planText), null);
        evidenceActions = new ConfiguredFieldEvidenceActions(datasourceActions, selectedFieldSource, "field-evidence",
                this::evidencePanel);
        refreshEvidence();
        var logs = new JButton("Query logs…");
        logs.addActionListener(event -> queries.showLogs(this));
        var savedLogs = new JButton("Open saved query log…");
        savedLogs.addActionListener(event -> openSavedLog());
        var transformSource = transformActions.addSource("transform", "Transform", null);
        transformClassesAction = transformActions.addAction(transformSource, "classes", "Classes",
                transformClassesDetail, this::showTransformPanels);
        filterGroupsAction = transformActions.addAction(transformSource, "filter-groups", "Groups",
                filterGroupsDetail, this::showTransformPanels);
        curateFieldAction = transformActions.addAction(transformClassesAction, "curate-field", "Curate field",
                fieldCurationDetail, null);
        var resolveIdentities = transformActions.addAction(transformSource, "resolve-identities",
                "Wikidata identities", identityCurationDetail, null);
        var mergeDuplicates = transformActions.addAction(transformSource, "merge-duplicates",
                "Merge duplicate instances", mergeDetail, null);
        var previewDetail = new JPanel(new BorderLayout());
        var previewTools = new JPanel(new FlowLayout(FlowLayout.LEFT));
        SwingCancellationConfirmation.wire(cancelPreview, this,
                () -> previewing && queries.runner().isRunning(), queries.runner()::cancel);
        previewTools.add(preview);
        previewTools.add(cancelPreview);
        previewTools.add(previewStatus);
        previewDetail.add(previewTools, BorderLayout.NORTH);
        previewResults.setName("transform.preview.results");
        previewDetail.add(previewResults, BorderLayout.CENTER);
        previewAction = transformActions.addAction(transformSource, "preview-population", "Preview population",
                previewDetail, null);
        preview.addActionListener(event -> previewPopulation());
        queries.runner().onRunningChanged(running -> {
            if (previewing) {
                if (!running) finishPreview();
            } else {
                configuration.setEditingEnabled(!running);
                updateSave();
            }
        });
        var projectActions = buildActions.addSource("project", "Project", null);
        buildAction = buildActions.addAction(projectActions, "build-project", "Build project", buildDetail, null);
        var membershipDetail = new JPanel(new BorderLayout());
        var membershipTools = new JPanel(new WrapLayout(FlowLayout.LEFT, 5, 5));
        membershipTools.add(inspectMembership);
        membershipTools.add(inspectTableMembership);
        membershipDetail.add(membershipTools, BorderLayout.NORTH);
        membershipDetail.add(membershipReviewStatus, BorderLayout.CENTER);
        membershipReviewStatus.setVerticalAlignment(SwingConstants.TOP);
        buildActions.addAction(projectActions, "membership-review", "Membership review", membershipDetail, null);
        inspectMembership.addActionListener(event -> reviewSavedMembership());
        inspectTableMembership.addActionListener(event -> reviewTableMembership());
        var loadInstancesTools = new JPanel(new WrapLayout(FlowLayout.LEFT, 5, 5));
        loadInstancesTools.add(loadInstances);
        loadInstancesTools.add(cancelLoadInstances);
        showLoadedInstances.setName("load.instances.show");
        showLoadedInstances.setEnabled(false);
        showLoadedInstances.addActionListener(event -> {
            revealInstances(true);
        });
        loadInstancesTools.add(showLoadedInstances);
        loadInstancesStatus.setName("load.instances.status");
        loadInstancesStatus.setEditable(false);
        loadInstancesStatus.setOpaque(false);
        loadInstancesStatus.setLineWrap(true);
        loadInstancesStatus.setWrapStyleWord(true);
        loadInstancesDetail.add(loadInstancesTools, BorderLayout.NORTH);
        loadInstancesDetail.add(loadInstancesStatus, BorderLayout.CENTER);
        SwingCancellationConfirmation.wire(cancelLoadInstances, this,
                () -> loadingInstances && queries.runner().isRunning(), queries.runner()::cancel);
        loadInstancesAction = buildActions.addAction(projectActions, "load-instances", "Saved instances",
                loadInstancesDetail, null);
        loadInstances.addActionListener(event -> loadSavedInstances());
        graphRunAction = buildActions.addAction(projectActions, "run-graph", "Run graph", graphRunDetail, null);
        planGraph.addActionListener(event -> planGraphRun());
        graphReview = new GraphDecisionReviewPanel(project,
                () -> !busy() && configuration.resolveUnappliedEdits("loading graph annotations"),
                loading -> {
                    configuration.setEditingEnabled(!loading);
                    updateSave();
                }, queries::info, this::graphAnnotationsChanged, this::applyGraphResult);
        graphReviewAction = buildActions.addAction(buildAction, "review-graph-decisions",
                "Review graph decisions", graphReview, graphReview::refresh);
        instancesWindow = new InstancesWindow(this, project.projectModel(), runState,
                null, this::showGraphFrontier, null,
                () -> project.modelFile(), population -> {
                    if (busy() || !configuration.resolveUnappliedEdits("creating a population selection")) return;
                    project.projectModel().replaceSelection(population);
                    project.populationChanged(population);
                    showNewConstruct(population);
                    declarationChanged();
                });
        instancesWindow.view().editGroupMembership(
                () -> !busy() && configuration.resolveUnappliedEdits("editing group members"),
                () -> {
                    discardTransformPanels();
                    if (buildPlanOpen) resetBuild("");
                });
        instancesWindow.instanceDomain(domain);
        generationWorkflows = new GenerationWorkflows(run -> installAcceptedRun(run, true),
                () -> { }); // the accepted result is revealed once its curation view is ready
        var savedRun = domain.capability(DomainCatalog.SavedRun.class);
        if (savedRun != null) {
            var loaded = savedRun.loaded();
            graphReview.results().restore(loaded.projection().objects(), queries::info);
            runState.restoreGraphLedger(loaded.projection().graphDiscovery());
            runState.accept(loaded.run(), true);
            runState.refreshNameCollisions();
            setInstanceDomain(domain);
            if (loaded.stale()) queries.info(loaded.staleWarning());
        }
        runSection = new RunSection(new RunSection.Actions(
                () -> startGeneration("generating the selected class", () -> generateClass(false)),
                () -> startGeneration("generating the project", this::generateDomain),
                // Build project, Show instances and Statements are already this workbench's
                // own actions (Build → Project, Saved instances, Discovery); no second route.
                null,
                () -> startGeneration("remapping instances", () -> generationWorkflows.remap(
                        project.projectModel(), runState.current(), runState.graphLedger())),
                () -> startGeneration("enriching instances", () -> generationWorkflows.enrich(
                        project.projectModel(), runState.current(), generationResultSave(false))),
                null,
                () -> GenerationWorkflows.showReport(this, generationRunner, project.projectName(),
                        runState.workflowSubject(), runState.current()),
                null,
                () -> startGeneration("generating the selected class to add", () -> generateClass(true))),
                depth -> {
                    var clazz = generationClass();
                    if (clazz == null || clazz.isImported()) return;
                    clazz.generationDepth(depth);
                    project.recordModelChange("Generation depth for " + clazz.className());
                    updateSave();
                });
        var singleStepControls = new JPanel(new BorderLayout());
        var singleStepScope = new JPanel(new BorderLayout());
        singleStepScope.add(Dialogs.wrapped("Run an operation on its own. Class generation can save its reviewed result here. For the full build, choose Build project."), BorderLayout.NORTH);
        var classRow = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 2));
        var classLabel = new JLabel("Class:");
        classLabel.setLabelFor(generationClass);
        generationClass.setName("build.single-step.class");
        classRow.add(classLabel);
        classRow.add(generationClass);
        singleStepScope.add(classRow, BorderLayout.CENTER);
        singleStepControls.add(singleStepScope, BorderLayout.NORTH);
        singleStepControls.add(runSection, BorderLayout.CENTER);
        var singleStepDetail = new JPanel(new BorderLayout());
        singleStepDetail.add(singleStepControls, BorderLayout.NORTH);
        buildActions.addAction(projectActions, "run-single-step", "Run a single step", singleStepDetail, null);
        generationRunner.onRunningChanged(running -> {
            generating = running;
            configuration.setEditingEnabled(!running);
            updateSave();
        });
        planBuild.addActionListener(event -> planBuild(false));
        editBuild.addActionListener(event -> toggleBuildEditor());
        var buildControls = new JPanel(new WrapLayout(FlowLayout.LEFT, 5, 5));
        buildControls.add(planBuild);
        buildControls.add(new JButton(retryBuildLookups));
        buildControls.add(editBuild);
        buildControls.add(buildStatus);
        buildStart.add(buildControls, BorderLayout.NORTH);
        buildEditorScroll.setBorder(BorderFactory.createEmptyBorder());
        buildEditorScroll.setVisible(false);
        buildStart.add(buildEditorScroll, BorderLayout.CENTER);
        buildRunner.onRunningChanged(running -> {
            building = running;
            configuration.setEditingEnabled(!running);
            updateSave();
        });
        graphRunner.onRunningChanged(running -> {
            runningGraph = running;
            configuration.setEditingEnabled(!running);
            updateSave();
        });
        resetBuild("");
        resetGraphRun("");
        transformActions.setSelectionListener(selection -> {
            filterGroupsSelected = filterGroupsAction.id().equals(selection.id());
            transformClassesSelected = transformClassesAction.id().equals(selection.id());
            if (filterGroups != null) filterGroups.classesActive(transformClassesSelected);
            previewActionSelected = isActionOrResult(previewAction, selection);
            mergeSelected = mergeDuplicates.id().equals(selection.id());
            if (mergeSelected) showMerge();
            boolean wasCurating = fieldCurationSelected || identityCurationSelected;
            fieldCurationSelected = curateFieldAction.id().equals(selection.id());
            identityCurationSelected = resolveIdentities.id().equals(selection.id());
            if (wasCurating || fieldCurationSelected || identityCurationSelected) refreshCuration();
        });
        buildActions.setSelectionListener(selection -> {
            buildActionSelected = isActionOrResult(buildAction, selection);
            loadInstancesActionSelected = isActionOrResult(loadInstancesAction, selection);
            if (loadInstancesActionSelected && !loadingInstances) showLoadInstancesReadiness();
            graphRunActionSelected = isActionOrResult(graphRunAction, selection);
        });
        for (var navigator : List.of(discoveryActions, buildActions, datasourceActions, transformActions)) {
            navigator.expandSources();
        }
        datasourceActions.selectAction(acquisition);
        buildActions.selectAction(buildAction);
        transformActions.selectAction(previewAction);
        compilePlan();
        configuration = projectConfiguration();
        discovery.webSourceProjectEdits(() -> !busy() && configuration.resolveUnappliedEdits("editing web page sources"),
                () -> {
                    project.recordModelChange("Web page sources");
                    updateSave();
                });
        discovery.publicationProjectEdits(
                () -> !busy() && configuration.resolveUnappliedEdits("saving cited evidence"),
                source -> {
                    showNewConstruct(source);
                    declarationChanged();
                    updateSave();
                }, this::curationChanged, () -> {
                    project.recordModelChange("Page maps");
                    configuration.refreshOutline();
                    declarationChanged();
                    updateSave();
                }, (type, admissions) ->
                        startGeneration("generating reviewed " + type + " cards", () -> {
                            if (!canGenerateClass()) return null;
                            var model = project.projectModel();
                            var clazz = model.findClass(type);
                            if (clazz == null || clazz.isImported() || !clazz.classKind().identityFromSource()) {
                                saveStatus.setText("This class can no longer load reviewed Wikidata identities.");
                                return null;
                            }
                            return generationWorkflows.generateReviewedMembers(model, clazz,
                                    admissions, runState.current(), generationResultSave(true));
                        }));
        attachBuildEditor();
        identityRunner.onRunningChanged(running -> {
            configuration.setEditingEnabled(!running);
            updateSave();
        });
        refreshGenerationClasses();
        generationClass.addActionListener(event -> updateGenerationControls());
        discovery.selection().addHost(new BoundedInstanceSelection.Host() {
            @Override public void selectionChanged(String reason) { }
            @Override public void updateActions() { updateSave(); }
        });
        actionTabs.setName("unified.action-tabs");
        actionTabs.addTab("Configuration", configuration);
        actionTabs.addTab("Discovery", discoveryActions);
        actionTabs.addTab("Build", buildActions);
        actionTabs.addTab("Datasource", datasourceActions);
        actionTabs.addTab("Transform", new DetachablePanel(
                transformActions, () -> "Transform — " + project.projectName()));
        add(actionTabs, BorderLayout.CENTER);

        var footer = new JPanel(new WrapLayout(FlowLayout.RIGHT, 5, 5));
        footer.add(saveStatus);
        footer.add(logs);
        footer.add(savedLogs);
        footer.add(save);
        add(footer, BorderLayout.SOUTH);
        updateSave();
    }

    private GeneratedClassModel generationClass() {
        return (GeneratedClassModel) generationClass.getSelectedItem();
    }

    private void refreshGenerationClasses() {
        var model = project.projectModel();
        var choices = model.declaredClasses().stream()
                .filter(clazz -> !clazz.isImported() || GenerationWorkflows.membershipProblem(model, clazz) == null)
                .sorted(java.util.Comparator.comparing(GeneratedClassModel::className, String.CASE_INSENSITIVE_ORDER))
                .toList();
        var current = generationClass();
        var selected = current == null ? null : choices.stream()
                .filter(clazz -> clazz.declarationId().equals(current.declarationId())).findFirst().orElse(null);
        var items = new DefaultComboBoxModel<>(choices.toArray(GeneratedClassModel[]::new));
        items.setSelectedItem(selected == null && choices.size() == 1 ? choices.getFirst() : selected);
        generationClass.setModel(items);
        updateGenerationControls();
    }

    private void updateGenerationControls() {
        var clazz = generationClass();
        if (clazz != null) runSection.syncDepth(clazz.generationDepth());
        boolean locked = busy();
        generationClass.setEnabled(!locked && generationClass.getItemCount() > 0);
        runSection.setRunLocked(locked, runState.current() != null, clazz != null);
    }

    private GenerationWorkflows.Action generateClass(boolean append) {
        if (!canGenerateClass()) return null;
        var live = project.projectModel();
        var clazz = generationClass();
        String problem = GenerationWorkflows.membershipProblem(live, clazz);
        if (problem != null) {
            saveStatus.setText(problem);
            return null;
        }
        return generationWorkflows.generateClass(live, clazz, runSection.depth(), runState.current(),
                append, generationResultSave(true));
    }

    private boolean canGenerateClass() {
        if (runState.hasUnsavedInstances()) {
            saveStatus.setText("Save or reload the current instances before generating a class.");
            return false;
        }
        if (!editedGroupTypes.isEmpty() || !graphReview.editedFiles().isEmpty()) {
            saveStatus.setText("Save the group or graph changes before generating a class.");
            return false;
        }
        return true;
    }

    private GenerationWorkflows.ResultSave generationResultSave(boolean classUpdate) {
        var owner = project;
        String signature = DomainSave.signature(owner.projectModel());
        String subject = runState.workflowSubject();
        var previous = runState.current();
        var ledger = runState.graphLedger();
        var annotations = graphReview.annotations();
        var editedTypes = Set.copyOf(editedGroupTypes);
        var groups = transform.editedGroupRoots(editedTypes);
        return new GenerationWorkflows.ResultSave(owner.saveGuard(), ledger, annotations, groups, () -> {
            if (busy() || owner != project || previous != runState.current() || !subject.equals(runState.workflowSubject())
                    || !signature.equals(DomainSave.signature(project.projectModel()))
                    || ledger != runState.graphLedger() || configuration.hasUnappliedEdits() || hasPendingCuration()
                    || !annotations.equals(graphReview.annotations())
                    || !editedTypes.equals(editedGroupTypes)
                    || classUpdate && runState.hasUnsavedInstances()) {
                throw new IllegalStateException("The project changed. Run the action again to review the current changes.");
            }
        }, (run, result) -> {
            project.modelSaved();
            graphReview.saved();
            editedGroupTypes.clear();
            result.report().forEach(queries::info);
            instancesWindow.savedRelationshipsChanged();
            installAcceptedRun(run, true, true);
        });
    }

    private GenerationWorkflows.Action generateDomain() {
        var model = project.projectModel();
        var results = graphReview.results();
        var additions = results == null ? Map.<String, List<String>>of()
                : results.pendingPopulationAcquisitions(runState.current() == null
                        ? List.of() : runState.current().dynamicObjects());
        if (additions.isEmpty() && model.classes().stream()
                .noneMatch(clazz -> GenerationWorkflows.membershipProblem(model, clazz) == null)) {
            saveStatus.setText(GenerationWorkflows.membershipProblem(model, model.rootClass()));
            return null;
        }
        return generationWorkflows.generateDomain(model, runState.graphLedger(), additions,
                project.saveGuard().storage(), runState.takeGenerationReason(), runState.current(),
                file -> GenerationWorkflows.chooseRecovery(this, file));
    }

    private void startGeneration(String activity,
            java.util.function.Supplier<GenerationWorkflows.Action> prepare) {
        if (busy() || !configuration.resolveUnappliedEdits(activity)) return;
        if (hasPendingCuration()) {
            saveStatus.setText("Save the curation changes before " + activity + ".");
            return;
        }
        if (project.saveGuard() == null) {
            saveStatus.setText("Open a saved project to run generation.");
            return;
        }
        try {
            var action = prepare.get();
            if (action == null) return;
            queries.logs().registerPipeline(action.logTitle(), action.pipeline(), action.projectName(),
                    project.snapshotFile().getAbsoluteFile().getParentFile().toPath());
            var plannedProject = project;
            var plannedSignature = DomainSave.signature(project.projectModel());
            var plannedSubject = runState.workflowSubject();
            var plannedLedger = runState.graphLedger();
            SwingProcessWorkflow.start(this, generationRunner, action, null, () -> {
                if (busy() || !configuration.resolveUnappliedEdits(activity)) return false;
                if (hasPendingCuration()) {
                    Dialogs.showMessage(this, "Save the curation changes before starting this operation.",
                            "Unsaved curation", JOptionPane.INFORMATION_MESSAGE);
                    return false;
                }
                if (project != plannedProject || !plannedSubject.equals(runState.workflowSubject())
                        || plannedLedger != runState.graphLedger()
                        || !plannedSignature.equals(DomainSave.signature(project.projectModel()))) {
                    Dialogs.showMessage(this, "The project or loaded instances changed. Open a new plan.",
                            "Plan is out of date", JOptionPane.WARNING_MESSAGE);
                    return false;
                }
                generationStatus = action.logTitle();
                return true;
            });
        } catch (Exception failure) {
            saveStatus.setText("Could not start " + activity + ": " + failure.getMessage());
        }
    }

    void installAcceptedRun(GenerationRun run, boolean reveal) {
        installAcceptedRun(run, reveal, false);
    }

    private void installAcceptedRun(GenerationRun run, boolean reveal, boolean alreadySaved) {
        if (busy()) throw new IllegalStateException("Finish the current action before accepting instances.");
        if (hasPendingCuration()) throw new IllegalStateException("Save curation before accepting instances.");
        runState.accept(run, alreadySaved);
        installingRun = true;
        configuration.setEditingEnabled(false);
        updateSave();
        var working = project;
        // The live group trees belong to the Swing thread; capture them before the worker reads the run.
        List<LoadedGroupRoot> editedGroups = transform.editedGroupRoots(editedGroupTypes);
        new SwingWorker<DomainModel, Void>() {
            @Override protected DomainModel doInBackground() {
                return DomainCatalog.inspectWorkingRun(working, run);
            }

            @Override protected void done() {
                String failure = null;
                try {
                    var inspected = get();
                    closeMergePanel();
                    domain = inspected;
                    project = inspected.capability(ProjectBacking.class);
                    graphReview.useProject(project);
                    transform.replaceLoadedDomain(inspected, editedGroups);
                    if (mergeSelected) showMerge();
                    discardTransformPanels();
                    if (filterGroupsSelected || transformClassesSelected) showTransformPanels();
                    discovery.refreshInstances();
                    refreshCuration();
                    evidenceTarget = null;
                    refreshEvidence();
                    runState.refreshNameCollisions();
                    updateInstances(inspected, reveal);
                } catch (Exception error) {
                    instancesWindow.instanceDomain(null);
                    instancesWindow.refreshRun();
                    failure = "Could not apply curation to the accepted run: " + error.getMessage();
                    queries.info(failure);
                } finally {
                    installingRun = false;
                    configuration.setEditingEnabled(true);
                    updateSave();
                    if (failure != null) saveStatus.setText(failure);
                }
            }
        }.execute();
    }

    private void showGraphFrontier() {
        if (busy() || runState.current() == null
                || !configuration.resolveUnappliedEdits("reviewing the graph frontier")) return;
        var action = new domain.workbench.modelbuilder.ui.GraphFrontierWorkflowAction(
                runState.workflowSubject(), runState.visibleGraphLedger(), instancesWindow.reviewableEdges(),
                runState.current().dynamicObjects(), decisions -> {
                    var edges = instancesWindow.reviewableEdges();
                    for (var decision : decisions) edges.stream()
                            .filter(edge -> edge.id().equals(decision.patternId())).findFirst()
                            .ifPresent(edge -> runState.queueExpansion(edge,
                                    EntityRef.wikidata(decision.qid())));
                    instancesWindow.frontierChanged();
                    runState.explainNextGeneration("Expand " + decisions.size() + " graph-frontier node(s)");
                    updateSave();
                }, runSection::requestDomainGeneration);
        SwingProcessWorkflow.start(this, generationRunner, action);
    }

    private void applyGraphResult(GraphDiscoveryResultStore.Artifact artifact) {
        if (busy()) return;
        var model = project.projectModel();
        var graph = model.findClass(artifact.type());
        String signature = GraphResults.configurationSignature(model, graph);
        if (!configuration.resolveUnappliedEdits("applying graph annotations")) return;
        if (!signature.equals(GraphResults.configurationSignature(model, graph))
                || !artifact.configurationSignature().isBlank()
                        && !signature.equals(artifact.configurationSignature())) {
            saveStatus.setText("The configuration changed. Run " + artifact.type() + " again before applying it.");
            return;
        }
        if (!confirmPersistence.test("Apply accepted instances of " + artifact.type()
                + " to " + artifact.outputClass() + "? Save writes "
                + project.snapshotFile().getPath() + ".")) return;
        try {
            var outcome = GraphApplication.apply(artifact, project.projectModel(), runState.current());
            if (outcome instanceof GraphApplication.AwaitingDecision waiting) {
                saveStatus.setText(waiting.message());
                return;
            }
            var applied = (GraphApplication.Applied) outcome;
            graphReview.results().markApplied(project.projectModel().findClass(artifact.type()), applied.result());
            installAcceptedRun(applied.run(), true);
        } catch (Exception failure) {
            saveStatus.setText("Could not apply graph annotations: " + failure.getMessage());
        }
    }

    private static boolean isActionOrResult(WorkbenchActionResultNavigator.Action action,
            WorkbenchActionResultNavigator.Selection selection) {
        return action.id().source().equals(selection.id().source())
                && action.id().action().equals(selection.id().action());
    }

    /** The Transform tab's action/result navigator (filter groups, population preview). */
    public JComponent transformView() {
        return transformActions;
    }

    private ProjectConfigurationPanel projectConfiguration() {
        var panel = ProjectConfigurationPanel.editWorkingConfiguration(project, transform,
                this::constructSelected, this::fieldApplied, this::classApplied,
                this::refreshPreview, this::updateSave, this::declarationChanged);
        panel.useQueryRunner(queries.runner());
        return panel;
    }

    private void showNewConstruct(Object construct) {
        configuration.showNewConstruct(construct);
        actionTabs.setSelectedComponent(configuration);
    }

    private boolean canRunGraph() {
        if (project.saveGuard() == null || !GraphRunWorkflow.hasTraversal(selectedClass)) return false;
        var model = project.projectModel();
        return !selectedClass.isImported() || model.importedGraphInputs(selectedClass.declarationId()) != null
                || model.buildOperations().stream().anyMatch(step ->
                        step.kind() == BuildOperation.Kind.RUN_GRAPH_CONSTRAINT && step.target(model) == selectedClass);
    }

    private void resetGraphRun(String message) {
        graphPlanOpen = false;
        if (graphRunActionSelected) buildActions.selectAction(graphRunAction);
        buildActions.clearResults(graphRunAction);
        graphRunStatus.setText(message.isBlank() ? (canRunGraph()
                ? "Plan " + selectedClass.className() + " with its configured start input."
                : "Select a configured local graph class.") : message);
        var controls = new JPanel(new FlowLayout(FlowLayout.LEFT));
        controls.add(planGraph);
        controls.add(graphRunStatus);
        graphRunDetail.removeAll();
        graphRunDetail.add(controls, BorderLayout.NORTH);
        graphRunDetail.revalidate();
        graphRunDetail.repaint();
        planGraph.setEnabled(!busy() && canRunGraph());
    }

    private void planGraphRun() {
        if (busy() || !canRunGraph() || !configuration.resolveUnappliedEdits("planning the graph run")) return;
        var graph = selectedClass;
        var file = graphReview.annotationFile(graph);
        try {
            var run = runState.current();
            // Only a hierarchy scope reads the run's class memberships; other graphs keep
            // the open domain's instances, including edits made after generation.
            var inputs = run != null && graph.graphSource() != null
                    && graph.graphSource().hierarchyScope() != null
                    ? run.graphInputs(graph) : domain.instances();
            var action = GraphRunWorkflow.action(project.projectModel(), graph, inputs, file,
                    new GraphRunWorkflow.ResultHandling("Keep annotations", "Close without keeping annotations",
                            "Keep annotations adds these decisions to the open project. "
                                    + saveVerb + " writes " + file.getPath() + ".",
                            () -> graphReview.previousForRun(graph),
                            artifact -> graphReview.keepRun(graph, artifact),
                            () -> buildActions.selectAction(graphReviewAction)));
            graphPlanOpen = true;
            SwingProcessWorkflow.embed(graphRunner, action, new SwingProcessWorkflow.Embedded(
                    graphRunDetail, () -> {
                        if (busy() || !configuration.resolveUnappliedEdits("running the graph")
                                || !graphPlanOpen || selectedClass != graph) return false;
                        graphPlanOpen = false;
                        queries.logs().registerPipeline("Run graph — " + graph.className(),
                                action.pipeline(), project.projectName(), file.getAbsoluteFile().getParentFile().toPath());
                        return true;
                    }, () -> resetGraphRun(""), WorkbenchResultViews::new,
                    tabs -> buildActions.publishResults(graphRunAction, tabs, 0, graphRunActionSelected)));
        } catch (Exception failure) {
            resetGraphRun("Could not plan " + graph.className() + ": " + failure.getMessage());
        }
    }

    private void resetBuild(String message) {
        buildPlanOpen = false;
        builtDomain = null;
        graphAwaitingReview = null;
        if (buildActionSelected) buildActions.selectAction(buildAction);
        buildActions.clearResults(buildAction);
        buildStatus.setText(message.isBlank() ? buildPlanPrompt() : message);
        refreshBuildRetry();
        showBuildDetail(buildStart);
    }

    private void showBuildDetail(JPanel detail) {
        buildDetail.removeAll();
        buildDetail.add(detail, BorderLayout.CENTER);
        buildDetail.revalidate();
        buildDetail.repaint();
    }

    private void attachBuildEditor() {
        buildEditorScroll.setViewportView(configuration.buildEditor());
        buildEditorScroll.setVisible(false);
        editBuild.setText("Edit build steps");
    }

    private void toggleBuildEditor() {
        if (busy()) return;
        boolean show = !buildEditorScroll.isVisible();
        if (show) configuration.buildEditor().refresh();
        buildEditorScroll.setVisible(show);
        editBuild.setText(show ? "Hide build steps" : "Edit build steps");
        buildStart.revalidate();
        buildStart.repaint();
    }

    private void refreshOpenBuildEditor() {
        if (configuration != null && buildEditorScroll.isVisible()) configuration.buildEditor().refresh();
    }

    private String buildPlanPrompt() { return "Plan the saved build of " + project.modelFile().getPath(); }

    private void refreshBuildRetry() {
        var guard = project.saveGuard();
        retryBuildAvailable = guard != null && ProjectBuild.canRetryLookups(project.projectModel(), guard.storage());
        retryBuildLookups.setEnabled(canRetryBuildLookups());
    }

    /** Retry continues the saved build, so it needs saved configuration and recorded failures. */
    private boolean canRetryBuildLookups() {
        return !busy() && project.unsavedModelChanges().isEmpty() && retryBuildAvailable;
    }

    private boolean buildReady(String activity) {
        if (busy() || !configuration.resolveUnappliedEdits(activity)) return false;
        if (runState.hasUnsavedInstances()) {
            resetBuild("Save the accepted instances before building the saved project.");
            return false;
        }
        if (hasPendingCuration() || !project.unsavedModelChanges().isEmpty()) {
            resetBuild("Use " + saveVerb + " to write " + savePaths() + " before building.");
            return false;
        }
        return true;
    }

    private void planBuild(boolean retryLookups) {
        if (!buildReady("planning the build")) return;
        var sessionGuard = project.saveGuard();
        if (sessionGuard == null) {
            resetBuild("Open a saved project to build it.");
            return;
        }
        try {
            var guard = sessionGuard.copy();
            var modelFile = project.modelFile();
            var storage = guard.storage();
            var saved = new GeneratedProjectModelStore().load(modelFile);
            guard.check();
            if (retryLookups && !ProjectBuild.canRetryLookups(saved, storage)) {
                resetBuild("There are no failed ranked lookups to retry for this saved build.");
                return;
            }
            if (saved.buildOperations().isEmpty()) {
                resetBuild("No build steps in " + modelFile.getName() + ". Use Edit build steps, then " + saveVerb + ".");
                String warnings = BuildProjectWorkflow.missingBuildWarnings(saved);
                if (!warnings.isBlank()) {
                    buildDetail.add(Dialogs.wrapped(warnings), BorderLayout.SOUTH);
                    buildDetail.revalidate();
                    buildDetail.repaint();
                }
                return;
            }
            var snapshot = storage.snapshotFile(saved.name());
            var action = BuildProjectWorkflow.action(this, saved, modelFile, storage, guard,
                    "Load " + modelFile.getName() + " and " + snapshot.getName(), say -> {
                        say.accept("Reading " + modelFile.getPath() + " and " + snapshot.getPath());
                        guard.check();
                        var loaded = readInstances(modelFile, snapshot, storage, say);
                        guard.check();
                        return new BuildProjectWorkflow.Loaded<>(loaded, loaded.domain().memberRoots().size()
                                + " saved instances loaded from " + snapshot.getPath());
                    }, this::installBuiltDomain,
                    "The open project has been refreshed. Select Instances to inspect it.",
                    "For a graph in this project, use Review graph decisions, save the decisions, "
                            + "and build again. For a dependency, open that project to review its graph.",
                    report -> {
                        if (report.outcome() == ProjectBuild.State.AWAITING_DECISION
                                || report.outcome() != ProjectBuild.State.CURRENT
                                        && report.files().contains(ManualCuration.fileForSnapshot(snapshot).getPath())) {
                            sessionGuard.acceptWritesFrom(guard);
                        }
                        if (report.outcome() != ProjectBuild.State.AWAITING_DECISION) return;
                        graphReview.reset(project);
                        graphReview.select(selectedClass);
                        graphAwaitingReview = report.steps().stream()
                                .filter(step -> step.action() == ProjectBuild.Action.STOPPED)
                                .map(step -> step.planned().operation())
                                .filter(step -> step.kind() == BuildOperation.Kind.APPLY_GRAPH_DECISIONS)
                                .map(step -> step.target(project.projectModel()))
                                .filter(Objects::nonNull).findFirst().orElse(null);
                    }, () -> {
                        if (modelFile.equals(project.modelFile())) project.saveGuard().acceptWritesFrom(guard);
                    }, configuration::openSavedFieldConfiguration, false, retryLookups, () -> planBuild(true),
                    this::installTableRowReview,
                    () -> modelFile.equals(project.modelFile()) && buildReady("reviewing table rows"));
            actionTabs.setSelectedComponent(buildActions);
            buildActions.selectAction(buildAction);
            resetBuild("");
            var workflow = new JPanel(new BorderLayout());
            showBuildDetail(workflow);
            buildPlanOpen = true;
            SwingProcessWorkflow.embed(buildRunner, action, new SwingProcessWorkflow.Embedded(
                    workflow, () -> {
                        if (!buildPlanOpen || !buildReady("running the build")) return false;
                        buildPlanOpen = false;
                        queries.logs().registerPipeline(retryLookups ? action.plan().title() : "Build project — " + saved.name(), action.pipeline(),
                                saved.name(), snapshot.getAbsoluteFile().getParentFile().toPath());
                        return true;
                    }, () -> resetBuild(""), WorkbenchResultViews::new,
                    tabs -> publishBuildResults(workflow, tabs)));
        } catch (Exception failure) {
            resetBuild("Could not plan build: " + failure.getMessage());
        }
    }

    private void reviewSavedMembership() {
        var sessionGuard = project.saveGuard();
        if (busy() || sessionGuard == null || !project.snapshotFile().isFile()) return;
        if (membershipReviewWindow != null && membershipReviewWindow.isDisplayable()) {
            membershipReviewWindow.toFront();
            return;
        }
        try {
            var guard = sessionGuard.copy();
            var saved = new GeneratedProjectModelStore().load(project.modelFile());
            guard.check();
            if (!ProjectBuild.hasMembershipReview(saved)) {
                membershipReviewStatus.setText("No membership review is configured in the saved project.");
                return;
            }
            membershipReviewWindow = BuildProjectWorkflow.showMembershipReview(this, saved, guard.storage(), guard,
                    () -> {
                        sessionGuard.acceptWritesFrom(guard);
                        if (buildPlanOpen) resetBuild("");
                        if (DomainCatalog.refreshListMembership(domain)) {
                            transform.refreshConfiguredGroups();
                            discardTransformPanels();
                            if (filterGroupsSelected || transformClassesSelected) showTransformPanels();
                            updateInstances(domain, false);
                        }
                    }, this::holdSavedCorrection, configuration::openSavedFieldConfiguration,
                    () -> !busy() && project.saveGuard() == sessionGuard);
        } catch (Exception failure) {
            Dialogs.showMessage(this, failure.getMessage(), "Could not open membership review",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * A review saved a correction through its own copy of the curation file. The open
     * project holds the same correction, so its next save keeps it, and shows it now.
     */
    private void holdSavedCorrection(Correction correction) {
        var curatable = domain == null ? null : domain.capability(Curatable.class);
        if (curatable == null || curatable.curation() == null) return;
        RelationChoices.put(curatable.curation(), correction);
        Corrections.apply(domain.instances(), List.<CorrectionSource>of(() -> List.of(correction)), domain::fieldSchema);
        updateInstances(domain, false);
    }

    private void reviewTableMembership() {
        var session = project.saveGuard();
        if (busy() || session == null) return;
        var guard = session.copy();
        TableMembershipReviewPanel.show(this, project.modelFile(), project.snapshotFile(), guard,
                () -> {
                    session.acceptWritesFrom(guard);
                    if (buildPlanOpen) resetBuild("");
                });
    }

    /** What Load instances will read, or why it cannot read it now. */
    private void showLoadInstancesReadiness() {
        File model = project.modelFile();
        File snapshot = project.snapshotFile();
        String loaded = shownInstances == null ? "" : loadedInstancesMessage(shownInstances, snapshot)
                + (hasInstancesToShow(shownInstances) ? " Show instances opens them; Load instances "
                        + "reads them again and opens the viewer.\n" : "\n");
        loadInstancesStatus.setText(!snapshot.isFile() ? missingInstancesMessage(snapshot)
                : loaded + (hasPendingCuration() || !project.unsavedModelChanges().isEmpty()
                ? "Use " + saveVerb + " to write " + savePaths() + " before loading instances."
                : !model.isFile() ? "No saved model at " + model.getPath() + "."
                : "Reads " + loadInstancePaths(model, snapshot) + "."));
    }

    private static String missingInstancesMessage(File snapshot) {
        return "No saved instances to load.\nExpected file: " + snapshot.getPath();
    }

    private boolean hasInstancesToShow(DomainModel instances) {
        return !instances.servedTypes().isEmpty() || !instances.groupRootBindings().isEmpty();
    }

    private String loadedInstancesMessage(DomainModel instances, File snapshot) {
        int count = instances.memberRoots().size();
        if (count > 0) return count + " saved instances loaded from " + snapshot.getPath() + ".";
        return "No instances to load from the saved snapshot.\nFile: " + snapshot.getPath();
    }

    private static String loadInstancePaths(File model, File snapshot) {
        return model.getPath() + " and " + snapshot.getPath() + ", with "
                + ManualCuration.fileForSnapshot(snapshot).getPath() + " and "
                + CorrectionsSidecar.beside(snapshot, ".autofix.json").getPath() + " when present";
    }

    /**
     * Opens the project's saved instances again through its saved model and curation: the
     * same reading as opening the project and as the last step of a build, without the
     * build. A field added and saved since the last build becomes usable this way.
     */
    private void loadSavedInstances() {
        if (busy()) return;
        File model = project.modelFile();
        File snapshot = project.snapshotFile();
        if (!snapshot.isFile()) {
            loadInstancesStatus.setText(missingInstancesMessage(snapshot));
            return;
        }
        if (!configuration.resolveUnappliedEdits("loading instances")) return;
        if (hasPendingCuration() || !project.unsavedModelChanges().isEmpty()
                || !model.isFile()) {
            showLoadInstancesReadiness();
            return;
        }
        if (runState.hasUnsavedInstances()
                && choice.ask("Load instances", "Loading replaces the unsaved accepted instances.",
                        new String[] {"Load saved instances", "Stay"}, 1) != 0) return;
        var storage = project.saveGuard() == null ? null : project.saveGuard().storage();
        if (storage == null) {
            loadInstancesStatus.setText("Open a saved project to load its instances.");
            return;
        }
        loadingInstances = true;
        configuration.setEditingEnabled(false);
        loadInstancesStatus.setText("Loading " + loadInstancePaths(model, snapshot) + "…");
        queries.runner().runOnCompletion(new LoadInstances(model, snapshot, storage, queries::info),
                result -> {
                    installLoadedDomain(result);
                    var loaded = result.domain();
                    if (buildPlanOpen) resetBuild("Saved instances reloaded. Plan the build again.");
                    else refreshBuildRetry();
                    loadInstancesStatus.setText(loadedInstancesMessage(loaded, snapshot));
                    updateInstances(loaded, hasInstancesToShow(loaded));
                    finishLoadingInstances();
                },
                failure -> {
                    loadInstancesStatus.setText("Could not load " + snapshot.getPath() + ": "
                            + failure.getMessage());
                    finishLoadingInstances();
                },
                () -> {
                    loadInstancesStatus.setText("Cancelled loading " + snapshot.getPath() + ".");
                    finishLoadingInstances();
                });
        updateSave();
    }

    private void finishLoadingInstances() {
        loadingInstances = false;
        configuration.setEditingEnabled(true);
        updateSave();
    }

    /** New instances are in {@link #instancesView()}: its window takes {@code title}, and
     *  opens when {@code reveal} is set. A build only refreshes it, as in ModelBuilder. */
    public record InstancesShown(String title, boolean reveal) { }

    public QueryObjectResultPanel instancesView() { return instancesWindow.view(); }

    public void onInstancesShown(Consumer<InstancesShown> listener) {
        instancesShown = listener;
    }

    private void setInstanceDomain(DomainModel instances) {
        shownInstances = instances;
        showLoadedInstances.setEnabled(hasInstancesToShow(instances));
        instancesWindow.instanceDomain(instances == domain ? transform.domain() : instances);
        instancesReady = false;
    }

    private void updateInstances(DomainModel instances, boolean reveal) {
        setInstanceDomain(instances);
        refreshInstancesView();
        revealInstances(reveal);
    }

    private void refreshInstancesView() {
        instancesWindow.refreshRun();
        instancesReady = true;
    }

    private void graphAnnotationsChanged() {
        updateSave();
    }

    private void revealInstances(boolean reveal) {
        if (reveal && !instancesReady) refreshInstancesView();
        if (instancesShown != null && shownInstances != null) {
            instancesShown.accept(new InstancesShown(
                    "Saved instances (" + shownInstances.memberRoots().size() + ") — "
                            + project.snapshotFile().getName(), reveal));
        }
        if (reveal && instancesShown == null) {
            instancesWindow.reveal();
        }
    }

    private record LoadedInstances(DomainModel domain, GraphResults graphs, ProjectLoad.Loaded run) { }

    private static LoadedInstances readInstances(File model, File snapshot, DomainStorage storage,
            Consumer<String> report) throws Exception {
        var opened = DomainCatalog.openRun(snapshot, model, storage, report);
        var backing = opened.domain().capability(ProjectBacking.class);
        var graphs = new GraphResults(backing.projectModel(), storage);
        graphs.restore(opened.loaded().projection().objects(), report);
        backing.saveGuard().check();
        return new LoadedInstances(opened.domain(), graphs, opened.loaded());
    }

    private record LoadInstances(File model, File snapshot, DomainStorage storage, Consumer<String> report)
            implements Query<LoadedInstances> {
        @Override public String purpose() { return "Load instances"; }
        @Override public String skeleton() {
            return "Read the saved instances through the saved model and curation";
        }
        @Override public Map<String, String> parameters() {
            return Map.of("Model", model.getPath(), "Instances", snapshot.getPath(),
                    "Curation", ManualCuration.fileForSnapshot(snapshot).getPath(),
                    "Auto fixes", CorrectionsSidecar.beside(snapshot, ".autofix.json").getPath());
        }
        @Override public LoadedInstances execute(QueryContext context) throws Exception {
            context.cancellation().throwIfCancelled();
            var loaded = readInstances(model, snapshot, storage, report);
            context.cancellation().throwIfCancelled();
            return loaded;
        }
        @Override public int rowCount(LoadedInstances result) { return result.domain().memberRoots().size(); }
        @Override public String summary(LoadedInstances result) {
            return rowCount(result) + " saved instances loaded from " + snapshot.getPath();
        }
    }

    private void installBuiltDomain(LoadedInstances loaded) {
        installLoadedDomain(loaded);
        configuration.setEditingEnabled(false);
        builtDomain = loaded.domain();
    }

    private void installTableRowReview(LoadedInstances loaded) {
        installLoadedDomain(loaded, true);
        updateInstances(domain, false);
        refreshCuration();
        updateSave();
    }

    /** Makes a freshly read project the open one, keeping the reader's place in it. */
    private void installLoadedDomain(LoadedInstances result) {
        installLoadedDomain(result, false);
    }

    private void installLoadedDomain(LoadedInstances result, boolean keepWorkingEdits) {
        var editedGroups = keepWorkingEdits ? transform.editedGroupRoots(editedGroupTypes) : List.<LoadedGroupRoot>of();
        if (membershipReviewWindow != null) membershipReviewWindow.dispose();
        var loaded = result.domain();
        var loadedProject = Objects.requireNonNull(loaded.capability(ProjectBacking.class),
                "The loaded instances have no saved project model.");
        boolean showingProject = configuration.selectedConstruct() == project.projectModel();
        var activeClass = selectedField == null ? selectedClass : project.projectModel().declaringClass(selectedField);
        String activeField = selectedField == null ? null : selectedField.name();
        int configurationTab = actionTabs.indexOfComponent(configuration);
        configuration.close();
        closeMergePanel();
        domain = loaded;
        project = loadedProject;
        if (keepWorkingEdits) graphReview.useProject(project);
        else graphReview.reset(project, result.graphs());
        runState.restoreGraphLedger(result.run().projection().graphDiscovery());
        runState.accept(result.run().run(), true);
        if (result.run().stale()) queries.info(result.run().staleWarning());
        runState.refreshNameCollisions();
        instancesWindow.useProject(project.projectModel(), null);
        transform.replaceLoadedDomain(loaded, editedGroups);
        if (mergeSelected) showMerge();
        discardTransformPanels();
        if (filterGroupsSelected || transformClassesSelected) showTransformPanels();
        discovery.refreshInstances();
        evidenceTarget = null;
        selectedField = null;
        selectedClass = null;
        resetGraphRun("");
        compilePlan();
        refreshEvidence();
        configuration = projectConfiguration();
        attachBuildEditor();
        if (showingProject) {
            configuration.selectConstruct(project.projectModel());
        } else if (activeClass != null) {
            var restored = project.projectModel().resolveClass(activeClass.declarationId(), activeClass.className());
            if (restored != null) {
                Object target = restored.fields().stream().filter(field -> field.name().equals(activeField))
                        .findFirst().<Object>map(field -> field).orElse(restored);
                configuration.selectConstruct(target);
            }
        }
        actionTabs.setComponentAt(configurationTab, configuration);
        refreshGenerationClasses();
    }

    private void publishBuildResults(JPanel workflow, JTabbedPane results) {
        var tabs = (WorkbenchResultViews) results;
        refreshBuildRetry();
        if (retryBuildAvailable) {
            var actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
            actions.add(new JButton(retryBuildLookups));
            workflow.add(actions, BorderLayout.SOUTH);
        }
        if (graphAwaitingReview != null) {
            var graph = graphAwaitingReview;
            String graphId = graph.declarationId();
            var detail = new JPanel(new FlowLayout(FlowLayout.LEFT));
            var review = new JButton("Review " + graph.className());
            var annotation = new JLabel("Load " + graphReview.annotationFile(graph).getPath());
            review.addActionListener(event -> {
                if (busy()) return;
                var current = project.projectModel().findClassById(graphId);
                if (current == null || current.graphSource() == null) {
                    annotation.setText("The saved model no longer declares the graph " + graph.className() + ".");
                    review.setEnabled(false);
                    return;
                }
                configuration.selectConstruct(current);
                if (configuration.selectedConstruct() != current) return;
                buildActions.selectAction(graphReviewAction);
                graphReview.loadAnnotations();
            });
            detail.add(review);
            detail.add(annotation);
            tabs.addTab("Graph decisions", detail);
        }
        if (builtDomain != null) {
            var built = builtDomain;
            updateInstances(built, false);
            var detail = new JPanel(new FlowLayout(FlowLayout.LEFT));
            var show = new JButton("Show instances");
            show.addActionListener(event -> revealInstances(true));
            detail.add(show);
            detail.add(new JLabel(built.memberRoots().size() + " saved instances in "
                    + project.snapshotFile().getPath()));
            tabs.addTab("Instances (" + built.memberRoots().size() + ")", detail);
            var model = project.projectModel();
            var builtGraphs = model.buildOperations().stream().filter(step -> step.kind().targetsGraph())
                    .map(step -> step.target(model)).filter(Objects::nonNull)
                    .map(GeneratedClassModel::className).collect(java.util.stream.Collectors.toSet());
            for (var graph : graphReview.annotations()) {
                if (!builtGraphs.contains(graph.type())) continue;
                var cards = new QueryObjectResultPanel();
                tabs.addLazyTab(graph.type(), cards, () ->
                        cards.acceptGrouped(null, Map.of(graph.type(), GraphResultPresentation.buildResult(graph))));
            }
        }
        showBuildDetail(buildStart);
        buildActions.publishResults(buildAction, tabs, workflow, 0, buildActionSelected);
    }

    private boolean busy() {
        return projectBusy() || discovery.selection().isRunning();
    }

    private boolean projectBusy() {
        return saving || loadingInstances || installingRun || generating
                || runningEvidence != null || previewing || building
                || graphReview.isLoading() || runningGraph || queries.runner().isRunning()
                || identityRunner.isRunning();
    }

    private void constructSelected(Object construct) {
        var clazz = construct instanceof GeneratedClassModel value ? value : null;
        if (selectedClass != clazz) {
            selectedClass = clazz;
            membershipDiscovery.showClass(project.projectModel(), clazz);
            refreshPreview();
            graphReview.select(clazz);
            resetGraphRun("");
        }
        fieldSelected(construct instanceof GeneratedFieldModel field ? field : null);
    }

    private void showTransformPanels() {
        if (filterGroups == null) {
            filterGroups = new FilterGroupsPanel(transform,
                    () -> !busy() && configuration.resolveUnappliedEdits("creating a transformed class"),
                    () -> !busy() && project.projectModel().findClass(transform.selectedType()) != null
                            && (project.snapshotFile().isFile() || runState.current() != null),
                    this::transformedClassCreated, this::groupEdited,
                    () -> transformActions.selectAction(transformClassesAction),
                    field -> editableTransformField(field) != null, this::editTransformField, queries.runner());
            transformClassesDetail.add(filterGroups.classesPanel(), BorderLayout.CENTER);
            filterGroupsDetail.add(filterGroups, BorderLayout.CENTER);
        }
        filterGroups.classesActive(transformClassesSelected);
        filterGroups.editingEnabled(!busy());
    }

    private GeneratedFieldModel editableTransformField(DomainField field) {
        if (field == null) return null;
        var model = project.projectModel();
        var type = model.findClass(field.type());
        if (type == null) return null;
        return type.effectiveFields(model).stream().filter(candidate -> {
            var owner = model.declaringClass(candidate);
            return owner != null && field.field().equals(OwnedFieldSources.declaredFieldPath(owner, candidate))
                    && loadedFieldMatches(owner.className(), field.field(), candidate);
        }).findFirst().orElse(null);
    }

    /** Opens the field in Curate field, or says why it could not. */
    private String editTransformField(DomainField field) {
        if (field == null) return "Choose a field first.";
        if (busy()) return "Wait for the running work to finish before editing " + field.displayPath() + ".";
        var target = editableTransformField(field);
        if (target == null) {
            return field.displayPath() + " cannot be edited here: it is not a field declared on "
                    + field.type() + " and loaded with its current definition.";
        }
        if (selectedField != target && !configuration.resolveUnappliedEdits("opening Curate field")) {
            return "Your unapplied edits are still open.";
        }
        configuration.selectConstruct(target);
        if (selectedField != target) {
            return field.displayPath() + " could not be opened: the Project tree does not show it.";
        }
        transformActions.selectAction(curateFieldAction);
        return null;
    }

    private void discardTransformPanels() {
        if (filterGroups == null) return;
        filterGroups.close();
        filterGroupsDetail.removeAll();
        transformClassesDetail.removeAll();
        filterGroups = null;
    }

    private void groupEdited(String type) {
        editedGroupTypes.add(type);
        if (instancesReady && shownInstances == domain) refreshInstancesView();
        if (buildPlanOpen) resetBuild("");
        updateSave();
    }

    private void transformedClassCreated(GeneratedClassModel output) {
        showNewConstruct(output);
        if (buildPlanOpen) resetBuild("");
        updateSave();
    }

    private void refreshPreview() {
        clearPreviewResults();
        previewInput = TransformationExecution.inputClass(project.projectModel(), selectedClass);
        previewStatus.setText(previewInput == null ? "Select a class with a configured transformation."
                : "Check loaded " + previewInput.className() + " instances for " + selectedClass.className() + ".");
        updateSave();
    }

    private void clearPreviewResults() {
        if (previewResults.getTabCount() == 0) return;
        if (previewActionSelected) transformActions.selectAction(previewAction);
        transformActions.clearResults(previewAction);
        previewResults.removeAll();
    }

    private void previewPopulation() {
        if (previewInput == null || busy() || queries.runner().isRunning()
                || !configuration.resolveUnappliedEdits("previewing the population")) return;
        clearPreviewResults();
        var input = previewInput;
        var output = selectedClass;
        var query = new PreviewPopulation(project.projectModel(), input, output, domain);
        previewing = true;
        previewCompleted = false;
        configuration.setEditingEnabled(false);
        previewStatus.setText("Checking loaded " + input.className() + " instances for " + output.className() + "…");
        updateSave();
        queries.runner().run(query, result -> javax.swing.SwingUtilities.invokeLater(() -> {
            if (previewing) showPreview(input.className(), result);
        }), failure -> {
            previewCompleted = true;
            previewStatus.setText("Population preview failed: " + failure.getMessage());
        });
    }

    private void showPreview(String input, TransformationExecution.Preview result) {
        previewCompleted = true;
        var view = FilterGroupsPanel.instanceCards(transform, input, result.members(), null);
        previewStatus.setText(result.members().size() + " of " + result.examined()
                + " loaded " + input + " instances match.");
        previewResults.addTab("Matching instances (" + result.members().size() + ")", view);
        transformActions.publishResults(previewAction, previewResults, 0, previewActionSelected);
    }

    private void finishPreview() {
        previewing = false;
        if (!previewCompleted) previewStatus.setText("Population preview cancelled.");
        configuration.setEditingEnabled(true);
        updateSave();
    }

    private record PreviewPopulation(GeneratedProjectModel model, GeneratedClassModel input,
            GeneratedClassModel output, DomainModel domain) implements Query<TransformationExecution.Preview> {
        @Override public String purpose() { return "Preview population for " + output.className(); }
        @Override public String skeleton() { return "Apply the configured filters to loaded instances"; }
        @Override public Map<String, String> parameters() {
            return Map.of("Input class", input.className(), "Output class", output.className());
        }
        @Override public TransformationExecution.Preview execute(QueryContext context) {
            context.cancellation().throwIfCancelled();
            return TransformationExecution.preview(model, output, domain.instances());
        }
        @Override public int rowCount(TransformationExecution.Preview result) { return result.members().size(); }
        @Override public String summary(TransformationExecution.Preview result) {
            return rowCount(result) + " of " + result.examined() + " loaded instances match";
        }
    }

    private void fieldSelected(GeneratedFieldModel field) {
        selectedField = field;
        showPlan(field);
        refreshEvidence();
        if (fieldCurationSelected || identityCurationSelected) refreshCuration();
    }

    private void refreshCuration() {
        fieldCurationDetail.removeAll();
        identityCurationDetail.removeAll();
        curationPanel = null;
        if (!fieldCurationSelected && !identityCurationSelected) return;
        var detail = fieldCurationSelected ? fieldCurationDetail : identityCurationDetail;
        var owner = selectedField == null ? selectedClass
                : project.projectModel().declaringClass(selectedField);
        String path = owner == null || selectedField == null ? null
                : OwnedFieldSources.declaredFieldPath(owner, selectedField);
        if (fieldCurationSelected && path == null) {
            detail.add(new JLabel("Select a field in the Project tree to edit its values."), BorderLayout.NORTH);
        } else if (owner == null) {
            detail.add(new JLabel("Select a class in the Project tree to review its Wikidata identities."),
                    BorderLayout.NORTH);
        } else if (fieldCurationSelected && !loadedFieldMatches(owner.className(), path, selectedField)) {
            detail.add(new JLabel(owner.className() + "." + path
                    + " needs instances built with its current field definition."), BorderLayout.NORTH);
        } else {
            showCurationPanel(detail, owner.className(), path);
        }
        detail.revalidate();
        detail.repaint();
    }

    private void showCurationPanel(JPanel detail, String type, String path) {
        var viewed = domain;
        var field = selectedField;
        List<objectview.Viewable> members = viewed.instancesOf(type).stream()
                .map(objectview.Viewable.class::cast).toList();
        if (identityCurationSelected) {
            members = IdentitySubjects.of(members, member -> viewed.entityIdentity(member.typeName())).resolvable();
        }
        if (members.isEmpty()) {
            detail.add(new JLabel(identityCurationSelected ? "No loaded entity identities for " + type + "."
                    : "No loaded " + type + " instances."), BorderLayout.NORTH);
            return;
        }
        var panel = new ValidationPanel(viewed, members, queries.runner(), this::curationChanged,
                (scope, label) -> {
                    if (busy() || !configuration.resolveUnappliedEdits("finding Wikidata identities")) return;
                    IdentityResolutionWorkflow.open(this, viewed, scope, type, identityRunner,
                            () -> domain == viewed && !busy(), () -> {
                                curationChanged();
                                if (identityCurationSelected) refreshCuration();
                            });
                }, WorkbenchPurpose.TRANSFORM);
        panel.useProjectSave(() -> !busy() && domain == viewed
                && configuration.resolveUnappliedEdits("editing loaded instances")
                && (identityCurationSelected || selectedField == field
                        && loadedFieldMatches(type, path, field)));
        if (identityCurationSelected) panel.useFixedIdentityTarget(type);
        else panel.useFixedTarget(type, path, "Select an instance to edit its value");
        curationPanel = panel;
        panel.manualEditingEnabled(!busy());
        detail.add(panel, BorderLayout.CENTER);
    }

    private void showMerge() {
        if (mergePanel != null) return;
        mergeDetail.removeAll();
        var curation = curationStore();
        if (curation == null || domain.instances().isEmpty()) {
            mergeDetail.add(new JLabel("Load or generate instances before merging duplicates."),
                    BorderLayout.NORTH);
        } else {
            var viewed = domain;
            mergePanel = new MergePanel(transform.domain(), curation,
                    () -> canMerge(viewed), merge -> CurationStaging.forCuration(curation).stage(merge),
                    this::mergeChanged);
            mergePanel.editingEnabled(!busy());
            mergeDetail.add(mergePanel, BorderLayout.CENTER);
        }
        mergeDetail.revalidate();
        mergeDetail.repaint();
    }

    private boolean canMerge(DomainModel viewed) {
        return !busy() && domain == viewed
                && configuration.resolveUnappliedEdits("merging duplicate instances");
    }

    private void mergeChanged() {
        discardTransformPanels();
        if (buildPlanOpen) resetBuild("");
        discovery.refreshInstances();
        refreshCuration();
        curationChanged();
    }

    private void closeMergePanel() {
        if (mergePanel != null) mergePanel.close();
        mergePanel = null;
        mergeDetail.removeAll();
    }

    private void openSavedLog() {
        if (savedLogInspector != null && savedLogInspector.isDisplayable()) {
            savedLogInspector.toFront();
            savedLogInspector.chooseAndOpen(savedLogInspector);
            return;
        }
        savedLogInspector = RunInspectorFrame.chooseAndShow(this,
                project.modelFile().getAbsoluteFile().getParentFile().toPath());
    }

    private void curationChanged() {
        if (instancesReady) refreshInstancesView();
        updateSave();
    }

    private void refreshEvidence() {
        var target = new EvidenceTarget(selectedField, selectedField == null ? null : selectedField.definition(),
                FieldSourceBindings.bindings(selectedField, SourceBindingSlot.CANDIDATE_EVIDENCE));
        if (!target.equals(evidenceTarget)) evidenceTarget = target;
        var owner = project.projectModel().declaringClass(selectedField);
        if (owner == null) {
            evidenceActions.show(null, "", List.of(), "Select a field to see its configured evidence recipes.");
            return;
        }
        String field = owner.className() + "." + OwnedFieldSources.declaredFieldPath(owner, selectedField);
        evidenceActions.show(target.definition(), field, target.recipes(),
                "No configured evidence recipes for " + field + ".", project.projectModel().textSources(),
                ModelSourceExecutionPlan.resolver(project.projectModel(), datasources));
    }

    private JComponent evidencePanel(SourceBinding recipe) {
        var target = evidenceTarget;
        var field = target.field();
        var owner = project.projectModel().declaringClass(field);
        String path = OwnedFieldSources.declaredFieldPath(owner, field);
        if (!loadedFieldMatches(owner.className(), path, field)) {
            var detail = new JPanel(new BorderLayout());
            detail.add(new JLabel(owner.className() + "." + path
                    + " needs instances built with its current field definition."), BorderLayout.NORTH);
            return detail;
        }
        var panel = new ValidationPanel(domain, null, queries.runner(), this::curationChanged, null,
                WorkbenchPurpose.DATASOURCE);
        panel.useConfiguredEvidenceTarget(owner.className(), path, "Select cards to limit the search",
                recipe, () -> {
                    if (busy() || !configuration.resolveUnappliedEdits("finding field evidence")) return false;
                    if (target == evidenceTarget) return true;
                    // Resolving the draft rebuilt the recipe list. The same recipe on the same,
                    // unchanged field keeps its panel, so the search continues there.
                    var current = evidenceTarget;
                    if (current != null && current.field() == target.field()
                            && Objects.equals(current.definition(), target.definition())
                            && current.recipes().contains(recipe) && evidenceActions.reveal(recipe)) {
                        return true;
                    }
                    Dialogs.showMessage(this, "This evidence recipe or its field changed. Select the recipe again.",
                            "Find configured evidence", JOptionPane.INFORMATION_MESSAGE);
                    return false;
                }, running -> {
                    runningEvidence = running ? panel : null;
                    configuration.setEditingEnabled(!running);
                    updateSave();
                });
        return panel;
    }

    private boolean loadedFieldMatches(String type, String path, GeneratedFieldModel field) {
        var resolved = DomainSchemas.resolve(domain, type, path);
        var declared = FieldDefinitions.toFieldRef(field.definition());
        return resolved != null && resolved.valueKind() == declared.valueKind()
                && (resolved.valueKind() != objectview.field.FieldKind.ORDERED
                        || FieldDefinitions.fromFieldRef(resolved).type() == field.type())
                && resolved.collection() == declared.collection()
                && Objects.equals(resolved.targetType(), declared.targetType());
    }

    private void compilePlan() {
        plan = null;
        planProblem = null;
        try {
            plan = ModelSourceExecutionPlan.compileStored(project.projectModel(), datasources);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            planProblem = invalid.getMessage();
        }
    }

    private void showPlan(GeneratedFieldModel field) {
        GeneratedProjectModel model = project.projectModel();
        var owner = model.declaringClass(field);
        if (owner == null) {
            planText.setText("Select a field to see its acquisition plan.");
            return;
        }
        String path = OwnedFieldSources.declaredFieldPath(owner, field);
        String fieldName = owner.className() + "." + path;
        var text = new StringBuilder();
        if (plan == null) {
            text.append(fieldName).append("\n\nCould not prepare the datasource plan.\n").append(planProblem);
        } else {
            var steps = plan.fieldValues(owner.className(), path).steps();
            for (var step : steps) {
                text.append(step.target().description()).append(" — ")
                        .append(step.operation().displayName()).append('\n');
                // The same description as the tree, field editor and Build plan, including
                // the text sources a recipe names.
                for (var element : step.effect().descriptionElements()) {
                    appendConfiguration(text, element, "  ");
                }
                var settings = step.operation().configurationElements(step.binding());
                if (!settings.isEmpty()) {
                    text.append("  Settings\n");
                    for (var element : settings) appendConfiguration(text, element, "    ");
                }
                text.append('\n');
            }
            if (steps.isEmpty()) text.append(fieldName)
                    .append("\n\nThis field has no datasource binding.");
        }
        planText.setText(text.toString().stripTrailing());
        planText.setCaretPosition(0);
    }

    private static void appendConfiguration(StringBuilder text, ConfigurationElement element,
            String indent) {
        text.append(indent).append(element.caption()).append('\n');
        for (var child : element.children()) appendConfiguration(text, child, indent + "  ");
    }

    private void declarationChanged() {
        refreshGenerationClasses();
        graphReview.declarationsChanged();
        refreshOpenBuildEditor();
        if (buildPlanOpen) resetBuild("");
        resetGraphRun("");
        compilePlan();
        fieldSelected(selectedField);
        refreshPreview();
        discovery.declarationsChanged();
    }

    private void classApplied(GeneratedClassModel clazz, boolean graphChanged) {
        refreshGenerationClasses();
        refreshOpenBuildEditor();
        membershipDiscovery.showClass(project.projectModel(), clazz);
        if (graphChanged) graphReview.configurationChanged(clazz);
        graphReview.select(clazz);
        resetGraphRun("");
        if (buildPlanOpen) resetBuild("");
        compilePlan();
        refreshPreview();
    }

    private void fieldApplied(GeneratedFieldModel field) {
        var owner = project.projectModel().declaringClass(field);
        String description = "Field configuration " + owner.className() + "."
                + OwnedFieldSources.declaredFieldPath(owner, field);
        project.recordModelChange(description);
        compilePlan();
        fieldSelected(field);
        instancesReady = false;
        updateSave();
    }

    /** Chooses among complete actions; a test may answer instead of the dialog. */
    @FunctionalInterface
    interface Choice { int ask(String title, String message, String[] options, int defaultOption); }

    private Choice choice = (title, message, options, defaultOption) ->
            Dialogs.choose(this, title, message, options, defaultOption);

    void choice(Choice value) { choice = value; }

    private java.util.function.Predicate<String> confirmPersistence = message ->
            Dialogs.confirmPersistence(this, verb(), message);

    private String verb() { return saveVerb; }

    private ManualCuration curationStore() {
        var curatable = domain.capability(Curatable.class);
        return curatable == null ? null : curatable.curation();
    }

    private boolean hasPendingCuration() {
        return CurationStaging.pendingCount(curationStore()) > 0;
    }

    private boolean hasUnsavedChanges() {
        return !unsavedChanges().isEmpty();
    }

    private List<String> unsavedChanges() {
        var changes = new java.util.ArrayList<>(project.unsavedModelChanges());
        if (hasPendingCuration()) changes.add("Staged curation changes");
        if (runState.hasUnsavedInstances()) changes.add("Accepted instances");
        return changes;
    }

    private String savePaths() {
        var paths = new java.util.ArrayList<String>();
        if (!hasPendingCuration() || configuration.hasUnappliedEdits()
                || !project.unsavedModelChanges().isEmpty() || runState.hasUnsavedInstances()) {
            paths.add(project.modelFile().getPath());
        }
        graphReview.editedFiles().forEach(file -> paths.add(file.getPath()));
        if (!editedGroupTypes.isEmpty() || runState.hasUnsavedInstances()) {
            paths.add(project.snapshotFile().getPath());
        }
        if (hasPendingCuration()) paths.add(curationStore().file().getPath());
        return String.join("\n", paths);
    }

    /** Lets a test confirm the shared persistence question instead of the dialog. */
    void persistenceConfirmation(java.util.function.Predicate<String> confirm) {
        confirmPersistence = confirm;
    }

    /**
     * Save is one complete action (#535): unapplied edits are resolved first, so it never
     * writes something other than what the form shows.
     */
    private void confirmSave() {
        if (busy()) return;
        boolean draft = configuration.hasUnappliedEdits();
        boolean applyDraft = false;
        if (draft) {
            int answer = choice.ask("Unapplied edits", configuration.editedConstructName()
                    + " has edits that are not applied.\n\nSave writes "
                    + savePaths() + ".",
                    new String[] {"Apply and save", "Discard draft and save applied changes",
                            "Stay"}, 2);
            if (answer == 2) return;
            applyDraft = answer == 0;
        }
        if (!applyDraft && !hasUnsavedChanges()) {
            if (draft) configuration.discardUnappliedEdits();
            saveStatus.setText("No applied changes to save.");
            return;
        }
        // Cancelling the file confirmation keeps the draft: nothing is applied or
        // discarded until the save is confirmed. Accepted instances are confirmed again
        // from their save plan, which needs the applied model; when there is no draft to
        // resolve, that plan's confirmation is the only one, since nothing changes before it.
        boolean generated = runState.hasUnsavedInstances();
        if ((!generated || draft) && !confirmPersistence.test(generated
                ? "Save the accepted instances and project changes to\n" + savePaths()
                : "Save the applied project changes to\n" + savePaths())) return;
        if (applyDraft) {
            // A refused Apply stops here with the draft open and its reason shown.
            if (!configuration.applyUnappliedEdits()) return;
        } else if (draft) {
            configuration.discardUnappliedEdits();
        }
        startSave(null);
    }

    private java.util.function.Consumer<String> saveFailure = message ->
            Dialogs.showMessage(this, message, "Save failed", JOptionPane.ERROR_MESSAGE);

    /** Lets a test receive a save failure instead of the modal message. */
    void saveFailure(java.util.function.Consumer<String> report) { saveFailure = report; }

    private boolean showSaveSuccess = true;

    /** Tests skip the modal success message. */
    void showSaveSuccess(boolean show) { showSaveSuccess = show; }

    boolean saving() { return saving; }

    private void startSave(Consumer<Boolean> afterSave) {
        if (!runState.hasUnsavedInstances()) {
            writeSave(null, afterSave);
            return;
        }
        saving = true;
        blockInput(true);
        saveStatus.setText("Planning save of " + project.snapshotFile().getPath() + "…");
        updateSave();
        new SwingWorker<ProjectSave, Void>() {
            @Override protected ProjectSave doInBackground() throws Exception {
                return planGeneratedSave();
            }

            @Override protected void done() {
                try {
                    var generated = get();
                    var details = new StringBuilder(String.join("\n", generated.planLines()));
                    if (hasPendingCuration()) details.append("\nSave curation to ").append(curationStore().file());
                    for (var warning : generated.warnings()) details.append("\n\n").append(warning.message());
                    if (!confirmPersistence.test("Save the accepted run and project changes?\n\n" + details)) {
                        finishSave();
                        if (afterSave != null) afterSave.accept(false);
                        return;
                    }
                    writeSave(generated, afterSave);
                } catch (Exception failure) {
                    finishSave();
                    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                    saveFailure.accept(cause.getMessage());
                    if (afterSave != null) afterSave.accept(false);
                }
            }
        }.execute();
    }

    private void finishSave() {
        blockInput(false);
        saving = false;
        updateSave();
    }

    private void writeSave(ProjectSave acceptedSave, Consumer<Boolean> afterSave) {
        String savedPaths = acceptedSave == null ? savePaths() : String.join("\n", acceptedSave.planLines())
                + (hasPendingCuration() ? "\n" + curationStore().file().getPath() : "");
        var pending = hasPendingCuration() ? CurationStaging.forCuration(curationStore()) : null;
        boolean saveModel = !project.unsavedModelChanges().isEmpty();
        boolean savingGraphDecisions = !graphReview.editedFiles().isEmpty();
        saving = true;
        // Keep the reader's place in view; only block input while the file is written.
        blockInput(true);
        saveStatus.setText("Saving " + project.modelFile().getName() + "…");
        updateSave();
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                if (acceptedSave != null) {
                    // The plan was made from a detached copy of the uncurated run.
                    acceptedSave.write().report().forEach(queries::info);
                } else if (saveModel) {
                    saveProject();
                }
                if (pending != null) pending.apply();
                return null;
            }

            @Override protected void done() {
                boolean saved = false;
                try {
                    get();
                    saved = true;
                    graphReview.saved();
                    editedGroupTypes.clear();
                    if (acceptedSave != null) {
                        project.modelSaved();
                        if (acceptedSave.instances() > 0) runState.markSaved();
                    }
                    if (buildPlanOpen || savingGraphDecisions) resetBuild("");
                    else {
                        buildStatus.setText(buildPlanPrompt());
                        refreshBuildRetry();
                    }
                    if (afterSave == null && showSaveSuccess) {
                        Dialogs.showPersistenceSuccess(UnifiedWorkbenchPanel.this, saveVerb,
                                project.projectName(), savedPaths);
                    }
                } catch (Exception failure) {
                    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                    // The applied changes stay in memory; only the write failed.
                    saveFailure.accept(cause.getMessage());
                } finally {
                    finishSave();
                }
                if (afterSave != null) {
                    afterSave.accept(saved && (acceptedSave == null || acceptedSave.instances() > 0));
                }
            }
        }.execute();
    }

    private ProjectSave planGeneratedSave() throws Exception {
        var run = runState.current();
        var guard = project.saveGuard();
        if (run == null || guard == null) throw new IllegalStateException("There is no accepted run to save.");
        var raw = new ProjectSave.Run(PoolCopy.deepCopy(run.dynamicObjects()), run.loadedDeclarations(),
                run.selfReferenceAudit().ledger(), run.modelSnapshot(), run.generatedFromSignature(), run.templateGroups());
        return ProjectSave.plan(new ProjectSave.Input(project.projectModel().copy(), raw,
                runState.graphLedger(), graphReview.annotations(), List.of(),
                transform.editedGroupRoots(editedGroupTypes)), guard.storage(), guard);
    }

    void saveProject() throws Exception {
        if (!editedGroupTypes.isEmpty()) {
            var guard = project.saveGuard();
            var plan = ProjectSave.plan(new ProjectSave.Input(project.projectModel().copy(), null, null,
                    graphReview.annotations(), List.of(), transform.editedGroupRoots(editedGroupTypes)),
                    guard.storage(), guard);
            plan.write().report().forEach(queries::info);
            project.modelSaved();
        } else if (graphReview.editedFiles().isEmpty()) {
            project.writeProjectModel();
        } else {
            project.saveProject(() -> { }, () -> {
                graphReview.writeEdits();
                return null;
            });
        }
    }

    private void updateSave() {
        discovery.selection().hostBusy(projectBusy());
        boolean dirty = !project.unsavedModelChanges().isEmpty();
        if (curationPanel != null) curationPanel.manualEditingEnabled(!busy());
        if (mergePanel != null) mergePanel.editingEnabled(!busy());
        // Enabled whenever not saving: unapplied edits can be the only change, and the
        // form cannot announce every keystroke. Save itself says when there is nothing.
        save.setEnabled(!busy());
        runSection.showProject(project.projectModel().isModel(), project.projectModel().supportsExecution());
        updateGenerationControls();
        runSection.updateRunReport(runState.current());
        preview.setEnabled(previewInput != null && !busy());
        if (filterGroups != null) filterGroups.editingEnabled(!busy());
        cancelPreview.setEnabled(previewing && queries.runner().isRunning());
        planBuild.setEnabled(!busy());
        retryBuildLookups.setEnabled(canRetryBuildLookups());
        loadInstances.setEnabled(!busy());
        cancelLoadInstances.setEnabled(loadingInstances && queries.runner().isRunning());
        editBuild.setEnabled(!busy());
        if (configuration != null) configuration.buildEditor().setEditingEnabled(!busy());
        boolean membershipConfigured = ProjectBuild.hasMembershipReview(project.projectModel());
        boolean membershipSaved = project.saveGuard() != null
                && project.modelFile().isFile() && project.snapshotFile().isFile();
        inspectMembership.setEnabled(!busy() && membershipConfigured && membershipSaved);
        var curatable = domain.capability(Curatable.class);
        boolean tableRowsSaved = membershipSaved && curatable != null && curatable.curation() != null
                && TableMembershipReview.hasRetainedEvidence(curatable.curation());
        inspectTableMembership.setEnabled(!busy() && tableRowsSaved);
        membershipReviewStatus.setText(!membershipSaved ? "Build and save instances before reviewing membership."
                : membershipConfigured || tableRowsSaved ? "Review saved evidence without running Build."
                : "No saved membership evidence is available for review.");
        planGraph.setEnabled(!busy() && canRunGraph());
        graphReview.setReviewEnabled(!busy());
        membershipDiscovery.setDiscoveryEnabled(!busy());
        if (loadingInstances) {
            saveStatus.setText("Loading instances…");
        } else if (runningEvidence != null) {
            saveStatus.setText("Finding and reviewing configured field evidence");
        } else if (identityRunner.isRunning()) {
            saveStatus.setText("Finding Wikidata identities — see Query logs");
        } else if (previewing) {
            saveStatus.setText("Previewing population for " + selectedClass.className());
        } else if (installingRun) {
            saveStatus.setText("Applying saved curation to the accepted instances…");
        } else if (generating) {
            saveStatus.setText(generationStatus + " — see Query logs");
        } else if (building) {
            saveStatus.setText("Building " + project.projectName());
        } else if (runningGraph) {
            saveStatus.setText("Running " + selectedClass.className());
        } else if (graphReview.isLoading()) {
            saveStatus.setText("Loading graph annotations");
        } else if (queries.runner().isRunning()) {
            saveStatus.setText("Running query");
        } else if (!saving) {
            saveStatus.setText(graphReview.editedFiles().isEmpty()
                    ? runState.hasUnsavedInstances() ? "Accepted instances are not saved"
                            : dirty ? "Applied configuration has unsaved changes"
                            : hasPendingCuration() ? "Curation has unsaved changes" : " "
                    : "Graph annotations have unsaved changes");
        }
    }

    private void blockInput(boolean block) {
        configuration.setEditingEnabled(!block);
        JRootPane root = getRootPane();
        if (root == null) return;
        Component glass = root.getGlassPane();
        if (block && glass.getMouseListeners().length == 0) {
            glass.addMouseListener(new java.awt.event.MouseAdapter() { });
            glass.addKeyListener(new java.awt.event.KeyAdapter() { });
        }
        glass.setCursor(block ? Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR) : null);
        glass.setVisible(block);
        if (block) glass.requestFocusInWindow();
    }

    /** Lets a test answer the unapplied-edits question instead of the shared dialog. */
    void unappliedDecision(java.util.function.BiFunction<String, String,
            process.swing.Dialogs.UnappliedEdits> decision) {
        configuration.unappliedDecision(decision);
    }

    /** Whether the open editor holds unapplied edits. */
    boolean hasUnappliedEdits() { return configuration.hasUnappliedEdits(); }

    /**
     * Close is one decision among complete actions (#535): with unapplied edits, Apply,
     * save and close / Discard changes and close / Stay; with only applied unsaved
     * changes, Save and close / Discard changes and close / Stay. Stay is the default.
     * A refused Apply or a failed save keeps the window and the edits open.
     */
    public void requestClose(Consumer<Boolean> finished) {
        if (closeBlockedByWork()) {
            finished.accept(false);
            return;
        }
        boolean draft = configuration.hasUnappliedEdits();
        var changes = unsavedChanges();
        if (!draft && changes.isEmpty()) {
            finished.accept(true);
            return;
        }
        var message = new StringBuilder();
        if (draft) {
            message.append(configuration.editedConstructName()).append(" has unapplied edits.\n\n");
        }
        if (!changes.isEmpty()) {
            message.append("Unsaved changes\n  • ").append(String.join("\n  • ", changes)).append("\n\n");
        }
        message.append("Saving writes to\n").append(savePaths());
        String[] options = {draft ? "Apply, save and close" : "Save and close",
                "Discard changes and close", "Stay"};
        int answer = choice.ask("Unsaved project changes", message.toString(), options, 2);
        if (answer == 1) {
            finished.accept(true);
        } else if (answer != 0 || (draft && !configuration.applyUnappliedEdits())) {
            finished.accept(false);
        } else if (!hasUnsavedChanges()) {
            finished.accept(true);
        } else {
            startSave(finished);
        }
    }

    private boolean closeBlockedByWork() {
        if (saving || installingRun || graphReview.isLoading()) return true;
        if (generating) {
            SwingCancellationConfirmation.requestForVisibleRun(this, generationRunner::cancel);
            return true;
        }
        if (!discovery.requestStopRun(this)) return true;
        if (identityRunner.isRunning()) {
            SwingCancellationConfirmation.requestForVisibleRun(this, identityRunner::cancel);
            return true;
        }
        if (building) {
            SwingCancellationConfirmation.requestForVisibleRun(this, buildRunner::cancel);
            return true;
        }
        if (runningGraph) {
            SwingCancellationConfirmation.requestForVisibleRun(this, graphRunner::cancel);
            return true;
        }
        if (queries.runner().isRunning() || previewing || loadingInstances) {
            SwingCancellationConfirmation.requestForVisibleRun(this, queries.runner()::cancel);
            return true;
        }
        if (runningEvidence != null) {
            SwingCancellationConfirmation.requestForVisibleRun(this, runningEvidence::cancelFindData);
            return true;
        }
        return false;
    }

    public void refreshConfigurationActions() { configuration.refreshAvailableCommands(); }

    @Override public void close() {
        if (membershipReviewWindow != null) membershipReviewWindow.dispose();
        identityRunner.cancel();
        if (hasPendingCuration()) CurationStaging.forCuration(curationStore()).discard();
        instancesWindow.close();
        closeMergePanel();
        if (savedLogInspector != null) savedLogInspector.dispose();
        runState.replaceProject(null);
        discardTransformPanels();
        discovery.close();
        configuration.close();
        queries.logs().resetForProjectSwitch();
    }
}
