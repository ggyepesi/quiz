package process.swing;

import objectview.utils.swing.SwingWindowActivation;
import objectview.virtual.VirtualizedCardList;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A panel whose content can be moved to a window and back when it is too crowded where
 * it is docked.
 *
 * <p>The content is MOVED, never copied: the same component is reparented, so its
 * selection, scroll position, running work and results survive, and a result is never
 * shown in two places at once. While the content is in its window, the panel shows a
 * placeholder that can bring it back; closing the window also brings it back. The window
 * comes from {@link Dialogs#workbenchToolWindow}, so it belongs to the project window and
 * closes with it. Its size and position are remembered for this panel's lifetime only
 * (per session), never persisted.</p>
 */
public final class DetachablePanel extends JPanel {

    static final String TO_WINDOW = "To window";
    static final String BACK_TO_PANEL = "Back to panel";

    private final JComponent content;
    private final Supplier<String> title;
    private final Consumer<JDialog> opener;
    private final JComponent windowControls;
    private final Consumer<Boolean> dockingListener;
    private Component windowOwner;
    private Window observedDock;
    private final ComponentAdapter dockVisibility = new ComponentAdapter() {
        @Override public void componentHidden(ComponentEvent event) {
            if (window != null && !event.getComponent().isVisible()) window.setVisible(false);
        }

        @Override public void componentShown(ComponentEvent event) {
            if (window != null && !window.isVisible() && event.getComponent().isVisible()) {
                window.setAutoRequestFocus(false);
                window.setVisible(true);
            }
        }
    };
    private final JPanel docked = new JPanel(new BorderLayout());
    private final JPanel placeholder = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
    private final JButton toWindow = new JButton("⇱ " + TO_WINDOW);
    private JDialog window;
    private Rectangle lastBounds;
    private List<ScrollPosition> dockedScroll = List.of();
    private boolean virtualizedDock;

    public DetachablePanel(JComponent content, Supplier<String> title) {
        this(content, title, SwingWindowActivation::showAndFocus);
    }

    public DetachablePanel(JComponent content, Supplier<String> title, JComponent dockControls,
                           JComponent windowControls, Consumer<Boolean> dockingListener) {
        this(content, title, SwingWindowActivation::showAndFocus, dockControls, windowControls,
                dockingListener);
    }

    /** {@code opener} shows the window; tests supply one that does not. */
    DetachablePanel(JComponent content, Supplier<String> title, Consumer<JDialog> opener) {
        this(content, title, opener, null, null, ignored -> { });
    }

    /** A separate action (for example a review) is the only way to detach this editor. */
    public static DetachablePanel externallyOpened(JComponent content, Consumer<Boolean> dockingListener) {
        return new DetachablePanel(content, null, SwingWindowActivation::showAndFocus,
                null, null, dockingListener, false);
    }

    /** The owning list keeps the window alive when it recycles the card's dock row. */
    public static VirtualizedCardList.CardWindow openCard(Window owner, JComponent card,
                                                         String title, Runnable returned) {
        return openCard(owner, card, title, returned, null);
    }

    public static VirtualizedCardList.CardWindow openCard(Window owner, JComponent card,
                                                         String title, Runnable returned,
                                                         JComponent toolbarControl) {
        var panel = externallyOpened(card, moved -> {
            if (!moved) returned.run();
        });
        panel.virtualizedDock = true;
        if (!title.isBlank()) ((JLabel) panel.placeholder.getComponent(0)).setText(title);
        panel.toWindow(owner, title.isBlank() ? "Instance" : title, content -> {
            var scroll = new JScrollPane(content);
            scroll.getVerticalScrollBar().setUnitIncrement(20);
            return scroll;
        }, toolbarControl);
        return new VirtualizedCardList.CardWindow(panel, panel::backToPanel);
    }

    private DetachablePanel(JComponent content, Supplier<String> title, Consumer<JDialog> opener,
                            JComponent dockControls, JComponent windowControls,
                            Consumer<Boolean> dockingListener) {
        this(content, title, opener, dockControls, windowControls, dockingListener, true);
    }

    private DetachablePanel(JComponent content, Supplier<String> title, Consumer<JDialog> opener,
                            JComponent dockControls, JComponent windowControls,
                            Consumer<Boolean> dockingListener, boolean showDockButton) {
        super(new BorderLayout());
        this.content = Objects.requireNonNull(content, "content");
        this.title = title == null ? () -> "" : title;
        this.opener = Objects.requireNonNull(opener, "opener");
        this.windowControls = windowControls;
        this.dockingListener = Objects.requireNonNull(dockingListener, "dockingListener");
        setName("detachable");

        toWindow.setName("detachable.toWindow");
        toWindow.setToolTipText("Move this to its own window; Back to panel returns it here.");
        toWindow.setMargin(new java.awt.Insets(0, 6, 0, 6));
        toWindow.addActionListener(event -> toWindow());
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        bar.add(toWindow);
        if (dockControls != null) bar.add(dockControls);
        if (showDockButton) docked.add(bar, BorderLayout.NORTH);
        docked.add(content, BorderLayout.CENTER);

        JButton back = new JButton(BACK_TO_PANEL);
        back.setName("detachable.placeholder.back");
        back.addActionListener(event -> backToPanel());
        JButton raise = new JButton("Show window");
        raise.addActionListener(event -> revealWindow());
        placeholder.setName("detachable.placeholder");
        placeholder.add(new JLabel("Shown in a separate window."));
        placeholder.add(raise);
        placeholder.add(back);

        add(docked, BorderLayout.CENTER);
    }

    public boolean isDetached() { return window != null; }

    /** Gives the detached window the project owner when it needs to sit alongside its dock. */
    public void windowOwner(Component owner) { windowOwner = owner; }

    /** Raises an already detached window without changing the docking state. */
    public boolean revealWindow() {
        if (window == null) return false;
        if (!window.isShowing() || !window.isActive()) opener.accept(window);
        return true;
    }

    /** The window's title follows what the content currently shows. */
    public void titleChanged() {
        if (window != null) window.setTitle(windowTitle());
    }

    /** Moves the content into its window, creating the window on first use. */
    public void toWindow() {
        Window dock = SwingUtilities.getWindowAncestor(this);
        Window project = windowOwner instanceof Window owner ? owner
                : windowOwner == null ? null : SwingUtilities.getWindowAncestor(windowOwner);
        toWindow(project == null ? dock : project, windowTitle(), Function.identity());
    }

    /** Move the same content under an explicit owner, optionally adding window-only views. */
    public void toWindow(Window owner, String windowTitle, Function<JComponent, JComponent> windowView) {
        toWindow(owner, windowTitle, windowView, null);
    }

    private void toWindow(Window owner, String windowTitle, Function<JComponent, JComponent> windowView,
                          JComponent toolbarControl) {
        if (revealWindow()) return;
        Window dock = SwingUtilities.getWindowAncestor(this);
        JDialog dialog = Dialogs.workbenchToolWindow(owner, windowTitle);
        JButton back = new JButton(BACK_TO_PANEL);
        back.setName("detachable.window.back");
        back.addActionListener(event -> backToPanelAndFocus());
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        if (toolbarControl != null) bar.add(toolbarControl);
        bar.add(back);
        JPanel pane = new JPanel(new BorderLayout());
        pane.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        JPanel header = new JPanel(new BorderLayout());
        header.add(bar, BorderLayout.NORTH);
        if (windowControls != null) header.add(windowControls, BorderLayout.CENTER);
        pane.add(header, BorderLayout.NORTH);
        dockedScroll = scrollPositions();
        docked.remove(content);
        pane.add(windowView.apply(content), BorderLayout.CENTER);
        dialog.setContentPane(pane);
        // Closing the window is the same as Back to panel: nothing is ever lost with it.
        dialog.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) { backToPanelAndFocus(); }
            @Override public void windowClosed(WindowEvent event) {
                if (window == dialog) backToPanel();
            }
        });
        if (lastBounds != null) {
            dialog.setBounds(lastBounds);
        } else {
            Dimension size = virtualizedDock ? new Dimension() : content.getSize();
            dialog.setSize(Math.max(900, size.width + 40), Math.max(650, size.height + 80));
            dialog.setLocationRelativeTo(windowOwner != null && dock != null ? dock : owner);
        }
        window = dialog;
        if (windowOwner != null && dock != null && dock != owner) {
            // A sibling window no longer follows the dock's visibility through AWT ownership.
            observedDock = dock;
            observedDock.addComponentListener(dockVisibility);
        }
        swap(placeholder);
        dockingListener.accept(true);
        opener.accept(dialog);
        restoreScroll(dialog, dockedScroll);
    }

    private void backToPanelAndFocus() {
        if (window == null) return;
        Window dock = SwingUtilities.getWindowAncestor(this);
        if (dock == null && virtualizedDock) dock = window.getOwner();
        backToPanel();
        Window destination = SwingUtilities.getWindowAncestor(content);
        if (destination == null) destination = dock;
        if (destination != null && destination.isShowing()) {
            SwingWindowActivation.showAndFocus(destination);
        }
    }

    /** Returns the content to this panel and disposes its window. */
    public void backToPanel() {
        if (window == null) return;
        JDialog closing = window;
        window = null;
        if (observedDock != null) {
            observedDock.removeComponentListener(dockVisibility);
            observedDock = null;
        }
        lastBounds = closing.getBounds();
        List<ScrollPosition> returning = scrollPositions().stream()
                .map(position -> position.returningFrom(dockedScroll))
                .toList();
        dockedScroll = List.of();
        content.getParent().remove(content);
        if (windowControls != null) windowControls.getParent().remove(windowControls);
        docked.add(content, BorderLayout.CENTER);
        swap(docked);
        dockingListener.accept(false);
        closing.dispose();
        restoreScroll(SwingUtilities.getWindowAncestor(this), returning);
    }

    @Override public void removeNotify() {
        super.removeNotify();
        // Changing tabs or repacking sections can reparent this panel in the same
        // event. Only an actual removal should close its floating window.
        if (window != null && !virtualizedDock) SwingUtilities.invokeLater(() -> {
            if (!isDisplayable()) backToPanel();
        });
    }

    private List<ScrollPosition> scrollPositions() {
        List<ScrollPosition> positions = new ArrayList<>();
        captureScroll(content, positions);
        return positions;
    }

    private static void captureScroll(Component component, List<ScrollPosition> positions) {
        if (component instanceof JViewport viewport && viewport.getView() != null) {
            positions.add(new ScrollPosition(viewport, viewport.getView(), viewport.getViewPosition()));
        }
        if (component instanceof Container parent) {
            for (Component child : parent.getComponents()) captureScroll(child, positions);
        }
    }

    private static void restoreScroll(Window host, List<ScrollPosition> positions) {
        if (host == null || !host.isDisplayable() || positions.isEmpty()) return;
        host.validate();
        for (var position : positions) {
            if (position.viewport().getView() == position.view()) {
                position.viewport().setViewPosition(position.clamped());
            }
        }
    }

    private record ScrollPosition(JViewport viewport, Component view, Point point) {
        Point clamped() {
            Dimension size = viewport.getViewSize();
            Dimension extent = viewport.getExtentSize();
            return new Point(Math.clamp(point.x, 0, Math.max(0, size.width - extent.width)),
                    Math.clamp(point.y, 0, Math.max(0, size.height - extent.height)));
        }

        ScrollPosition returningFrom(List<ScrollPosition> docked) {
            for (var original : docked) {
                if (original.viewport != viewport || original.view != view) continue;
                // The larger host may only be able to show a clamped position (even
                // zero when everything fits). Keep the original on axes the reader
                // did not move away from that clamped position.
                Point bound = original.clamped();
                return new ScrollPosition(viewport, view, new Point(
                        point.x == bound.x ? original.point.x : point.x,
                        point.y == bound.y ? original.point.y : point.y));
            }
            return this;
        }
    }

    private void swap(JComponent shown) {
        removeAll();
        add(shown, BorderLayout.CENTER);
        revalidate();
        repaint();
    }

    private String windowTitle() {
        String text = title.get();
        return text == null || text.isBlank() ? "Detached view" : text;
    }

    JDialog window() { return window; }
}
