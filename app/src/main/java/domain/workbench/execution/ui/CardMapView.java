package domain.workbench.execution.ui;

import domain.config.DatasourceResultViews;
import domain.datasource.MapPictures;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRuntimeServices;
import objectview.ViewableAdapter;
import objectview.field.DynamicFields;
import objectview.field.FieldSchema;
import objectview.media.ImagePane;
import objectview.render.Card;
import objectview.render.InlineField;
import objectview.render.RenderContext;
import objectview.utils.BrowserLauncher;
import objectview.utils.swing.CachedImage;
import objectview.utils.swing.GridBagUtils;
import objectview.utils.swing.WrapLayout;

import javax.imageio.ImageIO;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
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
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/** Shows a registered map result as an ordinary image in the expanded card field. */
final class CardMapView extends JPanel {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(CardMapView.class);
    private final JPanel mapPanel = new JPanel(new BorderLayout());
    private final JCheckBox names = new JCheckBox("Show names");
    private final JPanel extentControls = new JPanel(new WrapLayout(FlowLayout.LEADING, 4, 0));
    private final JPanel sources = new JPanel(new WrapLayout(FlowLayout.LEADING, 4, 2));
    private final JPanel image = new JPanel(new GridBagLayout());
    private final OpenMapFields.Request request;
    private final Supplier<SourceRuntimeServices> services;
    private final List<MapViewOperation.LinkedCard> context;
    private final boolean thumbnails;
    private final Runnable resized;
    private SwingWorker<Display, Void> worker;
    private List<MapViewOperation.Extent> extents = List.of();
    private String selectedExtent = "";
    private MapViewOperation.Result currentMap;
    private boolean showingResult;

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
        var mapControls = new JPanel(new BorderLayout());
        mapControls.setOpaque(false);
        mapControls.add(extentControls, BorderLayout.CENTER);
        mapControls.add(names, BorderLayout.SOUTH);
        mapPanel.add(mapControls, BorderLayout.NORTH);
        mapPanel.add(image, BorderLayout.CENTER);
        mapPanel.add(sources, BorderLayout.SOUTH);
        add(mapPanel, BorderLayout.CENTER);
        loadExtent("");
    }

    private record Display(MapViewOperation.Result map, BufferedImage image,
                           List<MapViewOperation.Extent> extents) { }

    private void loadExtent(String extent) {
        cancel();
        var reuse = selectedExtent.equals(extent) ? currentMap : null;
        if (reuse == null) currentMap = null;
        selectedExtent = extent;
        boolean showNames = names.isSelected();
        var loading = new JLabel("Opening map…");
        if (image.getComponentCount() != 0 && image.getComponent(0) instanceof ImagePane previous) {
            loading.setPreferredSize(previous.getPreferredSize());
        }
        showImage(loading);
        sources.removeAll();
        sources.revalidate();
        sources.repaint();
        worker = new SwingWorker<>() {
            @Override protected Display doInBackground() throws Exception {
                var runtime = services.get();
                var method = request.method();
                var map = reuse;
                if (map == null) {
                    map = extent.isEmpty() && !context.isEmpty()
                            ? method.open(request.argument(), context, runtime)
                            : method.open(request.argument(), extent, runtime);
                }
                if (map == null) return null;
                var full = ImageIO.read(new ByteArrayInputStream(MapPictures.cardPng(map, showNames)));
                if (full == null) throw new IOException("The rendered map could not be decoded.");
                return new Display(map, full, method.extents(request.argument(), runtime));
            }

            @Override protected void done() {
                if (worker != this) return;
                worker = null;
                try {
                    var display = get();
                    if (display == null) {
                        showImage(new JLabel("No map available."));
                    } else {
                        currentMap = display.map();
                        showExtents(extent, display.extents());
                        names.setVisible(!display.map().labels().isEmpty());
                        showImage(imagePane(display));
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
                    showImage(new JLabel("Couldn’t load map."));
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        worker.execute();
    }

    /** The card and its two tabs are rendered by ObjectView's ordinary View Config. */
    private void showResult(MapViewOperation.Result result) {
        if (showingResult || request.resultView() == null) return;
        showingResult = true;
        var schema = DatasourceResultViews.schema(request.resultClass());
        var values = new LinkedHashMap<String, Object>();
        for (var field : schema.fields()) {
            Object value = field.name().equals("map") ? (InlineField) (thumbnails, resized) -> {
                if (mapPanel.getParent() == this) remove(mapPanel);
                return mapPanel;
            } : result.instanceValue(field.name());
            if (value != null) values.put(field.name(), value);
        }
        var instance = new ResultInstance(request.resultClass().name(), schema, Map.copyOf(values));
        var context = new RenderContext();
        remove(mapPanel);
        add(new Card(instance, request.resultView(), context, false, true), BorderLayout.CENTER);
        revalidate();
        repaint();
    }

    private static final class ResultInstance extends ViewableAdapter implements DynamicFields {
        private final String type;
        private final FieldSchema schema;
        private final Map<String, Object> values;

        private ResultInstance(String type, FieldSchema schema, Map<String, Object> values) {
            this.type = type;
            this.schema = schema;
            this.values = values;
        }

        @Override public String typeName() { return type; }
        @Override public String getName() { return type; }
        @Override public String getDisplayName() { return type; }
        @Override public String getIdentifier() { return type; }
        @Override public Map<String, Object> dynamicFieldValues() { return values; }
        @Override public FieldSchema dynamicFieldSchema() { return schema; }
    }

    private JComponent imagePane(Display display) {
        String extentLabel = display.extents().stream().filter(extent -> extent.id().equals(selectedExtent))
                .map(MapViewOperation.Extent::label).findFirst().orElse("Map");
        String title = request.title() + " — " + extentLabel;
        try {
            var pane = new ImagePane(title, null, new CachedImage(display.image()), true, false,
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
