package graphview;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class InteractiveGraphViewTest {
    @Test void localPageProvidesVisibleEdgesCardsLinksAndExplicitControls() {
        String page = InteractiveGraphView.page();
        assertAll(() -> assertTrue(page.contains("cytoscape({")),
                () -> assertTrue(page.contains("nodeHtmlLabel")),
                () -> assertTrue(page.contains("enablePointerEvents:true")),
                () -> assertTrue(page.contains("class=\"node-link\"")),
                () -> assertTrue(page.contains("onclick=\"selectNode(event,this.dataset.node)\"")),
                () -> assertTrue(page.contains("selectNode(event,this.dataset.node);graphBridge.open")),
                () -> assertTrue(page.contains("path2dEnabled(false)")),
                () -> assertTrue(page.contains("if(!this.__graphPathStarted)")),
                () -> assertTrue(page.contains("case'radial'")),
                () -> assertTrue(page.contains("case'concentric'")),
                () -> assertTrue(page.contains("case'cose'")),
                () -> assertTrue(page.contains("window.addEventListener('resize',resizeGraph)"),
                        "fit follows the WebView viewport resize"),
                () -> assertTrue(page.contains("window.resizeGraph=resizeGraph"),
                        "a graph loaded on a hidden tab can also resize when revealed"),
                () -> assertTrue(page.contains("function collapseSelected()")),
                () -> assertFalse(page.contains("__CYTOSCAPE__")));
    }

    @Test void diagramEdgesAndLabelsUseDirectDrawingAcrossViewportChanges() {
        String page = InteractiveGraphView.page();
        assertTrue(page.contains("renderer.drawLayeredElements=renderer.drawElements"),
                "the embedded renderer cannot rely on the cached edge layer after a resize");
        assertTrue(page.contains("renderer.drawCachedElements=renderer.drawElements"),
                "the alternate redraw path must also paint labels without cached textures");
    }

    @Test void diagramCardsKeepTheirMousePressUntilTheClick() {
        String page = InteractiveGraphView.page();
        assertTrue(page.contains("cardPress=diagram?' onmousedown=\"event.stopPropagation()\"'"),
                "the canvas must not rebuild the pointed-at diagram card between press and release");
        assertTrue(page.contains("${cardPress} onclick=\"selectNode(event,this.dataset.node)\""));
    }

    @Test void modelJsonPreservesProviderNeutralNodeAndEdgeMeaning() throws Exception {
        GraphViewModel model = new GraphViewModel(
                List.of(new GraphViewModel.Node("Q1", "One", java.net.URI.create("https://example.test/Q1"),
                                2, GraphViewModel.State.FRONTIER, Map.of("Jurisdiction", "Hungary"), new Object()),
                        new GraphViewModel.Node("Q2", "Two", null, 3, GraphViewModel.State.DEFAULT,
                                Map.of(), null, GraphViewModel.Disclosure.COLLAPSED)),
                List.of(new GraphViewModel.Edge("P39", "Q1", "Q2", "position held", true,
                        GraphViewModel.EdgeKind.FIELD)));
        JsonNode json = new ObjectMapper().readTree(InteractiveGraphView.modelJson(model));
        assertAll(() -> assertEquals("One", json.at("/nodes/0/data/label").asText()),
                () -> assertEquals("Hungary", json.at("/nodes/0/data/details/Jurisdiction").asText()),
                () -> assertEquals("none", json.at("/nodes/0/data/disclosure").asText()),
                () -> assertEquals("collapsed", json.at("/nodes/1/data/disclosure").asText()),
                () -> assertEquals("position held", json.at("/edges/0/data/label").asText()),
                () -> assertEquals("field", json.at("/edges/0/data/kind").asText()),
                () -> assertTrue(json.at("/edges/0/data/directed").asBoolean()));
    }

    // The renderer's assets are named twice: as a Maven version and as a path inside
    // the WebJar. Bumping the pom leaves the path pointing at something that is no
    // longer there, and the loader says so — but only when a reader opens the view.
    // This moves that to the build, which is where the version is changed.
    @Test void theRenderersAssetsResolveOnTheClasspath() {
        for (String resource : InteractiveGraphView.assetPaths()) {
            assertNotNull(InteractiveGraphView.class.getResourceAsStream(resource),
                    "missing WebJar asset — has the version in pom.xml moved? " + resource);
        }
    }

    @Test void aClosedGraphIgnoresLaterModelAndRefreshRequests() {
        InteractiveGraphView graph = new InteractiveGraphView();
        graph.close();

        assertDoesNotThrow(() -> {
            graph.model(new GraphViewModel(List.of(), List.of()));
            graph.refresh();
            graph.close();
        });
    }
}
