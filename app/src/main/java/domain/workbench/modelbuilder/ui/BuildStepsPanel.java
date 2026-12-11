package domain.workbench.modelbuilder.ui;

import domain.workbench.ui.OrderedChoiceList;

import domain.build.GraphResults;
import domain.config.BuildOperation;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.PopulationSelection;
import domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation;

import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.List;

/** Edits the ordered build operations of one open project. */
public final class BuildStepsPanel extends JPanel {
    private final GeneratedProjectModel project;
    private final OrderedChoiceList<BuildOperation> steps = new OrderedChoiceList<>(true,
            BuildOperation::repeat, BuildStepsPanel::uniqueBuildChoice);
    private Runnable afterChange = () -> { };

    BuildStepsPanel(GeneratedProjectModel project) {
        super(new BorderLayout());
        this.project = project;
        setName("project.build");
        steps.title("Build");
        steps.describe(operation -> operation.describe(project));
        steps.onChange(() -> {
            project.buildOperations(steps.chosen());
            afterChange.run();
        });
        add(steps, BorderLayout.CENTER);
    }

    void afterChange(Runnable changed) {
        afterChange = changed;
    }

    public void setEditingEnabled(boolean enabled) {
        steps.setEditingEnabled(enabled);
    }

    public void refresh() {
        steps.show(project.buildOperations(), possibleSteps());
    }

    private record BuildChoice(BuildOperation.Kind kind, String target) { }

    private static BuildChoice uniqueBuildChoice(BuildOperation step) {
        return switch (step.kind()) {
            // A later Generate can acquire graph additions. Rebuilding can require applying
            // graph decisions and running a transformation again within the same build.
            case GENERATE_PROJECT, APPLY_GRAPH_DECISIONS, LOAD_GRAPH_ADDITIONS, RUN_TRANSFORMATION,
                 FILL_GENERATED_GROUPS -> null;
            case BUILD_DEPENDENCY -> new BuildChoice(step.kind(), step.targetProjectName());
            case RUN_GRAPH_CONSTRAINT, PUBLISH_POPULATION -> new BuildChoice(step.kind(), step.targetDeclarationId());
            case SAVE_PROJECT_RESULT -> new BuildChoice(step.kind(), "");
        };
    }

    /** Every step the project could take: generate, run and apply each graph, save. */
    private List<BuildOperation> possibleSteps() {
        List<BuildOperation> steps = new ArrayList<>();
        for (var imported : project.imports()) {
            if (imported != null && !imported.modelName().isBlank()) {
                steps.add(BuildOperation.dependency(imported.modelName()));
            }
        }
        steps.add(new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""));
        for (var outputClass : project.declaredClasses()) {
            if (outputClass == null || outputClass.isImported()
                    || !outputClass.materializedByTransformation()) continue;
            steps.add(new BuildOperation(BuildOperation.Kind.RUN_TRANSFORMATION,
                    outputClass.declarationId()));
        }
        for (var selection : project.selections()) {
            if (!(selection instanceof PopulationSelection population)
                    || population.isImported()) continue;
            if (!population.publishesInstances(project)) continue;
            steps.add(new BuildOperation(BuildOperation.Kind.PUBLISH_POPULATION,
                    population.declarationId()));
        }
        for (GeneratedClassModel graph : project.graphClasses()) {
            if (graph == null || (graph.isImported()
                    && project.importedGraphInputs(graph.declarationId()) == null)) continue;
            steps.add(new BuildOperation(BuildOperation.Kind.RUN_GRAPH_CONSTRAINT, graph.declarationId()));
            steps.add(new BuildOperation(BuildOperation.Kind.APPLY_GRAPH_DECISIONS, graph.declarationId()));
            if (GraphResults.populationOperation(graph.graphSource()) == PopulationOperation.ADD) {
                steps.add(new BuildOperation(BuildOperation.Kind.LOAD_GRAPH_ADDITIONS, graph.declarationId()));
            }
        }
        steps.add(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, ""));
        return steps;
    }

}
