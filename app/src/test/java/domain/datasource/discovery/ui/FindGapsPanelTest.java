package domain.datasource.discovery.ui;

import domain.runtime.SnapshotDomain;
import domain.transform.ui.BoundedInstanceSelection;
import domain.transform.ui.TransformController;
import domain.workbench.execution.ui.SwingQuerySession;
import work.QueryContext;

import javax.swing.JComponent;
import java.util.List;
import java.util.function.Consumer;

public final class FindGapsPanelTest {
    public static void inspectLayout(Consumer<JComponent> inspect) {
        var domain = new SnapshotDomain(List.of());
        var controller = new TransformController(domain, null);
        var selection = new BoundedInstanceSelection(controller, new BoundedInstanceSelection.Host() {
            @Override public void selectionChanged(String reason) { }
            @Override public void updateActions() { }
        }, 50, 12, "entities", ignored -> true, "have Wikidata QIDs");
        try (var queries = new SwingQuerySession(new QueryContext());
                var panel = new FindGapsPanel(controller::domain, selection, queries)) {
            panel.offerSelection(() -> { });
            inspect.accept(panel);
        }
    }
}
