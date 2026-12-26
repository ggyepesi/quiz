package domain.workbench.execution.ui;

import domain.config.DatasourceResultViews;
import domain.config.OpenMapBinding;
import domain.datasource.MapPictures;
import domain.datasource.MapPictures.Viewport;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRuntimeServices;
import objectview.field.FieldPath;
import objectview.media.ImagePane;
import objectview.render.Card;
import objectview.render.InlineField;
import objectview.render.RenderContext;
import objectview.utils.BrowserLauncher;
import objectview.utils.swing.CachedImage;
import objectview.utils.swing.GridBagUtils;
import objectview.utils.swing.SwingWindowActivation;
import objectview.utils.swing.WrapLayout;
import process.swing.Dialogs;

import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Cursor;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Rectangle2D;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/** Shows a registered map result as an ordinary image in the expanded card field. */
final class CardMapView extends JPanel {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(CardMapView.class);
    private static final int MAX_ZOOM = 300;
    private static final int ZOOM_STEP = 25;
    private final JPanel mapPanel = new JPanel(new BorderLayout());
    private final JCheckBox names = new JCheckBox("Show names");
    private final JComboBox<MapViewOperation.BackgroundChoice> background = new JComboBox<>();
    private final JComboBox<LayerChoice> layers = new JComboBox<>();
    private final JComboBox<MapViewOperation.OverlayChoice> overlays = new JComboBox<>();
    private final JCheckBox placeNames = new JCheckBox("Place names");
    private final JPanel zoomControls = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
    private final JButton zoomOut = new JButton("−");
    private final JButton resetZoom = new JButton();
    private final JButton zoomIn = new JButton("+");
    private final JPanel extentControls = new JPanel(new WrapLayout(FlowLayout.LEADING, 4, 0));
    private final JPanel sources = new JPanel(new WrapLayout(FlowLayout.LEADING, 4, 2));
    private final JPanel image = new JPanel(new GridBagLayout());
    private final JLabel mapStatus = new JLabel();
    private final OpenMapFields.Request request;
    private final Supplier<SourceRuntimeServices> services;
    private final List<MapViewOperation.LinkedCard> context;
    private final boolean thumbnails;
    private final boolean fullSize;
    private final Runnable resized;
    private SwingWorker<Display, Void> worker;
    private List<MapViewOperation.Extent> extents = List.of();
    private String selectedExtent = "";
    private Display currentDisplay;
    private MapChoice currentChoice;
    private Viewport viewport = Viewport.FIT;
    private boolean restoringAppearance;
    private Card resultCard;
    private Map<String, Object> shownValues = Map.of();

    CardMapView(OpenMapFields.Request request, Supplier<SourceRuntimeServices> services,
            List<MapViewOperation.LinkedCard> context,
            boolean thumbnails, Runnable resized) {
        this(request, services, context, thumbnails, resized, null);
    }

    private CardMapView(OpenMapFields.Request request, Supplier<SourceRuntimeServices> services,
            List<MapViewOperation.LinkedCard> context, boolean thumbnails, Runnable resized, OpenedMap initial) {
        super(new BorderLayout());
        this.request = request;
        this.services = services;
        this.context = context;
        this.thumbnails = thumbnails;
        this.fullSize = initial != null;
        this.resized = resized;
        setOpaque(false);
        mapPanel.setOpaque(false);
        names.setVisible(false);
        names.setOpaque(false);
        names.addActionListener(event -> requestAppearance());
        extentControls.setOpaque(false);
        image.setOpaque(false);
        sources.setOpaque(false);
        extentControls.setName("map.extents");
        background.setName("map.background");
        layers.setName("map.layers");
        overlays.setName("map.overlays");
        mapStatus.setName("map.status");
        mapStatus.setVisible(false);
        var mapControls = new JPanel(new BorderLayout());
        mapControls.setOpaque(false);
        mapControls.add(extentControls, BorderLayout.NORTH);
        var appearanceControls = new JPanel(new WrapLayout(FlowLayout.LEADING, 4, 0));
        appearanceControls.setOpaque(false);
        configureAppearance(appearanceControls);
        appearanceControls.add(names);
        configureZoom();
        appearanceControls.add(zoomControls);
        mapControls.add(appearanceControls, BorderLayout.CENTER);
        mapControls.add(mapStatus, BorderLayout.SOUTH);
        mapPanel.add(mapControls, BorderLayout.NORTH);
        mapPanel.add(image, BorderLayout.CENTER);
        mapPanel.add(sources, BorderLayout.SOUTH);
        add(mapPanel, BorderLayout.CENTER);
        if (initial == null) loadExtent(request.extent());
        else showDisplay(initial.display(), initial.choice(), initial.viewport());
    }

    private void configureAppearance(JPanel controls) {
        var options = request.method().appearanceOptions();
        if (!options.backgrounds().isEmpty()) {
            for (var option : options.backgrounds()) {
                background.addItem(option);
                if (option.id().equals(request.appearance().background())) background.setSelectedItem(option);
            }
            controls.add(labelledDropdown("Backgrounds", background));
            background.addActionListener(event -> requestAppearance());
        }
        if (!request.geometryLayers().isEmpty()) {
            request.geometryLayers().forEach(layer -> layers.addItem(new LayerChoice(layer.resource(), layer.name())));
            layers.setSelectedIndex(-1);
            layers.setEnabled(false);
            controls.add(labelledDropdown("Layers", layers));
            layers.addActionListener(event -> requestGeometryLayer());
        }
        var choices = request.method().overlayChoices();
        if (!choices.isEmpty()) {
            overlays.addItem(new MapViewOperation.OverlayChoice("", "None", "", ""));
            choices.forEach(overlays::addItem);
            overlays.setPrototypeDisplayValue(new MapViewOperation.OverlayChoice("", "Natural Earth overlay", "", ""));
            controls.add(labelledDropdown("Overlays", overlays));
            overlays.addActionListener(event -> requestAppearance());
        }
        if (options.placeNames()) {
            placeNames.setOpaque(false);
            placeNames.setSelected(request.appearance().placeNames());
            controls.add(placeNames);
            placeNames.addActionListener(event -> requestAppearance());
        }
    }

    private void requestAppearance() {
        if (!restoringAppearance) loadExtent(selectedExtent);
    }

    private void requestGeometryLayer() {
        var choice = (LayerChoice) layers.getSelectedItem();
        if (restoringAppearance || choice == null) return;
        if (currentChoice != null && choice.resource().equals(currentChoice.layer())) return;
        selectDrawnLayer();
        loadExtent(selectedExtent, viewport, choice.resource());
    }

    private void selectDrawnLayer() {
        restoringAppearance = true;
        try {
            if (currentChoice == null) layers.setSelectedIndex(-1);
            else restoreSelection(layers, LayerChoice::resource, currentChoice.layer());
        } finally {
            restoringAppearance = false;
        }
    }

    private static JPanel labelledDropdown(String title, JComboBox<?> dropdown) {
        var pair = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
        pair.setOpaque(false);
        var label = new JLabel(title);
        label.setLabelFor(dropdown);
        pair.add(label);
        pair.add(dropdown);
        return pair;
    }

    private void configureZoom() {
        zoomControls.setOpaque(false);
        zoomControls.setVisible(false);
        zoomControls.add(new JLabel("Zoom"));
        addZoomButton(zoomOut, "Zoom out", () -> changeZoom(viewport.zoomPercent() - ZOOM_STEP));
        addZoomButton(resetZoom, "Reset zoom", () -> changeZoom(Viewport.FIT.zoomPercent()));
        addZoomButton(zoomIn, "Zoom in", () -> changeZoom(viewport.zoomPercent() + ZOOM_STEP));
    }

    private void addZoomButton(JButton button, String label, Runnable action) {
        button.setToolTipText(label);
        button.getAccessibleContext().setAccessibleName(label);
        button.addActionListener(event -> action.run());
        zoomControls.add(button);
    }

    private void changeZoom(int zoom) {
        if (currentChoice != null) loadExtent(currentChoice.extent(), viewport.withZoom(zoom));
    }

    private void updateZoomControls(boolean loading) {
        zoomControls.setVisible(currentDisplay != null);
        int zoomPercent = viewport.zoomPercent();
        resetZoom.setText(zoomPercent + "%");
        resetZoom.setEnabled(!loading && zoomPercent != Viewport.FIT.zoomPercent());
        zoomOut.setEnabled(!loading && zoomPercent > Viewport.FIT.zoomPercent());
        zoomIn.setEnabled(!loading && zoomPercent < MAX_ZOOM);
    }

    private record Display(MapViewOperation.Result map, CachedImage image, CachedImage fittedImage,
                           List<MapViewOperation.Extent> extents, boolean showNames) { }

    private record OpenedMap(Display display, MapChoice choice, Viewport viewport) { }

    private record LayerChoice(String resource, String label) {
        @Override public String toString() { return label; }
    }

    private record MapChoice(String extent, MapViewOperation.Appearance appearance, String layer) { }

    private void loadExtent(String extent) {
        loadExtent(extent, viewport);
    }

    private void loadExtent(String extent, Viewport view) {
        loadExtent(extent, view, currentChoice == null ? "" : currentChoice.layer());
    }

    private void loadExtent(String extent, Viewport view, String layer) {
        cancel();
        var choice = (MapViewOperation.BackgroundChoice) background.getSelectedItem();
        var overlay = (MapViewOperation.OverlayChoice) overlays.getSelectedItem();
        var appearance = new MapViewOperation.Appearance(
                choice == null ? request.appearance().background() : choice.id(), placeNames.isSelected(),
                overlay == null ? "" : overlay.id());
        var requested = new MapChoice(extent, appearance, layer);
        var reuse = requested.equals(currentChoice) ? currentDisplay : null;
        selectedExtent = extent;
        boolean showNames = names.isSelected();
        layers.setEnabled(false);
        updateZoomControls(true);
        showStatus("Opening map…");
        worker = new SwingWorker<>() {
            @Override protected Display doInBackground() throws Exception {
                if (reuse != null) {
                    var fit = reuse.showNames() == showNames ? reuse.fittedImage() : MapPictures.cardImage(reuse.map(), showNames);
                    return display(reuse.map(), fit, reuse.extents(), showNames, view);
                }
                var runtime = services.get();
                var method = OpenMapBinding.selectGeometryLayer(request.method(), request.geometryLayers(), requested.layer());
                var map = method.open(request.argument(), extent, appearance, context, runtime);
                if (map == null) return null;
                return display(map, MapPictures.cardImage(map, showNames), method.extents(request.argument(), runtime),
                        showNames, view);
            }

            @Override protected void done() {
                if (worker != this) return;
                worker = null;
                try {
                    var display = get();
                    if (display == null) {
                        showFailure(requested.layer().isEmpty() ? "No map available."
                                : "No map in this layer for " + request.title() + ".");
                    } else {
                        showDisplay(display, requested, view);
                    }
                } catch (ExecutionException unavailable) {
                    LOG.warn("Could not open map for {}", request.title(), unavailable.getCause());
                    showFailure("Couldn’t load map.");
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        worker.execute();
    }

    private static Display display(MapViewOperation.Result map, CachedImage fit, List<MapViewOperation.Extent> extents,
            boolean showNames, Viewport viewport) throws Exception {
        var image = viewport.zoomPercent() == Viewport.FIT.zoomPercent() ? fit : MapPictures.cardImage(map, showNames, viewport);
        return new Display(map, image, fit, extents, showNames);
    }

    private void showDisplay(Display display, MapChoice choice, Viewport view) {
        currentDisplay = display;
        var map = display.map();
        var drawnLayer = map.geometryLayer();
        currentChoice = new MapChoice(choice.extent(), choice.appearance(), drawnLayer == null ? "" : drawnLayer);
        selectedExtent = choice.extent();
        viewport = view;
        selectDrawnLayer();
        restoreDrawnAppearance();
        layers.setEnabled(layers.getItemCount() > 0);
        updateZoomControls(false);
        showStatus("");
        showExtents(selectedExtent, display.extents());
        names.setVisible(!map.labels().isEmpty());
        var pane = imagePane(display);
        showImage(pane);
        if (fullSize && pane instanceof ImagePane mapImage
                && SwingUtilities.getWindowAncestor(this) instanceof JDialog window) {
            window.setTitle(mapImage.getTitle());
        }
        sources.removeAll();
        if (request.resultView() == null) {
            addSource(map.contextSource());
            addSource(map.source());
        }
        var overlay = map.overlay();
        if (overlay != null) {
            addSource(overlay.source());
            if (overlay.drawing() == null) sources.add(new JLabel("No overlay features in this extent."));
        }
        if (!map.outsideFrame().isEmpty()) {
            sources.add(new JLabel("Parts beyond this view: " + String.join(", ", map.outsideFrame())));
        }
        sources.revalidate();
        sources.repaint();
        showResult(map);
        resized.run();
    }

    private void showFailure(String message) {
        if (currentChoice != null) {
            selectedExtent = currentChoice.extent();
            restoreDrawnAppearance();
        }
        if (image.getComponentCount() != 0 && image.getComponent(0) instanceof PannableMapImage pane) pane.clearPreview();
        layers.setEnabled(layers.getItemCount() > 0);
        updateZoomControls(false);
        showStatus(message);
    }

    private void restoreDrawnAppearance() {
        var appearance = currentChoice.appearance();
        restoringAppearance = true;
        try {
            restoreSelection(overlays, MapViewOperation.OverlayChoice::id, appearance.overlay());
            restoreSelection(background, MapViewOperation.BackgroundChoice::id, appearance.background());
            placeNames.setSelected(appearance.placeNames());
            names.setSelected(currentDisplay.showNames());
        } finally {
            restoringAppearance = false;
        }
    }

    private static <T> void restoreSelection(JComboBox<T> box, java.util.function.Function<T, String> id, String selected) {
        for (int i = 0; i < box.getItemCount(); i++) {
            if (selected.equals(id.apply(box.getItemAt(i)))) {
                box.setSelectedIndex(i);
                return;
            }
        }
    }

    private void showStatus(String message) {
        mapStatus.setText(message);
        mapStatus.setVisible(!message.isEmpty());
        resized.run();
    }

    /** The card and its two tabs are rendered by ObjectView's ordinary View Config. */
    private void showResult(MapViewOperation.Result result) {
        if (request.resultView() == null || resultCard != null && shownValues.equals(result.values())) return;
        shownValues = result.values();
        InlineField drawing = (thumbnails, resized) -> mapPanel;
        var instance = DatasourceResultViews.instance(request.resultClass(), result, drawing);
        var context = new RenderContext();
        remove(resultCard == null ? mapPanel : resultCard);
        resultCard = new Card(instance, request.resultView(), context, false, true);
        add(resultCard, BorderLayout.CENTER);
        if (fullSize) resultCard.revealPath(FieldPath.of("map"));
        revalidate();
        repaint();
    }

    private JComponent imagePane(Display display) {
        String extentLabel = display.extents().stream().filter(extent -> extent.id().equals(selectedExtent))
                .map(MapViewOperation.Extent::label).findFirst().orElse("Map");
        String title = request.title() + " — " + extentLabel;
        try {
            var pane = fullSize && viewport.zoomPercent() > Viewport.FIT.zoomPercent()
                    ? new PannableMapImage(title, display)
                    : new ImagePane(title, null, display.image(), true, false, ImagePane.ImageKind.FULL, ImagePane.LoadPolicy.IMMEDIATE);
            if (fullSize) {
                var source = display.image();
                pane.setDisplayCap(Math.max(source.getFullImageWidth(), source.getFullImageHeight()));
                // The window scrolls when the drawing cannot fit. A smaller minimum
                // would let GridBagLayout fall back to a thumbnail on its first pass.
                pane.setMinimumSize(pane.getPreferredSize());
            } else if (thumbnails) {
                pane.setDisplayCap(ImagePane.THUMBNAIL_DISPLAY_CAP);
            }
            pane.setSelectionListener(this::openFullSizeMap);
            return pane;
        } catch (Exception unavailable) {
            LOG.warn("Could not display map for {}", request.title(), unavailable);
            return new JLabel("Couldn’t load map.");
        }
    }

    private void openFullSizeMap(ImagePane pane) {
        if (fullSize || currentDisplay == null || GraphicsEnvironment.isHeadless()) return;
        var view = new CardMapView(request, services, context, false, () -> {},
                new OpenedMap(currentDisplay, currentChoice, viewport));
        var window = Dialogs.inspectionWindow(this, pane.getTitle());
        window.setContentPane(new JScrollPane(view));
        window.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                view.cancel();
            }
        });
        window.pack();
        var screen = window.getGraphicsConfiguration();
        var bounds = screen.getBounds();
        var insets = window.getToolkit().getScreenInsets(screen);
        window.setSize(Math.min(window.getWidth(), bounds.width - insets.left - insets.right),
                Math.min(window.getHeight(), bounds.height - insets.top - insets.bottom));
        // The controls wrap once the window has its final width. Lay out the map
        // and its controls at that width before showing the window.
        view.mapPanel.invalidate();
        window.validate();
        window.setLocationRelativeTo(pane);
        SwingWindowActivation.showAndFocus(window);
    }

    private final class PannableMapImage extends ImagePane {
        private final java.awt.Image fittedImage;
        private final String frame;
        private Point pressed;
        private Viewport preview;

        PannableMapImage(String title, Display display) throws Exception {
            super(title, null, display.image(), true, false, ImageKind.FULL, LoadPolicy.IMMEDIATE);
            fittedImage = display.fittedImage().getFullImage();
            frame = display.map().viewBox();
            setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
            var pan = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent event) {
                    if (worker == null && SwingUtilities.isLeftMouseButton(event)) pressed = event.getPoint();
                }

                @Override public void mouseDragged(MouseEvent event) {
                    if (pressed == null || worker != null) return;
                    double dx = event.getX() - pressed.x, dy = event.getY() - pressed.y;
                    if (preview == null && Math.hypot(dx, dy) < 5) return;
                    preview = viewport.dragged(dx, dy, MapPictures.fittedFrame(frame, canvas()));
                    repaint();
                }

                @Override public void mouseReleased(MouseEvent event) {
                    if (pressed == null || !SwingUtilities.isLeftMouseButton(event)) return;
                    pressed = null;
                    if (worker == null && preview != null && !preview.equals(viewport)) {
                        loadExtent(currentChoice.extent(), preview);
                    } else {
                        clearPreview();
                    }
                }
            };
            addMouseListener(pan);
            addMouseMotionListener(pan);
        }

        private Rectangle2D canvas() {
            double width = fittedImage.getWidth(null), height = fittedImage.getHeight(null);
            double scale = Math.min(getWidth() / width, getHeight() / height);
            return new Rectangle2D.Double(0, 0, width * scale, height * scale);
        }

        private void clearPreview() {
            preview = null;
            repaint();
        }

        @Override protected void paintComponent(Graphics graphics) {
            if (preview == null) {
                super.paintComponent(graphics);
                return;
            }
            // Translate the already loaded fit image during the gesture.
            // Releasing draws the selected area at full quality.
            var drawing = (Graphics2D) graphics.create();
            try {
                var canvas = canvas();
                var fittedFrame = MapPictures.fittedFrame(frame, canvas);
                double zoom = preview.magnification();
                drawing.clip(canvas);
                drawing.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                drawing.translate(canvas.getCenterX() - zoom * (canvas.getCenterX() + preview.panX() * fittedFrame.getWidth()),
                        canvas.getCenterY() - zoom * (canvas.getCenterY() + preview.panY() * fittedFrame.getHeight()));
                drawing.scale(zoom * canvas.getWidth() / fittedImage.getWidth(null),
                        zoom * canvas.getHeight() / fittedImage.getHeight(null));
                drawing.drawImage(fittedImage, 0, 0, null);
            } finally {
                drawing.dispose();
            }
        }
    }

    private void showImage(JComponent component) {
        image.removeAll();
        image.add(component, GridBagUtils.weighted(0, 0, 1, 0, GridBagConstraints.CENTER,
                GridBagConstraints.NONE, new Insets(2, 4, 2, 4)));
        image.revalidate();
        image.repaint();
        resized.run();
    }

    private void showExtents(String selected, List<MapViewOperation.Extent> choices) {
        if (extents.equals(choices)) return;
        extents = choices;
        extentControls.removeAll();
        var group = new ButtonGroup();
        if (choices.size() > 1) {
            selectedExtent = selected.isEmpty() ? choices.getFirst().id() : selected;
            for (var choice : choices) {
                var button = new JToggleButton(choice.label());
                button.setSelected(choice.id().equals(selectedExtent));
                button.addActionListener(event -> {
                    if (button.isSelected() && !choice.id().equals(selectedExtent)) {
                        loadExtent(choice.id(), Viewport.FIT);
                    }
                });
                group.add(button);
                extentControls.add(button);
            }
        }
        extentControls.revalidate();
        extentControls.repaint();
    }

    private void cancel() {
        if (worker != null) {
            var pending = worker;
            worker = null;
            pending.cancel(true);
        }
    }

    private void addSource(MapViewOperation.Source source) {
        if (source == null || source.url() == null || source.url().isBlank()) return;
        var link = new JButton(source.label());
        link.setToolTipText(source.url());
        link.addActionListener(event -> BrowserLauncher.open(source.url()));
        sources.add(link);
    }

}
