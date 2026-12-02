package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.ConfigurationPaths;
import domain.datasource.api.BindingScope;
import graphview.GraphViewModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigurationGraphPreviewAppTest {
    @Test void thePreviewKeepsTheRealDeityGroupAndTableRowRulesWithoutLoadingAProjectSnapshot(@TempDir Path data)
            throws Exception {
        var paths = ConfigurationGraphPreviewApp.loadSample(Path.of(".."), DomainStorage.in(data.toFile())).paths();
        var classes = paths.paths().stream().map(path -> path.destination().className()).collect(Collectors.toSet());
        assertTrue(classes.containsAll(Set.of("EgyptianDeity", "DeityGroup")), classes.toString());
        var symbol = new ConfigurationPaths.Destination("EgyptianDeity", BindingScope.FIELD_VALUE, "symbol");
        assertEquals(List.of(new ConfigurationPaths.Destination(
                "EgyptianDeity", BindingScope.SOURCE_CORRESPONDENCE, "")), paths.path(symbol).rules().getFirst().inputs());
        var groups = new ConfigurationPaths.Destination("DeityGroup", BindingScope.CLASS_POPULATION, "");
        assertEquals(List.of("DeityGroupDiscovery"), paths.path(groups).graphs().stream()
                .map(graph -> graph.graph().name()).toList());
        var members = new ConfigurationPaths.Destination("DeityGroup", BindingScope.FIELD_VALUE, "members");
        var explanation = paths.report("Preview", List.of(symbol, members), Function.identity(), Function.identity());
        assertTrue(explanation.contains("Rendered.Symbol"));
        assertTrue(explanation.contains("Row class: "), "a table-row recipe names its row class");
        assertTrue(explanation.contains("Membership policy"));
        try (var files = Files.list(data)) {
            assertEquals(0, files.count(), "the preview writes no project artifacts");
        }
    }

    @Test void theDiagramDrawsFieldsAndLinksToTheSameRulesAndMembershipPolicy(@TempDir Path data)
            throws Exception {
        var sample = ConfigurationGraphPreviewApp.loadSample(Path.of(".."), DomainStorage.in(data.toFile()));
        var diagram = new ConfigurationGraphOverview(sample.project(), sample.paths(), id -> id, id -> id);
        var view = diagram.view(Set.of());
        var graph = view.model();
        assertTrue(graph.nodes().stream().allMatch(node -> node.details().isEmpty()));
        assertEquals("Field · Symbol", graph.nodes().stream().filter(node -> node.id().equals("EgyptianDeity.symbol"))
                .findFirst().orElseThrow().label());
        assertTrue(graph.edges().stream().allMatch(edge -> edge.directed() && view.details().containsKey(edge.id())));
        var memberType = edge(view, "DeityGroup.members", "DeityGroupMember");
        assertEquals("accepts", memberType.label());
        assertEquals(GraphViewModel.EdgeKind.FIELD, memberType.kind());
        var membership = edge(view, "DeityGroup", "DeityGroup.members");
        var policy = view.details().get(membership.id());
        assertTrue(policy.explanation().contains("How Build decides"));
        assertTrue(policy.path() instanceof ConfigurationPathsView.MembershipPolicy);
        var symbol = edge(view, "datasource:Wikipedia", "EgyptianDeity.symbol");
        assertEquals(GraphViewModel.EdgeKind.CONTRIBUTION, symbol.kind());
        assertTrue(view.details().get(symbol.id()).explanation().contains("Rendered.Symbol"));
        assertTrue(view.details().get(symbol.id()).path() instanceof ConfigurationPaths.Rule);
        assertEquals(GraphViewModel.EdgeKind.INHERITANCE, edge(view, "EgyptianDeity", "DeityGroupMember").kind());
        assertEquals(GraphViewModel.EdgeKind.DEFAULT, edge(view, "EgyptianDeity", "DeityGroupDiscovery").kind());
        var graphOutput = edge(view, "DeityGroupDiscovery", "DeityGroup");
        assertTrue(view.details().get(graphOutput.id()).path() instanceof ConfigurationPaths.GraphProducer);
        SwingUtilities.invokeAndWait(() -> {
            var preview = ConfigurationGraphPreviewApp.preview(sample, Map.of());
            assertTrue(preview.getComponent(0) instanceof ConfigurationGraphView);
            assertTrue(preview.getComponent(0).isVisible());
        });
    }

    @Test void foldingOneClassKeepsSharedInputsAndSummarizesItsExternalFieldConnections(@TempDir Path data)
            throws Exception {
        var sample = ConfigurationGraphPreviewApp.loadSample(Path.of(".."), DomainStorage.in(data.toFile()));
        var diagram = new ConfigurationGraphOverview(sample.project(), sample.paths(), id -> id, id -> id);
        var initial = diagram.view(Set.of());
        var folded = diagram.view(Set.of("DeityGroup"));
        assertEquals(GraphViewModel.Disclosure.EXPANDED, disclosure(initial, "DeityGroup"));
        assertEquals(GraphViewModel.Disclosure.NONE, disclosure(initial, "DeityGroupMember"));
        assertEquals(GraphViewModel.Disclosure.COLLAPSED, disclosure(folded, "DeityGroup"));
        assertEquals(GraphViewModel.Disclosure.EXPANDED, disclosure(folded, "EgyptianDeity"));
        var visible = folded.model().nodes().stream().map(GraphViewModel.Node::id).collect(Collectors.toSet());
        assertFalse(visible.contains("DeityGroup.members"));
        assertTrue(visible.containsAll(Set.of("datasource:Wikipedia", "datasource:Wikidata", "DeityGroupMember",
                "EgyptianDeity.symbol")));
        assertTrue(folded.model().edges().stream().allMatch(edge ->
                visible.contains(edge.sourceId()) && visible.contains(edge.targetId())));
        var wikipedia = edge(folded, "datasource:Wikipedia", "DeityGroup");
        assertEquals(GraphViewModel.EdgeKind.CONTRIBUTION, wikipedia.kind());
        var explanation = folded.details().get(wikipedia.id()).explanation();
        assertTrue(explanation.contains("Groups of Egyptian deities"), explanation);
        assertTrue(explanation.contains("Rendered.Members"), explanation);
        assertEquals(initial, diagram.view(Set.of()), "expanding restores the original arrows and details");
    }

    private static GraphViewModel.Edge edge(ConfigurationGraphOverview.View view, String from, String to) {
        return view.model().edges().stream().filter(edge -> edge.sourceId().equals(from) && edge.targetId().equals(to))
                .findFirst().orElseThrow();
    }

    private static GraphViewModel.Disclosure disclosure(ConfigurationGraphOverview.View view, String id) {
        return view.model().nodes().stream().filter(node -> node.id().equals(id))
                .findFirst().orElseThrow().disclosure();
    }
}
