package domain.config;

import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;

import java.util.LinkedHashMap;
import java.util.List;

/** An authored field whose source runs when its consumer requests the value. */
public final class OnDemandFields {
    private OnDemandFields() { }

    public static boolean isOnDemand(GeneratedFieldModel field) {
        return field != null && field.mapping().productionKind() == FieldProductionKind.ON_DEMAND;
    }

    public static SourceBinding binding(GeneratedFieldModel field) {
        return isOnDemand(field) ? field.sourceBindings().stream()
                .filter(source -> source.target().slot() == SourceBindingSlot.ON_DEMAND).findFirst().orElse(null) : null;
    }

    public static List<GeneratedFieldModel> declared(GeneratedProjectModel project, GeneratedClassModel owner) {
        return owner == null ? List.of() : owner.effectiveFields(project).stream()
                .filter(OnDemandFields::isOnDemand).toList();
    }

    public static SourceBinding bind(GeneratedProjectModel project, GeneratedClassModel owner,
            GeneratedFieldModel field, SourceRecipe recipe, DatasourceRegistry registry) {
        var target = SourceBindingTarget.onDemand(owner.className(), owner.declarationId(), field.name());
        var operation = ModelSourceExecutionPlan.resolve(project, new SourceBinding(target, recipe), registry);
        var parameters = new LinkedHashMap<String, String>();
        for (var parameter : operation.parameters()) {
            String value = recipe.parameter(parameter.key());
            if (parameter.required() || !parameter.usesDefault(value)) parameters.put(parameter.key(), value);
        }
        return new SourceBinding(target, new SourceRecipe(recipe.providerId(), recipe.operationId(), parameters));
    }

    public static void validate(GeneratedProjectModel project, GeneratedClassModel owner,
            GeneratedFieldModel field, SourceBinding binding, DatasourceRegistry registry) {
        if (binding == null) throw new IllegalArgumentException("Choose a datasource method for this on-demand field.");
        if (field.isNameField() || field.required()) {
            throw new IllegalArgumentException("An on-demand field cannot be the name or a required saved value.");
        }
        if (!binding.target().className().equals(owner.className()) || !binding.target().fieldPath().equals(field.name())) {
            throw new IllegalArgumentException("Bind the datasource method to this field.");
        }
        if (field.sourceBindings().size() > 1 || field.fallbackMapping() != null
                || field.wikipediaCategoryRule() != null || !field.mapping().propertyPid().isBlank()) {
            throw new IllegalArgumentException("An on-demand field must have a single on-demand source.");
        }
        var operation = ModelSourceExecutionPlan.resolve(project, binding, registry);
        FieldSourceCompatibility.requireCompatible(binding, operation, field.type(), field.collection());
        FieldSourceCompatibility.requireModelFieldInputs(project, binding, operation);
        if (operation instanceof MapViewOperation method) OpenMapBinding.validateInputs(project, owner, binding, method);
    }
}
