package domain.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import domain.datasource.Datasources;
import domain.datasource.api.MapViewOperation;
import objectview.field.FieldKind;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import objectview.plan.TypeShape;
import objectview.plan.ViewConfigDesugar;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.ViewConfigJsonIO;

import java.util.List;

/** The datasource class's instance fields, projected into ObjectView. */
public final class DatasourceResultViews {
    private DatasourceResultViews() { }

    public static FieldSchema schema(DatasourceClass declaration) {
        List<FieldRef> fields = declaration.instanceFields(Datasources.standard()).stream()
                .map(DatasourceResultViews::field).toList();
        return () -> fields;
    }

    public static ViewConfig read(DatasourceClass declaration, JsonNode saved) {
        var config = ViewConfigJsonIO.fromTree(saved);
        return config == null ? null : ViewConfigDesugar.preparedView(config, shape(declaration));
    }

    /** A result view saves the actual field ticks and presentation, independent of renderer state. */
    public static JsonNode write(DatasourceClass declaration, ViewConfig config) {
        var saved = ViewConfigJsonIO.toTree(ViewConfigDesugar.preparedView(config, shape(declaration)));
        omitRuntimeFlags(saved);
        return saved;
    }

    private static TypeShape shape(DatasourceClass declaration) {
        var schema = schema(declaration);
        return TypeShape.ofType(declaration.name(), type -> declaration.name().equals(type) ? schema : null);
    }

    private static void omitRuntimeFlags(JsonNode node) {
        if (!(node instanceof ObjectNode config)) return;
        config.remove(List.of("allFields", "allMinorFields", "addListener"));
        config.path("fields").forEach(DatasourceResultViews::omitRuntimeFlags);
        config.path("rememberedFields").forEach(DatasourceResultViews::omitRuntimeFlags);
    }

    private static FieldRef field(MapViewOperation.InstanceField field) {
        var kind = switch (field.kind()) {
            case IMAGE -> FieldKind.MEDIA;
            case NUMBER -> FieldKind.ORDERED;
            case LINK, TEXT -> FieldKind.TEXT;
        };
        return FieldRef.of(field.name(), kind, field.kind().typeLabel(), false, false, false,
                false, field.kind() == MapViewOperation.ResultFieldKind.LINK, "", false);
    }
}
