package domain.datasource.api;

import java.util.List;
import java.util.Optional;

/** Provider plugin boundary shared by ModelBuilder, Transform and generation. */
public interface DatasourceProvider {
    String id();
    String displayName();
    List<? extends DatasourceOperation> operations();

    /** Ordinary fields every instance backed by this provider declares. */
    default List<? extends DatasourceInstanceField> instanceFields() {
        return List.of();
    }

    /** Ordinary instance fields contributed only when one operation is configured. */
    default List<? extends DatasourceInstanceField> instanceFields(SourceBinding binding) {
        return List.of();
    }

    /** Every instance field this provider can contribute, including those that depend
     *  on a configured operation; consumers that ask what a field means read this. */
    default List<? extends DatasourceInstanceField> declaredInstanceFields() {
        return instanceFields();
    }

    default Optional<DatasourceOperation> operation(String operationId) {
        return operations().stream()
                .filter(operation -> operation.id().equals(operationId))
                .map(DatasourceOperation.class::cast)
                .findFirst();
    }
}
