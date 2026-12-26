package domain.datasource.api;

import java.util.Collection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** One registry through which applications discover datasource capabilities. */
public final class DatasourceRegistry {
    private final Map<String, DatasourceProvider> providers = new LinkedHashMap<>();

    public DatasourceRegistry(Collection<? extends DatasourceProvider> providers) {
        if (providers != null) {
            for (DatasourceProvider provider : providers) {
                if (provider == null) continue;
                DatasourceProvider previous = this.providers.put(provider.id(), provider);
                if (previous != null) {
                    throw new IllegalArgumentException(
                            "Duplicate datasource provider: " + provider.id());
                }
            }
        }
    }

    public Collection<DatasourceProvider> providers() {
        return java.util.List.copyOf(providers.values());
    }

    public Optional<DatasourceProvider> provider(String id) {
        return Optional.ofNullable(providers.get(id));
    }

    /** A project can add configured operations to an installed provider without
     * publishing them into other projects' registries. */
    public DatasourceRegistry withOperations(String providerId, List<? extends DatasourceOperation> additions) {
        var provider = provider(providerId).orElseThrow(() ->
                new IllegalArgumentException("No datasource provider '" + providerId + "' is installed."));
        var operations = new ArrayList<DatasourceOperation>(provider.operations());
        var ids = new java.util.HashSet<>(operations.stream().map(DatasourceOperation::id).toList());
        for (var operation : additions) {
            if (!ids.add(operation.id())) {
                throw new IllegalArgumentException("Duplicate datasource operation: " + operation.id());
            }
            operations.add(operation);
        }
        var combined = new ArrayList<>(providers.values());
        combined.replaceAll(existing -> existing == provider
                ? new ExtendedProvider(provider, List.copyOf(operations)) : existing);
        return new DatasourceRegistry(combined);
    }

    private record ExtendedProvider(DatasourceProvider base, List<DatasourceOperation> operations)
            implements DatasourceProvider {
        @Override public String id() { return base.id(); }
        @Override public String displayName() { return base.displayName(); }
        @Override public List<? extends DatasourceInstanceField> instanceFields() { return base.instanceFields(); }
        @Override public List<? extends DatasourceInstanceField> instanceFields(SourceBinding binding) {
            return base.instanceFields(binding);
        }
        @Override public List<? extends DatasourceInstanceField> declaredInstanceFields() {
            return base.declaredInstanceFields();
        }
    }

    public <T extends DatasourceOperation> Optional<T> operation(
            String providerId, String operationId, Class<T> type) {
        if (type == null) return Optional.empty();
        return provider(providerId).flatMap(provider -> provider.operation(operationId))
                .filter(type::isInstance).map(type::cast);
    }

    /**
     * The operation, or a failure naming what was asked for.
     *
     * <p>An absent operation is a composition error, not a runtime condition: the
     * registry that a caller was handed either declares it or the application was
     * assembled wrong. Returning empty and letting the caller quietly do nothing is the
     * shape of failure this codebase keeps paying for — a rule that reported "not run",
     * a remap that reported success. Duplicate ids already fail here; a missing one
     * should too.
     */
    public <T extends DatasourceOperation> T require(
            String providerId, String operationId, Class<T> type) {
        return operation(providerId, operationId, type).orElseThrow(
                () -> new IllegalStateException(
                        "No " + (type == null ? "operation" : type.getSimpleName())
                                + " '" + operationId + "' on datasource provider '"
                                + providerId + "'. Registered: " + providers.keySet()));
    }
}
