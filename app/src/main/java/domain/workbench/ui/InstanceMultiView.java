package domain.workbench.ui;

import objectview.demo.MultiView;
import process.swing.DetachablePanel;

import javax.swing.JComponent;
import java.util.function.Consumer;

/** The shared ObjectView section layout, hosted in the workbench's movable panels. */
public final class InstanceMultiView extends MultiView {
    @Override
    protected SectionHost hostSection(String title, JComponent body, JComponent dockControls,
                                      JComponent windowControls, Consumer<Boolean> moved) {
        var panel = new DetachablePanel(body, () -> title, dockControls, windowControls, moved);
        return new SectionHost(panel, panel::revealWindow, panel::backToPanel);
    }
}
