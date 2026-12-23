package domain.config;

import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.schema.FieldType;

import java.util.List;

/** The recipe in a class's existing source bindings that supplies its Open map action. */
public final class OpenMapBinding {
    private OpenMapBinding() { }

    public static SourceBinding of(GeneratedClassModel clazz) {
        return ClassSourceBindings.binding(clazz, SourceBindingSlot.OPEN_MAP);
    }

    public static SourceBinding bind(GeneratedClassModel clazz, SourceRecipe recipe) {
        return new SourceBinding(SourceBindingTarget.openMap(clazz.className(), clazz.declarationId()), recipe);
    }

    public static void replace(GeneratedClassModel clazz, SourceBinding binding) {
        clazz.sourceBindings().removeIf(source -> source.target().slot() == SourceBindingSlot.OPEN_MAP);
        if (binding != null) clazz.sourceBindings().add(binding);
    }

    public static DatasourceClass.Method declaration(GeneratedProjectModel project, SourceBinding binding) {
        var recipe = binding.recipe();
        return project.datasourceMethod(recipe.providerId(), recipe.operationId());
    }

    private static DatasourceClass.Method requireDeclaration(GeneratedProjectModel project, SourceBinding binding) {
        var method = declaration(project, binding);
        if (method == null) {
            throw new IllegalArgumentException("No datasource class declares "
                    + binding.recipe().providerId() + "." + binding.recipe().operationId() + " in "
                    + project.name() + ". Add the method to its datasource class in the Datasources model.");
        }
        return method;
    }

    public static MapViewOperation resolve(GeneratedProjectModel project, SourceBinding binding,
                                           DatasourceRegistry registry) {
        requireDeclaration(project, binding);
        if (binding.resolve(registry) instanceof MapViewOperation method) return method;
        throw new IllegalArgumentException("Choose a datasource method that returns a map view.");
    }

    public static void validate(GeneratedProjectModel project, GeneratedClassModel clazz, SourceBinding binding,
                                DatasourceRegistry registry) {
        var method = requireDeclaration(project, binding).resolve(registry, MapViewOperation.class);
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
        binding.resolve(registry);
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
