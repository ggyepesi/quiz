package process.swing.workflow;

import org.junit.jupiter.api.Test;
import process.Process;
import process.ProcessOutcome;
import process.ProcessStatus;

import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Incomplete runs explain why Apply is disabled in text the reader can copy. */
class ProcessWorkflowResultsTextTest {
    @Test void thePartialResultSummaryCanBeSelectedAndCopied() throws Exception {
        String message = "Could not finish reading image statements for Flag of Vanuatu.svg.\n"
                + "Previous values were kept.";
        String summary = message + " (partial result — applying is disabled by execution settings)";
        SwingUtilities.invokeAndWait(() -> {
            var host = new JPanel(new BorderLayout());
            var action = new ProcessWorkflowAction<String, String>() {
                @Override public String id() { return "enrich"; }
                @Override public ProcessWorkflowPlan plan() {
                    return new ProcessWorkflowPlan("Enrich", "", List.of());
                }
                @Override public Process<String> process() {
                    throw new AssertionError("This test only displays a prepared result");
                }
                @Override public ProcessOutcome<String> preparedOutcome() {
                    return ProcessOutcome.partial("result", null, message);
                }
                @Override public boolean applyAllowed(ProcessStatus status) { return false; }
                @Override public ProcessWorkflowResults<String> results(ProcessOutcome<String> outcome) {
                    return new ProcessWorkflowResults<>("Enrich", outcome.summary(), "Apply", List.of(),
                            outcome::result, "Close without applying");
                }
                @Override public void apply(List<String> decisions) {
                    throw new AssertionError("The partial result cannot be applied");
                }
            };
            SwingProcessWorkflow.embed(null, action, new SwingProcessWorkflow.Embedded(
                    host, () -> true, () -> { }, JTabbedPane::new, tabs -> { }));

            var resultPage = (JPanel) host.getComponent(0);
            var heading = (JPanel) ((BorderLayout) resultPage.getLayout()).getLayoutComponent(BorderLayout.NORTH);
            var messageScroll = (javax.swing.JScrollPane) ((BorderLayout) heading.getLayout())
                    .getLayoutComponent(BorderLayout.CENTER);
            var text = (JTextArea) messageScroll.getViewport().getView();
            assertTrue(text.isFocusable());
            assertFalse(text.isEditable());
            text.selectAll();
            assertEquals(summary, text.getSelectedText());
        });
    }
}
