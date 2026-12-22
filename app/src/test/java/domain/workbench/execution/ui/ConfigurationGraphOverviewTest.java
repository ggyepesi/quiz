package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.BuildSources;
import domain.build.ConfigurationPaths;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.api.BindingScope;
import graphview.GraphViewModel;
import org.junit.jupiter.api.BeforeEach;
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

class ConfigurationGraphOverviewTest {
    @TempDir Path data;
    private GeneratedProjectModel project;
    private ConfigurationPaths paths;

    @BeforeEach void loadSavedConfiguration() throws Exception {
        project = new GeneratedProjectModelStore().load(
                Path.of("../data/wikidata/egyptiangods/egyptiangods.model.json").toFile());
        paths = ConfigurationPaths.of(project, BuildSources.saved(project, DomainStorage.in(data.toFile())));
    }

    @Test void thePathsShowDeityGroupAndTableRowRulesWithoutAProjectSnapshot() throws Exception {
        var classes = paths.paths().stream().map(path -> path.destination().className()).collect(Collectors.toSet());
        assertTrue(classes.containsAll(Set.of("EgyptianDeity", "EgyptianDeityGroup")), classes.toString());
        var symbol = new ConfigurationPaths.Destination("EgyptianDeity", BindingScope.FIELD_VALUE, "symbol");
        assertEquals(List.of(new ConfigurationPaths.Destination(
                "EgyptianDeity", BindingScope.SOURCE_CORRESPONDENCE, "")), paths.path(symbol).rules().getFirst().inputs());
        var groups = new ConfigurationPaths.Destination("EgyptianDeityGroup", BindingScope.CLASS_POPULATION, "");
        assertEquals(List.of("DeityGroupDiscovery"), paths.path(groups).graphs().stream()
                .map(graph -> graph.graph().name()).toList());
        var members = new ConfigurationPaths.Destination("EgyptianDeityGroup", BindingScope.FIELD_VALUE, "members");
        var explanation = paths.report("Egyptian Gods", List.of(symbol, members), Function.identity(), Function.identity());
        assertTrue(explanation.contains("Rendered.Symbol"));
        assertTrue(explanation.contains("Row class: "), "a table-row recipe names its row class");
        assertTrue(explanation.contains("Membership policy"));
        try (var files = Files.list(data)) {
            assertEquals(0, files.count(), "inspecting configuration writes no project artifacts");
        }
    }

    @Test void theDiagramDrawsFieldsAndLinksToTheSameRulesAndMembershipPolicy() throws Exception {
        var diagram = new ConfigurationGraphOverview(project, paths, Function.identity(), Function.identity());
        var view = diagram.overview();
        var group = diagram.focus("EgyptianDeityGroup");
        var deity = diagram.focus("EgyptianDeity");
        for (var shown : List.of(view, group, deity)) {
            assertTrue(shown.model().nodes().stream().allMatch(node -> node.details().isEmpty()));
            assertTrue(shown.model().edges().stream().allMatch(edge ->
                    edge.directed() && shown.details().containsKey(edge.id())));
        }
        assertEquals("Field · symbol", deity.model().nodes().stream().filter(node -> node.id().equals("EgyptianDeity.symbol"))
                .findFirst().orElseThrow().label());
        var memberType = edge(group, "EgyptianDeityGroup.members", "DeityGroupMember");
        assertEquals("accepts", memberType.label());
        assertEquals(GraphViewModel.EdgeKind.FIELD, memberType.kind());
        var membership = edge(group, "EgyptianDeityGroup", "EgyptianDeityGroup.members");
        var policy = group.details().get(membership.id());
        assertTrue(policy.explanation().contains("How Build decides"));
        assertTrue(policy.path() instanceof ConfigurationPathsView.MembershipPolicy);
        var symbol = edge(deity, "datasource:Wikipedia", "EgyptianDeity.symbol");
        assertEquals(GraphViewModel.EdgeKind.CONTRIBUTION, symbol.kind());
        assertTrue(deity.details().get(symbol.id()).explanation().contains("Rendered.Symbol"));
        assertTrue(deity.details().get(symbol.id()).path() instanceof ConfigurationPaths.Rule);
        var inheritance = edge(view, "EgyptianDeity", "DeityGroupMember");
        assertEquals(GraphViewModel.EdgeKind.INHERITANCE, inheritance.kind());
        assertEquals("EgyptianDeity", view.details().get(inheritance.id()).path());
        assertEquals(GraphViewModel.EdgeKind.DEFAULT, edge(view, "EgyptianDeity", "DeityGroupDiscovery").kind());
        var graphOutput = edge(view, "DeityGroupDiscovery", "EgyptianDeityGroup");
        assertTrue(view.details().get(graphOutput.id()).path() instanceof ConfigurationPaths.GraphProducer);
        SwingUtilities.invokeAndWait(() -> {
            var inputs = new BuildInputsView(diagram, paths, Map.of(), Map.of());
            assertTrue(inputs.getComponent(0) instanceof ConfigurationGraphView);
            assertTrue(inputs.getComponent(0).isVisible());
        });
    }

    @Test void theOverviewFoldsEveryClassAndSummarizesItsFieldConnections() {
        var diagram = new ConfigurationGraphOverview(project, paths, Function.identity(), Function.identity());
        var folded = diagram.overview();
        assertEquals(GraphViewModel.Disclosure.COLLAPSED, disclosure(folded, "EgyptianDeityGroup"));
        assertEquals(GraphViewModel.Disclosure.COLLAPSED, disclosure(folded, "EgyptianDeity"));
        assertEquals(GraphViewModel.Disclosure.NONE, disclosure(folded, "DeityGroupMember"));
        var visible = folded.model().nodes().stream().map(GraphViewModel.Node::id).collect(Collectors.toSet());
        assertFalse(visible.contains("EgyptianDeityGroup.members"));
        assertFalse(visible.contains("EgyptianDeity.symbol"));
        assertTrue(visible.containsAll(Set.of("datasource:Wikipedia", "datasource:Wikidata", "DeityGroupMember")));
        assertTrue(folded.model().edges().stream().allMatch(edge ->
                visible.contains(edge.sourceId()) && visible.contains(edge.targetId())));
        var wikipedia = edge(folded, "datasource:Wikipedia", "EgyptianDeityGroup");
        assertEquals(GraphViewModel.EdgeKind.CONTRIBUTION, wikipedia.kind());
        var explanation = folded.details().get(wikipedia.id()).explanation();
        assertTrue(explanation.contains("Groups of Egyptian deities"), explanation);
        assertTrue(explanation.contains("Rendered.Members"), explanation);
        assertEquals(folded, diagram.overview(), "returning from a focus restores the same overview");
    }

    @Test void aFieldsViewShowsOnlyDirectConnectionsAndCanFocusAConnectedClass() {
        var diagram = new ConfigurationGraphOverview(project, paths, Function.identity(), Function.identity());
        var assessor = diagram.focus("MaatAssessorRecord");
        assertEquals(GraphViewModel.Disclosure.EXPANDED, disclosure(assessor, "MaatAssessorRecord"));
        assertEquals(GraphViewModel.Disclosure.COLLAPSED, disclosure(assessor, "EgyptianDeityGroup"));
        assertEquals(GraphViewModel.EdgeKind.FIELD, edge(assessor, "MaatAssessorRecord.groups", "EgyptianDeityGroup").kind());
        assertFalse(assessor.details().containsKey("EgyptianDeityGroup.members"));

        var group = diagram.focus("EgyptianDeityGroup");
        assertEquals(Set.of("EgyptianDeityGroup", "EgyptianDeityGroup.members", "DeityGroupMember", "MaatAssessorRecord",
                "CavernDeityEntry", "datasource:Wikidata", "datasource:Wikipedia"),
                group.model().nodes().stream().map(GraphViewModel.Node::id).collect(Collectors.toSet()));
        assertTrue(group.model().edges().stream().allMatch(edge -> edge.sourceId().equals("EgyptianDeityGroup.members")
                || edge.targetId().equals("EgyptianDeityGroup.members")));
        assertEquals(GraphViewModel.Disclosure.COLLAPSED, disclosure(group, "MaatAssessorRecord"));
        assertEquals(GraphViewModel.Disclosure.EXPANDED, disclosure(group, "EgyptianDeityGroup"));
        assertTrue(group.details().get(edge(group, "EgyptianDeityGroup", "EgyptianDeityGroup.members").id()).path()
                instanceof ConfigurationPathsView.MembershipPolicy);
        assertEquals(assessor, diagram.focus("MaatAssessorRecord"), "the previous focus can be restored exactly");
    }

    @Test void theGraphConnectsWikipediaListTemplatesToTheirMemberClass() throws Exception {
        var mythology = new GeneratedProjectModelStore().load(
                Path.of("../data/wikidata/mythology/mythology.model.json").toFile());
        var sources = BuildSources.saved(mythology, DomainStorage.in(data.toFile()));
        var paths = ConfigurationPaths.of(mythology, sources);
        var view = new ConfigurationGraphOverview(mythology, paths, Function.identity(), Function.identity()).overview();
        var groups = edge(view, "datasource:Wikipedia", "group-template:Mythological pairs");
        assertEquals("finds groups", groups.label());
        assertTrue(view.details().get(groups.id()).explanation().contains("List of mythological pairs"));
        assertEquals("links members from", edge(view, "group-template:Mythological pairs", "Character").label());
    }

    @Test void theGraphConnectsTerritoryReferencesToTheirPoliticalStatusGroup() throws Exception {
        var countries = new GeneratedProjectModelStore().load(
                Path.of("../data/wikidata/countries/countries.model.json").toFile());
        var sources = BuildSources.saved(countries, DomainStorage.in(data.toFile()));
        var paths = ConfigurationPaths.of(countries, sources);
        var template = countries.groupTemplates().stream()
                .filter(group -> group.name().equals("By political status")).findFirst().orElseThrow();
        var view = new ConfigurationGraphOverview(countries, paths, Function.identity(), Function.identity())
                .focus("Country");
        var subgroups = edge(view, "Country.territories", template.source(countries).className());
        assertEquals("supplies subgroup members", subgroups.label());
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
