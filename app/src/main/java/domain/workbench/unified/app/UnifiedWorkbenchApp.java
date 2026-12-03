package domain.workbench.unified.app;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.DomainNavigator;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.WikidataLabelLookup;
import domain.workbench.unified.ui.UnifiedWorkbenchPanel;

import javax.swing.JFrame;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

public final class UnifiedWorkbenchApp {
    private UnifiedWorkbenchApp() { }

    public static void main(String[] args) {
        var storage = DomainStorage.inDefaultLocation();
        DomainNavigator.showProjects(storage, () -> DomainCatalog.runBacked(storage),
                "Unified Workbench — projects", UnifiedWorkbenchApp::openFrame,
                model -> DomainCatalog.newWorkingProject(model, storage));
    }

    public static JFrame openFrame(DomainModel domain, String name) {
        var queries = SwingQuerySession.openWorkbench();
        UnifiedWorkbenchPanel panel;
        try {
            panel = new UnifiedWorkbenchPanel(domain, queries);
        } catch (RuntimeException failure) {
            queries.close();
            throw failure;
        }
        WikidataLabelLookup.install(queries.runner());
        var frame = new JFrame("Unified Workbench — " + name);
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.add(panel);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowActivated(WindowEvent event) {
                panel.refreshConfigurationActions();
            }

            @Override public void windowClosing(WindowEvent event) {
                panel.requestClose(frame::dispose);
            }

            @Override public void windowClosed(WindowEvent event) {
                panel.close();
                queries.close();
            }
        });
        frame.setSize(1260, 870);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        return frame;
    }
}
