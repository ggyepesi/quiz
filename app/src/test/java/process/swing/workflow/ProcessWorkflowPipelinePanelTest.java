package process.swing.workflow;

import org.junit.jupiter.api.Test;
import process.ProcessWorkflowPipeline;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How a phase's run state READS — the panel's own concern, not the pipeline's. */
class ProcessWorkflowPipelinePanelTest {

    @Test void groupedPassesShareAProgressBlockAndKeepTheirOwnDetails() throws Exception {
        var pipeline = new ProcessWorkflowPipeline(List.of(
                new ProcessWorkflowPipeline.Phase("paths", "Run ancestor graph", "", List.of()),
                new ProcessWorkflowPipeline.Phase("load", "Generate project", "", List.of()),
                new ProcessWorkflowPipeline.Phase("filter", "Run filter graph", "", List.of()),
                new ProcessWorkflowPipeline.Phase("save", "Save project", "", List.of()),
                new ProcessWorkflowPipeline.Phase("open", "Open saved result", "", List.of())),
                phase -> !phase.id().equals("open"));
        var group = new ProcessWorkflowPipelinePanel.PhaseGroup("Apply the Trees hierarchy scope", List.of(
                new ProcessWorkflowPipelinePanel.PhaseGroup.Pass("paths", "Find parent paths"),
                new ProcessWorkflowPipelinePanel.PhaseGroup.Pass("load", "Load the selected ancestors"),
                new ProcessWorkflowPipelinePanel.PhaseGroup.Pass("filter", "Keep the Trees within scope")));
        var panel = new AtomicReference<ProcessWorkflowPipelinePanel>();
        SwingUtilities.invokeAndWait(() -> panel.set(new ProcessWorkflowPipelinePanel(pipeline, List.of(group))));

        pipeline.start("paths", "");
        pipeline.complete("paths", "199 ancestors");
        pipeline.start("load", "");
        SwingUtilities.invokeAndWait(() -> {
            var split = (JSplitPane) panel.get().getComponent(0);
            var blocks = (Container) ((JScrollPane) split.getLeftComponent()).getViewport().getView();
            assertEquals(3, Stream.of(blocks.getComponents()).filter(JButton.class::isInstance).count());
            String label = findButton(panel.get()).getText();
            assertTrue(label.contains("1 · Apply the Trees hierarchy scope"), label);
            assertTrue(((JButton) blocks.getComponent(2)).getText().contains("2 · Save project"));
            String openLabel = ((JButton) blocks.getComponent(4)).getText();
            assertTrue(openLabel.contains("Open saved result"), openLabel);
            assertFalse(openLabel.contains("3 ·"), openLabel);
            assertTrue(label.contains("RUNNING"), label);
            assertTrue(label.contains("Load the selected ancestors"), label);
            assertEquals("paths", panel.get().selectedPhaseId());
            assertEquals("1 · Apply the Trees hierarchy scope", panel.get().runningPhaseTitle());
        });

        pipeline.partial("load", "A taxon could not be read.");
        pipeline.cancel("filter", "Not reached");
        pipeline.cancel("save", "Not reached");
        SwingUtilities.invokeAndWait(() -> {
            String label = findButton(panel.get()).getText();
            assertTrue(label.contains("PARTIAL"), label);
            var split = (JSplitPane) panel.get().getComponent(0);
            var details = (Container) ((JScrollPane) split.getRightComponent()).getViewport().getView();
            List<String> boxes = Stream.of(details.getComponents()).filter(JPanel.class::isInstance)
                    .map(JPanel.class::cast).map(box -> Stream.of(box.getComponents())
                            .filter(JLabel.class::isInstance).map(JLabel.class::cast).map(JLabel::getText)
                            .collect(java.util.stream.Collectors.joining(" "))).toList();
            assertEquals(3, boxes.size());
            assertTrue(boxes.get(0).contains("Find parent paths") && boxes.get(0).contains("199 ancestors"));
            assertTrue(boxes.get(1).contains("A taxon could not be read."));
            assertTrue(boxes.get(2).contains("Keep the Trees within scope") && boxes.get(2).contains("CANCELLED"));
        });
        assertEquals(List.of("paths", "load", "filter", "save", "open"),
                pipeline.snapshot().stream().map(state -> state.phase().id()).toList());
    }

    @Test void theActiveStepShowsTheDecisionItIsWaitingForInsteadOfRunning() throws Exception {
        var pipeline = new ProcessWorkflowPipeline(List.of(
                new ProcessWorkflowPipeline.Phase("save", "Save project", "", List.of())));
        var panel = new AtomicReference<ProcessWorkflowPipelinePanel>();
        SwingUtilities.invokeAndWait(() -> panel.set(new ProcessWorkflowPipelinePanel(pipeline)));
        pipeline.start("save", "RUNNING — Save project");
        pipeline.awaitDecision("Awaiting membership decision", () -> {
            SwingUtilities.invokeAndWait(() -> {
                String label = findButton(panel.get()).getText();
                assertTrue(label.contains("Awaiting membership decision"), label);
                assertFalse(label.contains("RUNNING"), label);
            });
            return 0;
        });
        SwingUtilities.invokeAndWait(() -> assertTrue(findButton(panel.get()).getText().contains("RUNNING")));
    }

    @Test void theExplanationFollowsThePhaseThatStartsRunning() throws Exception {
        ProcessWorkflowPipeline pipeline = new ProcessWorkflowPipeline(List.of(
                new ProcessWorkflowPipeline.Phase(
                        "first", "Generate project", "", List.of()),
                new ProcessWorkflowPipeline.Phase(
                        "second", "Generate project", "", List.of())));
        AtomicReference<ProcessWorkflowPipelinePanel> shown = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> shown.set(
                new ProcessWorkflowPipelinePanel(pipeline)));

        pipeline.start("first", "running first generation");
        SwingUtilities.invokeAndWait(() -> { });
        pipeline.complete("first", "first generation complete");
        pipeline.start("second", "running second generation");
        SwingUtilities.invokeAndWait(() -> { });

        assertEquals("second", shown.get().selectedPhaseId());
    }

    @Test void formatsElapsedTimeCompactly() {
        assertEquals("<1s", ProcessWorkflowPipelinePanel.formatElapsed(999));
        assertEquals("12s", ProcessWorkflowPipelinePanel.formatElapsed(12_345));
        assertEquals("2m 05s", ProcessWorkflowPipelinePanel.formatElapsed(125_000));
        assertEquals("1h 02m 03s", ProcessWorkflowPipelinePanel.formatElapsed(3_723_000));
    }

    @Test void aNarrowViewFollowsGenerationAfterTheDependencyTurnsGreen() throws Exception {
        var pipeline = new ProcessWorkflowPipeline(List.of(
                new ProcessWorkflowPipeline.Phase("tax", "Build dependency Taxonomy", "", List.of()),
                new ProcessWorkflowPipeline.Phase("generate", "Generate project", "", List.of()),
                new ProcessWorkflowPipeline.Phase("save", "Save project", "", List.of())));
        var view = new AtomicReference<JScrollPane>();
        SwingUtilities.invokeAndWait(() -> {
            var panel = new ProcessWorkflowPipelinePanel(pipeline);
            panel.setSize(520, 360);
            panel.doLayout();
            var split = (JSplitPane) panel.getComponent(0);
            split.setDividerLocation(230);
            split.doLayout();
            var scroll = (JScrollPane) split.getLeftComponent();
            scroll.doLayout();
            var viewport = scroll.getViewport();
            viewport.doLayout();
            ((Container) viewport.getView()).doLayout();
            view.set(scroll);
        });

        pipeline.start("tax", "Building Taxonomy");
        pipeline.complete("tax", "Taxonomy saved");
        pipeline.start("generate", "Generating Mammals");

        SwingUtilities.invokeAndWait(() -> {
            var viewport = view.get().getViewport();
            var graph = (Container) viewport.getView();
            var dependency = (JButton) graph.getComponent(0);
            var generation = (JButton) graph.getComponent(2);
            assertTrue(dependency.getText().contains("COMPLETED"), dependency.getText());
            assertTrue(generation.getText().contains("RUNNING"), generation.getText());
            assertTrue(viewport.getViewRect().contains(generation.getBounds()), viewport.getViewRect().toString());
        });
    }

    @Test void phaseBlocksHaveRoomForTitleStatusAndRunSummary() throws Exception {
        ProcessWorkflowPipeline pipeline = new ProcessWorkflowPipeline(List.of(
                new ProcessWorkflowPipeline.Phase(
                        "category-members", "Discover Wikipedia category members",
                        "", List.of())));
        AtomicReference<ProcessWorkflowPipelinePanel> shown = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> shown.set(
                new ProcessWorkflowPipelinePanel(pipeline)));

        pipeline.start("category-members",
                "Reading category members and resolving their configured instances");
        SwingUtilities.invokeAndWait(() -> { });

        JButton phase = findButton(shown.get());
        assertTrue(phase.getPreferredSize().height >= 100,
                "A phase with a wrapping title and summary must not be clipped");
        assertTrue(phase.getText().contains("Reading category members"));
    }

    private static JButton findButton(Container root) {
        for (Component component : root.getComponents()) {
            if (component instanceof JButton button) return button;
            if (component instanceof Container container) {
                JButton nested = findButtonOrNull(container);
                if (nested != null) return nested;
            }
        }
        throw new AssertionError("No phase button found");
    }

    private static JButton findButtonOrNull(Container root) {
        for (Component component : root.getComponents()) {
            if (component instanceof JButton button) return button;
            if (component instanceof Container container) {
                JButton nested = findButtonOrNull(container);
                if (nested != null) return nested;
            }
        }
        return null;
    }
}
