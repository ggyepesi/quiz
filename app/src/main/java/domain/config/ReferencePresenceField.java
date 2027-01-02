package domain.config;

import domain.datasource.schema.FieldType;

import java.util.List;

/** Selectable inputs of a Boolean that reports the presence of a reference. */
public final class ReferencePresenceField {
    private ReferencePresenceField() { }

    public static List<String> sources(GeneratedProjectModel model, GeneratedClassModel owner) {
        if (owner == null || model == null) return List.of();
        return owner.effectiveFields(model).stream().filter(field -> field.type() == FieldType.ENTITY)
                .filter(field -> !field.unclassedEntity()).map(GeneratedFieldModel::name).distinct().toList();
    }
}
