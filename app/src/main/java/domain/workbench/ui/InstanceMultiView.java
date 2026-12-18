package domain.workbench.ui;

import objectview.demo.MultiView;
import process.swing.DetachablePanel;

import javax.swing.Action;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import java.awt.Component;
import java.util.function.Consumer;

/** The shared ObjectView section layout, hosted in the workbench's movable panels. */
public final class InstanceMultiView extends MultiView {
    private final Component windowOwner;

    public InstanceMultiView() {
        this(null);
    }

    public InstanceMultiView(Component windowOwner) {
        this(windowOwner, null);
    }

    public InstanceMultiView(Component windowOwner, Action sourceFields) {
        super(sourceFields);
        this.windowOwner = windowOwner;
        context().setCardWindowOpener((owner, card, title, returned) ->
                DetachablePanel.openCard(owner, card, title, returned,
                        sourceFields == null ? null : new JCheckBox(sourceFields)));
    }

    @Override
    protected SectionHost hostSection(String title, JComponent body, JComponent dockControls,
                                      JComponent windowControls, Consumer<Boolean> moved) {
        var panel = new DetachablePanel(body, () -> title, dockControls, windowControls, moved);
        panel.windowOwner(windowOwner);
        return new SectionHost(panel, panel::revealWindow, panel::backToPanel);
    }
}
