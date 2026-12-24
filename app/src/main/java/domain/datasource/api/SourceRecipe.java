package domain.datasource.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Durable configuration of one operation offered by a domain.datasource.
 *
 * <p>The catalogue describes what may be configured; a recipe records one choice:
 * provider + operation + normalized parameters. Scope belongs to the place which binds
 * the recipe (class population, class names, field value, evidence), not to this value,
 * so the same contract works throughout ModelBuilder and Transform without importing
 * either application's model.
 *
 * <p>The provider and operation identify a registered operation and, where the model
 * declares it, its datasource method. The recipe contains only the call arguments.
 */
public record SourceRecipe(
        String providerId,
        String operationId,
        Map<String, String> parameters) {

    public SourceRecipe {
        providerId = cleanRequired(providerId, "provider id");
        operationId = cleanRequired(operationId, "operation id");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        if (parameters != null) {
            parameters.forEach((key, value) -> {
                if (key != null && !key.isBlank()) {
                    copy.put(key.trim(), value == null ? "" : value.trim());
                }
            });
        }
        parameters = Map.copyOf(copy);
    }

    public String parameter(String name) {
        return parameters.getOrDefault(name, "");
    }

    /** Resolve the configured offering, failing with the registry's diagnostic. */
    public DatasourceOperation resolve(DatasourceRegistry registry) {
        return resolve(registry, null);
    }

    /** Checks the arguments and slot after the operation has been resolved. */
    public DatasourceOperation validate(DatasourceOperation operation, BindingScope expectedScope) {
        for (ParameterDescriptor parameter : operation.parameters()) {
            String value = parameter.effectiveValue(parameter(parameter.key()));
            if (parameter.required() && value.isBlank()) {
                throw new IllegalArgumentException("Datasource recipe " + providerId + "."
                        + operationId + " requires parameter '" + parameter.key() + "'");
            }
            if (!value.isBlank() && parameter.kind() == ParameterDescriptor.Kind.CHOICE
                    && !parameter.options().isEmpty()
                    && !parameter.options().contains(value)) {
                throw new IllegalArgumentException("Datasource recipe " + providerId + "."
                        + operationId + " has unknown " + parameter.key() + ": " + value);
            }
        }
        if (expectedScope != null && operation.scope() != expectedScope) {
            throw new IllegalArgumentException(
                    "Datasource recipe " + providerId + "." + operationId
                            + " has scope " + operation.scope() + ", not "
                            + expectedScope);
        }
        return operation;
    }

    /** Resolve and verify that this recipe is being attached at the right scope. */
    public DatasourceOperation resolve(DatasourceRegistry registry, BindingScope expectedScope) {
        if (registry == null) {
            throw new IllegalArgumentException("Datasource registry is required");
        }
        return validate(registry.require(providerId, operationId, DatasourceOperation.class), expectedScope);
    }

    private static String cleanRequired(String value, String what) {
        String clean = value == null ? "" : value.trim();
        if (clean.isEmpty()) throw new IllegalArgumentException(what + " is required");
        return clean;
    }
}
