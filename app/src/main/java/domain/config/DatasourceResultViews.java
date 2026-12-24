package domain.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import domain.datasource.Datasources;
import domain.datasource.api.MapViewOperation;
import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.field.DynamicFields;
import objectview.field.FieldKind;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import objectview.plan.TypeShape;
import objectview.plan.ViewConfigDesugar;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.ViewConfigJsonIO;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    /** The same result record for a Swing map pane and an interactive web drawing. */
    public static Viewable instance(DatasourceClass declaration, MapViewOperation.Result result, Object drawing) {
        var schema = schema(declaration);
        var values = new LinkedHashMap<String, Object>();
        for (var field : schema.fields()) {
            Object value = field.name().equals("map") ? drawing : result.instanceValue(field.name());
            if (value != null) values.put(field.name(), value);
        }
        return new ResultInstance(declaration.name(), schema, Map.copyOf(values));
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
