package domain.transform.ui;

import objectview.field.FieldKind;
import objectview.field.FieldRef;
import domain.config.FieldCardinality;
import domain.config.FieldDefinition;
import domain.config.FieldRenderMode;
import domain.datasource.schema.FieldType;

/** Adapts the shared producer-neutral field definition to the runtime schema. */
public final class FieldDefinitions {
    private FieldDefinitions() {}

    public static FieldRef toFieldRef(FieldDefinition definition) {
        if (definition == null) return null;
        boolean collection = definition.cardinality().isCollection();
        boolean reference = definition.type() == FieldType.ENTITY;
        FieldKind valueKind = switch (definition.type()) {
            case BOOLEAN -> FieldKind.BOOLEAN;
            case NUMBER, DATE -> FieldKind.ORDERED;
            case STRING, TEXT, MAP_VIEW -> FieldKind.TEXT;
            case IMAGE -> FieldKind.MEDIA;
            case ENTITY -> FieldKind.REFERENCE;
            case AUTO -> FieldKind.UNKNOWN;
        };
        FieldKind kind = collection ? FieldKind.COLLECTION
                : reference ? FieldKind.REFERENCE : valueKind;
        String scalarLabel = switch (definition.type()) {
            case BOOLEAN -> "Boolean";
            case NUMBER -> "Number";
            case DATE -> "Date";
            case STRING -> "String";
            case TEXT -> "Text";
            case IMAGE -> "ImagePane";
            case MAP_VIEW -> definition.type().toString();
            case ENTITY -> definition.entityClassName().isBlank()
                    ? "Viewable" : definition.entityClassName();
            case AUTO -> "Object";
        };
        String label = collection ? "Collection<" + scalarLabel + ">" : scalarLabel;
        var field = FieldRef.described(definition.name(), kind, valueKind, label,
                reference, collection,
                reference ? definition.entityClassName() : null,
                false, false, false, false, "", false);
        return FieldRef.withHiddenByDefault(
                definition.renderMode().describe(field, field.role()), definition.hiddenByDefault());
    }

    public static FieldDefinition fromFieldRef(FieldRef field) {
        if (field == null) return null;
        FieldType type = field.reference() ? FieldType.ENTITY
                : switch (field.valueKind()) {
                    case BOOLEAN -> FieldType.BOOLEAN;
                    case ORDERED -> orderedType(field.typeLabel());
                    case TEXT -> textType(field.typeLabel());
                    case MEDIA -> FieldType.IMAGE;
                    case REFERENCE -> FieldType.ENTITY;
                    case COLLECTION, UNKNOWN -> FieldType.AUTO;
                };
        FieldCardinality cardinality = !field.mapKeyType().isBlank() ? FieldCardinality.MAP
                : field.collection() ? FieldCardinality.COLLECTION : FieldCardinality.SINGLE;
        FieldRenderMode render = field.opensWithOwner() ? FieldRenderMode.INLINE_DETAILS
                : field.inline() || field.embedded() ? FieldRenderMode.INLINE
                : field.annotatedReference() || field.reference()
                ? FieldRenderMode.REFERENCE : FieldRenderMode.AUTO;
        return new FieldDefinition(field.name(), type,
                field.targetType(), cardinality, render, false, field.hiddenByDefault());
    }

    private static FieldType orderedType(String label) {
        String value = label == null ? "" : label.toLowerCase(java.util.Locale.ROOT);
        return value.contains("date") || value.contains("year")
                ? FieldType.DATE : FieldType.NUMBER;
    }

    private static FieldType textType(String label) {
        if (FieldType.MAP_VIEW.toString().equals(label)) return FieldType.MAP_VIEW;
        return label != null && label.toLowerCase(java.util.Locale.ROOT).contains("text")
                ? FieldType.TEXT : FieldType.STRING;
    }
}
