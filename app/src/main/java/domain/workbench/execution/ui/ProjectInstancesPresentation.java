package domain.workbench.execution.ui;

import domain.DomainModel;
import domain.build.GraphDiscoveryResultStore;
import domain.compile.transform.ProductCompiler;
import domain.config.ConstructInventory;
import domain.config.GeneratedProjectModel;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.ProductDomain;
import objectview.Viewable;
import wikidata.explore.query.result.ObjectQueryResult;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** The ordinary classes, configured groups and graph peers of a project's instances. */
public final class ProjectInstancesPresentation {
    private ProjectInstancesPresentation() { }

    public static void show(QueryObjectResultPanel viewer, GeneratedProjectModel model,
            ObjectQueryResult result, Collection<GraphDiscoveryResultStore.Artifact> graphs,
            Function<GraphDiscoveryResultStore.Artifact, QueryObjectResultPanel.GroupedSection> review) {
        var schemas = ProductCompiler.classSchemas(model);
        viewer.schemaDomain(new ProductDomain(schemas.withMembers(schemas.allClassNames()),
                result.objects(), Viewable.class, null));
        var visible = ConstructInventory.of(model).visibleInstances(result.objects());
        viewer.configuredGroups(ConfiguredGroups.presentationBindings(model, result.objects(), visible));
        viewer.acceptGrouped(new ObjectQueryResult(
                visible, result.primaryClass(),
                result.generatedSource(), result.typeOrder(), result.partTypes()), sections(graphs, review));
    }

    public static void showSaved(QueryObjectResultPanel viewer, GeneratedProjectModel model,
            DomainModel domain, Collection<GraphDiscoveryResultStore.Artifact> graphs) {
        showSaved(viewer, model, domain, graphs,
                graph -> GraphResultPresentation.review(graph, java.util.List.of(), null));
    }

    public static void showSaved(QueryObjectResultPanel viewer, GeneratedProjectModel model,
            DomainModel domain, Collection<GraphDiscoveryResultStore.Artifact> graphs,
            Function<GraphDiscoveryResultStore.Artifact, QueryObjectResultPanel.GroupedSection> review) {
        var visible = ConstructInventory.of(model).visibleInstances(domain.memberRoots());
        viewer.configuredGroups(ConfiguredGroups.presentationBindings(model, domain.instances(), visible));
        viewer.schemaDomain(domain);
        viewer.acceptSavedRoots(visible,
                sections(graphs, review));
    }

    private static Map<String, QueryObjectResultPanel.GroupedSection> sections(
            Collection<GraphDiscoveryResultStore.Artifact> graphs,
            Function<GraphDiscoveryResultStore.Artifact, QueryObjectResultPanel.GroupedSection> review) {
        var sections = new LinkedHashMap<String, QueryObjectResultPanel.GroupedSection>();
        graphs.forEach(graph -> sections.put(graph.type(), review.apply(graph)));
        return sections;
    }
}
