package domain.datasource.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/** A registered card action that maps a saved field value or instance identity. */
public interface MapViewOperation extends DatasourceOperation {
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
        return Optional.of(new MethodDeclaration(id(), SourceBindingSlot.OPEN_MAP, arguments));
    }

    @Override default BindingScope scope() { return BindingScope.CLASS_ACTION; }

    /** Optional saved reference fields to draw in the same frame as the main feature. */
    default List<ParameterDescriptor> contextArguments() { return List.of(); }

    @Override default List<ParameterDescriptor> parameters() {
        return Stream.concat(fieldArgument().stream(), contextArguments().stream()).toList();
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

    /** Provides the geometry and an answer-free background for an opted-in blind extent. */
    default Result openBlind(String argument, String extent, SourceRuntimeServices services) throws IOException {
        return open(argument, extent, services);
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

    /** A label in the selected map frame. A blind clue never paints these labels. */
    record Label(String text, double x, double y) { }

    /** The saved target card and its own configured map call. */
    record LinkedCard(RecordLink card, String name, MapViewOperation method, String argument) { }

    record Feature(RecordLink card, String name, String outline, List<Double> point,
                   String viewBox, Source source) { }

    record Background(String url, int width, int height) { }

    record Area(String fillPath, String boundaryPath) { }

    record RecordLink(String domain, String type, String id) { }

    record Source(String label, String url, RecordLink record) { }

    record Result(String viewBox, Background background, List<String> land, Area area,
                  List<Double> point, String course, List<String> outsideFrame, Source source, Source contextSource,
                  List<Feature> context,
                  Map<String, Object> values,
                  List<Label> labels) {
        public Result {
            values = Map.copyOf(values);
            labels = List.copyOf(labels);
        }

        public Result(String viewBox, Background background, List<String> land, Area area,
                List<Double> point, String course, List<String> outsideFrame, Source source, Source contextSource,
                List<Feature> context) {
            this(viewBox, background, land, area, point, course, outsideFrame, source, contextSource,
                    context, Map.of(), List.of());
        }

        public Result(String viewBox, Background background, List<String> land, Area area,
                List<Double> point, String course, List<String> outsideFrame, Source source, Source contextSource) {
            this(viewBox, background, land, area, point, course, outsideFrame, source, contextSource, List.of());
        }

        public Result withInstanceFields(Map<String, Object> values, List<Label> labels) {
            return new Result(viewBox, background, land, area, point, course, outsideFrame, source,
                    contextSource, context, values, labels);
        }

        /** The value the method supplied for one of its declared instance fields. */
        public Object instanceValue(String name) { return values.get(name); }
    }
}
