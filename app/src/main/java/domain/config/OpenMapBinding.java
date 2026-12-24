package domain.config;

import com.fasterxml.jackson.databind.JsonNode;
import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.MapGeometryLayers;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.schema.FieldType;
import wikidata.MonolingualTextCodec;
import objectview.Viewable;
import objectview.field.FieldSet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;

/** Model bindings and shared inputs for maps opened from cards or used in quizzes. */
public final class OpenMapBinding {
    private OpenMapBinding() { }

    public record Call(SourceBinding binding, JsonNode resultView) {
        public String name() { return binding.target().fieldPath(); }
    }

    /** The configured on-demand map fields and their result presentation. */
    public static List<Call> calls(GeneratedProjectModel project, GeneratedClassModel owner) {
        if (owner == null) return List.of();
        var calls = new ArrayList<Call>();
        for (var field : OnDemandFields.declared(project, owner)) {
            if (field.type() != FieldType.MAP_VIEW) continue;
            var binding = OnDemandFields.binding(field);
            if (binding != null) calls.add(new Call(binding, field.resultView()));
        }
        return List.copyOf(calls);
    }

    /** The configured field determines the argument in both the desktop and web map. */
    public static String argument(SourceBinding binding, MapViewOperation method, FieldSet fields, String identifier) {
        var parameter = method.fieldArgument().orElse(null);
        Object value = parameter == null ? identifier : fields.read(binding.recipe().parameter(parameter.key()));
        return value instanceof String text ? MonolingualTextCodec.text(text) : "";
    }

    public static MapViewOperation.Appearance appearance(SourceBinding binding) {
        return new MapViewOperation.Appearance(binding.recipe().parameter(MapViewOperation.BACKGROUND),
                Boolean.parseBoolean(binding.recipe().parameter(MapViewOperation.PLACE_NAMES)));
    }

    public static String extent(SourceBinding binding, List<MapViewOperation.Extent> choices) {
        String configured = binding.recipe().parameter(MapViewOperation.EXTENT);
        return choices.stream().filter(choice -> choice.id().equals(configured)).map(MapViewOperation.Extent::id)
                .findFirst().orElseGet(() -> choices.isEmpty() ? "" : choices.getFirst().id());
    }

    /** Resolves the configured saved reference fields in order, through the caller's card catalogue. */
    public static List<MapViewOperation.LinkedCard> context(SourceBinding binding, MapViewOperation method,
            FieldSet fields, Function<Viewable, MapViewOperation.LinkedCard> resolve) {
        var links = new LinkedHashMap<MapViewOperation.RecordLink, MapViewOperation.LinkedCard>();
        for (var parameter : method.contextArguments()) {
            String field = binding.recipe().parameter(parameter.key());
            if (field.isBlank()) continue;
            Object value = fields.read(field);
            Collection<?> targets = value instanceof Collection<?> values ? values
                    : value instanceof Viewable card ? List.of(card) : List.of();
            for (var target : targets) {
                if (!(target instanceof Viewable reference)) continue;
                var card = resolve.apply(reference);
                if (card != null) links.putIfAbsent(card.card(), card);
            }
        }
        return List.copyOf(links.values());
    }

    public static DatasourceClass.Method declaration(GeneratedProjectModel project, SourceBinding binding) {
        return ModelSourceExecutionPlan.declaration(project, binding.recipe());
    }

    public static MapViewOperation resolve(GeneratedProjectModel project, SourceBinding binding,
                                           DatasourceRegistry registry) {
        if (ModelSourceExecutionPlan.resolve(project, binding, registry) instanceof MapViewOperation method) {
            return method;
        }
        throw new IllegalArgumentException("Choose a datasource method that returns a map view.");
    }

    /** Applies a temporary choice from the owning method's declared geometry layers. */
    public static MapViewOperation selectGeometryLayer(MapViewOperation method,
            List<MapGeometryLayers.Layer> layers, String resource) {
        if (resource == null || resource.isEmpty()) return method;
        var choice = layers.stream().filter(layer -> layer.resource().equals(resource)).findFirst();
        if (method instanceof MapViewOperation.Layered factory && choice.isPresent()) {
            return factory.withGeometryLayers(List.of(choice.get()));
        }
        throw new IllegalArgumentException("Choose a geometry layer declared for this map.");
    }

    static void validateInputs(GeneratedProjectModel project, GeneratedClassModel clazz,
            SourceBinding binding, MapViewOperation method) {
        method.fieldArgument().ifPresent(argument -> {
            if (!textFields(project, clazz).contains(binding.recipe().parameter(argument.key()))) {
                throw new IllegalArgumentException("Choose a single text field for " + argument.label() + ".");
            }
        });
        for (var argument : method.contextArguments()) {
            String name = binding.recipe().parameter(argument.key());
            if (!name.isBlank() && !referenceFields(project, clazz).contains(name)) {
                throw new IllegalArgumentException("Choose a field of saved links for " + argument.label() + ".");
            }
        }
        binding.recipe().validate(method, binding.target().scope());
        method.appearanceOptions().validate(appearance(binding));
    }

    public static List<String> referenceFields(GeneratedProjectModel project, GeneratedClassModel clazz) {
        if (clazz == null) return List.of();
        return clazz.effectiveFields(project).stream()
                .filter(field -> field.type() == FieldType.ENTITY && !field.entityClassName().isBlank())
                .map(GeneratedFieldModel::name).toList();
    }

    public static List<String> textFields(GeneratedProjectModel project, GeneratedClassModel clazz) {
        if (clazz == null) return List.of();
        return clazz.effectiveFields(project).stream()
                .filter(field -> field != null && (field.type() == FieldType.STRING || field.type() == FieldType.TEXT)
                        && field.cardinality() == FieldCardinality.SINGLE)
                .map(GeneratedFieldModel::name).toList();
    }
}
