package quiz.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.config.OpenMapBinding;
import domain.datasource.Datasources;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRuntimeServices;
import objectview.Viewable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Options and lazy drawing for a map selected as a quiz field. */
public final class QuizMapClue {
    public record Selection(String field, String extent,
                     @JsonInclude(JsonInclude.Include.NON_EMPTY) String background,
                     @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean placeNames) {
        MapViewOperation.Appearance appearance() { return new MapViewOperation.Appearance(background, placeNames); }
    }
    public record Offer(String field, List<MapViewOperation.Extent> extents, MapViewOperation.AppearanceOptions appearanceOptions,
                 String defaultExtent, MapViewOperation.Appearance defaultAppearance) { }
    private record Operation(String field, MapViewOperation method) { }
    static final String PATH = "/api/saved-quizzes/map-clue";
    static final String LAYER_PATH = "/api/saved-quizzes/map-layer";

    /**
     * The browser receives drawing primitives only. Browsable map metadata stays on the server.
     * The browser fetches each shared background layer at its own URL.
     */
    record Drawing(String viewBox, String layer, Shape feature,
                   @JsonInclude(JsonInclude.Include.NON_EMPTY) List<MapViewOperation.Label> placeLabels) { }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Layer(List<String> land, MapViewOperation.Background background) { }
    record Shape(String kind, String fillPath, String boundaryPath, String path, List<Double> point) {
        static Shape of(MapViewOperation.Result map) {
            if (map.area() != null) {
                var area = map.area();
                return area.boundaryPath() == null
                        ? new Shape("boundary", null, null, area.fillPath(), null)
                        : new Shape("region", area.fillPath(), area.boundaryPath(), null, null);
            }
            if (map.course() != null && !map.course().isEmpty()) {
                return new Shape("course", null, null, map.course(), null);
            }
            return map.point() == null || map.point().isEmpty() ? null
                    : new Shape("point", null, null, null, map.point());
        }
    }

    private record Request(MapViewOperation method, String argument, String extent, MapViewOperation.Appearance appearance,
                           SourceRuntimeServices services) {
        Drawing drawing(Run run, int question) throws IOException {
            var map = method.openBlindMap(argument, extent, appearance, services);
            if (map == null) return null;
            var feature = Shape.of(map);
            return feature == null ? null
                    : new Drawing(map.viewBox(), run.layerUrl(question, land(map), map.background()), feature, map.placeLabels());
        }

        Layer layer() throws IOException {
            var layerAppearance = new MapViewOperation.Appearance(appearance.background(), false);
            var map = method.openBlindMap(argument, extent, layerAppearance, services);
            return map == null ? null : new Layer(land(map), map.background());
        }

        /** Shapes are ordered by their own outline, so a shape's position never names its source record. */
        private static List<String> land(MapViewOperation.Result map) {
            return map.land().stream().sorted().toList();
        }
    }

    /** A run retains only the calls needed for its selected questions. */
    static final class Run {
        private final String id = UUID.randomUUID().toString();
        private final List<Request> requests = new ArrayList<>();
        /** Each distinct background, by digest, served from the first question that drew it. */
        private final Map<String, Integer> layers = new HashMap<>();

        String id() { return id; }

        private ViewableView.Field add(Request request) {
            int question = requests.size();
            requests.add(request);
            return new ViewableView.Field("Blind map", "blind-map", null, null, null,
                    PATH + "?run=" + id + "&question=" + question, null, null, null);
        }

        Drawing drawing(int question) throws IOException {
            return question < 0 || question >= requests.size() ? null
                    : requests.get(question).drawing(this, question);
        }

        private String layerUrl(int question, List<String> land, MapViewOperation.Background background) {
            var key = layerDigest(land, background);
            int layer;
            synchronized (layers) {
                layer = layers.computeIfAbsent(key, unused -> question);
            }
            return LAYER_PATH + "?run=" + id + "&layer=" + layer;
        }

        /** Reopens the map so the datasource supplies the layer, including any cached terrain. */
        Layer layer(int layer) throws IOException {
            synchronized (layers) {
                if (!layers.containsValue(layer)) return null;
            }
            return requests.get(layer).layer();
        }

        private static String layerDigest(List<String> land, MapViewOperation.Background background) {
            try {
                var sha = MessageDigest.getInstance("SHA-256");
                for (String shape : land) {
                    sha.update(shape.getBytes(StandardCharsets.UTF_8));
                    sha.update((byte) '\n');
                }
                if (background != null) {
                    sha.update((byte) (background.terrain() ? 1 : 0));
                    sha.update(ByteBuffer.allocate(2 * Integer.BYTES)
                            .putInt(background.width()).putInt(background.height()).array());
                    sha.update(background.url().getBytes(StandardCharsets.UTF_8));
                }
                return HexFormat.of().formatHex(sha.digest());
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException(unavailable);
            }
        }
    }

    private QuizMapClue() { }

    static Offer offer(ViewableSource.OpenMapInput input) {
        var operation = operation(input);
        return operation == null || operation.method().blindExtents().isEmpty()
                ? null : new Offer(operation.field(), operation.method().blindExtents(), operation.method().appearanceOptions(),
                        OpenMapBinding.extent(input.binding(), operation.method().blindExtents()),
                        OpenMapBinding.appearance(input.binding()));
    }

    private static Operation operation(ViewableSource.OpenMapInput input) {
        if (input == null || input.binding().target().fieldPath().isBlank()) return null;
        return new Operation(input.binding().target().fieldPath(),
                OpenMapBinding.resolve(input.model(), input.binding(), Datasources.standard()));
    }

    static Prepared prepare(ViewableStore store, ViewableStore.Address address, Viewable sample,
            Selection selection, SourceRuntimeServices services) throws Exception {
        var input = store.openMapInput(address, sample, address.type(), selection.field());
        var operation = operation(input);
        if (operation == null || !operation.field().equals(selection.field())) {
            throw new IllegalArgumentException("The selected class no longer offers this map field.");
        }
        if (operation.method().blindExtents().stream().noneMatch(extent -> extent.id().equals(selection.extent()))) {
            throw new IllegalArgumentException("Choose an extent supported by the map field.");
        }
        operation.method().appearanceOptions().validate(selection.appearance());
        return new Prepared(store, address, selection, operation.method(), services);
    }

    record Prepared(ViewableStore store, ViewableStore.Address address, Selection selection,
                    MapViewOperation method, SourceRuntimeServices services) {
        String argument(Viewable instance) throws Exception {
            var input = store.openMapInput(address, instance, address.type(), selection.field());
            if (input == null) return null;
            var argument = OpenMapBinding.argument(input.binding(), method, input.fields(), instance.getIdentifier());
            return argument.isBlank() || !method.supportsBlindExtent(argument, selection.extent(), services)
                    ? null : argument;
        }

        ViewableView.Field clue(Run run, String argument) {
            return run.add(new Request(method, argument, selection.extent(), selection.appearance(), services));
        }
    }
}
