package quiz.web;

import domain.config.OpenMapBinding;
import domain.datasource.Datasources;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRuntimeServices;
import objectview.Viewable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Explicitly selected map clue. The usual quiz field picker needs no action fields. */
final class QuizMapClue {
    record Selection(String field, String extent) { }
    record Offer(String field, List<MapViewOperation.Extent> extents) { }
    private record Operation(String field, MapViewOperation method) { }
    static final String PATH = "/api/saved-quizzes/map-clue";
    static final String LAND_PATH = "/api/saved-quizzes/map-land";

    /**
     * The browser receives drawing primitives only. Browsable map metadata stays on the server.
     * {@code land} is the URL of the run's background layer, so questions sharing one frame share it.
     */
    record Drawing(String viewBox, String land, Shape feature) { }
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

    private record Request(MapViewOperation method, String argument, String extent,
                           SourceRuntimeServices services) {
        Drawing drawing(Run run, int question) throws IOException {
            var map = method.openBlind(argument, extent, services);
            if (map == null) return null;
            var feature = Shape.of(map);
            return feature == null ? null
                    : new Drawing(map.viewBox(), run.landUrl(question, land(map)), feature);
        }

        /** Shapes are ordered by their own outline, so a shape's position never names its source record. */
        List<String> land() throws IOException {
            var map = method.openBlind(argument, extent, services);
            return map == null ? null : land(map);
        }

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

        private String landUrl(int question, List<String> land) {
            int layer;
            synchronized (layers) {
                layer = layers.computeIfAbsent(digest(land), unused -> question);
            }
            return LAND_PATH + "?run=" + id + "&layer=" + layer;
        }

        /** Redraws a served layer's background instead of retaining every background of every run. */
        List<String> land(int layer) throws IOException {
            synchronized (layers) {
                if (!layers.containsValue(layer)) return null;
            }
            return requests.get(layer).land();
        }

        private static String digest(List<String> land) {
            try {
                var sha = MessageDigest.getInstance("SHA-256");
                for (String shape : land) {
                    sha.update(shape.getBytes(StandardCharsets.UTF_8));
                    sha.update((byte) '\n');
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
                ? null : new Offer(operation.field(), operation.method().blindExtents());
    }

    private static Operation operation(ViewableSource.OpenMapInput input) {
        if (input == null || input.binding().target().fieldPath().isBlank()) return null;
        return new Operation(input.binding().target().fieldPath(),
                OpenMapBinding.resolve(input.model(), input.binding(), Datasources.standard()));
    }

    static Prepared prepare(ViewableStore store, ViewableStore.Address address, Viewable sample,
            Selection selection, SourceRuntimeServices services) throws Exception {
        var input = store.openMapInput(address, sample, address.type());
        var operation = operation(input);
        if (operation == null || !operation.field().equals(selection.field())) {
            throw new IllegalArgumentException("The selected class no longer offers this map field.");
        }
        if (operation.method().blindExtents().stream().noneMatch(extent -> extent.id().equals(selection.extent()))) {
            throw new IllegalArgumentException("Choose an extent supported by the map field.");
        }
        return new Prepared(store, address, selection, operation.method(), services);
    }

    record Prepared(ViewableStore store, ViewableStore.Address address, Selection selection,
                    MapViewOperation method, SourceRuntimeServices services) {
        String argument(Viewable instance) throws Exception {
            var input = store.openMapInput(address, instance, address.type());
            if (input == null) return null;
            var argument = OpenMapBinding.argument(input.binding(), method, input.fields(), instance.getIdentifier());
            return argument.isBlank() || !method.supportsBlindExtent(argument, selection.extent(), services)
                    ? null : argument;
        }

        ViewableView.Field clue(Run run, String argument) {
            return run.add(new Request(method, argument, selection.extent(), services));
        }
    }
}
