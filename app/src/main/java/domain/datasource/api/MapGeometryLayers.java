package domain.datasource.api;

import java.net.URI;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/** Geometry sources and the common priority rule for resolving an exact source identity. */
public final class MapGeometryLayers {
    private MapGeometryLayers() { }

    /** A datasource operation whose recipe selects another declared method's layers. */
    public interface FromMethod extends DatasourceOperation {
        String geometryMethod(SourceRecipe recipe);
        DatasourceOperation withGeometryLayers(List<Layer> layers);
    }

    public record Layer(int priority, String name, String resource, String sourceUrl) {
        public Layer {
            if (priority < 1 || name == null || name.isBlank() || resource == null || resource.isBlank()) {
                throw new IllegalArgumentException("Enter a positive priority, layer name and resource.");
            }
            URI source = URI.create(sourceUrl == null ? "" : sourceUrl.strip());
            if (source.getHost() == null || !"https".equalsIgnoreCase(source.getScheme())) {
                throw new IllegalArgumentException("Enter an HTTPS source link for " + name + ".");
            }
            name = name.strip();
            resource = resource.strip();
            sourceUrl = source.toString();
        }

    }

    public record Match<T>(Layer layer, T geometry) { }

    public static List<Layer> ordered(List<Layer> layers) {
        var ordered = layers.stream().sorted(Comparator.comparingInt(Layer::priority)).toList();
        if (ordered.stream().map(Layer::resource).distinct().count() != ordered.size()) {
            throw new IllegalArgumentException("Declare each geometry resource once per method.");
        }
        return ordered;
    }

    /** Reads layers in priority order, stopping at the first priority with any matches. */
    public static <T> Match<T> match(List<Layer> ordered, Function<Layer, T> lookup) {
        Match<T> match = null;
        for (var layer : ordered) {
            if (match != null && layer.priority() > match.layer().priority()) break;
            T geometry = lookup.apply(layer);
            if (geometry == null) continue;
            if (match != null) return null;
            match = new Match<>(layer, geometry);
        }
        return match;
    }
}
