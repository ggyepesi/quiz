package domain.datasource.graphhistory;

import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.PopulationSelection;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.QualifiedClosureScope;
import domain.datasource.graph.execution.QualifiedGraphClosure;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Resolves the saved graph declaration and its normal model population selection. */
public record HistoryClosureProject(Path modelFile, Path evidenceFile, String projectName,
        GraphDiscoveryConfiguration graph, List<EntityRef> seedOffices, SavedHistoryEvidence evidence) {

    public static HistoryClosureProject load(Path modelFile, Path evidenceFile) throws IOException {
        var model = new GeneratedProjectModelStore().load(modelFile.toFile());
        List<GeneratedClassModel> graphs = model.classes().stream()
                .filter(type -> type.graphSource() != null && type.graphSource().qualifiedClosure() != null)
                .toList();
        if (graphs.size() != 1) throw new IOException("Choose a model with one qualified closure graph.");
        var type = graphs.getFirst();
        var graph = type.graphSource().configurationFor(model, type.className());
        var input = graph.startNode();
        var selection = input.populationSelectionId().isBlank() ? model.findSelection(input.populationSelection())
                : model.findSelectionById(input.populationSelectionId());
        if (!(selection instanceof PopulationSelection population) || population.instanceQids().isEmpty()) {
            throw new IOException("The graph needs a saved starting office population.");
        }
        var starts = population.instanceQids().stream().map(EntityRef::wikidata).toList();
        return new HistoryClosureProject(modelFile, evidenceFile, model.name(), graph, starts,
                SavedHistoryEvidence.load(evidenceFile));
    }

    public QualifiedGraphClosure.Result run(List<EntityRef> excludedHeadTypes) {
        var current = graph.qualifiedClosure();
        var types = current.types();
        var selected = new QualifiedClosureScope.Types(types.sovereign(), types.municipalRealms(),
                types.municipalOffices(), types.heirs(), types.dynasties(), types.governingBodies(),
                excludedHeadTypes, types.superclassDepth(), types.deferUnidentifiedPairs());
        var configuration = new GraphDiscoveryConfiguration(graph.name(), graph.startNode(),
                graph.nextNodes(), graph.hierarchyScope(),
                new QualifiedClosureScope(current.startRealm(), current.relations(), selected));
        return new QualifiedGraphClosure(configuration, evidence).run(seedOffices);
    }

    public QualifiedGraphClosure.Result run() { return run(graph.qualifiedClosure().types().excludedHeadTypes()); }
}
