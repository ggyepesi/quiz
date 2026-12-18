package domain.config;

import domain.datasource.schema.FieldType;
import objectview.field.FieldRef;
import objectview.field.FieldRole;

public enum FieldRenderMode {
    AUTO,
    INLINE,
    INLINE_DETAILS,
    REFERENCE,
    WITH_SOURCES;

    public boolean inline() { return this == INLINE || this == INLINE_DETAILS; }

    public boolean opensWithOwner() { return this == INLINE_DETAILS; }

    public static boolean supportsTextSources(FieldDefinition field) {
        return field.type() == FieldType.STRING
                && field.cardinality() == FieldCardinality.COLLECTION;
    }

    public FieldRef describe(FieldRef field, FieldRole role) {
        return FieldRef.described(field.name(), field.label(), role,
                field.kind(), field.valueKind(), field.typeLabel(), field.reference(),
                field.collection(), field.targetType(), field.structural(), field.minor(),
                inline() && !field.reference(), inline() && field.reference(),
                field.link(), field.linkText(), this == REFERENCE, opensWithOwner());
    }

    @Override
    public String toString() {
        return switch (this) {
            case AUTO -> "Auto";
            case INLINE -> "Inline";
            case INLINE_DETAILS -> "Inline details";
            case REFERENCE -> "Reference";
            case WITH_SOURCES -> "With sources";
        };
    }
}
