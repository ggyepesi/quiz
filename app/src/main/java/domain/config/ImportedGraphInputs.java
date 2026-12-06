package domain.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration.MatchExpansion;
import domain.datasource.graph.GraphDiscoveryConfiguration.StartNode;

/** Local inputs to an imported graph; the traversal and stopping relation stay in its model. */
public record ImportedGraphInputs(String graphId, StartNode start, String startClassId, EntityRef stopAt,
                                  @JsonInclude(JsonInclude.Include.NON_EMPTY) String outputClassId,
                                  @JsonInclude(JsonInclude.Include.NON_NULL) MatchExpansion matchExpansion) {
    public ImportedGraphInputs(String graphId, StartNode start, String startClassId, EntityRef stopAt) {
        this(graphId, start, startClassId, stopAt, "", null);
    }

    public ImportedGraphInputs(String graphId, StartNode start, String startClassId, EntityRef stopAt,
            String outputClassId) {
        this(graphId, start, startClassId, stopAt, outputClassId, null);
    }

    public ImportedGraphInputs {
        graphId = DeclarationIds.clean(graphId);
        startClassId = DeclarationIds.clean(startClassId);
        outputClassId = DeclarationIds.clean(outputClassId);
    }

    GeneratedClassModel resolvedOutput(GeneratedProjectModel project) {
        return outputClassId.isEmpty() ? null : project.findClassById(outputClassId);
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
