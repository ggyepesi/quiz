package domain.config;

import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.ModelConfigurationReference;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.schema.FieldType;

import java.util.ArrayList;
import java.util.List;

/** One model-aware check between a datasource operation and the field it fills. */
public final class FieldSourceCompatibility {
    private FieldSourceCompatibility() { }

    public static void requireCompatible(
            GeneratedProjectModel project, SourceExecutionPlan plan) {
        if (plan == null) return;
        for (SourceExecutionPlan.Step step : plan.steps()) {
            requireCompatible(project, step.binding(), step.operation());
        }
    }

    public static void requireCompatible(GeneratedProjectModel project,
            SourceBinding binding, DatasourceOperation operation) {
        if (binding == null || operation == null || !fillsField(binding)) return;
        GeneratedFieldModel field = OwnedFieldSources.declaredField(project,
                binding.target().className(), binding.target().fieldPath());
        if (field == null) {
            throw new IllegalArgumentException("Datasource operation targets unknown field "
                    + displayTarget(binding));
        }
        requireCompatible(binding, operation, field.type(),
                field.cardinality().isCollection());
        requireModelFieldInputs(project, binding, operation);
    }

    /** Resolve the same field inputs that the configuration tree records as dependencies. */
    public static void requireModelFieldInputs(GeneratedProjectModel project,
            SourceBinding binding, DatasourceOperation operation) {
        for (ModelConfigurationReference input : operation.modelFieldInputs(binding)) {
            String className = input.className();
            String path = input.fieldPath();
            var inputField = ConfigurationReferenceInventory.resolveField(project, className, path);
            if (inputField == null) {
                throw new IllegalArgumentException(input.role() + " '" + className + "." + path
                        + "' does not exist.");
            }
            boolean ownerImage = operation.parameters().stream().anyMatch(parameter ->
                    parameter.key().equals(input.fieldParameterKey())
                    && parameter.kind() == ParameterDescriptor.Kind.OWNER_IMAGE_FIELD);
            if (ownerImage && inputField.type() != FieldType.IMAGE) {
                throw new IllegalArgumentException(input.role() + " must hold an image.");
            }
            if (className.equals(binding.target().className()) && path.equals(binding.target().fieldPath())) {
                throw new IllegalArgumentException(input.role() + " must name another field.");
            }
        }
    }

    /**
     * The same check against a field shape that is not stored yet: an editor applying a
     * new type and a source together checks the source against the type being applied.
     */
    public static void requireCompatible(SourceBinding binding,
            DatasourceOperation operation, FieldType fieldType,
            boolean fieldCollection) {
        if (binding == null || operation == null || !fillsField(binding)) return;
        String incompatible = operation.outputSchema().incompatibility(
                fieldType, fieldCollection);
        if (!incompatible.isBlank()) {
            throw new IllegalArgumentException("Datasource operation "
                    + binding.recipe().providerId() + "."
                    + binding.recipe().operationId() + " cannot fill "
                    + displayTarget(binding) + ": " + incompatible);
        }
    }

    /**
     * The same check over the stored bindings, reported instead of thrown, so the model's
     * problem list names a mismatch before Generate refuses it. A binding whose operation
     * the registry cannot resolve is left to plan compilation, which names why.
     */
    public static List<FieldSourceBindings.ConfigurationProblem> problems(
            GeneratedProjectModel project, domain.datasource.api.DatasourceRegistry registry) {
        if (project == null || registry == null) return List.of();
        var resolve = ModelSourceExecutionPlan.resolver(project, registry);
        List<FieldSourceBindings.ConfigurationProblem> problems = new ArrayList<>();
        for (SourceBinding binding : FieldSourceBindings.collect(project)) {
            if (binding == null || !fillsField(binding)) continue;
            DatasourceOperation operation;
            try {
                operation = resolve.apply(binding);
            } catch (IllegalArgumentException | IllegalStateException unresolved) {
                continue;
            }
            try {
                requireCompatible(project, binding, operation);
            } catch (IllegalArgumentException incompatible) {
                problems.add(new FieldSourceBindings.ConfigurationProblem(
                        displayTarget(binding), incompatible.getMessage()));
            }
        }
        return List.copyOf(problems);
    }

    /** A saved binding in the wrong slot is an error, even if its output type would fit. */
    public static List<FieldSourceBindings.ConfigurationProblem> placementProblems(
            GeneratedProjectModel project, DatasourceRegistry registry) {
        List<FieldSourceBindings.ConfigurationProblem> problems = new ArrayList<>();
        for (SourceBinding binding : FieldSourceBindings.collect(project)) {
            if (!binding.target().slot().suppliesFieldValues()) continue;
            var operation = registry.provider(binding.recipe().providerId())
                    .flatMap(provider -> provider.operation(binding.recipe().operationId())).orElse(null);
            if (operation == null || operation.scope() != binding.target().scope()) continue;
            String problem = ModelSourceExecutionPlan.declarationProblem(project, binding, operation);
            if (problem.isEmpty()) problem = binding.fieldValueSlotProblem(operation.effect(binding));
            if (!problem.isEmpty()) {
                problems.add(new FieldSourceBindings.ConfigurationProblem(displayTarget(binding), problem));
            }
        }
        return List.copyOf(problems);
    }

    private static boolean fillsField(SourceBinding binding) {
        return binding.target().slot().suppliesFieldValues()
                || binding.target().slot() == domain.datasource.api.SourceBindingSlot.ON_DEMAND;
    }

    private static String displayTarget(SourceBinding binding) {
        String target = binding.target().className() + "." + binding.target().fieldPath();
        return binding.target().contextual() ? target + " at "
                + binding.target().contextClassName() + "."
                + binding.target().contextFieldPath() : target;
    }
}
