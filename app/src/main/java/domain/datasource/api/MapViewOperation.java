package domain.datasource.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/** A registered map factory for a saved field value or instance identity. */
public interface MapViewOperation extends DatasourceOperation {
    /** Map factories that take their geometry sources from the datasource declaration. */
    interface Layered extends MapViewOperation {
        Layered withGeometryLayers(List<MapGeometryLayers.Layer> layers);
    }

    String BACKGROUND = "background";
    String PLACE_NAMES = "placeNames";
    String EXTENT = "extent";
    /** An absent field argument means the method takes the card's saved identifier. */
    default Optional<ParameterDescriptor> fieldArgument() { return Optional.empty(); }

    /** Name of the value passed to the factory, independent of the recipe's field-binding key. */
    default String argumentName() {
        return fieldArgument().map(ParameterDescriptor::key).orElse("id");
    }

    default String argumentLabel() { return "Saved instance identifier"; }

    @Override default Optional<MethodDeclaration> methodDeclaration() {
        var arguments = new ArrayList<MethodArgument>();
        arguments.add(fieldArgument().map(parameter -> MethodArgument.parameter("Text", argumentName(), parameter))
                .orElseGet(() -> new MethodArgument("Text", argumentName(), argumentLabel(), "", false)));
        for (var context : contextArguments()) {
            arguments.add(MethodArgument.parameter("List<Link>", context.key(), context));
        }
        for (var parameter : renderingParameters()) {
            arguments.add(MethodArgument.parameter(parameter.kind() == ParameterDescriptor.Kind.BOOLEAN
                    ? "Boolean" : "Text", parameter.key(), parameter));
        }
        return Optional.of(new MethodDeclaration(id(), SourceBindingSlot.ON_DEMAND, arguments));
    }

    @Override default BindingScope scope() { return BindingScope.ON_DEMAND_FIELD; }

    /** Optional saved reference fields to draw in the same frame as the main feature. */
    default List<ParameterDescriptor> contextArguments() { return List.of(); }

    @Override default List<ParameterDescriptor> parameters() {
        return Stream.of(fieldArgument().stream(), contextArguments().stream(), renderingParameters().stream())
                .flatMap(stream -> stream).toList();
    }

    private List<ParameterDescriptor> renderingParameters() {
        var choices = blindExtents();
        if (choices.isEmpty()) return appearanceOptions().parameters();
        var parameters = new ArrayList<ParameterDescriptor>();
        parameters.add(new ParameterDescriptor(EXTENT, "Default extent", ParameterDescriptor.Kind.CHOICE, false,
                choices.getFirst().id(), choices.stream().map(Extent::id).toList(), "The frame used when the map first opens."));
        parameters.addAll(appearanceOptions().parameters());
        return parameters;
    }

    @Override default SourceValueSchema outputSchema() {
        return new SourceValueSchema(SourceValueKind.MAP_VIEW, false, "");
    }

    /** A local availability check. Geometry is opened by the explicit card action. */
    default boolean available(String argument, SourceRuntimeServices services) throws IOException { return true; }

    Result open(String argument, SourceRuntimeServices services) throws IOException;

    default Result open(String argument, List<LinkedCard> context, SourceRuntimeServices services) throws IOException {
        return open(argument, services);
    }

    /** A stable configured extent and its caption. */
    record Extent(String id, String label) { }

    record BackgroundChoice(String id, String label) {
        @Override public String toString() { return label; }
    }

    record OverlayChoice(String id, String label, String scale, String sourceUrl) {
        @Override public String toString() { return scale.isEmpty() ? label : label + " · " + scale; }
    }

    record Appearance(String background, boolean placeNames, String overlay) {
        public static final String PLAIN = "plain";
        public static final Appearance DEFAULT = new Appearance(PLAIN, false);

        public Appearance(String background, boolean placeNames) {
            this(background, placeNames, "");
        }

        public Appearance {
            if (background == null || background.isBlank()) background = PLAIN;
            if (overlay == null) overlay = "";
        }
    }

    /** Choices offered by the method in the map field and quiz editors. */
    record AppearanceOptions(List<BackgroundChoice> backgrounds, boolean placeNames) {
        public AppearanceOptions { backgrounds = List.copyOf(backgrounds); }

        List<ParameterDescriptor> parameters() {
            var parameters = new ArrayList<ParameterDescriptor>();
            if (!backgrounds.isEmpty()) parameters.add(new ParameterDescriptor(BACKGROUND, "Background",
                    ParameterDescriptor.Kind.CHOICE, false, Appearance.PLAIN,
                    backgrounds.stream().map(BackgroundChoice::id).toList(), "The initial map background."));
            if (placeNames) parameters.add(new ParameterDescriptor(PLACE_NAMES, "Place names",
                    ParameterDescriptor.Kind.BOOLEAN, false, "false", List.of(), "Show city and town names on the map."));
            return parameters;
        }

        public void validate(Appearance appearance) {
            if (!Appearance.PLAIN.equals(appearance.background())
                    && backgrounds.stream().noneMatch(choice -> choice.id().equals(appearance.background()))) {
                throw new IllegalArgumentException("Choose a background supported by the map field.");
            }
            if (appearance.placeNames() && !placeNames) {
                throw new IllegalArgumentException("The map field does not offer place names.");
            }
        }
    }

    default AppearanceOptions appearanceOptions() { return new AppearanceOptions(List.of(), false); }

    /** Optional datasets that can be drawn over the selected feature. */
    default List<OverlayChoice> overlayChoices() { return List.of(); }

    /** Extents the map can show for this instance. An empty list means the ordinary map frame. */
    default List<Extent> extents(String argument, SourceRuntimeServices services) throws IOException {
        return List.of();
    }

    /** Supported blind clue choices. A method opts in after supplying suitable geometry. */
    default List<Extent> blindExtents() { return List.of(); }

    default boolean supportsBlindExtent(String argument, String extent, SourceRuntimeServices services)
            throws IOException {
        return blindExtents().stream().anyMatch(choice -> choice.id().equals(extent))
                && extents(argument, services).stream().anyMatch(choice -> choice.id().equals(extent));
    }

    /** A named frame. The empty key opens the ordinary card map. */
    default Result open(String argument, String extent, SourceRuntimeServices services) throws IOException {
        return extent.isBlank() ? open(argument, services) : null;
    }

    /** Opens the requested frame and appearance for either browsing or a quiz clue. */
    default Result open(String argument, String extent, Appearance appearance, List<LinkedCard> context,
            SourceRuntimeServices services) throws IOException {
        appearanceOptions().validate(appearance);
        if (!appearance.overlay().isEmpty()) throw new IllegalArgumentException("The map field does not offer overlays.");
        return extent.isBlank() && !context.isEmpty() ? open(argument, context, services)
                : open(argument, extent, services);
    }

    /** Opens the geometry of a blind clue. Providers that supply place names exclude answer labels here. */
    default Result openBlindMap(String argument, String extent, Appearance appearance, SourceRuntimeServices services)
            throws IOException {
        return open(argument, extent, new Appearance(appearance.background(), false), List.of(), services);
    }

    enum ResultFieldKind {
        IMAGE("Image"), TEXT("Text"), NUMBER("Number"), LINK("Link");

        private final String typeLabel;

        ResultFieldKind(String typeLabel) { this.typeLabel = typeLabel; }

        public String typeLabel() { return typeLabel; }
    }

    /** Fields a factory can populate on its datasource instance. */
    record InstanceField(String name, ResultFieldKind kind) { }

    default List<InstanceField> instanceFields() {
        return List.of(new InstanceField("map", ResultFieldKind.IMAGE),
                new InstanceField("source", ResultFieldKind.LINK));
    }

    /** A label positioned in the selected map frame. */
    record Label(String text, double x, double y) { }

    /** The saved target card and its own configured map call. */
    record LinkedCard(RecordLink card, String name, MapViewOperation method, String argument) { }

    record Feature(RecordLink card, String name, String outline, List<Double> point,
                   String viewBox, Source source) { }

    record Background(String url, int width, int height, boolean terrain) {
        public Background(String url, int width, int height) { this(url, width, height, false); }
    }

    record Overlay(Background drawing, Source source) { }

    record Area(String fillPath, String boundaryPath) { }

    record RecordLink(String domain, String type, String id) { }

    record Source(String label, String url, RecordLink record) { }

    record Result(String viewBox, Background background, List<String> land, Area area,
                  List<Double> point, String course, List<String> outsideFrame, Source source, Source contextSource,
                  List<Feature> context,
                  Map<String, Object> values,
                  List<Label> labels, List<Label> placeLabels, Overlay overlay, String geometryLayer) {
        public Result {
            values = Map.copyOf(values);
            labels = List.copyOf(labels);
            placeLabels = List.copyOf(placeLabels);
        }

        public Result(String viewBox, Background background, List<String> land, Area area,
                      List<Double> point, String course, List<String> outsideFrame, Source source, Source contextSource,
                      List<Feature> context, Map<String, Object> values, List<Label> labels, List<Label> placeLabels) {
            this(viewBox, background, land, area, point, course, outsideFrame, source, contextSource, context,
                    values, labels, placeLabels, null, null);
        }

        public Result(String viewBox, Background background, List<String> land, Area area,
                List<Double> point, String course, List<String> outsideFrame, Source source, Source contextSource,
                List<Feature> context) {
            this(viewBox, background, land, area, point, course, outsideFrame, source, contextSource,
                    context, Map.of(), List.of(), List.of());
        }

        public Result(String viewBox, Background background, List<String> land, Area area,
                List<Double> point, String course, List<String> outsideFrame, Source source, Source contextSource) {
            this(viewBox, background, land, area, point, course, outsideFrame, source, contextSource, List.of());
        }

        public Result withInstanceFields(Map<String, Object> values, List<Label> labels) {
            return withInstanceFields(values, labels, List.of());
        }

        public Result withInstanceFields(Map<String, Object> values, List<Label> labels, List<Label> placeLabels) {
            return new Result(viewBox, background, land, area, point, course, outsideFrame, source,
                    contextSource, context, values, labels, placeLabels, overlay, geometryLayer);
        }

        /** The value the method supplied for one of its declared instance fields. */
        public Object instanceValue(String name) { return values.get(name); }
    }
}
