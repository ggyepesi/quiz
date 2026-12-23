package domain.datasource.api;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/** A registered card action that maps a saved field value or instance identity. */
public interface MapViewOperation extends DatasourceOperation {
    /** An absent field argument means the method takes the card's saved identifier. */
    default Optional<ParameterDescriptor> fieldArgument() { return Optional.empty(); }

    default String argumentLabel() { return "Saved instance identifier"; }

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
                  List<Feature> context) {
        public Result(String viewBox, Background background, List<String> land, Area area,
                List<Double> point, String course, List<String> outsideFrame, Source source, Source contextSource) {
            this(viewBox, background, land, area, point, course, outsideFrame, source, contextSource, List.of());
        }
    }
}
