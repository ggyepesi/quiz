package domain.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.MapGeometryLayers;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRecipe;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A model declaration exposing named methods from a registered datasource provider. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record DatasourceClass(String name, String providerId, List<String> methodIds, String importedFrom,
                              List<String> instanceFieldIds, @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean system,
                              Map<String, List<MapGeometryLayers.Layer>> geometryLayers) {
    /** The model that declares the system datasource classes every project has without importing them. */
    public static final String SYSTEM_MODEL = "Datasources";

    public DatasourceClass {
        name = name == null ? "" : name.trim();
        providerId = providerId == null ? "" : providerId;
        methodIds = methodIds == null ? List.of() : List.copyOf(methodIds);
        importedFrom = importedFrom == null ? "" : importedFrom;
        instanceFieldIds = instanceFieldIds == null ? List.of() : List.copyOf(instanceFieldIds);
        var ordered = new LinkedHashMap<String, List<MapGeometryLayers.Layer>>();
        if (geometryLayers != null) {
            for (var entry : geometryLayers.entrySet()) {
                if (!methodIds.contains(entry.getKey())) {
                    throw new IllegalArgumentException("Geometry layers must name a declared method: " + entry.getKey());
                }
                if (!entry.getValue().isEmpty()) ordered.put(entry.getKey(), MapGeometryLayers.ordered(entry.getValue()));
            }
        }
        geometryLayers = Map.copyOf(ordered);
    }

    public DatasourceClass(String name, String providerId, List<String> methodIds) {
        this(name, providerId, methodIds, "", List.of());
    }

    public DatasourceClass(String name, String providerId, List<String> methodIds, String importedFrom,
                           List<String> instanceFieldIds) {
        this(name, providerId, methodIds, importedFrom, instanceFieldIds, false, Map.of());
    }

    public boolean isImported() { return !importedFrom.isBlank(); }

    /** Whether this declaration comes from the system model rather than this project or an import. */
    public boolean isSystem() { return system; }

    public List<Method> methods() { return methodIds.stream().map(id -> new Method(this, id)).toList(); }

    public DatasourceClass importedFrom(String model) {
        return new DatasourceClass(name, providerId, methodIds, model, instanceFieldIds, false, geometryLayers);
    }

    DatasourceClass fromSystemModel(String model) {
        return new DatasourceClass(name, providerId, methodIds, model, instanceFieldIds, true, geometryLayers);
    }

    public List<MapViewOperation.InstanceField> availableInstanceFields(DatasourceRegistry registry) {
        return methodIds.stream().flatMap(id -> registry.operation(providerId, id, MapViewOperation.class).stream())
                .flatMap(method -> method.instanceFields().stream()).distinct().toList();
    }

    public List<MapViewOperation.InstanceField> instanceFields(DatasourceRegistry registry) {
        var available = availableInstanceFields(registry);
        return instanceFieldIds.stream().flatMap(name -> available.stream().filter(field -> field.name().equals(name)))
                .toList();
    }

    @Override public String toString() { return name; }

    public record Method(DatasourceClass owner, String operationId) {
        public String reference() { return owner.providerId() + "." + operationId; }

        public List<MapGeometryLayers.Layer> geometryLayers() {
            return owner.geometryLayers().getOrDefault(operationId, List.of());
        }

        public SourceRecipe recipe(Map<String, String> arguments) {
            return new SourceRecipe(owner.providerId(), operationId, arguments);
        }

        DatasourceOperation resolve(DatasourceRegistry registry, SourceRecipe recipe) {
            var operation = resolve(registry, DatasourceOperation.class);
            if (!(operation instanceof MapGeometryLayers.FromMethod input)) return operation;
            String method = input.geometryMethod(recipe);
            var layers = owner.geometryLayers().getOrDefault(method, List.of());
            if (layers.isEmpty()) {
                throw new IllegalArgumentException("Declare geometry layers on " + owner.name() + "." + method + ".");
            }
            return input.withGeometryLayers(layers);
        }

        public <T extends DatasourceOperation> T resolve(DatasourceRegistry registry, Class<T> type) {
            T operation = registry.require(owner.providerId(), operationId, type);
            var layers = geometryLayers();
            if (operation instanceof MapViewOperation.Layered factory) {
                return type.cast(factory.withGeometryLayers(layers));
            }
            if (!layers.isEmpty()) throw new IllegalArgumentException("This method does not accept geometry layers.");
            return operation;
        }

        @Override public String toString() { return operationId; }
    }
}
