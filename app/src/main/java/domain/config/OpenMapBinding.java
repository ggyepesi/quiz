package domain.config;

import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.schema.FieldType;
import wikidata.MonolingualTextCodec;
import objectview.Viewable;
import objectview.field.FieldSet;
import objectview.field.ViewableContractFieldSet;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;

/** The recipe in a class's existing source bindings that supplies its Open map action. */
public final class OpenMapBinding {
    private OpenMapBinding() { }

    public static SourceBinding of(GeneratedClassModel clazz) {
        return ClassSourceBindings.binding(clazz, SourceBindingSlot.OPEN_MAP);
    }

    public static SourceBinding bind(GeneratedClassModel clazz, SourceRecipe recipe) {
        return bind(clazz, "", recipe);
    }

    public static SourceBinding bind(GeneratedClassModel clazz, String fieldName, SourceRecipe recipe) {
        return new SourceBinding(SourceBindingTarget.openMap(clazz.className(), clazz.declarationId(), fieldName), recipe);
    }

    /** The configured field determines the argument in both the desktop and web map. */
    public static String argument(SourceBinding binding, MapViewOperation method, FieldSet fields, String identifier) {
        var parameter = method.fieldArgument().orElse(null);
        Object value = parameter == null ? identifier : fields.read(binding.recipe().parameter(parameter.key()));
        return value instanceof String text ? MonolingualTextCodec.text(text) : "";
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

    public static void replace(GeneratedClassModel clazz, SourceBinding binding) {
        var previous = of(clazz);
        if (previous == null || binding == null
                || !previous.recipe().providerId().equals(binding.recipe().providerId())
                || !previous.recipe().operationId().equals(binding.recipe().operationId())) {
            clazz.openMapView(null);
        }
        clazz.sourceBindings().removeIf(source -> source.target().slot() == SourceBindingSlot.OPEN_MAP);
        if (binding != null) clazz.sourceBindings().add(binding);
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

    public static void validate(GeneratedProjectModel project, GeneratedClassModel clazz, SourceBinding binding,
                                DatasourceRegistry registry) {
        String fieldName = binding.target().fieldPath();
        if (!fieldName.isBlank()) {
            if (!javax.lang.model.SourceVersion.isIdentifier(fieldName)
                    || javax.lang.model.SourceVersion.isKeyword(fieldName)) {
                throw new IllegalArgumentException("Enter a field name such as openMap.");
            }
            if (clazz.effectiveFields(project).stream().anyMatch(field -> field.name().equals(fieldName))
                    || ViewableContractFieldSet.fieldRefs().stream().anyMatch(field -> field.name().equals(fieldName))) {
                throw new IllegalArgumentException("The class already has a field named " + fieldName + ".");
            }
        }
        var declaration = declaration(project, binding);
        if (declaration == null) {
            throw new IllegalArgumentException(ModelSourceExecutionPlan.missingDeclaration(project, binding));
        }
        var method = declaration.resolve(registry, MapViewOperation.class);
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
