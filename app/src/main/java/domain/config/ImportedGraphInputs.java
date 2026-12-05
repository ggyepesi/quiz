package domain.config;

import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration.StartNode;

/** Local inputs to an imported graph; the traversal and stopping relation stay in its model. */
public record ImportedGraphInputs(String graphId, StartNode start, String startClassId,
                                  EntityRef stopAt) {
    public ImportedGraphInputs {
        graphId = DeclarationIds.clean(graphId);
        startClassId = DeclarationIds.clean(startClassId);
    }

    StartNode resolvedStart(GeneratedProjectModel project) {
        if (start == null) return null;
        if (!start.populationSelection().isBlank()) {
            var selection = project.resolveSelection(start.populationSelectionId(), start.populationSelection());
            return selection == null ? start : start.withPopulation(selection.declarationId(), selection.name());
        }
        var source = project.resolveClass(startClassId, start.qidSourceClass());
        return source == null ? start : new StartNode(source.className(), start.use());
    }
}
