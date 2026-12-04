package domain.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.datasource.schema.FieldType;

/**
 * Declares that each instance of a class is a group whose members are held by one
 * ordinary collection field.
 *
 * <p>This is presentation structure on the class, not a population producer: the
 * class may still be generated from a source, graph, aggregate or transformation in
 * the usual way. Consumers adapt the same instances to {@code ViewableGroup}; they do
 * not infer group semantics from a class name or from a field that happens to be a
 * collection.
 */
public record GroupClassSpec(String membersField,
                             @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean directInstancesOnly) {
    public GroupClassSpec(String membersField) {
        this(membersField, false);
    }

    public GroupClassSpec {
        membersField = clean(membersField);
        if (membersField.isBlank()) {
            throw new IllegalArgumentException("A group members field is required");
        }
    }

    public static boolean acceptsMembersField(GeneratedFieldModel field) {
        return field != null && acceptsMembersDefinition(field.definition());
    }

    public static boolean acceptsMembersDefinition(FieldDefinition field) {
        return field != null && field.type() == FieldType.ENTITY
                && field.cardinality() == FieldCardinality.COLLECTION
                && !field.entityClassName().isBlank();
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
