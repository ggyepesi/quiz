package domain.workbench.execution.ui;

import domain.config.DatasourceResultViews;
import domain.config.OpenMapBinding;
import domain.datasource.MapPictures;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRuntimeServices;
import objectview.media.ImagePane;
import objectview.render.Card;
import objectview.render.InlineField;
import objectview.render.RenderContext;
import objectview.utils.BrowserLauncher;
import objectview.utils.swing.CachedImage;
import objectview.utils.swing.GridBagUtils;
import objectview.utils.swing.WrapLayout;

import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/** Shows a registered map result as an ordinary image in the expanded card field. */
final class CardMapView extends JPanel {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(CardMapView.class);
    private final JPanel mapPanel = new JPanel(new BorderLayout());
    private final JCheckBox names = new JCheckBox("Show names");
    private final JComboBox<MapViewOperation.BackgroundChoice> background = new JComboBox<>();
    private final JComboBox<LayerChoice> layers = new JComboBox<>();
    private final JCheckBox placeNames = new JCheckBox("Place names");
    private final JPanel extentControls = new JPanel(new WrapLayout(FlowLayout.LEADING, 4, 0));
    private final JPanel sources = new JPanel(new WrapLayout(FlowLayout.LEADING, 4, 2));
    private final JPanel image = new JPanel(new GridBagLayout());
    private final JLabel mapStatus = new JLabel();
    private final OpenMapFields.Request request;
    private final Supplier<SourceRuntimeServices> services;
    private final List<MapViewOperation.LinkedCard> context;
    private final boolean thumbnails;
    private final Runnable resized;
    private SwingWorker<Display, Void> worker;
    private List<MapViewOperation.Extent> extents = List.of();
    private String selectedExtent = "";
    private MapViewOperation.Result currentMap;
    private MapChoice currentChoice;
    private boolean restoringLayer;
    private Card resultCard;
    private Map<String, Object> shownValues = Map.of();

    CardMapView(OpenMapFields.Request request, Supplier<SourceRuntimeServices> services,
            List<MapViewOperation.LinkedCard> context,
            boolean thumbnails, Runnable resized) {
        super(new BorderLayout());
        this.request = request;
        this.services = services;
        this.context = context;
        this.thumbnails = thumbnails;
        this.resized = resized;
        setOpaque(false);
        mapPanel.setOpaque(false);
        names.setVisible(false);
        names.setOpaque(false);
        names.addActionListener(event -> loadExtent(selectedExtent));
        extentControls.setOpaque(false);
        image.setOpaque(false);
        sources.setOpaque(false);
        extentControls.setName("map.extents");
        background.setName("map.background");
        layers.setName("map.layers");
        mapStatus.setName("map.status");
        mapStatus.setVisible(false);
        var mapControls = new JPanel(new BorderLayout());
        mapControls.setOpaque(false);
        mapControls.add(extentControls, BorderLayout.NORTH);
        var appearanceControls = new JPanel(new WrapLayout(FlowLayout.LEADING, 4, 0));
        appearanceControls.setOpaque(false);
        configureAppearance(appearanceControls);
        appearanceControls.add(names);
        mapControls.add(appearanceControls, BorderLayout.CENTER);
        mapControls.add(mapStatus, BorderLayout.SOUTH);
        mapPanel.add(mapControls, BorderLayout.NORTH);
        mapPanel.add(image, BorderLayout.CENTER);
        mapPanel.add(sources, BorderLayout.SOUTH);
        add(mapPanel, BorderLayout.CENTER);
        loadExtent(request.extent());
    }

    private void configureAppearance(JPanel controls) {
        var options = request.method().appearanceOptions();
        if (!options.backgrounds().isEmpty()) {
            for (var option : options.backgrounds()) {
                background.addItem(option);
                if (option.id().equals(request.appearance().background())) background.setSelectedItem(option);
            }
            var label = new JLabel("Background");
            label.setLabelFor(background);
            controls.add(label);
            controls.add(background);
            background.addActionListener(event -> loadExtent(selectedExtent));
        }
        if (!request.geometryLayers().isEmpty()) {
            layers.addItem(new LayerChoice("", "Automatic"));
            request.geometryLayers().forEach(layer -> layers.addItem(new LayerChoice(layer.resource(), layer.name())));
            var label = new JLabel("Layers");
            label.setLabelFor(layers);
            controls.add(label);
            controls.add(layers);
            layers.addActionListener(event -> {
                if (!restoringLayer) loadExtent(selectedExtent);
            });
        }
        if (options.placeNames()) {
            placeNames.setOpaque(false);
            placeNames.setSelected(request.appearance().placeNames());
            controls.add(placeNames);
            placeNames.addActionListener(event -> loadExtent(selectedExtent));
        }
    }

    private record Display(MapViewOperation.Result map, CachedImage image,
                           List<MapViewOperation.Extent> extents) { }

    private record LayerChoice(String resource, String label) {
        @Override public String toString() { return label; }
    }

    private record MapChoice(String extent, MapViewOperation.Appearance appearance, String layer) { }

    private void loadExtent(String extent) {
        cancel();
        var choice = (MapViewOperation.BackgroundChoice) background.getSelectedItem();
        var appearance = new MapViewOperation.Appearance(
                choice == null ? request.appearance().background() : choice.id(), placeNames.isSelected());
        var layer = (LayerChoice) layers.getSelectedItem();
        var requested = new MapChoice(extent, appearance, layer == null ? "" : layer.resource());
        var reuse = requested.equals(currentChoice) ? currentMap : null;
        selectedExtent = extent;
        boolean showNames = names.isSelected();
        showStatus("Opening map…");
        worker = new SwingWorker<>() {
            @Override protected Display doInBackground() throws Exception {
                var runtime = services.get();
                var method = OpenMapBinding.selectGeometryLayer(request.method(), request.geometryLayers(), requested.layer());
                var map = reuse;
                if (map == null) {
                    map = method.open(request.argument(), extent, appearance, context, runtime);
                }
                if (map == null) return null;
                return new Display(map, MapPictures.cardImage(map, showNames), method.extents(request.argument(), runtime));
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
                        currentMap = display.map();
                        currentChoice = requested;
                        showStatus("");
                        showExtents(extent, display.extents());
                        names.setVisible(!display.map().labels().isEmpty());
                        showImage(imagePane(display));
                        sources.removeAll();
                        if (request.resultView() == null) {
                            addSource(display.map().contextSource());
                            addSource(display.map().source());
                        }
                        if (!display.map().outsideFrame().isEmpty()) {
                            sources.add(new JLabel("Parts beyond this view: "
                                    + String.join(", ", display.map().outsideFrame())));
                        }
                        sources.revalidate();
                        sources.repaint();
                        showResult(display.map());
                        resized.run();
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

    private void showFailure(String message) {
        if (currentChoice != null) {
            selectedExtent = currentChoice.extent();
            for (int i = 0; i < layers.getItemCount(); i++) {
                if (layers.getItemAt(i).resource().equals(currentChoice.layer())) {
                    restoringLayer = true;
                    layers.setSelectedIndex(i);
                    restoringLayer = false;
                    break;
                }
            }
        }
        showStatus(message);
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
        revalidate();
        repaint();
    }

    private JComponent imagePane(Display display) {
        String extentLabel = display.extents().stream().filter(extent -> extent.id().equals(selectedExtent))
                .map(MapViewOperation.Extent::label).findFirst().orElse("Map");
        String title = request.title() + " — " + extentLabel;
        try {
            var pane = new ImagePane(title, null, display.image(), true, false,
                    ImagePane.ImageKind.FULL, ImagePane.LoadPolicy.IMMEDIATE);
            if (thumbnails) pane.setDisplayCap(ImagePane.THUMBNAIL_DISPLAY_CAP);
            return pane;
        } catch (Exception unavailable) {
            LOG.warn("Could not display map for {}", request.title(), unavailable);
            return new JLabel("Couldn’t load map.");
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
                        loadExtent(choice.id());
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
