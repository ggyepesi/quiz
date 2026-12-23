package domain.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceRegistry;

import java.util.List;

/** A model declaration exposing named methods from a registered datasource provider. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record DatasourceClass(String name, String providerId, List<String> methodIds, String importedFrom) {
    /** The model that declares the system datasource classes every project has without importing them. */
    public static final String SYSTEM_MODEL = "Datasources";

    public DatasourceClass {
        name = name == null ? "" : name.trim();
        providerId = providerId == null ? "" : providerId;
        methodIds = methodIds == null ? List.of() : List.copyOf(methodIds);
        importedFrom = importedFrom == null ? "" : importedFrom;
    }

    public DatasourceClass(String name, String providerId, List<String> methodIds) {
        this(name, providerId, methodIds, "");
    }

    public boolean isImported() { return !importedFrom.isBlank(); }

    /** Whether this declaration comes from the system model rather than this project or an import. */
    public boolean isSystem() { return SYSTEM_MODEL.equalsIgnoreCase(importedFrom); }

    public List<Method> methods() { return methodIds.stream().map(id -> new Method(this, id)).toList(); }

    @Override public String toString() { return name; }

    public record Method(DatasourceClass owner, String operationId) {
        public String reference() { return owner.providerId() + "." + operationId; }

        public <T extends DatasourceOperation> T resolve(DatasourceRegistry registry, Class<T> type) {
            return registry.require(owner.providerId(), operationId, type);
        }

        @Override public String toString() { return operationId; }
    }
}
