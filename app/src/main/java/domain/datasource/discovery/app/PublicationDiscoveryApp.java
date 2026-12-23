package domain.datasource.discovery.app;

import domain.DomainModel;
import domain.datasource.discovery.ui.DiscoveryResultListener;
import domain.datasource.discovery.ui.PublicationDiscoveryPanel;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.DomainNavigator;
import domain.workbench.ui.WorkbenchActionResultNavigator;

import javax.swing.JFrame;
import javax.swing.JTabbedPane;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

/** Standalone demonstration of the same publication discovery action used in Unified Workbench. */
public final class PublicationDiscoveryApp {
    private PublicationDiscoveryApp() { }

    public static void main(String[] args) {
        DomainNavigator.show(DomainCatalog::all, "Publication Discovery — saved projects",
                "Open in Publication Discovery", PublicationDiscoveryApp::open);
    }

    private static JFrame open(DomainModel domain, String name) {
        var window = new JFrame("Publication Discovery — " + name);
        var navigator = new WorkbenchActionResultNavigator();
        var panel = new PublicationDiscoveryPanel(() -> domain, null);
        var source = navigator.addSource("publications", "Publications", null);
        var action = navigator.addAction(source, PublicationDiscoveryPanel.ACTION,
                PublicationDiscoveryPanel.TITLE, panel, null);
        panel.setResultListener(new DiscoveryResultListener() {
            @Override public void published(String id, JTabbedPane tabs, int primaryTab) {
                navigator.publishResults(action, tabs, primaryTab);
            }
            @Override public void invalidated(String... actionIds) {
                navigator.clearResults(action);
            }
        });
        navigator.expandSources();
        navigator.selectAction(action);
        window.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        window.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                if (panel.requestStopRun(window)) window.dispose();
            }
            @Override public void windowClosed(WindowEvent event) { panel.close(); }
        });
        window.add(navigator);
        window.setSize(1280, 850);
        window.setLocationByPlatform(true);
        window.setVisible(true);
        return window;
    }
}
