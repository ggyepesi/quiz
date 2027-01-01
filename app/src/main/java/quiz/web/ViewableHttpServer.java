package quiz.web;

import domain.config.DomainReference;
import domain.config.OpenMapBinding;
import domain.config.DatasourceResultViews;
import domain.datasource.Datasources;
import domain.datasource.MapViews;
import domain.datasource.SettlementMapPoints;
import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.regionmap.OpenMap;
import domain.datasource.regionmap.RegionMapCatalogue;

import dataset.DomainStorage;
import domain.runtime.WikidataDynamicObject;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import domain.group.ViewableGroup;
import domain.workbench.modelbuilder.web.ModelBuilderApi;
import domain.workbench.modelbuilder.web.ModelBuilderAuth;
import objectview.field.FieldPath;
import objectview.media.ImageRef;
import objectview.Viewable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import quiz.QuizInputs;
import quiz.ordering.QuizSort;
import quiz.graph.ConnectionRule;
import quiz.ordering.EqualValuePolicy;
import quiz.ordering.OrderKey;
import quiz.ordering.OrderValueType;
import quiz.ordering.OrderingQuizConfig;
import quiz.ordering.OrderingQuizGenerator;
import quiz.ordering.SortDirection;
import quiz.web.ordering.OrderingQuizView;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * JSON API for browsing instances and playing or configuring quizzes over a {@link ViewableStore}, on the JDK's
 * built-in HTTP server (no extra dependency). Endpoints:
 * <ul>
 *   <li>{@code GET /api/types} — registered type names</li>
 *   <li>{@code GET /api/viewables?type=T} — shallow list ({id,name,type})</li>
 *   <li>{@code GET /api/viewable/{type}/{id}} — full {@link ViewableView}</li>
 * </ul>
 * Responses carry {@code Access-Control-Allow-Origin: *} so the Svelte dev
 * server can call it cross-port.
 */
public class ViewableHttpServer {

    private static final Logger log = LoggerFactory.getLogger(ViewableHttpServer.class);

    private final ViewableStore store;
    private final DomainStorage storage;
    private final ObjectMapper mapper = ViewableJson.mapper();
    private final BlurredImageService blurService;
    private final java.util.concurrent.ExecutorService exec =
            Executors.newCachedThreadPool();
    private final RequestLogFilter logFilter = new RequestLogFilter();
    private final DatasourceRegistry datasources;
    private final SourceRuntimeServices mapServices;
    private HttpServer server;
    private SavedQuizzes savedQuizzes;
    private com.sun.net.httpserver.Authenticator quizAuthors;

    // Domain → its type names, for grouping the client's class list as the number
    // of domains grows. Insertion-ordered; set by the bootstrap from the registry.
    private java.util.List<java.util.Map<String, Object>> domains =
            java.util.List.of();

    public ViewableHttpServer(ViewableStore store) {
        this(store, NaturalEarthData.standard());
    }

    public ViewableHttpServer(ViewableStore store, DomainStorage storage) {
        this(store, NaturalEarthData.in(storage), SettlementMapPoints.bundled(), storage);
    }

    ViewableHttpServer(ViewableStore store, NaturalEarthData mapData) {
        this(store, mapData, SettlementMapPoints.bundled());
    }

    ViewableHttpServer(ViewableStore store, NaturalEarthData mapData, SettlementMapPoints settlementMapPoints) {
        this(store, mapData, settlementMapPoints, DomainStorage.inDefaultLocation());
    }

    private ViewableHttpServer(ViewableStore store, NaturalEarthData mapData, SettlementMapPoints settlementMapPoints,
            DomainStorage storage) {
        this.store = store;
        this.storage = storage;
        this.datasources = Datasources.standard();
        this.mapServices = MapViews.services(mapData, settlementMapPoints, new RegionMapCatalogue.Loader(storage));
        this.blurService = new BlurredImageService(store);
    }

    /** Groups served types by domain ({@code [{name, types:[…]}]}) for /api/domains. */
    public ViewableHttpServer domains(
            java.util.LinkedHashMap<String, java.util.List<String>> byDomain) {
        java.util.List<java.util.Map<String, Object>> out = new java.util.ArrayList<>();
        if (byDomain != null) {
            byDomain.forEach((name, types) -> out.add(
                    java.util.Map.of("name", name, "types", types)));
        }
        this.domains = out;
        return this;
    }

    public ViewableHttpServer savedQuizzes(DomainStorage storage, Map<String, List<String>> classes) {
        return savedQuizzes(storage, classes, new ModelBuilderAuth(true));
    }

    ViewableHttpServer savedQuizzes(DomainStorage storage, Map<String, List<String>> classes,
            com.sun.net.httpserver.Authenticator authors) {
        savedQuizzes = new SavedQuizzes(storage, store, classes, mapServices);
        quizAuthors = authors;
        return this;
    }

    public void printQuizEditorCredentials(PrintStream output) {
        if (quizAuthors instanceof ModelBuilderAuth auth) {
            auth.printQuizEditorCredentials(output);
        }
    }

    public void start(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress(port), 0);
        context("/api/types", this::handleTypes);
        context("/api/domains", this::handleDomains);
        context("/api/viewables", this::handleList);
        context("/api/viewable/", this::handleDetail);
        context("/api/map/", this::handleMap);
        context(ViewableJson.IMAGE_PATH, this::handleImage);
        context("/api/ordering", this::handleOrdering);
        if (savedQuizzes != null) {
            context("/api/quiz-setup", this::handleQuizSetup);
            quizMutation("/api/quiz-setup/save", ex -> handleQuizDefinition(ex, true));
            context("/api/quiz-setup/try", ex -> handleQuizDefinition(ex, false));
            context("/api/saved-quizzes", this::handleSavedQuizzes);
            context("/api/saved-quizzes/play", this::handlePlaySavedQuiz);
            context(QuizMapClue.PATH, this::handleQuizMapClue);
            context(QuizMapClue.LAYER_PATH, this::handleQuizMapLayer);
            context("/api/saved-quizzes/next-node", this::handleNextQuizNode);
            quizMutation("/api/saved-quizzes/delete", this::handleDeleteSavedQuiz);
        }
        context("/api/fields", this::handleFields);
        context("/api/groups", this::handleGroups);
        context("/api/dimensions", this::handleDimensions);
        context("/api/coverage", this::handleCoverage);
        context("/api/missing", this::handleMissing);
        context("/api/chart/", this::handleChart);

        // Model-builder (workbench) endpoints — read-only first slice, gated by
        // a password since they expose the generation model. Auth only on these
        // contexts; the quiz API stays open.
        ModelBuilderApi builder = new ModelBuilderApi(storage);
        com.sun.net.httpserver.Authenticator builderAuth = new ModelBuilderAuth();
        secured("/api/builder/model", builder::handleModel, builderAuth);
        secured("/api/builder/ruletree", builder::handleRuleTree, builderAuth);
        secured("/api/builder/sparql", builder::handleSparqlPreview, builderAuth);

        // Real pool so concurrent clients (e.g. phone + laptop) are handled
        // independently instead of serially on one thread.
        server.setExecutor(exec);
        server.start();
        System.out.println("Viewable API on http://localhost:" + port() + "/api/types");
    }

    // Registers a context with request logging.
    private void context(String path, com.sun.net.httpserver.HttpHandler handler) {
        server.createContext(path, handler).getFilters().add(logFilter);
    }

    private void quizMutation(String path, com.sun.net.httpserver.HttpHandler handler) {
        if (quizAuthors instanceof ModelBuilderAuth auth && !auth.hasPassword()) {
            context(path, exchange -> writeJson(exchange, 503, Map.of("error",
                    "The server has no quiz editor password. Put one in " + ModelBuilderAuth.PASSWORD_FILE
                            + " in the project folder and restart the Java server.")));
            return;
        }
        secured(path, handler, quizAuthors);
    }

    // Registers a context with request logging and an authenticator gate.
    private void secured(
            String path,
            com.sun.net.httpserver.HttpHandler handler,
            com.sun.net.httpserver.Authenticator auth) {
        com.sun.net.httpserver.HttpContext ctx = server.createContext(path, handler);
        ctx.getFilters().add(logFilter);
        ctx.setAuthenticator(auth);
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** The bound port, including the operating-system-selected port after {@code start(0)}.
     *  Exposed so contract tests can exercise the real HTTP boundary without reserving a
     *  fixed port or racing another process. */
    public int port() {
        if (server == null) throw new IllegalStateException("Server has not been started");
        return server.getAddress().getPort();
    }

    /**
     * Which served collection a request means. A bare type name is enough while only one
     * domain serves it; once several do — which is what importing a shared model makes
     * ordinary — the request has to say, and {@code resolve} refuses rather than picking.
     */
    private ViewableStore.Address addressed(HttpExchange ex, String type) {
        String domain = queryParam(ex, "domain");
        if (domain != null && !domain.isBlank()) {
            return new ViewableStore.Address(domain, type);
        }
        return store.addressed(type);
    }

    private void handleTypes(HttpExchange ex) throws IOException {
        writeJson(ex, 200, store.types());
    }

    private void handleDomains(HttpExchange ex) throws IOException {
        writeJson(ex, 200, domains);
    }

    private void handleList(HttpExchange ex) throws IOException {
        String type = queryParam(ex, "type");
        String group = queryParam(ex, "group");   // optional: a dimension bucket fullName

        try {
            ViewableStore.Address listed = addressed(ex, type);
            Collection<Viewable> qs = group == null || group.isBlank()
                    ? store.list(addressed(ex, type))
                    : store.members(addressed(ex, type), group);   // live re-facet: bucket members only
            if (qs == null) {
                writeJson(ex, 404, Map.of("error", "unknown type: " + type));
                return;
            }

            List<ViewableView.Ref> items = new ArrayList<>();
            ViewableJson renderer = store.renderer(listed);
            for (Viewable q : qs) {
                items.add(renderer.servedCardRef(q, store.cardType(listed, q)));
            }
            writeJson(ex, 200, items, listed);
        } catch (Exception e) {
            writeJson(ex, 500, Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    private void handleDetail(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath().substring("/api/viewable/".length());
        int slash = path.indexOf('/');
        if (slash < 0) {
            writeJson(ex, 400, Map.of("error", "expected /api/viewable/{type}/{id}"));
            return;
        }

        String type = urlDecode(path.substring(0, slash));
        String id = urlDecode(path.substring(slash + 1));

        try {
            var address = addressed(ex, type);
            Viewable q = store.get(address, id);
            if (q == null) {
                var location = queryParam(ex, "root") == null ? store.groupLocation(address, id) : null;
                if (location != null) writeJson(ex, 200, location);
                else writeJson(ex, 404, Map.of("error", "not found: " + type + "/" + id));
                return;
            }
            String rootType = queryParam(ex, "root");
            String rootId = queryParam(ex, "rootId");
            // A collection member renders under its collection's config: the chip names
            // the card whose config that is and the path below it.
            var rootAddress = rootType == null || rootId == null ? null : addressed(ex, rootType);
            Viewable root = address != null && rootAddress != null
                    && address.domain().equals(rootAddress.domain()) ? store.get(rootAddress, rootId) : null;
            var renderer = store.renderer(root == null ? address : rootAddress);
            String cardType = store.cardType(address, q);
            if (root == null) {
                var card = renderer.servedCard(q, cardType);
                for (var input : store.openMapInputs(address, q, cardType)) {
                    try {
                        var call = openMapCall(input, q);
                        if (call == null || !call.method().available(call.argument(), mapServices)) continue;
                        card = card.withField(new ViewableView.Field(input.call().name(), "map-action",
                                null, null, null, null, null, null, null));
                    } catch (IOException | IllegalArgumentException | IllegalStateException unavailableMap) {
                        log.warn("Could not find a map for {}: {}", id, unavailableMap.getMessage());
                    }
                }
                writeJson(ex, 200, card, address);
            } else {
                writeJson(ex, 200, renderer.servedMember(q, root, null, queryParam(ex, "path"),
                        cardType, store.cardType(rootAddress, root)), address);
            }
        } catch (Exception e) {
            writeJson(ex, 500, Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    private record MapCall(MapViewOperation method, String argument, ViewableSource.OpenMapInput input) { }

    private MapCall openMapCall(ViewableStore.Address address, Viewable value, String cardType) throws Exception {
        return openMapCall(store.openMapInput(address, value, cardType, null), value);
    }

    private MapCall openMapCall(ViewableSource.OpenMapInput input, Viewable value) {
        if (input == null) return null;
        var method = OpenMapBinding.resolve(input.model(), input.binding(), datasources);
        var argument = OpenMapBinding.argument(input.binding(), method, input.fields(), value.getIdentifier());
        return argument.isBlank() ? null : new MapCall(method, argument, input);
    }

    private List<MapViewOperation.LinkedCard> mapContext(ViewableStore.Address owner, MapCall call) {
        return OpenMapBinding.context(call.input().binding(), call.method(), call.input().fields(), link -> {
            var address = DomainReference.targetOf(link)
                    .map(ref -> new ViewableStore.Address(ref.domainName(), ref.className()))
                    .orElseGet(() -> new ViewableStore.Address(owner.domain(), link.typeName()));
            try {
                var card = store.get(address, link.getIdentifier());
                if (card == null) return null;
                var related = openMapCall(address, card, store.cardType(address, card));
                if (related == null) return null;
                var ref = new MapViewOperation.RecordLink(address.domain(), address.type(), card.getIdentifier());
                return new MapViewOperation.LinkedCard(ref, card.getDisplayName(), related.method(), related.argument());
            } catch (Exception unavailable) {
                log.warn("Could not read the map context card {} / {}: {}",
                        address, link.getIdentifier(), unavailable.getMessage());
                return null;
            }
        });
    }

    private void handleMap(HttpExchange ex) throws IOException {
        if (!"GET".equals(ex.getRequestMethod())) {
            sendStatus(ex, 405);
            return;
        }
        String id = ex.getRequestURI().getPath().substring("/api/map/".length());
        try {
            var address = addressed(ex, queryParam(ex, "type"));
            Viewable value = store.get(address, id);
            var call = value == null ? null : openMapCall(
                    store.openMapInput(address, value, store.cardType(address, value), queryParam(ex, "field")), value);
            if (call == null) {
                writeJson(ex, 404, Map.of("error", "No map available for this card."));
                return;
            }
            var input = call.input();
            var declaration = OpenMapBinding.declaration(input.model(), input.binding());
            String geometryLayer = queryParam(ex, "geometryLayer");
            var method = OpenMapBinding.selectGeometryLayer(call.method(), declaration.geometryLayers(), geometryLayer);
            var extents = method.extents(call.argument(), mapServices);
            String extent = queryParam(ex, "extent");
            if (extent != null && extents.stream().noneMatch(choice -> choice.id().equals(extent))) {
                throw new IllegalArgumentException("Choose an extent available for this map.");
            }
            String selectedExtent = extent == null ? OpenMapBinding.extent(call.input().binding(), extents) : extent;
            var defaults = OpenMapBinding.appearance(call.input().binding());
            String background = queryParam(ex, "background");
            String placeNames = queryParam(ex, "placeNames");
            if (placeNames != null && !List.of("true", "false").contains(placeNames)) {
                throw new IllegalArgumentException("Choose whether to show place names.");
            }
            var appearance = new MapViewOperation.Appearance(background == null ? defaults.background() : background,
                    placeNames == null ? defaults.placeNames() : Boolean.parseBoolean(placeNames), queryParam(ex, "overlay"));
            var map = method.open(call.argument(), selectedExtent, appearance, mapContext(address, call), mapServices);
            if (map == null) {
                writeJson(ex, 404, Map.of("error", geometryLayer == null || geometryLayer.isEmpty()
                        ? "No map available for this card." : "No map is available in this layer for this card."));
                return;
            }
            var config = DatasourceResultViews.read(declaration.owner(), input.call().resultView());
            ObjectNode frame = mapper.valueToTree(map);
            frame.set("extents", mapper.valueToTree(extents));
            frame.put("extent", selectedExtent);
            frame.set("appearanceOptions", mapper.valueToTree(call.method().appearanceOptions()));
            frame.set("appearance", mapper.valueToTree(appearance));
            var overlays = method.overlayChoices();
            if (!overlays.isEmpty()) frame.set("overlayChoices", mapper.valueToTree(overlays));
            if (!declaration.geometryLayers().isEmpty()) {
                frame.set("geometryLayers", mapper.valueToTree(declaration.geometryLayers()));
            }
            if (config != null) {
                var instance = DatasourceResultViews.instance(declaration.owner(), map, ViewableJson.MapDrawing.INSTANCE);
                var presentation = ViewableJson.of(instance, config);
                var drawsMap = presentation.fields().stream().anyMatch(field -> "map-drawing".equals(field.kind()));
                if (!drawsMap) frame = mapper.createObjectNode();
                frame.set("presentation", mapper.valueToTree(presentation));
                writeJson(ex, 200, frame);
                return;
            }
            var record = map.source() == null ? null : map.source().record();
            if (record != null) {
                var link = frame.putObject("sourceCard");
                link.put("type", new ViewableStore.Address(record.domain(), record.type()).toString());
                link.put("id", record.id());
                link.put("name", record.id());
            }
            writeJson(ex, 200, frame);
        } catch (IllegalArgumentException invalid) {
            writeJson(ex, 400, Map.of("error", String.valueOf(invalid.getMessage())));
        } catch (Exception failure) {
            log.warn("Could not open the map for {}: {}", id, failure.getMessage());
            writeJson(ex, 500, Map.of("error", String.valueOf(failure.getMessage())));
        }
    }

    // GET /api/image/{type}/{id}/{field}[/{index}] -> PNG bytes of an
    // ImageRef field (or the index-th ImageRef of a collection field).
    private void handleImage(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getRawPath().substring(ViewableJson.IMAGE_PATH.length());
        String[] parts = path.split("/", 4);
        if (parts.length < 3) {
            sendStatus(ex, 400);
            return;
        }

        String type = urlDecode(parts[0]);
        String id = urlDecode(parts[1]);
        String field = urlDecode(parts[2]);
        Integer index = parts.length >= 4 ? parseIndex(urlDecode(parts[3])) : null;

        try {
            Viewable q = store.get(addressed(ex, type), id);
            Object value = q == null ? null : fieldValue(q, field);
            ImageRef ref = imageRefAt(value, index);

            if (ref == null) {
                sendStatus(ex, 404);
                return;
            }

            byte[] png = ref.pngBytes();
            if (png == null) {
                sendStatus(ex, 404);
                return;
            }

            Headers h = ex.getResponseHeaders();
            h.add("Content-Type", "image/png");
            h.add("Access-Control-Allow-Origin", "*");
            h.add("Cache-Control", "public, max-age=3600");
            ex.sendResponseHeaders(200, png.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(png);
            }
        } catch (Exception e) {
            log.warn("Could not display image {} on {}/{}: {}", field, type, id, e.getMessage());
            log.debug("Image loading details", e);
            sendStatus(ex, 500);
        }
    }

    // GET /api/chart/{type}/{id}/{field} -> the image with its answer text
    // (e.g. the constellation name) mosaicked out. Cached after first build.
    private void handleChart(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath().substring("/api/chart/".length());
        String[] parts = path.split("/", 3);
        if (parts.length < 3) {
            sendStatus(ex, 400);
            return;
        }
        try {
            byte[] img = blurService.blurred(
                    urlDecode(parts[0]), urlDecode(parts[1]), urlDecode(parts[2]));
            if (img == null) {
                sendStatus(ex, 404);
                return;
            }
            Headers h = ex.getResponseHeaders();
            // PNG magic 0x89; otherwise assume the (unblurred) original is JPEG.
            h.add("Content-Type", img.length > 0 && (img[0] & 0xff) == 0x89 ? "image/png" : "image/jpeg");
            h.add("Access-Control-Allow-Origin", "*");
            h.add("Cache-Control", "public, max-age=86400");
            ex.sendResponseHeaders(200, img.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(img);
            }
        } catch (Exception e) {
            log.warn("Could not display chart {}: {}", path, e.getMessage());
            log.debug("Chart loading details", e);
            sendStatus(ex, 500);
        }
    }

    // Build the blurred image in the background, so it's cached by the time the
    // player reaches that question/pair.
    private void prewarm(ViewableView.Field f) {
        if ("image".equals(f.kind())) {
            warm(f.url());
        } else if ("images".equals(f.kind()) && f.values() != null) {
            // A blurred member strip — warm each chart endpoint.
            for (String u : f.values()) {
                warm(u);
            }
        }
    }

    private void warm(String url) {
        if (url != null && url.startsWith("/api/chart/")) {
            exec.submit(() -> blurService.prewarm(url));
        }
    }

    private static Integer parseIndex(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static ImageRef imageRefAt(Object value, Integer index) {
        Object v = value;
        if (index != null) {
            v = null;
            if (value instanceof Collection<?> c) {
                int i = 0;
                for (Object item : c) {
                    if (i++ == index) {
                        v = item;
                        break;
                    }
                }
            }
        }
        return asImageRef(v);
    }

    /** A directly-renderable ImageRef, or a MediaValue rendered on demand — a saved
     *  manual domain's images are metadata-only MediaValues, not live ImagePanes. */
    private static ImageRef asImageRef(Object v) {
        if (v instanceof ImageRef r) {
            return r;
        }
        if (v instanceof objectview.media.MediaValue m
                && m.mediaUrl() != null && !m.mediaUrl().isBlank()) {
            try {
                return new objectview.media.ImagePane(
                        m.mediaLabel(), m.mediaUrl(), null, false, m.mediaSvg(), false);
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    private static Object fieldValue(Viewable q, String fieldName) {
        // A map-held snapshot object and a hand-written bean are one question (#87):
        // FieldSet picks the backing, so this reads the same either way — and a served
        // field that is DECLARED by the schema but not stored (a reference's display
        // name) resolves the way rendering resolves it, instead of coming back null.
        return objectview.field.FieldAccess.getPath(q, fieldName);
    }

    private void sendStatus(HttpExchange ex, int code) throws IOException {
        ex.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        ex.sendResponseHeaders(code, -1);
        ex.close();
    }

    // GET /api/fields?type=T -> [{name, label, kind}] across a sample of the dataset,
    // for the quiz config UI to offer prompt/answer choices.
    private void handleFields(HttpExchange ex) throws IOException {
        String type = queryParam(ex, "type");
        // Optional dotted path: fields available UNDER a reference, e.g.
        // path=namedAfter -> the fields of a constellation's named-after target.
        String path = queryParam(ex, "path");

        try {
            var address = addressed(ex, type);
            Collection<Viewable> qs = store.list(address);
            if (qs == null) {
                writeJson(ex, 404, Map.of("error", "unknown type: " + type));
                return;
            }

            Viewable first = qs.isEmpty() ? null : qs.iterator().next();
            var renderer = store.renderer(address);
            var connections = path == null || path.isBlank()
                    ? renderer.quizConnectionFields(first) : List.<QuizInputs.ConnectionField>of();
            var sortFields = path == null || path.isBlank()
                    ? renderer.quizSortFields(first) : List.<QuizSort.Choice>of();
            List<Map<String, Object>> out = new ArrayList<>();
            boolean withinCollection = renderer.quizCollectionPath(first, FieldPath.parse(path));
            for (var field : renderer.quizFieldChoices(first, path)) {
                String kind = ViewableJson.webKind(field);
                out.add(Map.of("name", field.name(), "label", field.label(), "kind", kind,
                        "collection", withinCollection || field.collection()
                                || field.kind() == objectview.field.FieldKind.COLLECTION,
                        "expandable", field.role() != objectview.field.FieldRole.DISPLAY
                                && ("ref".equals(kind) || "refs".equals(kind)),
                        "connection", ConnectionRule.Kind.RELATION.supports(field),
                        "sharedValueConnection", ConnectionRule.Kind.SHARED_VALUE.supports(field),
                        "sortFields", sortFields.stream().filter(choice ->
                                field.name().equals(FieldPath.parse(choice.field()).first())).toList(),
                        "nestedConnections", connections.stream().filter(choice -> choice.path().size() > 1
                                && field.name().equals(choice.path().first()))
                                .map(choice -> Map.of("name", choice.path().dotted(), "label", choice.label(),
                                        "connection", ConnectionRule.Kind.RELATION.supports(choice.field()),
                                        "sharedValueConnection", ConnectionRule.Kind.SHARED_VALUE.supports(choice.field())))
                                .toList()));
            }
            if (first != null && (path == null || path.isBlank())) {
                for (var input : store.openMapInputs(address, first, address.type())) {
                    var offer = QuizMapClue.offer(input);
                    if (offer != null) {
                        out.add(Map.of("name", offer.field(), "label", offer.field(), "kind", "on-demand",
                                "expandable", false, "mapOptions", offer));
                    }
                }
            }
            writeJson(ex, 200, out);
        } catch (Exception e) {
            writeJson(ex, 500, Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    // GET /api/groups?type=T -> the group tree (or null if the type has none).
    private void handleGroups(HttpExchange ex) throws IOException {
        String type = queryParam(ex, "type");
        try {
            var address = addressed(ex, type);
            var root = store.rootGroup(address);
            writeJson(ex, 200, root == null ? null : GroupNode.of(root, store.list(address).size()), address);
        } catch (Exception e) {
            writeJson(ex, 500, Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    // GET /api/dimensions?type=T -> the DECLARED groupable dimensions [{label,path,kind}]
    // the client offers for live re-faceting (grouping executed on demand).
    private void handleDimensions(HttpExchange ex) throws IOException {
        String type = queryParam(ex, "type");
        try {
            writeJson(ex, 200, store.dimensions(addressed(ex, type)));
        } catch (Exception e) {
            writeJson(ex, 500, Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    // GET /api/coverage?type=T -> per-field coverage [{label,path,present,total}] over
    // the served pool (the first consistency check: present vs. missing per field).
    private void handleCoverage(HttpExchange ex) throws IOException {
        String type = queryParam(ex, "type");
        try {
            writeJson(ex, 200, store.coverage(addressed(ex, type)));
        } catch (Exception e) {
            writeJson(ex, 500, Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    // GET /api/missing?type=T&path=P&limit=N -> members lacking a value at P (the
    // drill-down behind a coverage gap): [{id,name,type}], id is a Q-id to link to WD.
    private void handleMissing(HttpExchange ex) throws IOException {
        String type = queryParam(ex, "type");
        String path = queryParam(ex, "path");
        int limit = intParam(ex, "limit", 200);
        try {
            writeJson(ex, 200, store.missing(addressed(ex, type), path, limit),
                    addressed(ex, type));
        } catch (Exception e) {
            writeJson(ex, 500, Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    private void handleQuizSetup(HttpExchange ex) throws IOException {
        if (!quizMethod(ex, "GET")) return;
        writeJson(ex, 200, savedQuizzes.setup());
    }

    private void handleQuizDefinition(HttpExchange ex, boolean save) throws IOException {
        if (!quizMethod(ex, "POST")) return;
        String contentType = ex.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            writeJson(ex, 415, Map.of("error", "Send the quiz definition as JSON."));
            return;
        }
        try (var body = ex.getRequestBody()) {
            int maximum = 32 * 1024;
            byte[] data = body.readNBytes(maximum + 1);
            if (data.length > maximum) {
                writeJson(ex, 413, Map.of("error", "The quiz definition is too large."));
                return;
            }
            var request = mapper.readValue(data, SavedQuizzes.SaveRequest.class);
            if (save) {
                var saved = savedQuizzes.save(request);
                writeJson(ex, request.original() == null ? 201 : 200, saved);
            } else {
                var trial = savedQuizzes.tryDraft(request);
                writeQuizGame(ex, trial.game(), trial, new ViewableStore.Address(request.domain(), request.quiz().className()));
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            writeJson(ex, 400, Map.of("error", "The quiz definition could not be read."));
        } catch (IllegalArgumentException e) {
            writeJson(ex, 400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            log.warn(save ? "Could not save the quiz." : "Could not start the trial.", e);
            writeJson(ex, 500, Map.of("error", save ? "Could not save the quiz." : "Could not start the trial."));
        }
    }

    private void handleSavedQuizzes(HttpExchange ex) throws IOException {
        if (!quizMethod(ex, "GET")) return;
        try {
            writeJson(ex, 200, savedQuizzes.catalogue());
        } catch (IOException e) {
            writeJson(ex, 500, Map.of("error", "Could not read the saved quizzes."));
        }
    }

    private void handleDeleteSavedQuiz(HttpExchange ex) throws IOException {
        if (!quizMethod(ex, "DELETE")) return;
        try {
            if (savedQuizzes.delete(queryParam(ex, "domain"), queryParam(ex, "name"))) {
                writeJson(ex, 200, Map.of("deleted", true));
            } else {
                writeJson(ex, 404, Map.of("error", "This saved quiz could not be found."));
            }
        } catch (Exception e) {
            writeJson(ex, 500, Map.of("error", "Could not delete the quiz."));
        }
    }

    private void handlePlaySavedQuiz(HttpExchange ex) throws IOException {
        if (!quizMethod(ex, "GET")) return;
        try {
            String domain = queryParam(ex, "domain");
            var quiz = savedQuizzes.find(domain, queryParam(ex, "name"));
            if (quiz == null) {
                writeJson(ex, 404, Map.of("error", "This saved quiz could not be found."));
                return;
            }
            var game = savedQuizzes.play(domain, quiz);
            writeQuizGame(ex, game, game, new ViewableStore.Address(domain, quiz.className()));
        } catch (IllegalArgumentException e) {
            writeJson(ex, 400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            writeJson(ex, 500, Map.of("error", "Could not open the saved quiz."));
        }
    }

    private void handleQuizMapClue(HttpExchange ex) throws IOException {
        if (!quizMethod(ex, "GET")) return;
        try {
            var clue = savedQuizzes.mapClue(queryParam(ex, "run"), intParam(ex, "question", -1));
            if (clue == null) {
                writeJson(ex, 404, Map.of("error", "This map clue is no longer available."));
                return;
            }
            writeJson(ex, 200, clue);
        } catch (IOException | RuntimeException failure) {
            writeJson(ex, 500, Map.of("error", "Could not load the map clue."));
        }
    }

    private void handleQuizMapLayer(HttpExchange ex) throws IOException {
        if (!quizMethod(ex, "GET")) return;
        try {
            var layer = savedQuizzes.mapLayer(queryParam(ex, "run"), intParam(ex, "layer", -1));
            if (layer == null) {
                writeJson(ex, 404, Map.of("error", "This map clue is no longer available."));
                return;
            }
            writeJson(ex, 200, layer);
        } catch (IOException | RuntimeException failure) {
            writeJson(ex, 500, Map.of("error", "Could not load the map clue."));
        }
    }

    private void handleNextQuizNode(HttpExchange ex) throws IOException {
        if (!quizMethod(ex, "POST")) return;
        try (var body = ex.getRequestBody()) {
            int maximum = 32 * 1024;
            byte[] data = body.readNBytes(maximum + 1);
            if (data.length > maximum) {
                writeJson(ex, 413, Map.of("error", "The current path is too long."));
                return;
            }
            writeJson(ex, 200, savedQuizzes.nextNode(mapper.readValue(data, SavedQuizzes.NodeRequest.class)));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            writeJson(ex, 400, Map.of("error", "The current path could not be read."));
        } catch (IllegalArgumentException e) {
            writeJson(ex, 400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            writeJson(ex, 500, Map.of("error", "Could not check the next node."));
        }
    }

    private boolean quizMethod(HttpExchange ex, String method) throws IOException {
        if (method.equals(ex.getRequestMethod())) return true;
        ex.getResponseHeaders().set("Allow", method);
        writeJson(ex, 405, Map.of("error", "Use " + method + " for this action."));
        return false;
    }

    private void writeQuizGame(HttpExchange ex, QuizGame game, Object body, ViewableStore.Address address) throws IOException {
        game.promptFields().forEach(this::prewarm);
        writeJson(ex, 200, body, address);
    }

    // GET /api/ordering?type=&group=&prompt=&answer=&order=&valueType=&n=
    // -> a stateless ordered-card deck. Generated from its URL parameters.
    private void handleOrdering(HttpExchange ex) throws IOException {
        String type = queryParam(ex, "type");
        String group = queryParam(ex, "group");
        List<String> prompt = csv(queryParam(ex, "prompt"));
        List<String> answer = csv(queryParam(ex, "answer"));
        String order = queryParam(ex, "order");
        int n = intParam(ex, "n", 10);

        if (type == null || order == null || order.isBlank()) {
            writeJson(ex, 400, Map.of("error", "need type and order"));
            return;
        }
        try {
            OrderValueType valueType = enumParam(
                    queryParam(ex, "valueType"), OrderValueType.class, OrderValueType.DATE);
            SortDirection direction = enumParam(
                    queryParam(ex, "direction"), SortDirection.class, SortDirection.ASCENDING);
            EqualValuePolicy equality = enumParam(
                    queryParam(ex, "equalValues"), EqualValuePolicy.class,
                    EqualValuePolicy.EQUIVALENT);

            var address = addressed(ex, type);
            Collection<Viewable> members = store.members(address, group);
            if (members == null) {
                writeJson(ex, 404, Map.of("error", "unknown type: " + type));
                return;
            }
            if (members.isEmpty()) {
                String scope = group == null || group.isBlank()
                        ? type : type + " group '" + group + "'";
                writeJson(ex, 400, Map.of("error", "no members found for " + scope));
                return;
            }

            Class<? extends objectview.Viewable> cls = members.stream()
                    .findFirst().map(Viewable::getClass).orElse(Viewable.class);
            objectview.viewconfig.ViewConfig promptView = selectedView(cls, prompt);
            objectview.viewconfig.ViewConfig answerView = selectedView(cls, answer);
            OrderingQuizConfig config = new OrderingQuizConfig(
                    promptView, answerView, new OrderKey(order, valueType),
                    direction, equality);

            OrderingQuizGenerator.GenerationResult generation =
                    OrderingQuizGenerator.generate(members, config);
            List<OrderingQuizGenerator.Item> items =
                    new ArrayList<>(generation.items());
            int total = members.size();
            int matched = generation.matched();
            int missing = generation.missing();
            int invalid = generation.invalid();
            // Missing values and entity-local data errors are skipped. If the
            // configuration produces no usable values at all, still fail the
            // request and include one rejected entity as a diagnostic.
            if (matched == 0) {
                String example = generation.invalidItems().isEmpty()
                        ? ""
                        : "; example invalid item "
                        + invalidItemDescription(generation.invalidItems().getFirst());
                writeJson(ex, 400, Map.of("error",
                        "no usable values for order field '" + order + "' among "
                        + total + " " + type + " (missing=" + missing
                        + ", invalid=" + invalid + ")" + example
                        + " — check the field name and valueType"));
                return;
            }
            java.util.Collections.shuffle(items);
            if (items.size() > Math.max(1, n)) {
                items = new ArrayList<>(items.subList(0, Math.max(1, n)));
            }
            writeJson(ex, 200, new OrderingQuizView(
                    "ORDERING", valueType == OrderValueType.DATE ? "TIMELINE" : "SCALE",
                    type, order, valueType, direction, equality,
                    total, matched, missing, invalid, List.copyOf(items)), address);
        } catch (IllegalArgumentException e) {
            writeJson(ex, 400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            writeJson(ex, 500, Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    private static String invalidItemDescription(
            OrderingQuizGenerator.InvalidItem item) {
        String identity = item.id() != null && !item.id().isBlank()
                ? "'" + item.id() + "'"
                : item.name() != null && !item.name().isBlank()
                ? "'" + item.name() + "'" : "<unknown>";
        return identity + ": " + item.message();
    }

    private static objectview.viewconfig.ViewConfig selectedView(
            Class<? extends objectview.Viewable> cls, List<String> fields) {
        objectview.viewconfig.ViewConfig config =
                objectview.viewconfig.ViewConfig.of(cls);
        config.setAllFields(false);
        for (String field : fields) {
            config.addField(field, objectview.viewconfig.ViewConfig.leaf());
        }
        return config;
    }

    private static <E extends Enum<E>> E enumParam(
            String raw, Class<E> type, E fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Invalid " + type.getSimpleName() + ": " + raw);
        }
    }

    private static List<String> csv(String s) {
        if (s == null || s.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : s.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    private static int intParam(HttpExchange ex, String key, int def) {
        String v = queryParam(ex, key);
        if (v == null) {
            return def;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /**
     * Adds the owning domain to type names and locally served image URLs.
     *
     * <p>Done here, at the wire, and not in {@link ViewableJson}: within a domain a bare
     * type name is exactly right, and threading a domain through view building would put
     * a serving concern into the rendering of every field. What the client needs is an
     * address it can send back, which is a property of the wire.
     */
    private void writeJson(HttpExchange ex, int code, Object body,
            ViewableStore.Address address) throws IOException {
        if (address == null || address.domain().isBlank()) {
            writeJson(ex, code, body);
            return;
        }
        JsonNode tree = mapper.valueToTree(body);
        qualifyAddresses(tree, address.domain());
        writeJson(ex, code, tree);
    }

    private static void qualifyAddresses(JsonNode node, String domain) {
        if (node instanceof ObjectNode object) {
            JsonNode type = object.get("type");
            if (type != null && type.isTextual() && !type.asText().isBlank()
                    && type.asText().indexOf(ViewableStore.Address.SEPARATOR) < 0) {
                object.put("type", new ViewableStore.Address(domain, type.asText()).toString());
            }
            String kind = object.path("kind").asText();
            object.fields().forEachRemaining(field -> {
                boolean image = switch (field.getKey()) {
                    case "thumb", "images", "optionImages" -> true;
                    case "url" -> "image".equals(kind);
                    case "values" -> "images".equals(kind);
                    default -> false;
                };
                if (image) field.setValue(qualifyImageUrls(field.getValue(), domain));
                else qualifyAddresses(field.getValue(), domain);
            });
        } else if (node.isArray()) {
            node.forEach(child -> qualifyAddresses(child, domain));
        }
    }

    private static JsonNode qualifyImageUrls(JsonNode node, String domain) {
        if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) array.set(i, qualifyImageUrls(array.get(i), domain));
        } else if (node.isTextual()) {
            String url = node.asText();
            if (!url.startsWith(ViewableJson.IMAGE_PATH)) return node;
            int typeStart = ViewableJson.IMAGE_PATH.length();
            int typeEnd = url.indexOf('/', typeStart);
            if (typeEnd < 0) return node;
            String type = urlDecode(url.substring(typeStart, typeEnd));
            if (type.indexOf(ViewableStore.Address.SEPARATOR) < 0) {
                var address = new ViewableStore.Address(domain, type);
                return TextNode.valueOf(ViewableJson.IMAGE_PATH
                        + URLEncoder.encode(address.toString(), StandardCharsets.UTF_8) + url.substring(typeEnd));
            }
        }
        return node;
    }

    private void writeJson(HttpExchange ex, int code, Object body) throws IOException {
        byte[] bytes = mapper.writeValueAsBytes(body);
        Headers h = ex.getResponseHeaders();
        h.add("Content-Type", "application/json; charset=utf-8");
        h.add("Access-Control-Allow-Origin", "*");
        // Dynamic data (esp. each fresh quiz) must not be cached.
        h.add("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String queryParam(HttpExchange ex, String key) {
        String query = ex.getRequestURI().getRawQuery();
        if (query == null) {
            return null;
        }
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(key)) {
                return urlDecode(part.substring(eq + 1));
            }
        }
        return null;
    }

    private static String urlDecode(String s) {
        return URLDecoder.decode(s, StandardCharsets.UTF_8);
    }
}
