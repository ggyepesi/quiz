package domain.workbench.modelbuilder.ui;

import domain.build.GraphResults;

import domain.build.GraphDiscoveryResultStore;

import domain.config.FieldCardinality;
import domain.config.FieldSampleContext;
import domain.config.ConfigurationReferenceInventory;
import domain.datasource.schema.FieldType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;
import domain.config.GroupedMapTemplate;
import domain.config.DatasourceClass;
import domain.datasource.wikipedia.WikipediaGroupSource;
import domain.workbench.execution.ui.BuildProjectWorkflow;
import domain.transform.DynamicViewable;
import objectview.view.SearchableView;
import domain.datasource.api.ConfigurationElement;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.config.MembershipPattern;
import domain.config.OwnedComponentSite;
import domain.config.OwnedFieldSources;
import domain.config.ProductionChain;
import domain.config.RuleDirection;
import domain.config.StatementClassSource;
import domain.config.TextSource;
import domain.workbench.advisor.EffectiveClassExplanations;
import domain.workbench.execution.ui.SwingQueryRunner;
import objectview.Viewable;
import objectview.utils.swing.GridBagUtils;
import process.swing.Dialogs;
import process.swing.DetachablePanel;
import wikidata.explore.query.logical.SampleEffectiveClassQuery;
import wikidata.explore.query.logical.SampleDerivedClassQuery;
import wikidata.explore.query.logical.SampleStatementClassQuery;
import wikidata.explore.query.result.ClassSampleResult;
import domain.compile.rule.RuleNode;
import domain.compile.rule.RuleTreeCompiler;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import domain.workbench.ui.ExploreByExamplePanel;
import domain.workbench.ui.ConfigurationTreePanel;
import domain.workbench.ui.SelectionsButton;
import domain.workbench.ui.WorkbenchSelections;
import domain.transform.pipeline.ui.TransformationConfigurationEditor;

/**
 * Hosts the mutually exclusive editors for qid-identity source classes,
 * statement-reification classes and fields.
 */
public class ModelSourceWorkbenchPanel extends JPanel implements AutoCloseable {

    private final GeneratedProjectModel projectModel;
    private final WorkbenchSelections selections = new WorkbenchSelections();

    private final ClassSourcePanel classSourcePanel =
            new ClassSourcePanel();
    private final FieldSourcePanel fieldSourcePanel =
            new FieldSourcePanel();
    private Runnable restoreFieldInspection;
    private final DetachablePanel fieldDock = DetachablePanel.externallyOpened(fieldSourcePanel, detached -> {
        if (!detached && restoreFieldInspection != null) {
            var restore = restoreFieldInspection;
            restoreFieldInspection = null;
            restore.run();
        }
    });
    private final StatementSourcePanel statementSourcePanel =
            new StatementSourcePanel();
    private final OwnedClassPanel ownedClassPanel;
    private final AggregateClassPanel aggregateClassPanel;
    private final EffectiveClassPanel effectiveClassPanel = new EffectiveClassPanel();
    private final GraphConstraintsPanel graphConstraintsPanel;
    private final TextSourceEditorPanel textSourceEditor = new TextSourceEditorPanel();
    private final JButton previewGroups = new JButton("Preview groups from source…");
    private Supplier<? extends java.util.Collection<? extends Viewable>> groupPreviewInstances = List::of;
    private SwingQueryRunner groupPreviewRunner;
    private final JTextArea groupTemplateSummary = classSummary("group.template.summary");
    private final JTabbedPane editorTabs = new JTabbedPane();
    private final JPanel explanationSlot = new JPanel(new BorderLayout());
    private final DetachablePanel configurationDock = new DetachablePanel(editorTabs,
            this::configurationWindowTitle);

    /**
     * The kinds themselves, not labels standing in for them.
     *
     * <p>It held Strings and every read asked for an INDEX — {@code kind == 2} meant
     * Owned because Owned happened to be third. Reordering the labels would have
     * renamed every kind silently, and one read used the index to choose which editor's
     * pending edits to flush into the model.
     */
    private final JComboBox<domain.config.ClassKind> kindBox =
            new JComboBox<>(domain.config.ClassKind.values());

    {
        // The kind's own word for itself, so the label and the value cannot part company
        // the way a parallel String array let them.
        kindBox.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(
                    javax.swing.JList<?> list, Object value, int index,
                    boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                if (value instanceof domain.config.ClassKind kind) {
                    setText(kind.label());
                }
                return this;
            }
        });
    }

    /** Says, above the editor, that what is shown belongs to another model. Visible
     *  only for an imported class, whose controls are all disabled — without it the
     *  editor would look merely broken. */
    private final JLabel importedNotice = new JLabel();
    private final JPanel kindHeader = new JPanel(new GridBagLayout());
    private final JTextArea classInstances = classSummary("class.instancesFrom");
    private final JLabel classPublicationLabel = new JLabel("Build publishes:");
    private final JTextArea classPublications = classSummary("class.buildPublications");
    private final JPanel reusableSelectionsPanel =
            new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));

    private boolean updatingKind = false;
    private boolean editingEnabled = true;
    private enum ConfigurationAccess { MODEL_BUILDER, INSPECT, UNIFIED_WORKBENCH }
    private ConfigurationAccess configurationAccess = ConfigurationAccess.MODEL_BUILDER;

    private final JPanel cardPanel =
            new JPanel(new CardLayout());
    private final DomainOverviewPanel domainOverview;
    private SelectionViewerPanel selectionEditor;

    private final JTabbedPane helperTabs =
            new JTabbedPane(
                    JTabbedPane.TOP,
                    JTabbedPane.SCROLL_TAB_LAYOUT);
    private final JTabbedPane wikidataTools =
            new JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT);
    private final JTabbedPane wikipediaTools =
            new JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT);

    private final NodeSamplePanel samplePanel =
            new NodeSamplePanel();
    private final PropertyDiscoveryPanel discoveryPanel =
            new PropertyDiscoveryPanel();
    private final SubclassDiscoveryPanel subclassDiscoveryPanel =
            new SubclassDiscoveryPanel();
    private final WikiProjectSeedPanel wikiProjectPanel =
            new WikiProjectSeedPanel();
    private final ExploreByExamplePanel explorePanel =
            new ExploreByExamplePanel();
    private final CategorySeedPanel categoryPanel =
            new CategorySeedPanel();
    private final CachedPropertyViewablePanel propertyPanel =
            new CachedPropertyViewablePanel();
    private final EntityRelationDiscoveryPanel entityRelationPanel =
            new EntityRelationDiscoveryPanel();
    private final GraphPatternSamplePanel graphPatternPanel;
    private final GraphConfigurationDiagram graphConfigurationDiagram;

    private Object selected;
    private ClassConfigurationDraft classDraft;
    private final domain.config.GeneratedProjectModelStore modelStore =
            new domain.config.GeneratedProjectModelStore();
    private java.util.List<String> shownRepresentations = java.util.List.of();
    private java.util.Map<String, java.util.List<String>> shownRepresentationEvidence = java.util.Map.of();
    private final JButton applyClass = new JButton("Apply class settings");
    private final JLabel classApplyStatus = new JLabel();
    private final JPanel classDraftActions = new JPanel(new BorderLayout(6, 0));
    /** Applying the editor being left invokes afterChange, whose model-tree refresh can
     * fire the selection listener again before the outer transition has completed. */
    private boolean changingSelection;
    private java.util.function.BooleanSupplier beforeKindChange = () -> true;

    private Consumer<Void> afterChange =
            ignored -> {};
    private java.util.function.BiConsumer<GeneratedClassModel, Boolean> afterApplyClass =
            (clazz, graphChanged) -> { };
    private Consumer<GeneratedFieldModel> afterApplyField =
            field -> {};
    private Consumer<GeneratedFieldModel> onFieldAddedFromTool =
            field -> {};
    private Consumer<ClassSampleResult> onClassSample = ignored -> {};
    private Function<WorkbenchSelections.Entity, String> onUseMembershipType =
            ignored -> "No membership editor is connected.";

    public ModelSourceWorkbenchPanel(
            GeneratedProjectModel projectModel) {
        this(projectModel, new GraphResults(
                projectModel, dataset.DomainStorage.inDefaultLocation()));
    }

    /** The graph results are the project's, held by whoever holds the project. */
    ModelSourceWorkbenchPanel(
            GeneratedProjectModel projectModel, GraphResults graphResults) {

        super(new BorderLayout(4, 4));
        this.projectModel = projectModel;
        this.domainOverview = new DomainOverviewPanel(projectModel);
        this.graphPatternPanel = new GraphPatternSamplePanel(projectModel);
        this.graphConfigurationDiagram = new GraphConfigurationDiagram(projectModel);
        this.graphConstraintsPanel = new GraphConstraintsPanel(projectModel, graphResults);
        this.graphConstraintsPanel.propertyCache(propertyPanel::propertyCache);
        this.ownedClassPanel = new OwnedClassPanel(projectModel);
        this.aggregateClassPanel = new AggregateClassPanel(projectModel);
        this.explorePanel.selections(selections);
        this.propertyPanel.selections(selections);
        this.entityRelationPanel.selections(selections);
        this.discoveryPanel.selections(selections);
        this.subclassDiscoveryPanel.selections(selections);
        this.subclassDiscoveryPanel.rankedTypeDraft(() -> selected instanceof GeneratedFieldModel
                ? fieldSourcePanel.rankedTypeDraft() : null);
        this.subclassDiscoveryPanel.onAddMembershipTarget(
                this::addMembershipTargetFromExplorer);
        this.subclassDiscoveryPanel.onUseMembershipType(
                value -> onUseMembershipType.apply(value));
        this.ownedClassPanel.afterChange(ignored -> afterChange.accept(null));
        this.aggregateClassPanel.afterChange(ignored -> afterChange.accept(null));
        this.graphConstraintsPanel.afterChange(ignored -> afterChange.accept(null));
        this.domainOverview.afterChange(ignored -> afterChange.accept(null));

        classSourcePanel.setProjectModel(projectModel);

        statementSourcePanel.setProjectModel(
                projectModel);
        buildUi();
    }

    public void setQueryRunner(
            SwingQueryRunner queryRunner) {

        classSourcePanel.setQueryRunner(queryRunner);
        fieldSourcePanel.setQueryRunner(queryRunner);
        samplePanel.setQueryRunner(queryRunner);
        discoveryPanel.setQueryRunner(queryRunner);
        subclassDiscoveryPanel.setQueryRunner(queryRunner);
        wikiProjectPanel.setQueryRunner(queryRunner);
        explorePanel.setQueryRunner(queryRunner);
        categoryPanel.setQueryRunner(queryRunner);
        graphPatternPanel.setQueryRunner(queryRunner);
        entityRelationPanel.setQueryRunner(queryRunner);
        sourcePreviewQueryRunner(queryRunner);
    }

    public void sourcePreviewQueryRunner(SwingQueryRunner queryRunner) {
        groupPreviewRunner = queryRunner;
        fieldSourcePanel.relatedPopulationPreviewRunner(queryRunner);
        textSourceEditor.browseChapters(queryRunner == null ? null : () -> browsePerseus(queryRunner));
    }

    private void previewGroupSource() {
        if (!(selected instanceof GroupTemplate template) || template.groupSource() == null
                || groupPreviewRunner == null || groupPreviewRunner.isRunning()) return;
        if (!resolveUnappliedEditsForGroupPreview()) return;
        var project = projectModel;
        var members = template.loadedMembers(project, groupPreviewInstances.get());
        if (members.isEmpty()) {
            Dialogs.showMessage(this, "Load instances of " + template.memberClassName() + " to preview its groups.",
                    "Preview groups", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        try {
            var operation = (WikipediaGroupSource) ModelSourceExecutionPlan.resolve(project, template.groupSourceBinding());
            groupPreviewRunner.runOnCompletion(operation.query(template.groupSource(), members), result -> {
                if (projectModel != project || selected != template) return;
                var cards = new java.util.ArrayList<DynamicViewable>();
                for (var group : result.groups()) {
                    var entry = group.first();
                    String reason = group.reviewReason();
                    cards.add(BuildProjectWorkflow.groupListCard(group.id(), template.name(),
                            entry.caption(), reason.isBlank() ? "Resolved" : "Needs review",
                            reason, entry.source(), group.linkedPages(), group.matchedMembers()));
                }
                if (cards.isEmpty()) {
                    Dialogs.showMessage(this, "No entries match the configured list settings.", "Preview groups",
                            JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
                var view = SearchableView.builder(cards).sample(cards.getFirst()).columns(1).build();
                var dialog = Dialogs.reviewDialog(this, "Preview " + template.name());
                dialog.setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
                dialog.setContentPane(view);
                dialog.setSize(800, 570);
                dialog.setLocationRelativeTo(this);
                try { dialog.setVisible(true); }
                finally { view.dispose(); dialog.dispose(); }
            }, error -> Dialogs.showMessage(this, error.getMessage(), "Could not preview groups",
                    JOptionPane.ERROR_MESSAGE), () -> { });
        } catch (IllegalArgumentException incomplete) {
            Dialogs.showMessage(this, incomplete.getMessage(), "Check group template", JOptionPane.WARNING_MESSAGE);
        }
    }

    private boolean resolveUnappliedEditsForGroupPreview() {
        if (!hasUnappliedEdits()) return true;
        return switch (Dialogs.unappliedEdits(this, editedConstructName(), "previewing groups")) {
            case APPLY -> applyUnappliedEdits();
            case DISCARD -> { discardUnappliedEdits(); yield true; }
            case STAY -> false;
        };
    }

    private void browsePerseus(SwingQueryRunner runner) {
        if (!(selected instanceof TextSource text) || !canEditSelectedConstruct() || runner.isRunning()) return;
        if (hasUnappliedEdits()) {
            switch (Dialogs.unappliedEdits(this, editedConstructName(), "browsing the configured Perseus edition")) {
                case APPLY -> { if (!applyUnappliedEdits()) return; }
                case DISCARD -> discardUnappliedEdits();
                case STAY -> { return; }
            }
        }
        if (selected != text || text.site() != TextSource.Site.PERSEUS) return;
        String citation = PerseusChapterBrowser.show(this, text, runner);
        if (citation == null) return;
        // The shared runner posts its lock release on the EDT after publishing the preview.
        SwingUtilities.invokeLater(() -> {
            if (selected == text && canEditSelectedConstruct() && textSourceEditor.addPerseusChapter(citation)) {
                afterChange.accept(null);
            } else {
                Dialogs.showMessage(this, "The current text source could not accept " + citation + ".",
                        "Chapter not added", JOptionPane.WARNING_MESSAGE);
            }
        });
    }

    public void setProcessRunner(process.swing.SwingProcessRunner processRunner) {
        graphConstraintsPanel.setProcessRunner(processRunner);
    }

    public void sourceInstances(Supplier<? extends java.util.Collection<? extends Viewable>> instances) {
        groupPreviewInstances = instances;
        fieldSourcePanel.sourceInstances(instances);
    }

    public void graphInstances(
            Function<GeneratedClassModel, java.util.Collection<? extends Viewable>> instances) {
        graphConstraintsPanel.graphInstances(instances);
    }

    void onGraphResult(GraphConstraintsPanel.GraphResultApplier applier) {
        graphConstraintsPanel.onGraphResult(applier);
    }

    public void afterGraphResultApplied(Runnable continuation) {
        graphConstraintsPanel.afterGraphResultApplied(continuation);
    }

    public void afterChange(
            Consumer<Void> afterChange) {

        Consumer<Void> downstream = afterChange == null ? ignored -> {} : afterChange;
        this.afterChange = ignored -> {
            graphConfigurationDiagram.refresh();
            if (selected instanceof GeneratedClassModel clazz) {
                refreshClassSummary(clazz);
                effectiveClassPanel.showClass(projectModel, clazz);
            }
            downstream.accept(null);
        };

        classSourcePanel.afterChange(
                this.afterChange);
        fieldSourcePanel.afterChange(
                this.afterChange);
        statementSourcePanel.afterChange(
                this.afterChange);
    }

    /**
     * Routes the class panel's free-text log to the query-log window.
     */
    public void log(
            Consumer<String> log) {

        classSourcePanel.log(log);
    }

    public void afterApplyField(
            Consumer<GeneratedFieldModel> consumer) {

        afterApplyField =
                consumer == null
                        ? field -> {}
                        : consumer;
    }

    /** Unapplied edits in the editor this host lets the user change (#535). */
    public boolean hasUnappliedEdits() {
        return switch (selected) {
            case GeneratedFieldModel field -> (canEditSelectedConstruct()
                    || fieldSourcePanel.canEditImportedSource())
                    && fieldSourcePanel.hasUnappliedEdits();
            case GeneratedClassModel clazz -> {
                if (classDraft != null) {
                    var changes = classDraft.changes();
                    yield changes.refusal() != null || !changes.writers().isEmpty()
                            || representationsChanged(clazz);
                }
                yield configurationAccess == ConfigurationAccess.UNIFIED_WORKBENCH
                        && clazz.materializedByTransformation()
                        && classSourcePanel.hasCurrentTransformationDraft();
            }
            case domain.config.TextSource text -> canEditSelectedConstruct()
                    && textSourceEditor.differs();
            case null, default -> false;
        };
    }

    /** Applies them as the editor's Apply does; false when Apply refused. */
    public boolean applyUnappliedEdits() {
        if (!hasUnappliedEdits()) return true;
        if (selected instanceof TextSource text) {
            return applyTextDraft(text);
        }
        if (selected instanceof GeneratedClassModel clazz) {
            return classDraft == null ? classSourcePanel.applyTransformationDraft()
                    : applyClassDraft(clazz);
        }
        return fieldSourcePanel.applyUnappliedEdits();
    }

    public void discardUnappliedEdits() {
        if (selected instanceof GeneratedClassModel clazz && clazz.materializedByTransformation()
                && hasUnappliedEdits()) {
            classSourcePanel.discardTransformationDraft();
        } else {
            edit(selected);
        }
    }

    public String editedConstructName() {
        if (selected instanceof domain.config.TextSource text) return "Text source " + text.name();
        if (selected instanceof GeneratedClassModel clazz) {
            return (clazz.materializedByTransformation() ? "Transformation for "
                    : clazz.classKind() == domain.config.ClassKind.GRAPH ? "Graph " : "Class ")
                    + clazz.className();
        }
        return fieldSourcePanel.editedConstructName();
    }

    private boolean applyTextDraft(TextSource text) {
        if (!canEditSelectedConstruct()) return false;
        if (configurationAccess == ConfigurationAccess.UNIFIED_WORKBENCH) {
            var candidate = projectModel.copy();
            textSourceEditor.writeDraft(candidate.findTextSourceById(text.declarationId()));
            var errors = domain.config.GeneratedProjectModelValidator.introducedErrors(projectModel, candidate);
            if (!errors.isEmpty()) return refuseClassApply(errors.getFirst().toString());
        }
        applyTextSourceEdits();
        textSourceEditor.refreshDeclaration(projectModel);
        classApplyStatus.setText("Applied.");
        return true;
    }

    public void beforeKindChange(java.util.function.BooleanSupplier beforeKindChange) {
        this.beforeKindChange = beforeKindChange;
    }

    private boolean representationsChanged(GeneratedClassModel clazz) {
        return clazz.classKind() == domain.config.ClassKind.SOURCE
                && (!shownRepresentations.equals(classSourcePanel.representations())
                    || !shownRepresentationEvidence.equals(classSourcePanel.representationEvidence()));
    }

    private boolean applyClassDraft(GeneratedClassModel clazz) {
        if (!canEditSelectedConstruct()) return false;
        var changes = classDraft.changes();
        if (changes.refusal() != null) return refuseClassApply(changes.refusal());
        boolean changeRepresentations = representationsChanged(clazz);
        if (changes.writers().isEmpty() && !changeRepresentations) return true;

        var candidate = projectModel.copy();
        var copy = candidate.findClass(clazz.className());
        changes.writeTo(copy);
        if (changeRepresentations) candidate.representationClasses(copy, classSourcePanel.representations(),
                classSourcePanel.representationEvidence());
        var errors = domain.config.GeneratedProjectModelValidator.introducedErrors(projectModel, candidate);
        if (!errors.isEmpty()) return refuseClassApply(errors.getFirst().toString());
        var previousGraph = clazz.graphSource();
        changes.writeTo(clazz);
        if (changeRepresentations) projectModel.representationClasses(clazz, classSourcePanel.representations(),
                classSourcePanel.representationEvidence());
        boolean graphChanged = !java.util.Objects.equals(previousGraph, clazz.graphSource());
        int appliedNode = graphChanged ? graphConstraintsPanel.appliedNodeIndex(clazz.graphSource()) : -1;
        edit(clazz);
        if (graphChanged) graphConstraintsPanel.selectAppliedNode(appliedNode);
        classApplyStatus.setText("Applied.");
        afterApplyClass.accept(clazz, graphChanged);
        return true;
    }

    private boolean refuseClassApply(String reason) {
        classApplyStatus.setText("Could not apply. " + reason);
        classApplyStatus.setToolTipText(reason);
        return false;
    }

    public void afterApplyClass(java.util.function.BiConsumer<GeneratedClassModel, Boolean> callback) {
        afterApplyClass = callback;
    }

    public void unappliedDecision(java.util.function.BiFunction<String, String,
            process.swing.Dialogs.UnappliedEdits> decision) {
        fieldSourcePanel.unappliedDecision(decision);
    }

    public Object selected() {
        return selected;
    }

    /** Lend the actual field editor to a review, leaving the project and its selection alone. */
    public Runnable openSavedFieldConfiguration(Component review, GeneratedProjectModel saved,
            GeneratedFieldModel field, String title) {
        if (!fieldDock.revealWindow()) {
            if (hasUnappliedEdits()) {
                throw new IllegalStateException("The configuration editor has unapplied changes. "
                        + "Close the review and apply or discard them before opening saved field settings.");
            }
            restoreFieldInspection = fieldSourcePanel.inspectSavedField(saved, field, () -> {
                showSelectedExplanation();
                applySelectionEditability();
            });
            fieldDock.toWindow(SwingUtilities.getWindowAncestor(review), title, editor -> {
                var tabs = new JTabbedPane();
                tabs.addTab("Configuration", editor);
                tabs.addTab("Explanation", fieldSourcePanel.explanationView());
                return tabs;
            });
        }
        return fieldDock::backToPanel;
    }

    public NodeSamplePanel samplePanel() {
        return samplePanel;
    }

    public PropertyDiscoveryPanel discoveryPanel() {
        return discoveryPanel;
    }

    SubclassDiscoveryPanel subclassDiscoveryPanel() {
        return subclassDiscoveryPanel;
    }

    public WikiProjectSeedPanel wikiProjectPanel() {
        return wikiProjectPanel;
    }

    public ExploreByExamplePanel explorePanel() {
        return explorePanel;
    }

    public CategorySeedPanel categoryPanel() {
        return categoryPanel;
    }

    /** See {@link FieldSourcePanel#onReloadField}. */
    public void onReloadField(java.util.function.Consumer<String> consumer) {
        fieldSourcePanel.onReloadField(consumer);
    }

    public void onFieldAddedFromTool(
            Consumer<GeneratedFieldModel> consumer) {

        onFieldAddedFromTool =
                consumer == null
                        ? field -> {}
                        : consumer;
    }

    public void onClassSample(Consumer<ClassSampleResult> consumer) {
        onClassSample = consumer == null ? ignored -> {} : consumer;
    }

    /** The surrounding frame owns the one mutation used by every discovery surface to
     *  replace a Source class's leading membership type. */
    public void onUseMembershipType(
            Function<WorkbenchSelections.Entity, String> handler) {
        onUseMembershipType = handler == null
                ? ignored -> "No membership editor is connected." : handler;
    }

    public void onGraphSelection(Consumer<Object> consumer) {
        graphConfigurationDiagram.onActivate(consumer);
    }

    public void onConfigurationNavigation(Consumer<Object> consumer) {
        Consumer<Object> destination = consumer == null ? ignored -> { } : consumer;
        datasourceDeclaration.onNavigate(destination);
        fieldSourcePanel.onDatasourceMethod(destination::accept);
        classSourcePanel.onDatasourceMethod(destination::accept);
        Consumer<ConfigurationReferenceInventory.Site> navigate = site -> {
            Object resolved = ConfigurationReferenceInventory.resolve(projectModel, site);
            if (resolved instanceof ConfigurationReferenceInventory.BindingSite binding) {
                Object owner = ConfigurationReferenceInventory.resolve(projectModel, binding.storageSite());
                if (owner != null) {
                    destination.accept(owner);
                    if (owner == selected && owner instanceof GeneratedFieldModel) {
                        fieldSourcePanel.selectBinding(binding.bindingSite());
                    }
                }
                return;
            }
            if (resolved != null) {
                destination.accept(resolved);
                if (resolved == selected && site.kind()
                        == ConfigurationReferenceInventory.SiteKind.CONFIGURATION) {
                    graphConstraintsPanel.selectConfigurationPath(site.fieldPath());
                }
            }
        };
        for (var tree : configurationTrees()) {
            tree.onNavigate(navigate);
            tree.navigationAvailableWhen(site ->
                    ConfigurationReferenceInventory.resolve(projectModel, site) != null);
        }
    }

    private List<ConfigurationTreePanel> configurationTrees() {
        return List.of(classSourcePanel.configurationEditor().tree(),
                statementSourcePanel.configurationEditor().tree(),
                ownedClassPanel.configurationEditor().tree(),
                aggregateClassPanel.configurationEditor().tree(),
                fieldSourcePanel.configurationTree(), graphConstraintsPanel.configurationTree(),
                textSourceEditor.configurationTree());
    }

    /** Shows the same editors without ModelBuilder's source-authoring or execution actions. */
    public void inspectConfiguration(TransformationConfigurationEditor.Fields fields,
            Consumer<GeneratedClassModel> transformationApplied) {
        configurationAccess = ConfigurationAccess.INSPECT;
        classSourcePanel.transformationEditor(fields, transformationApplied);
        configureLocalEditor("Edit class, field and datasource declarations in ModelBuilder.");
    }

    /** The unified workbench edits the working model through the shared configuration editors. */
    public void editWorkingConfiguration(TransformationConfigurationEditor.Fields fields,
            Consumer<GeneratedClassModel> transformationApplied) {
        configurationAccess = ConfigurationAccess.UNIFIED_WORKBENCH;
        classSourcePanel.deferClassEdits();
        classSourcePanel.offerMembershipTypePreview();
        statementSourcePanel.deferClassEdits();
        ownedClassPanel.deferClassEdits();
        aggregateClassPanel.deferClassEdits();
        graphConstraintsPanel.deferClassEdits();
        classSourcePanel.transformationEditor(fields, transformationApplied);
        fieldSourcePanel.showLocalFieldEditor();
        configureLocalEditor("Use Actions and results to check the applied configuration.");
    }

    private void configureLocalEditor(String message) {
        editorTabs.remove(samplePanel);
        reusableSelectionsPanel.removeAll();
        var notice = new JLabel(message);
        notice.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        reusableSelectionsPanel.add(notice);
        for (var tree : configurationTrees()) {
            tree.selectionScope(load -> wikidata.ui.WikidataLabels.withCachedLabels(() -> {
                load.run();
                if (!canEditSelectedConstruct()) {
                    tree.editorDetails().forEach(detail -> EditableComponents.setEditable(detail, false));
                }
                classSourcePanel.refreshTransformationAccess();
            }));
        }
        applySelectionEditability();
    }

    public boolean hasTransformationDrafts() { return classSourcePanel.hasTransformationDrafts(); }

    public void loadedProjectStatus(boolean modelSaved, boolean snapshotSaved, int loadedObjects) {
        domainStatus(() -> new DomainOverviewPanel.Status(modelSaved, snapshotSaved, loadedObjects));
    }

    /** The window's reusable selections, shared with tools that name or consume them. */
    public domain.workbench.ui.WorkbenchSelections selections() {
        return selections;
    }

    public void selectionEditor(SelectionViewerPanel editor) {
        if (selectionEditor != null) cardPanel.remove(selectionEditor);
        selectionEditor = editor;
        if (editor != null) cardPanel.add(editor, "selection");
    }

    public void domainStatus(Supplier<DomainOverviewPanel.Status> supplier) {
        domainOverview.status(supplier);
    }

    public void refreshDomainOverview() {
        domainOverview.refresh();
    }

    /** Give the host the same build editor used in ModelBuilder's project overview. */
    public BuildStepsPanel takeBuildEditor(Runnable changed) {
        return domainOverview.takeBuildEditor(changed);
    }

    /** Opens the vocabulary/population editor in the Configuration area. */
    public void showSelections(domain.config.Selection selection) {
        if (selectionEditor == null) return;
        this.selected = selection;
        kindBox.setEnabled(editingEnabled);
        kindHeader.setVisible(false);
        selectionEditor.edit(selection);
        ((CardLayout) cardPanel.getLayout()).show(cardPanel, "selection");
    }

    public JComponent helperTools() {
        return helperTabs;
    }

    public CachedPropertyViewablePanel propertyPanel() {
        return propertyPanel;
    }


    /** Opens the existing property catalogue from explanatory/configuration links. */
    public void showProperties() {
        showWikidataTool(propertyPanel);
    }

    private void showWikidataTool(Component tool) {
        helperTabs.setSelectedComponent(wikidataTools);
        wikidataTools.setSelectedComponent(tool);
    }

    /** Brings the sample into view where it now lives, beside the class's editor.
     * Unlike a helper tool this needs no separate window, so the Explorer is left
     * alone rather than opened over the panel showing the result. */
    /** Hands the sampled instances to whichever editor is showing. */

    private void showSample() {
        editorTabs.setSelectedComponent(samplePanel);
    }

    /** Names the owning model above a disabled editor, or hides the notice. */
    private void showImportedNotice(GeneratedClassModel clazz) {
        boolean imported = clazz != null && clazz.isImported();
        importedNotice.setVisible(imported);
        if (imported) {
            importedNotice.setText("Imported from " + clazz.importedFrom()
                    + " — owned there, and edited there. Shown here as it stands.");
        }
    }

    /** The class declaring this field, or null when it belongs to none. */
    private GeneratedClassModel owningClassOf(GeneratedFieldModel field) {
        return projectModel == null ? null : projectModel.declaringClass(field);
    }

    /** Locks every mutation surface owned by the workbench, including helper tools
     * currently hosted in the separate Explorer window. Labels and containers remain
     * enabled so the selected configuration can still be read.
     *
     * <p>The sample is named separately because it no longer sits under
     * {@code helperTabs}. It runs a query rather than editing the model, but a run
     * already in progress is exactly when a second one must not be startable — which
     * is the lock it inherited while it was a helper tool. */
    public void setEditingEnabled(boolean enabled) {
        editingEnabled = enabled;
        EditableComponents.setEditable(helperTabs, enabled);
        EditableComponents.setEditable(samplePanel, enabled);
        classSourcePanel.setTransformationEditingEnabled(enabled);
        applySelectionEditability();
    }

    /**
     * Applies both reasons an editor may be read-only: a process-wide lock and
     * declaration ownership.  They must be combined here.  Applying the former to the
     * whole card with {@code true} used to reopen an imported declaration after a
     * domain load or process-state refresh.
     */
    private boolean canEditSelectedConstruct() {
        boolean declarationOwnedHere = selected == null || switch (selected) {
            case GeneratedClassModel clazz -> !clazz.isImported();
            case GeneratedFieldModel field -> {
                GeneratedClassModel owner = owningClassOf(field);
                yield (owner == null || !owner.isImported())
                        && !domain.config.OwnedClassSemantics.isOwnerReferenceField(owner, field);
            }
            case domain.config.Selection selection -> !selection.isImported();
            case domain.config.TextSource text -> !text.isImported();
            default -> true;
        };
        return editingEnabled && declarationOwnedHere && switch (configurationAccess) {
            case MODEL_BUILDER -> true;
            case INSPECT -> false;
            case UNIFIED_WORKBENCH -> switch (selected) {
                case GeneratedClassModel clazz -> editsClassDraft(clazz);
                case GeneratedFieldModel field -> true;
                case TextSource text -> true;
                case null, default -> false;
            };
        };
    }

    private boolean editsClassDraft(GeneratedClassModel clazz) {
        return configurationAccess == ConfigurationAccess.UNIFIED_WORKBENCH
                && !clazz.isImported() && !clazz.materializedByTransformation();
    }

    private boolean localConfiguration() {
        return configurationAccess != ConfigurationAccess.MODEL_BUILDER;
    }

    private void applySelectionEditability() {
        boolean editable = canEditSelectedConstruct();
        for (Component editor : cardPanel.getComponents()) {
            if (editor == domainOverview) continue;
            if (localConfiguration() && editor == selectionEditor) continue;
            if (editor == fieldDock) fieldSourcePanel.setEditingEnabled(editable,
                    editingEnabled && configurationAccess != ConfigurationAccess.INSPECT
                            && selected instanceof GeneratedFieldModel);
            else EditableComponents.setEditable(editor, editable);
        }
        boolean editingProject = editingEnabled && selected instanceof GeneratedProjectModel;
        boolean editOverview = editingProject && configurationAccess == ConfigurationAccess.MODEL_BUILDER;
        domainOverview.setEditingEnabled(editOverview, editOverview);
        EditableComponents.setEditable(kindHeader, editable && selected instanceof GeneratedClassModel);
        if (localConfiguration()) {
            graphConstraintsPanel.setDraftEditingAllowed(editable
                    && selected instanceof GeneratedClassModel clazz
                    && clazz.classKind() == domain.config.ClassKind.GRAPH);
        }
        graphConstraintsPanel.setImportedInputsEditable(editingEnabled
                && configurationAccess != ConfigurationAccess.INSPECT
                && selected == graphConstraintsPanel.editing());
        if (editable && classDraft != null) {
            switch (((GeneratedClassModel) selected).classKind()) {
                case OWNED -> ownedClassPanel.refreshDraftControlAvailability();
                case STATEMENT -> statementSourcePanel.refreshDraftControlAvailability();
                default -> { }
            }
        }
        applyClass.setEnabled(editable);
        classSourcePanel.membershipTypePreviewEditable(editable && classDraft != null);
        classSourcePanel.refreshTransformationAccess();
    }

    public void edit(Object selected) {
        if (localConfiguration()) {
            wikidata.ui.WikidataLabels.withCachedLabels(() -> showConstruct(selected));
        } else {
            showConstruct(selected);
        }
    }

    private void showConstruct(Object selected) {
        this.selected = selected;
        classDraft = null;
        classApplyStatus.setText("");
        classApplyStatus.setToolTipText(null);
        // A disabled Sample button must reflect what is selected NOW: the reasons are
        // computed from the current selection, and asking them once at wiring time made
        // them permanently stale. The shown result is about the selection too, so the
        // panel is told what it is now about rather than only re-asked what is possible.
        samplePanel.showSubject(selected);

        CardLayout layout =
                (CardLayout) cardPanel.getLayout();

        if (selected instanceof GeneratedClassModel clazz) {
            refreshClassSummary(clazz);
            effectiveClassPanel.showClass(projectModel, clazz);
            updatingKind = true;
            // The stored kind, not what the configuration has reached. Asking
            // reifiesStatements() asked whether a property had been filled in, so a
            // class just switched to Statement — which has none yet — answered "Source"
            // and the combo snapped back, leaving no way to reach the editor that picks
            // the property. The same stored kind picks the editor (showEditor).
            kindBox.setSelectedItem(clazz.classKind());
            kindBox.setEnabled(editingEnabled);
            updatingKind = false;

            kindHeader.setVisible(true);

            showEditor(clazz);
            if (editsClassDraft(clazz)) {
                classDraft = new ClassConfigurationDraft(clazz, switch (clazz.classKind()) {
                    case SOURCE -> classSourcePanel.draftSections();
                    case STATEMENT -> statementSourcePanel.draftSections();
                    case OWNED -> ownedClassPanel.draftSections();
                    case AGGREGATE -> aggregateClassPanel.draftSections();
                    case GRAPH -> graphConstraintsPanel.draftSections();
                }, modelStore);
                if (clazz.classKind() == domain.config.ClassKind.SOURCE) {
                    shownRepresentations = List.copyOf(classSourcePanel.representations());
                    shownRepresentationEvidence = java.util.Map.copyOf(classSourcePanel.representationEvidence());
                }
            }
            // An imported class is not edited here at all — name, membership, identity
            // and everything else belong to the model that owns it. Locking the card
            // rather than each control means a new control cannot be added to these
            // editors and quietly escape the rule. Reapplied on every selection, so
            // this project's own classes stay editable.
            EditableComponents.setEditable(cardPanel, editingEnabled && !clazz.isImported());
            kindBox.setEnabled(editingEnabled && !clazz.isImported());
            showImportedNotice(clazz);
        } else if (selected
                instanceof GeneratedFieldModel field) {
            kindBox.setEnabled(editingEnabled);
            kindHeader.setVisible(false);
            showImportedNotice(null);
            if (field.membershipTemplateId().isBlank() || !field.membershipValueField().isEmpty()) {
                fieldSourcePanel.edit(field);
                showImportedNotice(owningClassOf(field));
                layout.show(cardPanel, "field");
            } else {
                fieldSourcePanel.edit(null);
                var template = projectModel.findGroupTemplate(field.membershipTemplateId());
                previewGroups.setVisible(false);
                groupTemplateSummary.setText(template == null ? "Choose a group template."
                        : field.groupMembershipDescription(template));
                layout.show(cardPanel, "group-template");
            }
        } else if (selected instanceof domain.config.Selection selection
                && selectionEditor != null) {
            effectiveClassPanel.clear();
            kindBox.setEnabled(editingEnabled && !selection.isImported());
            kindHeader.setVisible(false);
            importedNotice.setVisible(selection.isImported());
            if (selection.isImported()) importedNotice.setText("Imported from "
                    + selection.importedFrom() + " — owned and edited there.");
            selectionEditor.edit(selection);
            if (!localConfiguration()) EditableComponents.setEditable(selectionEditor,
                    editingEnabled && !selection.isImported());
            layout.show(cardPanel, "selection");
        } else if (selected == SingleRootClassModelPanel.ConfigurationSection.VOCABULARIES
                && selectionEditor != null) {
            effectiveClassPanel.clear();
            kindBox.setEnabled(editingEnabled);
            kindHeader.setVisible(false);
            showImportedNotice(null);
            selectionEditor.edit(null);
            layout.show(cardPanel, "selection");
        } else if (selected instanceof domain.config.TextSource
                || selected == SingleRootClassModelPanel.ConfigurationSection.TEXT_SOURCES) {
            domain.config.TextSource text = selected instanceof domain.config.TextSource source
                    ? source : null;
            effectiveClassPanel.clear();
            kindBox.setEnabled(editingEnabled);
            kindHeader.setVisible(false);
            showImportedNotice(null);
            importedNotice.setVisible(text != null && text.isImported());
            if (text != null && text.isImported()) importedNotice.setText("Imported from "
                    + text.importedFrom() + " — owned and edited there.");
            textSourceEditor.edit(projectModel, text);
            layout.show(cardPanel, "text-source");
        } else if (selected instanceof domain.config.PageMap
                || selected == SingleRootClassModelPanel.ConfigurationSection.PAGE_MAPS) {
            effectiveClassPanel.clear();
            kindHeader.setVisible(false);
            showImportedNotice(null);
            previewGroups.setVisible(false);
            String description = selected instanceof domain.config.PageMap map
                    ? map.name() + "\n\nEntry link rule: " + map.rules().entryLinks()
                            + "\nProfile link rule: " + map.rules().profileLinks()
                            + "\n\nLinked-list Discovery offers this page map for any List URL."
                            + " Use Edit page map… to change its name or rules."
                    : "Page maps are added from linked-list Discovery with Add page map….";
            String problem = projectModel.pageMapProblem();
            if (!problem.isEmpty()) {
                description += "\n\n" + problem + " Use Edit page map… or Remove page map to resolve it before saving.";
            }
            groupTemplateSummary.setText(description);
            layout.show(cardPanel, "group-template");
        } else if (selected instanceof domain.config.WebPageSource
                || selected == SingleRootClassModelPanel.ConfigurationSection.WEB_PAGE_SOURCES) {
            effectiveClassPanel.clear();
            kindHeader.setVisible(false);
            showImportedNotice(null);
            previewGroups.setVisible(false);
            String description;
            if (selected instanceof domain.config.WebPageSource source) {
                var target = projectModel.findClassById(source.classDeclarationId());
                description = source.name() + "\n\nRow label: " + source.fieldLabel()
                        + "\nName from: " + source.nameText()
                        + "\nMatch: exact Wikidata label or alias of an instance of " + source.matchType()
                        + "\nTarget class: " + (target == null ? "not in the model" : target.className())
                        + "\n\nPages\n" + String.join("\n", source.pages())
                        + "\n\nEdit, preview or remove it in Discovery under Web page sources.";
                if (!source.problem().isEmpty()) description += "\n\nNeeds fixing: " + source.problem();
            } else {
                description = "Web page sources are added in Discovery with Add source….";
            }
            String problem = projectModel.webPageSourceProblem();
            if (!problem.isEmpty()) description += "\n\n" + problem + " Fix or remove it in Discovery before saving.";
            groupTemplateSummary.setText(description);
            layout.show(cardPanel, "group-template");
        } else if (selected instanceof DatasourceClass || selected instanceof DatasourceClass.Method
                || selected == SingleRootClassModelPanel.ConfigurationSection.DATASOURCE_CLASSES) {
            effectiveClassPanel.clear();
            kindHeader.setVisible(false);
            showImportedNotice(null);
            datasourceDeclaration.showDeclaration(projectModel, selected);
            layout.show(cardPanel, "datasource-class");
        } else if (selected instanceof GroupedMapTemplate || selected instanceof GroupedMapTemplate.Use
                || selected == SingleRootClassModelPanel.ConfigurationSection.MAP_TEMPLATES) {
            effectiveClassPanel.clear();
            kindHeader.setVisible(false);
            showImportedNotice(null);
            previewGroups.setVisible(false);
            groupTemplateSummary.setText(GroupedMapEditor.describe(projectModel, dataset.DomainStorage.inDefaultLocation(), selected));
            layout.show(cardPanel, "group-template");
        } else if (selected instanceof GroupTemplate
                || selected == SingleRootClassModelPanel.ConfigurationSection.GROUP_TEMPLATES) {
            effectiveClassPanel.clear();
            kindHeader.setVisible(false);
            showImportedNotice(null);
            previewGroups.setVisible(selected instanceof GroupTemplate candidate && candidate.groupSource() != null);
            if (selected instanceof GroupTemplate template && template.groupSource() != null) {
                var binding = template.groupSourceBinding();
                var operation = ModelSourceExecutionPlan.resolve(projectModel, binding);
                var member = template.memberClass(projectModel);
                groupTemplateSummary.setText(template.name() + "\n\nDescription class: Void"
                        + "\nMember class: " + (member == null ? template.memberClassName() : member.className())
                        + "\n" + operation.displayName() + "\n"
                        + String.join("\n", operation.configurationElements(binding).stream()
                                .map(ConfigurationElement::caption).toList())
                        + "\n\nUnclear entries wait in Build → Membership review.");
            } else if (selected instanceof GroupTemplate template && template.groupsSavedValues()) {
                var member = template.memberClass(projectModel);
                var references = template.storedReferenceGroups();
                groupTemplateSummary.setText(template.name() + "\n\nMember class: "
                        + (member == null ? template.memberClassName() : member.className())
                        + (references == null ? "\nOne group per set of saved values in " + template.savedValueField()
                                : storedReferenceSummary(template, references))
                        + (template.unmatchedGroupName().isEmpty() ? ""
                            : (references == null ? "\nGroup for empty values: " : "\nGroup for unmatched cards: ")
                                    + template.unmatchedGroupName()));
            } else if (selected instanceof GroupTemplate template && template.acquisition() != null) {
                var acquisition = template.acquisition();
                var registry = ModelSourceExecutionPlan.registryFor(projectModel, Datasources.standard());
                var source = new StringBuilder(template.name())
                        .append("\n\nDescription class: Void")
                        .append("\nMember class: ").append(template.memberClassName());
                if (acquisition.population() != null) {
                    var recipe = acquisition.population();
                    source.append("\nGroups from ").append(recipe.resolve(registry).displayName());
                    String category = recipe.parameter("category");
                    if (!category.isBlank()) source.append(" — ").append(category);
                }
                if (acquisition.primaryMembers() != null) {
                    source.append("\nMembers from ").append(acquisition.primaryMembers().resolve(registry).displayName());
                }
                for (var recipe : acquisition.memberEvidence()) {
                    var binding = new domain.datasource.api.SourceBinding(
                            domain.datasource.api.SourceBindingTarget.fieldValue(acquisition.recordName(),
                                    template.membersField(), domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE),
                            recipe);
                    source.append("\n").append(recipe.resolve(registry).summary(binding));
                }
                if (acquisition.corroboratedMembership()) {
                    source.append("\n\nAgreement and group-side lists decide. Review disagreements.");
                }
                groupTemplateSummary.setText(source.toString());
            } else if (selected instanceof GroupTemplate template && template.source(projectModel) != null) {
                String source = template.source(projectModel).className();
                var descriptionClass = template.description(projectModel);
                var memberClass = template.memberClass(projectModel);
                var population = template.population(projectModel);
                groupTemplateSummary.setText(template.name() + "\n\nGroup records from " + source
                        + (population == null ? "" : "\nPopulation: " + population.name())
                        + (template.descriptionField().isBlank() ? ""
                            : "\nDescription from " + source + "." + template.descriptionField())
                        + "\nDescription class: " + (descriptionClass == null ? "Void" : descriptionClass.className())
                        + "\nMembers from " + source + "." + template.membersField()
                        + (memberClass == null ? "" : "\nMember class: " + memberClass.className())
                        + (template.parentField().isBlank() ? "" : "\nChildren from " + source + "." + template.parentField()
                            + " (parent links)")
                        + (template.childrenField().isBlank() ? "" : "\nChildren from " + source + "." + template.childrenField()));
            } else {
                groupTemplateSummary.setText("Choose a template or add one to show loaded records as groups.");
            }
            layout.show(cardPanel, "group-template");
        } else if (selected instanceof GeneratedProjectModel) {
            effectiveClassPanel.clear();
            kindBox.setEnabled(editingEnabled);
            kindHeader.setVisible(false);
            showImportedNotice(null);
            domainOverview.refresh();
            layout.show(cardPanel, "domain");
        } else {
            effectiveClassPanel.clear();
            kindBox.setEnabled(editingEnabled);
            kindHeader.setVisible(false);
            showImportedNotice(null);
            layout.show(cardPanel, "empty");
        }

        boolean editText = selected instanceof TextSource text && !text.isImported()
                && configurationAccess == ConfigurationAccess.UNIFIED_WORKBENCH;
        applyClass.setText(editText ? "Apply text source" : "Apply class settings");
        classDraftActions.setVisible(classDraft != null || editText);
        showSelectedExplanation();
        configurationDock.titleChanged();
        discoveryPanel.refreshNodeTitle();
        discoveryPanel.refreshRelationRouteTarget();
        subclassDiscoveryPanel.showClass(projectModel, classForExplorerMembership());
        classSourcePanel.membershipSearchActive(selected instanceof GeneratedClassModel clazz
                && clazz.classKind() == domain.config.ClassKind.SOURCE && !clazz.isImported());
        graphPatternPanel.refreshPatterns();
        graphConfigurationDiagram.selection(selected);
        reusableSelectionsPanel.setVisible(localConfiguration()
                || !(selected instanceof GeneratedClassModel clazz)
                || clazz.classKind() != domain.config.ClassKind.AGGREGATE);

        // Editors update their own conditional enablement while loading a declaration.
        // Ownership and the process-wide lock are the final authority and therefore run
        // afterwards on every selection, including when editing is globally enabled.
        applySelectionEditability();
    }

    private void showSelectedExplanation() {
        explanationSlot.removeAll();
        if (selected instanceof GeneratedFieldModel) {
            if (!fieldDock.isDetached()) explanationSlot.add(fieldSourcePanel.explanationView());
        } else {
            explanationSlot.add(effectiveClassPanel);
        }
        explanationSlot.revalidate();
        explanationSlot.repaint();
    }

    /**
     * Commits the editor being left, then presents another model node.
     *
     * <p>A tree selection changes before its listener is notified. Keeping this
     * transition here means the workbench still knows which editor owns the pending
     * values; callers that replace the whole model can continue to use {@link #edit}
     * without writing stale controls into the old model.</p>
     */
    public void changeSelection(Object next) {
        if (changingSelection) {
            return;
        }
        changingSelection = true;
        try {
            if (next == selected && next instanceof domain.config.TextSource) {
                textSourceEditor.refreshDeclaration(projectModel);
                applySelectionEditability();
                return;
            }
            if (selected != null && selected != next
                    && isLiveSelection(selected)) {
                applyEdits();
            }
            edit(next);
        } finally {
            changingSelection = false;
        }
    }

    /** Whether the selected editor still owns a declaration in the current model. */
    private boolean isLiveSelection(Object value) {
        if (value instanceof GeneratedClassModel clazz) {
            return projectModel.classes().contains(clazz);
        }
        if (value instanceof GeneratedFieldModel field) {
            return projectModel.declaringClass(field) != null;
        }
        if (value instanceof domain.config.Selection selection) {
            return projectModel.selections().contains(selection);
        }
        if (value instanceof domain.config.TextSource text) {
            return projectModel.textSources().contains(text);
        }
        if (value instanceof GroupTemplate template) {
            return projectModel.groupTemplates().contains(template);
        }
        if (value instanceof domain.config.PageMap map) return projectModel.pageMaps().stream().anyMatch(entry -> entry == map);
        if (value instanceof domain.config.WebPageSource source) return projectModel.webPageSources().contains(source);
        if (value instanceof DatasourceClass declaration) return projectModel.datasourceClasses().contains(declaration);
        if (value instanceof DatasourceClass.Method method) return projectModel.datasourceClasses().contains(method.owner());
        if (value instanceof GroupedMapTemplate template) return projectModel.groupedMapTemplates().contains(template);
        if (value instanceof GroupedMapTemplate.Use use) return projectModel.groupedMapUses().contains(use);
        return value == projectModel
                || value instanceof SingleRootClassModelPanel.ConfigurationSection;
    }

    /**
     * Detaches every editor without committing it.
     *
     * <p>This is the other half of a confirmed "discard changes" operation. A
     * domain load replaces the contents of the shared project object; leaving an
     * old editor selected lets the tree-selection event produced by that replacement
     * flush stale controls into the new domain. In particular, an old class name can
     * then collide with a vocabulary in the domain being loaded.</p>
     */
    /**
     * Shows the editor for a class's stored kind. Which editor shows a class used to be
     * decided three ways — here by whether a statement's property was filled in and by
     * membership pattern, in {@link #applyEdits()} by the stored kind, and in the kind
     * switcher by a third chain — so a statement class with no property yet was shown in
     * one editor and flushed through another. This and {@link #flushEditor} are now the
     * only places that map a kind to its editor.
     */
    private void showEditor(GeneratedClassModel clazz) {
        CardLayout layout = (CardLayout) cardPanel.getLayout();
        switch (clazz.classKind()) {
            case STATEMENT -> { statementSourcePanel.edit(clazz); layout.show(cardPanel, "statement"); }
            case OWNED -> { ownedClassPanel.edit(clazz); layout.show(cardPanel, "owned"); }
            case AGGREGATE -> { aggregateClassPanel.edit(clazz); layout.show(cardPanel, "aggregate"); }
            case GRAPH -> { graphConstraintsPanel.edit(clazz); layout.show(cardPanel, "graph-constraints"); }
            case SOURCE -> { classSourcePanel.edit(clazz); layout.show(cardPanel, "class"); }
        }
    }

    /** Writes the editor that {@link #showEditor} shows for this class. A graph is
     *  flushed by its pending-edits rule, which never creates a graph out of defaults. */
    private void flushEditor(GeneratedClassModel clazz) {
        if (clazz.isImported()) return;
        switch (clazz.classKind()) {
            case STATEMENT -> statementSourcePanel.applyEdits();
            case OWNED -> ownedClassPanel.applyEdits();
            case AGGREGATE -> aggregateClassPanel.applyEdits();
            case GRAPH -> graphConstraintsPanel.applyPendingEdits();
            case SOURCE -> classSourcePanel.applyEdits();
        }
    }

    void abandonEdits() {
        selected = null;
        classSourcePanel.edit(null);
        graphConstraintsPanel.edit(null);
        statementSourcePanel.edit(null);
        ownedClassPanel.edit(null);
        aggregateClassPanel.edit(null);
        fieldSourcePanel.edit(null);
        graphConstraintsPanel.abandon();
        edit(null);
    }

    private String configurationWindowTitle() {
        String subject = switch (selected) {
            case GeneratedClassModel clazz -> clazz.className();
            case GeneratedFieldModel field -> fieldSourcePanel.editedConstructName();
            case domain.config.TextSource text -> text.name();
            case domain.config.Selection selection -> selection.name();
            case null, default -> projectModel.name();
        };
        return "Configuration — " + subject;
    }

    private String storedReferenceSummary(GroupTemplate template, GroupTemplate.StoredReferenceGroups references) {
        var target = GroupTemplate.referenceValueClass(projectModel, template.savedValueSource(projectModel));
        var labels = GroupTemplateEditor.referenceCards(projectModel, target, groupPreviewInstances.get());
        return (references.includeSubclasses() ? "\nIncludes subclasses" : "\nDirect membership only")
                + "\nMatch any saved " + (target == null ? "Wikidata item" : target.className() + " card")
                + " in " + template.savedValueField() + "\n\n"
                + references.groups().stream().map(group -> group.description(
                        ref -> GroupTemplateEditor.referenceLabel(projectModel, labels, ref)))
                        .collect(java.util.stream.Collectors.joining("\n"));
    }

    private String selectedNodeTitle() {
        GeneratedClassModel clazz = null;

        if (selected
                instanceof GeneratedClassModel selectedClass) {
            clazz = selectedClass;
        } else if (selected
                instanceof GeneratedFieldModel field) {
            clazz = projectModel.declaringClass(field);
        }

        if (clazz == null) {
            return null;
        }

        String qid = clazz.membership().qids().isEmpty()
                ? "" : clazz.membership().qids().get(0);

        return clazz.className()
                + (qid != null
                && !qid.isBlank()
                ? " (" + qid + ")"
                : "");
    }

    private GeneratedClassModel classForExplorerMembership() {
        GeneratedClassModel clazz = selected instanceof GeneratedClassModel selectedClass
                ? selectedClass
                : selected instanceof GeneratedFieldModel field
                        ? projectModel.declaringClass(field) : null;
        return clazz != null
                && clazz.classKind() == domain.config.ClassKind.SOURCE
                && !clazz.isImported() ? clazz : null;
    }

    private String relationRouteTargetName() {
        return selected instanceof GeneratedFieldModel
                ? fieldSourcePanel.relationRouteTargetName() : "";
    }

    private String relationRouteUnavailableReason() {
        return selected instanceof GeneratedFieldModel
                ? fieldSourcePanel.relationRouteUnavailableReason()
                : "Select an entity-list field in Configuration first.";
    }

    private void addRelationRoute(domain.datasource.graph.RelationRoute route) {
        String unavailable = relationRouteUnavailableReason();
        if (!unavailable.isBlank()) throw new IllegalArgumentException(unavailable);
        fieldSourcePanel.addRelationRoute(route);
    }

    /** Explicit bridge from exploration to configuration. Merely selecting or viewing
     * a discovered subclass changes nothing; this runs only from the tool's Add action. */
    private void addMembershipTargetFromExplorer(String rawQid) {
        applyEdits();
        GeneratedClassModel clazz = classForExplorerMembership();
        String qid = RuleNode.cleanQid(rawQid);
        if (clazz == null || !wikidata.WikidataIds.isQid(qid)) return;
        domain.config.EntityBound membership = clazz.membership();
        if (membership.kind() != domain.config.EntityBound.Kind.RELATION) return;
        java.util.List<String> targets = new java.util.ArrayList<>(membership.qids());
        if (!targets.contains(qid)) targets.add(qid);
        clazz.membership(domain.config.EntityBound.qualifiedRelation(
                membership.relationPid(), targets, membership.includeDescendants(),
                membership.qualifierCondition(), membership.fromValues()));
        classSourcePanel.edit(clazz);
        subclassDiscoveryPanel.showClass(projectModel, clazz);
        afterChange.accept(null);
    }

    /**
     * Flushes the editor that owns the selected class, chosen by what the class IS.
     *
     * <p>It used to be chosen by the kind combo's index — a stored fact read off a
     * widget. When the two disagreed the wrong panel was flushed and the right one's
     * edits were dropped without a word, and they DID disagree: until the kind became
     * stored, it snapped back to Source while the statement card was still showing.
     */
    /**
     * Asks before a class gives up its own population to become a graph class.
     *
     * <p>A graph class is populated by its traversal, so {@code classKind(GRAPH)} clears
     * the statement source, the population query, the seeds and the membership rule.
     * Owned asks before doing that; Graph did it on the gesture, so choosing Graph on
     * Position to see what it was left Position a graph class — the combo reading Graph
     * over a class whose P31 membership had gone, and no way back but undoing it by
     * hand. Asked only when something would actually be lost: a question about nothing
     * is noise, and a fresh class has nothing to give up.
     */
    private boolean confirmBecomingAGraphClass(GeneratedClassModel clazz) {
        String lost = describeIndependentPopulation(clazz);
        if (lost.isEmpty()) return true;
        return graphKindConfirmation.test(
                "Make " + clazz.className() + " a Graph class?\n\n"
                        + "Its instances will be discovered by traversing a relation and "
                        + "classified by evidence tests. It will lose " + lost + ".");
    }

    /** What {@code classKind(GRAPH)} will clear, so the question names the loss. */
    private static String describeIndependentPopulation(GeneratedClassModel clazz) {
        java.util.List<String> lost = new java.util.ArrayList<>();
        if (clazz.statementSource() != null) lost.add("its statement source");
        if (clazz.populationSource() != null) lost.add("its population query");
        if (clazz.membership().bounded()) lost.add("its membership rule");
        if (!clazz.seedQids().isEmpty()) {
            lost.add(clazz.seedQids().size() + " seed QID"
                    + (clazz.seedQids().size() == 1 ? "" : "s"));
        }
        return String.join(", ", lost);
    }

    /** The question, asked as a dialog by default and answered directly by tests. */
    private java.util.function.Predicate<String> graphKindConfirmation =
            question -> JOptionPane.showConfirmDialog(this, question, "Graph class",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE)
                    == JOptionPane.OK_OPTION;

    void graphKindConfirmation(java.util.function.Predicate<String> value) {
        graphKindConfirmation = value == null ? question -> true : value;
    }

    public void applyEdits() {
        if (localConfiguration()) return;
        if (selected instanceof GeneratedClassModel clazz) flushEditor(clazz);
        if (selected instanceof domain.config.TextSource) applyTextSourceEdits();

        // A field editor keeps pending Swing values even after another tree node
        // is selected. Always flush it before save, generation or preview.
        fieldSourcePanel.applyEdits();
        // The graph editor keeps them too, and used to be flushed only while its own
        // section was still selected — so constraints edited and then left by clicking
        // any other node never reached model.json. It decides for itself whether it is
        // holding anything, which is what lets this be unconditional like the field one.
        graphConstraintsPanel.applyPendingEdits();
    }

    /** Writes the text-source draft and lets the tree relabel what changed. */
    private void applyTextSourceEdits() {
        if (textSourceEditor.applyEdits()) afterChange.accept(null);
    }

    public RuleNode temporaryRuleNodeForSelected() {
        applyEdits();

        GeneratedClassModel sampled = samplingClass();
        if (sampled == null) {
            return null;
        }
        RuleNode node = RuleTreeCompiler.compileClass(sampled);
        // An evidence-derived kind declares no membership source — it is stamped from
        // P31 evidence, not queried — so the compiled node has no type to sample. Give
        // this node the rule's evidence type. It is TEMPORARY, for discovery and samples
        // only: the generation plan must keep compiling the class as it is, or a stamped
        // kind would silently become an extracted one.
        if (node != null && clean(node.sourceQid()).isEmpty()) {
            node.sourceQid(MembershipPattern.typeQid(sampled, projectModel));
        }
        return node;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * The class whose MEMBERS answer questions asked about the selection — which
     * properties occur, what a sample looks like.
     *
     * <p>For an owned component that is the class that OWNS it: a component has no
     * members to query, its instances being the owner's entities under the owner's QID.
     * Discovering "properties of Name" would sample nothing, while the properties its
     * fields load — P734, P735 — are properties of the Person one hop up.
     */
    private GeneratedClassModel samplingClass() {
        return samplingClass(projectModel, selected);
    }

    private static GeneratedClassModel samplingClass(
            GeneratedProjectModel model, Object selection) {
        if (model == null) return null;
        GeneratedClassModel clazz = null;
        if (selection instanceof GeneratedClassModel selectedClass) {
            clazz = selectedClass;
        } else if (selection instanceof GeneratedFieldModel field) {
            clazz = model.declaringClass(field);
        }
        if (clazz == null && selection == null) {
            return model.rootClass();
        }
        if (clazz == null) return null;
        GeneratedClassModel bearer =
                MembershipPattern.owningEntityClass(clazz, model);
        return bearer == null ? clazz : bearer;
    }

    public FieldSampleContext fieldSampleContextForSelected() {
        List<FieldSampleContext> contexts = fieldSampleContextsForSelected();
        return contexts.isEmpty() ? null : contexts.getFirst();
    }

    public List<FieldSampleContext> fieldSampleContextsForSelected() {
        applyEdits();

        if (selected
                instanceof GeneratedFieldModel field) {
            return fieldSampleContexts(projectModel, field,
                    fieldSourcePanel.selectedSourceSite());
        }

        return List.of();
    }

    static FieldSampleContext fieldSampleContext(
            GeneratedProjectModel model, GeneratedFieldModel field) {
        GeneratedClassModel owner = samplingClass(model, field);
        return field == null || owner == null ? null : new FieldSampleContext(
                    // A field is sampled on the population that carries it. Using
                    // the project root made Person.spouse in History compile the
                    // blank History root and issue BIND(wd: AS ?root).
                    owner,
                    field,
                    MembershipPattern.typeQid(owner, model));
    }

    static List<FieldSampleContext> fieldSampleContexts(
            GeneratedProjectModel model, GeneratedFieldModel field,
            OwnedComponentSite selectedSite) {
        if (model == null || field == null) return List.of();
        GeneratedClassModel component = model.declaringClass(field);
        if (component == null || !component.ownedClass()) {
            FieldSampleContext context = fieldSampleContext(model, field);
            return context == null ? List.of() : List.of(context);
        }
        String path = OwnedFieldSources.declaredFieldPath(component, field);
        List<OwnedComponentSite> sites = selectedSite == null
                ? MembershipPattern.ownedBy(component, model).stream()
                        .map(site -> new OwnedComponentSite(component.className(),
                                site.ownerClass(), site.fieldName())).toList()
                : List.of(selectedSite);
        List<FieldSampleContext> contexts = new java.util.ArrayList<>();
        for (OwnedComponentSite site : sites) {
            GeneratedClassModel owner = model.findClass(site.ownerClass());
            GeneratedFieldModel effective = OwnedFieldSources.effectiveField(
                    model, component, site, path);
            if (owner == null || effective == null) continue;
            GeneratedClassModel bearer = MembershipPattern.owningEntityClass(owner, model);
            if (bearer != null) owner = bearer;
            contexts.add(new FieldSampleContext(owner, effective,
                    MembershipPattern.typeQid(owner, model), site));
        }
        return List.copyOf(contexts);
    }

    public void useProperty(
            String pid,
            String label) {

        useProperty(pid, label, null);
    }

    public void useProperty(
            String pid,
            String label,
            RuleDirection direction) {

        useProperty(pid, label, direction, true);
    }

    private void useProperty(
            String pid,
            String label,
            RuleDirection direction,
            boolean showSampleTab) {

        GeneratedFieldModel field =
                createFieldForProperty(label);

        if (field == null) {
            return;
        }

        if (direction != null) {
            field.mapping().direction(direction);
            fieldSourcePanel.edit(field);
        }

        fieldSourcePanel.useProperty(pid, label);

        onFieldAddedFromTool.accept(field);

        afterChange.accept(null);
    }

    /**
     * Adds a qualifier-backed field to the selected class.
     */
    public void useQualifier(
            String qualifierPid,
            String label) {

        GeneratedFieldModel field =
                createFieldForProperty(label);

        if (field == null) {
            return;
        }

        field.mapping().qualifierPid(
                RuleNode.cleanPid(qualifierPid));
        // A discovered qualifier is the same semantic property everywhere it is
        // rendered. Keep its resolved label with its PID, as useProperty does.
        field.mapping().propertyLabel(label);

        fieldSourcePanel.edit(field);
        onFieldAddedFromTool.accept(field);
        afterChange.accept(null);
    }

    private GeneratedFieldModel createFieldForProperty(
            String label) {

        GeneratedClassModel clazz =
                selected
                        instanceof GeneratedClassModel selectedClass
                        ? selectedClass
                        : projectModel.rootClass();

        if (clazz == null) {
            return null;
        }

        GeneratedFieldModel field =
                clazz.addField(
                        uniqueFieldName(clazz, label),
                        FieldType.AUTO,
                        FieldCardinality.SINGLE);

        selected = field;
        fieldSourcePanel.edit(field);
        afterApplyField.accept(field);
        return field;
    }

    private static String uniqueFieldName(
            GeneratedClassModel clazz,
            String label) {

        String base = toFieldName(label);
        String result = base;

        for (int suffix = 2;
             fieldNameExists(clazz, result);
             suffix++) {
            result = base + suffix;
        }

        return result;
    }

    private static boolean fieldNameExists(
            GeneratedClassModel clazz,
            String name) {

        for (GeneratedFieldModel field
                : clazz.fields()) {
            if (field != null
                    && name.equals(field.name())) {
                return true;
            }
        }

        return false;
    }

    private static String toFieldName(
            String label) {

        if (label == null || label.isBlank()) {
            return "field";
        }

        StringBuilder result =
                new StringBuilder();

        for (String part
                : label.trim()
                       .split("[^A-Za-z0-9]+")) {
            if (part.isEmpty()) {
                continue;
            }

            if (result.isEmpty()) {
                result.append(
                        Character.toLowerCase(
                                part.charAt(0)));
            } else {
                result.append(
                        Character.toUpperCase(
                                part.charAt(0)));
            }

            result.append(part.substring(1));
        }

        if (result.isEmpty()
                || !Character.isJavaIdentifierStart(
                result.charAt(0))) {
            result.insert(0, "f");
        }

        return result.toString();
    }

    private static JTextArea classSummary(String name) {
        var summary = new JTextArea(0, 28);
        summary.setName(name);
        summary.setFont(UIManager.getFont("Label.font"));
        summary.setOpaque(false);
        summary.setLineWrap(true);
        summary.setWrapStyleWord(true);
        EditableComponents.keepReadOnly(summary);
        return summary;
    }

    private void refreshClassSummary(GeneratedClassModel clazz) {
        classInstances.setText(EffectiveClassExplanations.instanceDescription(clazz, projectModel));
        var publications = EffectiveClassExplanations.buildPublications(projectModel, clazz);
        classPublications.setText(String.join(", ", publications));
        classPublications.setVisible(!publications.isEmpty());
        classPublicationLabel.setVisible(!publications.isEmpty());
    }

    private final DatasourceClassEditor datasourceDeclaration = new DatasourceClassEditor();

    private void buildUi() {
        cardPanel.add(domainOverview, "domain");
        cardPanel.add(
                classSourcePanel,
                "class");
        cardPanel.add(
                statementSourcePanel,
                "statement");
        cardPanel.add(
                ownedClassPanel,
                "owned");
        cardPanel.add(aggregateClassPanel, "aggregate");
        cardPanel.add(
                fieldDock,
                "field");
        cardPanel.add(graphConstraintsPanel, "graph-constraints");
        cardPanel.add(textSourceEditor, "text-source");
        cardPanel.add(datasourceDeclaration, "datasource-class");
        var groupTemplate = new JPanel(new BorderLayout(5, 5));
        groupTemplate.add(groupTemplateSummary, BorderLayout.CENTER);
        var templateActions = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.TRAILING));
        templateActions.add(previewGroups);
        previewGroups.setVisible(false);
        previewGroups.addActionListener(event -> previewGroupSource());
        groupTemplate.add(templateActions, BorderLayout.SOUTH);
        cardPanel.add(groupTemplate, "group-template");
        classDraftActions.add(classApplyStatus, BorderLayout.CENTER);
        classDraftActions.add(applyClass, BorderLayout.EAST);
        classDraftActions.setVisible(false);
        applyClass.addActionListener(event -> applyUnappliedEdits());
        cardPanel.add(
                new JLabel(
                        "Select the class or a field."),
                "empty");

        var kindChoice = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        kindChoice.add(kindBox);
        GridBagUtils.labeledRow(kindHeader, 0, "Class kind:", kindChoice);
        GridBagUtils.labeledRow(kindHeader, 1, "Instances from:", classInstances);
        GridBagUtils.labeledRow(kindHeader, 2, classPublicationLabel, classPublications);
        kindHeader.setVisible(false);

        kindBox.setName("class.kind");
        kindBox.addActionListener(event -> {
            if (updatingKind) return;
            if (configurationAccess != ConfigurationAccess.UNIFIED_WORKBENCH) {
                switchClassKind();
                return;
            }
            Object construct = selected;
            Object kind = kindBox.getSelectedItem();
            // The popup is still painting its selected item during this event on Aqua.
            SwingUtilities.invokeLater(() -> {
                if (selected == construct && kindBox.getSelectedItem() == kind) switchClassKind();
            });
        });

        fieldSourcePanel.setPropertyCache(
                propertyPanel.propertyCache());
        fieldSourcePanel.setProjectModel(
                projectModel);

        samplePanel.setClassSampleSupplier(this::classSampleQueryForSelected);
        samplePanel.setClassSampleUnavailableReason(this::classSampleUnavailableReason);
        samplePanel.onClassSample(onClassSample);
        samplePanel.setFieldSampleContextsSupplier(
                this::fieldSampleContextsForSelected);

        // Success stays out of the reader's way; a failure does not, or the message
        // naming the unsampleable field lands on a tab nobody is looking at.
        samplePanel.onSampleFailed(this::showSample);
        fieldSourcePanel.afterApplyField(
                field -> {
                    selected = field;
                    fieldSourcePanel.edit(field);
                    afterApplyField.accept(field);
                    if (configurationAccess != ConfigurationAccess.UNIFIED_WORKBENCH) {
                        afterChange.accept(null);
                    }
                });

        discoveryPanel.setNodeSupplier(
                this::temporaryRuleNodeForSelected);
        discoveryPanel.setNodeTitleSupplier(
                this::selectedNodeTitle);
        discoveryPanel.setApplyEdits(
                this::applyEdits);
        discoveryPanel.relationRouteTarget(
                this::relationRouteTargetName,
                this::relationRouteUnavailableReason,
                this::addRelationRoute);

        discoveryPanel.addFieldUnavailableReason(() ->
                selected instanceof GeneratedClassModel clazz
                        && clazz.classKind() == domain.config.ClassKind.AGGREGATE
                        ? "An aggregate's fields come from the class it groups, and "
                                + "nothing is fetched for it — a discovered property "
                                + "cannot fill one."
                        : "");

        discoveryPanel.onAddField(
                property -> {
                    RuleDirection direction =
                            "incoming".equalsIgnoreCase(
                                    property.direction())
                                    ? RuleDirection.ITEM_TO_ROOT
                                    : RuleDirection.ROOT_TO_ITEM;

                    useProperty(
                            property.pid(),
                            property.label(),
                            direction,
                            false);
                    afterChange.accept(null);
                });

        discoveryPanel.onAddAllowedQid(
                qid -> {
                    if (selected
                            instanceof GeneratedFieldModel field) {
                        field.mapping()
                             .allowedQids()
                             .add(qid);
                        fieldSourcePanel.edit(field);
                        afterChange.accept(null);
                    }
                });

        discoveryPanel.onAddExcludedQid(
                qid -> {
                    if (selected
                            instanceof GeneratedFieldModel field) {
                        field.mapping()
                             .excludedQids()
                             .add(qid);
                        fieldSourcePanel.edit(field);
                        afterChange.accept(null);
                    }
                });

        wikidataTools.addTab(
                "Entity",
                explorePanel);
        wikidataTools.addTab(
                "Discover",
                discoveryPanel);
        wikidataTools.addTab(
                "Membership",
                subclassDiscoveryPanel);
        wikidataTools.addTab("Type search", classSourcePanel.membershipSearch());
        wikidataTools.addTab(
                "Graph patterns",
                graphPatternPanel);
        wikidataTools.addTab(
                "Properties",
                propertyPanel);
        wikidataTools.addTab(
                "Entity relations",
                entityRelationPanel);

        wikipediaTools.addTab(
                "Categories",
                categoryPanel);
        wikipediaTools.addTab(
                "WikiProjects",
                wikiProjectPanel);

        helperTabs.addTab("Wikidata", wikidataTools);
        helperTabs.addTab("Wikipedia", wikipediaTools);

        JPanel config = new JPanel(new BorderLayout());
        JPanel configHeader = new JPanel();
        configHeader.setLayout(new BoxLayout(configHeader, BoxLayout.Y_AXIS));
        importedNotice.setVisible(false);
        importedNotice.setForeground(new java.awt.Color(120, 85, 20));
        importedNotice.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        configHeader.add(importedNotice);
        configHeader.add(kindHeader);
        reusableSelectionsPanel.add(new SelectionsButton(selections).useProperties(
                "Use selected property",
                SelectionsButton.Cardinality.SINGLE,
                values -> useSelectedProperty(values.getFirst())));
        configHeader.add(reusableSelectionsPanel);
        config.add(configHeader, BorderLayout.NORTH);
        config.add(
                cardPanel,
                BorderLayout.CENTER);

        var footer = new JPanel(new BorderLayout());
        footer.add(graphConfigurationDiagram, BorderLayout.CENTER);
        footer.add(classDraftActions, BorderLayout.SOUTH);
        config.add(footer, BorderLayout.SOUTH);

        editorTabs.addTab("Configuration", config);
        editorTabs.addTab("Explanation", explanationSlot);
        // Sampling asks what the SELECTED CLASS produces: it compiles the effective
        // class and runs its own production route. Explorer tools explore Wikidata and
        // know nothing about this model, which is the opposite question — so the sample
        // belongs beside the class's editor and its explanation.
        editorTabs.addTab("Sample", samplePanel);
        add(configurationDock, BorderLayout.CENTER);
    }

    private work.Query<ClassSampleResult> classSampleQueryForSelected() {
        GeneratedClassModel requested = selected instanceof GeneratedClassModel clazz
                ? clazz : selected instanceof GeneratedFieldModel field
                ? projectModel.declaringClass(field) : null;
        GeneratedClassModel sampled = samplingClass();
        if (requested == null || sampled == null) return null;
        MembershipPattern pattern = MembershipPattern.of(requested, projectModel);
        // Each production route has its own adapter; returning null is an explicit
        // unsupported state rather than quietly sampling a class's source and
        // presenting those entities as produced records.
        if (pattern == MembershipPattern.REIFIED) {
            return new SampleStatementClassQuery(projectModel, requested.className(),
                    MembershipPattern.describe(requested, projectModel),
                    NodeSamplePanel.SAMPLE_LIMIT);
        }
        // Owned and aggregated are one route: a class with no population of its own,
        // sampled by following its production chain to the class that has one. The
        // chain is also what refuses, since only it can see a cycle or an ambiguity.
        if (pattern == MembershipPattern.AGGREGATED
                || pattern == MembershipPattern.OWNED_COMPONENT) {
            return ProductionChain.of(requested, projectModel).resolved()
                    ? new SampleDerivedClassQuery(projectModel, requested.className(),
                            MembershipPattern.describe(requested, projectModel),
                            NodeSamplePanel.SAMPLE_LIMIT)
                    : null;
        }
        RuleNode preview = temporaryRuleNodeForSelected();
        if (preview == null || preview.sourceQid().isBlank()
                && preview.additionalSourceQids().isEmpty()
                && preview.includedQids().isEmpty()
                && !preview.hasQualifiedMembership()) return null;
        return new SampleEffectiveClassQuery(projectModel, requested.className(),
                sampled.className(), MembershipPattern.describe(requested, projectModel),
                NodeSamplePanel.SAMPLE_LIMIT);
    }

    private String classSampleUnavailableReason() {
        GeneratedClassModel requested = selected instanceof GeneratedClassModel clazz
                ? clazz : selected instanceof GeneratedFieldModel field
                ? projectModel.declaringClass(field) : null;
        if (requested == null) return "Select a class to sample instances.";
        return switch (MembershipPattern.of(requested, projectModel)) {
            case REIFIED -> "This statement class has no executable reification recipe.";
            case AGGREGATED, OWNED_COMPONENT ->
                    ProductionChain.of(requested, projectModel).refusal();
            default -> "This class has no population or classification evidence to sample.";
        };
    }

    private boolean canUseSelectedProperty() {
        if (!editingEnabled) return false;
        if (selected instanceof GeneratedFieldModel field) {
            GeneratedClassModel owner = owningClassOf(field);
            return owner == null || !owner.isImported();
        }
        return selected instanceof GeneratedClassModel clazz
                && clazz.classKind() == domain.config.ClassKind.SOURCE
                && !clazz.isImported() && !clazz.materializedByTransformation();
    }

    private void useSelectedProperty(WorkbenchSelections.Property property) {
        if (property == null || !canUseSelectedProperty()) return;
        if (selected instanceof GeneratedFieldModel) {
            fieldSourcePanel.useProperty(property.pid(), property.label());
        } else if (selected instanceof GeneratedClassModel clazz
                && !clazz.reifiesStatements() && !clazz.ownedClass()) {
            classSourcePanel.usePopulationProperty(property.pid(), property.label());
        }
    }

    private void switchClassKind() {
        if (updatingKind
                || !(selected
                instanceof GeneratedClassModel clazz)) {
            return;
        }

        // The widget IS the input here — the reader has just chosen — so it is read.
        // What it must not be read for is what the class already IS; that is stored.
        domain.config.ClassKind kind =
                (domain.config.ClassKind) kindBox.getSelectedItem();
        if (kind == null || kind == clazz.classKind()) return;
        boolean unified = configurationAccess == ConfigurationAccess.UNIFIED_WORKBENCH;
        if (unified) {
            restoreKindChoice(clazz);
            if (!canEditSelectedConstruct() || !beforeKindChange.getAsBoolean()) return;
        } else {
            flushEditor(clazz);
        }
        var previousGraph = clazz.graphSource();
        boolean toStatement = kind == domain.config.ClassKind.STATEMENT;
        reusableSelectionsPanel.setVisible(
                kind != domain.config.ClassKind.AGGREGATE);

        if (kind == domain.config.ClassKind.GRAPH) {
            // Becoming a graph class costs the class its own population: classKind
            // clears the statement source, the query and the seeds, because a graph
            // class is populated by its traversal. That is exactly what Owned asks
            // before doing, and this did it on the gesture — so choosing Graph on
            // Position to see what it was made Position a graph class with no way
            // back, the combo showing Graph over a class whose seeds had gone.
            if (clazz.classKind() != domain.config.ClassKind.GRAPH
                    && !confirmBecomingAGraphClass(clazz)) {
                restoreKindChoice(clazz);
                return;
            }
            // Kind is a declaration in its own right. The graph source remains absent
            // until Apply records a start node; an incomplete default must not invent
            // whichever class happens to be first in the chooser.
            clazz.classKind(domain.config.ClassKind.GRAPH);
            kindChanged(clazz, previousGraph);
            return;
        }

        if (kind == domain.config.ClassKind.AGGREGATE) {
            clazz.statementSource(null);
            clazz.classKind(domain.config.ClassKind.AGGREGATE);
            if (clazz.aggregateSource() == null) {
                clazz.aggregateSource(new domain.config.AggregateClassSource());
            }
            kindChanged(clazz, previousGraph);
            return;
        }

        if (kind == domain.config.ClassKind.OWNED) {
            if (!clazz.ownedClass()) {
                int answer = JOptionPane.showConfirmDialog(this,
                        "Make " + clazz.className() + " an Owned class?\n\n"
                                + "It will no longer have an independent Wikidata source. "
                                + "Its instances will be created by ENTITY fields that "
                                + "target it.",
                        "Owned class", JOptionPane.OK_CANCEL_OPTION,
                        JOptionPane.QUESTION_MESSAGE);
                if (answer != JOptionPane.OK_OPTION) {
                    restoreKindChoice(clazz);
                    return;
                }
                if (clazz.classKind() == domain.config.ClassKind.AGGREGATE) {
                    clazz.aggregateSource(null);
                }
                clazz.ownedClass(true);
            }
            kindChanged(clazz, previousGraph);
            return;
        }

        if (toStatement) {
            if (clazz.classKind() == domain.config.ClassKind.AGGREGATE) {
                clazz.aggregateSource(null);
                clazz.classKind(domain.config.ClassKind.SOURCE);
            }
            if (clazz.ownedClass()) {
                clazz.ownedClass(false);
            }
            if (!clazz.reifiesStatements()) {

                // Nothing is invented here. This used to take findFirst() over the
                // project's classes — so switching a class to a statement class in
                // History silently declared Person its subject population, purely
                // because Person is declared first. An arbitrary pick presented as a
                // decision is exactly what directive 11 forbids: the UI is the
                // authority for authored configuration, and a blank is honest.
                String sourceClass = "";

                // Switching class kind now writes the explicit source object.
                // It no longer creates a hidden dependency between the legacy
                // statementSourceClass field and instanceMapping.propertyPid.
                //
                // The source class is OPTIONAL (subjects can be discovered from the
                // statement property alone), so a single-class model still becomes a
                // valid statement class — a blank source class yields a property-only
                // source, refined in the statement panel. Previously a blank source
                // produced a null here, so the kind couldn't switch at all.
                // Nor the property. "P1411" is the Oscars nomination property, and it
                // was being written into every new statement class in every domain.
                clazz.statementSource(
                        new StatementClassSource(sourceClass, ""));

            } else if (clazz.classKind() != domain.config.ClassKind.STATEMENT) {
                // A source it already had is kept; setting it again stores the kind, so
                // the editor shown below is chosen by the stored Statement kind.
                clazz.statementSource(clazz.statementSource());
            }

        } else {
            if (clazz.classKind() == domain.config.ClassKind.GRAPH) {
                clazz.classKind(domain.config.ClassKind.SOURCE);
            } else if (clazz.classKind() == domain.config.ClassKind.AGGREGATE) {
                clazz.aggregateSource(null);
                clazz.classKind(domain.config.ClassKind.SOURCE);
            }
            if (clazz.ownedClass()) {
                clazz.ownedClass(false);
            }
            if (clazz.reifiesStatements()) {
                clazz.statementSource(null);
                clazz.canonical(null);
            }

        }

        kindChanged(clazz, previousGraph);
    }

    private void restoreKindChoice(GeneratedClassModel clazz) {
        updatingKind = true;
        try {
            kindBox.setSelectedItem(clazz.classKind());
        } finally {
            updatingKind = false;
        }
    }

    private void kindChanged(GeneratedClassModel clazz, domain.config.GraphClassSource previousGraph) {
        if (configurationAccess == ConfigurationAccess.UNIFIED_WORKBENCH) {
            edit(clazz);
            afterApplyClass.accept(clazz, !java.util.Objects.equals(previousGraph, clazz.graphSource()));
        } else {
            showEditor(clazz);
            afterChange.accept(null);
        }
    }

    /** Releases helper tools that hold more than memory. */
    @Override public void close() {
        fieldDock.backToPanel();
        configurationDock.backToPanel();
        entityRelationPanel.close();
    }
}
