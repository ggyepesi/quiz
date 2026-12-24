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

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** The ordinary classes, configured groups and graph peers of a project's instances. */
public final class ProjectInstancesPresentation {
    private ProjectInstancesPresentation() { }

    public static void show(QueryObjectResultPanel viewer, GeneratedProjectModel model,
            ObjectQueryResult result, Collection<GraphDiscoveryResultStore.Artifact> graphs,
            Function<GraphDiscoveryResultStore.Artifact, QueryObjectResultPanel.GroupedSection> review) {
        var schemas = ProductCompiler.classSchemas(model);
        var domain = new ProductDomain(schemas.withMembers(schemas.allClassNames()),
                result.objects(), Viewable.class, null);
        viewer.schemaDomain(domain);
        viewer.mapConfiguration(model);
        viewer.collectionCharts(model, domain);
        var standalone = Set.copyOf(domain.servedTypes());
        var visible = ConstructInventory.of(model).visibleInstances(result.objects()).stream()
                .filter(value -> standalone.contains(value.typeName())).toList();
        viewer.configuredGroups(ConfiguredGroups.presentationBindings(model, result.objects()));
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
        var inventory = ConstructInventory.of(model);
        var standalone = Set.copyOf(domain.servedTypes());
        Map<String, List<Viewable>> byClass = new LinkedHashMap<>();
        for (var instance : inventory.visibleInstances(domain.memberRoots())) {
            var classes = domain.directClasses(instance);
            var shownClasses = classes.isEmpty() ? List.of(instance.typeName()) : classes;
            // Keep the canonical instance in every section to which it was explicitly assigned.
            for (String type : shownClasses) if (standalone.contains(type)) {
                byClass.computeIfAbsent(type, ignored -> new ArrayList<>()).add(instance);
            }
        }
        viewer.configuredGroups(ConfiguredGroups.presentationBindings(domain));
        viewer.schemaDomain(domain);
        viewer.mapConfiguration(model);
        viewer.collectionCharts(model, domain);
        viewer.acceptSavedRoots(byClass, sections(graphs, review));
    }

    private static Map<String, QueryObjectResultPanel.GroupedSection> sections(
            Collection<GraphDiscoveryResultStore.Artifact> graphs,
            Function<GraphDiscoveryResultStore.Artifact, QueryObjectResultPanel.GroupedSection> review) {
        var sections = new LinkedHashMap<String, QueryObjectResultPanel.GroupedSection>();
        graphs.forEach(graph -> sections.put(graph.type(), review.apply(graph)));
        return sections;
    }
}
