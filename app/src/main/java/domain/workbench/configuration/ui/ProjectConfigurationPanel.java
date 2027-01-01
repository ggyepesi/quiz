package domain.workbench.configuration.ui;

import aux.SplitPaneUtils;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.PopulationSelection;
import domain.provenance.SourceIdentities;
import domain.transform.ui.ProjectBacking;
import domain.transform.ui.TransformController;
import domain.transform.ui.TransformWorkbenchPanel;
import domain.transform.ui.WorkbenchPurpose;
import domain.transform.pipeline.ui.TransformationConfigurationEditor;
import domain.workbench.modelbuilder.ui.BuildStepsPanel;
import domain.workbench.modelbuilder.ui.ClassTransferActions;
import domain.workbench.modelbuilder.ui.ModelSourceWorkbenchPanel;
import domain.workbench.modelbuilder.ui.SelectionViewerPanel;
import domain.workbench.modelbuilder.ui.SingleRootClassModelPanel;
import objectview.Viewable;
import process.swing.Dialogs;

import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** The ModelBuilder configuration navigator and detail editors over an open project. */
public final class ProjectConfigurationPanel extends JPanel implements AutoCloseable {
    private final ModelSourceWorkbenchPanel details;
    private final SingleRootClassModelPanel constructs;
    private final SelectionViewerPanel selections;
    private BuildStepsPanel buildEditor;

    public ProjectConfigurationPanel(ProjectBacking project, TransformController controller,
            WorkbenchPurpose purpose, List<? extends Viewable> selectedInstances, Object initialConstruct,
            Runnable populationChanged) {
        this(project, controller.domain().instances().size(), initialConstruct, false, (details, selections) -> {
            GeneratedProjectModel model = project.projectModel();
            selections.inspect(selection -> purpose.showsTransformActions() && !selection.isImported()
                            && selection instanceof PopulationSelection population
                            && !isTransformationOutput(model, population),
                    population -> selectedInstances.stream()
                            .filter(value -> controller.domain().isInstanceOf(value, population.className()))
                            .map(SourceIdentities::wikidataQid)
                            .filter(wikidata.WikidataIds::isQid).distinct().toList());
            selections.afterChange(selection -> {
                if (selection instanceof PopulationSelection population) project.populationChanged(population);
                populationChanged.run();
            });
            var fields = purpose.showsTransformActions() ? transformationFields(controller) : null;
            details.inspectConfiguration(fields, clazz -> transformationApplied(project, clazz));
        }, ignored -> { });
    }

    /** Mounts the shared editors over the unified workbench's open project. */
    public static ProjectConfigurationPanel editWorkingConfiguration(ProjectBacking project,
            TransformController controller, Consumer<Object> selected,
            Consumer<GeneratedFieldModel> fieldApplied,
            BiConsumer<GeneratedClassModel, Boolean> classApplied,
            Runnable recipeApplied, Runnable buildChanged,
            Runnable configurationChanged) {
        var panel = new ProjectConfigurationPanel(project, controller.domain().instances().size(),
                project.projectModel().rootClass(), true,
                (details, selections) -> {
            selections.inspect(selection -> !selection.isImported()
                    && (selection instanceof domain.config.VocabularySelection
                        || selection instanceof PopulationSelection population
                            && !isTransformationOutput(project.projectModel(), population)),
                    ignored -> List.of());
            selections.editExplicitQids();
            selections.afterChange(selection -> {
                if (selection instanceof PopulationSelection population) project.populationChanged(population);
                else project.recordModelChange("Vocabulary " + selection.name());
                configurationChanged.run();
            });
            details.sourceInstances(() -> controller.domain().instances());
            details.editWorkingConfiguration(transformationFields(controller), clazz -> {
                transformationApplied(project, clazz);
                recipeApplied.run();
            });
            details.afterChange(ignored -> {
                if (details.selected() instanceof GeneratedFieldModel field) {
                    fieldApplied.accept(field);
                } else if (details.selected() instanceof GeneratedClassModel graph
                        && graph.isImported() && graph.graphSource() != null) {
                    project.recordModelChange("Local graph inputs for " + graph.className());
                    classApplied.accept(graph, true);
                } else if (details.selected() instanceof domain.config.TextSource text) {
                    project.recordModelChange("Text source " + text.name());
                    configurationChanged.run();
                }
            });
        }, selected);
        panel.constructs.sourceInstances(() -> controller.domain().instances());
        panel.buildEditor = panel.details.takeBuildEditor(() -> {
            project.recordModelChange("Build steps");
            buildChanged.run();
        });
        panel.constructs.onCommand((label, action) -> {
            if (!panel.editingAllowed || !panel.resolveUnappliedEdits(label)) return;
            panel.restoringSelection = true;
            try {
                action.run();
            } finally {
                panel.restoringSelection = false;
            }
        });
        if (project.saveGuard() != null) {
            new ClassTransferActions(panel.constructs, project.saveGuard().storage(), () -> { });
        }
        panel.constructs.curatedEntries((types, field) -> {
            var curatable = controller.domain().capability(domain.curation.Curatable.class);
            return curatable == null || curatable.curation() == null ? 0
                    : curatable.curation().entriesForField(types, field);
        });
        panel.constructs.onModelChanged(() -> {
            project.recordModelChange("Project declarations");
            Object target = panel.constructs.selectedUserObject();
            panel.details.edit(target);
            if (target instanceof PopulationSelection population) project.populationChanged(population);
            selected.accept(target);
            configurationChanged.run();
        });
        panel.details.beforeKindChange(() -> panel.resolveUnappliedEdits("changing the class kind"));
        panel.details.afterApplyClass((clazz, graphChanged) -> {
            project.recordModelChange("Class configuration for " + clazz.className());
            panel.restoringSelection = true;
            try {
                panel.constructs.refresh();
            } finally {
                panel.restoringSelection = false;
            }
            classApplied.accept(clazz, graphChanged);
        });
        return panel;
    }

    private static TransformationConfigurationEditor.Fields transformationFields(TransformController controller) {
        return new TransformationConfigurationEditor.Fields(controller.domain(),
                controller::candidateValueSelection, controller::sampleFieldValue);
    }

    private static void transformationApplied(ProjectBacking project, GeneratedClassModel clazz) {
        project.recordModelChange("Population transformation for " + clazz.className());
    }

    private boolean restoringSelection;
    private boolean editingAllowed = true;
    private java.util.function.BiFunction<String, String, process.swing.Dialogs.UnappliedEdits>
            unappliedDecision = (construct, action) ->
                    process.swing.Dialogs.unappliedEdits(this, construct, action);

    private ProjectConfigurationPanel(ProjectBacking project, int loadedObjects, Object initialConstruct,
            boolean structuralEdits, BiConsumer<ModelSourceWorkbenchPanel, SelectionViewerPanel> configure,
            Consumer<Object> selected) {
        super(new BorderLayout());
        GeneratedProjectModel model = project.projectModel();
        constructs = new SingleRootClassModelPanel(model, structuralEdits);
        details = new ModelSourceWorkbenchPanel(model);
        selections = new SelectionViewerPanel(model, null, null);
        details.selectionEditor(selections);
        configure.accept(details, selections);
        details.loadedProjectStatus(project.modelFile().isFile(), project.snapshotFile().isFile(), loadedObjects);
        details.onConfigurationNavigation(constructs::selectConstruct);
        details.onGraphSelection(constructs::selectConstruct);
        constructs.addTreeSelectionListener(event -> {
            if (restoringSelection) return;
            Object construct = constructs.selectedUserObject();
            if (SingleRootClassModelPanel.isConfigurable(construct) && construct != details.selected()) {
                // Leaving a construct with unapplied edits asks first (#535); Stay keeps
                // both the edits and the selection.
                if (!editingAllowed || !resolveUnappliedEdits("opening another construct")) {
                    restoringSelection = true;
                    try {
                        constructs.selectConstruct(details.selected());
                    } finally {
                        restoringSelection = false;
                    }
                    return;
                }
                details.edit(construct);
                selected.accept(construct);
            }
        });
        constructs.selectConstruct(initialConstruct);
        if (details.selected() == null) {
            details.edit(constructs.selectedUserObject());
            selected.accept(details.selected());
        }
        // The editors' preferred widths must not prevent the reader dragging the divider.
        constructs.setMinimumSize(new Dimension(180, 0));
        details.setMinimumSize(new Dimension(240, 0));
        var split = SplitPaneUtils.horizontal(constructs, details, 0.0);
        split.setName("project.configuration.split");
        split.setDividerLocation(340);
        add(split, BorderLayout.CENTER);
    }

    private static boolean isTransformationOutput(GeneratedProjectModel model,
            PopulationSelection population) {
        var output = model.findClass(population.className());
        return output != null && output.materializedByTransformation();
    }

    public void useQueryRunner(domain.workbench.execution.ui.SwingQueryRunner runner) {
        details.sourcePreviewQueryRunner(runner);
    }

    public void refreshAvailableCommands() { constructs.refreshAvailableCommands(); }

    public boolean hasDrafts() { return details.hasTransformationDrafts(); }

    public void selectConstruct(Object construct) { constructs.selectConstruct(construct); }

    /** Show a declaration created by another component over this same working model. */
    /** Shows declarations another work area added, keeping the open editor and its unapplied edits. */
    public void refreshOutline() {
        restoringSelection = true;
        try {
            constructs.refresh();
        } finally {
            restoringSelection = false;
        }
    }

    public void showNewConstruct(Object construct) {
        constructs.refresh();
        constructs.selectConstruct(construct);
    }

    public Object selectedConstruct() { return details.selected(); }

    public BuildStepsPanel buildEditor() { return buildEditor; }

    public Runnable openSavedFieldConfiguration(java.awt.Component review, GeneratedProjectModel saved,
            GeneratedFieldModel field, String title) {
        return details.openSavedFieldConfiguration(review, saved, field, title);
    }

    public void setEditingEnabled(boolean enabled) {
        editingAllowed = enabled;
        constructs.setEditingEnabled(enabled);
        selections.setEditingEnabled(enabled);
        details.setEditingEnabled(enabled);
    }

    /**
     * Before an action that needs the open editor's draft settled: asks Apply /
     * Discard / Stay. Returns whether the action may continue; Discard reloads the
     * editor from the model, and a refused Apply stays.
     */
    public boolean resolveUnappliedEdits(String action) {
        if (!details.hasUnappliedEdits()) return true;
        return switch (unappliedDecision.apply(details.editedConstructName(), action)) {
            case APPLY -> details.applyUnappliedEdits();
            case DISCARD -> {
                discardUnappliedEdits();
                yield true;
            }
            case STAY -> false;
        };
    }

    public boolean hasUnappliedEdits() { return details.hasUnappliedEdits(); }

    /** Applies the open editor's edits as its Apply does; false when Apply refused. */
    public boolean applyUnappliedEdits() { return details.applyUnappliedEdits(); }

    public String editedConstructName() { return details.editedConstructName(); }

    /** Reloads the open construct from the working model, dropping its draft. */
    public void discardUnappliedEdits() { details.discardUnappliedEdits(); }

    /** Lets a test or host answer the question instead of the shared dialog. */
    public void unappliedDecision(java.util.function.BiFunction<String, String,
            process.swing.Dialogs.UnappliedEdits> decision) {
        unappliedDecision = decision;
        details.unappliedDecision(decision);
    }

    /** Application composition: mount the shared model editor over this workbench's scope. */
    public static void open(TransformWorkbenchPanel.ConfigurationContext context) {
        var panel = new ProjectConfigurationPanel(context.project(), context.controller(),
                context.purpose(), context.selectedInstances(), context.selectedConstruct(),
                context.populationChanged());
        JDialog dialog = Dialogs.reviewDialog(context.owner(),
                "Configuration — " + context.project().projectName());
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        dialog.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                if (panel.hasDrafts()) {
                    Object[] options = {"Discard changes", "Keep editing"};
                    int answer = JOptionPane.showOptionDialog(dialog,
                            "Discard the unapplied transformation edits?",
                            "Unapplied transformation edits", JOptionPane.DEFAULT_OPTION,
                            JOptionPane.WARNING_MESSAGE, null, options, options[1]);
                    if (answer != 0) return;
                }
                dialog.dispose();
            }

            @Override public void windowClosed(WindowEvent event) { panel.close(); }
        });
        dialog.add(panel);
        dialog.setMinimumSize(new Dimension(780, 460));
        dialog.setSize(1120, 690);
        dialog.setLocationRelativeTo(context.owner());
        dialog.setVisible(true);
    }

    @Override public void close() { details.close(); }
}
