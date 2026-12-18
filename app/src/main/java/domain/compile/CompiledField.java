package domain.compile;

import domain.datasource.schema.FieldType;

import domain.compile.filter.WikidataValueFilterOperator;
import domain.config.*;

import java.util.List;

/**
 * Immutable field definition used by runtime planners.
 *
 * <p>Configured names are retained for diagnostics. Resolved names use the
 * actual case-preserving declaration found by the compiler.</p>
 */
public record CompiledField(
        String name,
        FieldType type,
        String configuredEntityClassName,
        String entityDeclarationId,
        String entityClassName,
        FieldCardinality cardinality,
        FieldRenderMode renderMode,
        boolean required,
        FieldExpectation expectation,
        WikidataValueFilterOperator filterOperator,
        Double filterValue,
        EdgeMembershipMode edgeMembership,
        String unit,
        CompiledFieldSource source,
        List<CompiledField> nestedFields) {

    public CompiledField {
        name = clean(name);
        type = type == null ? FieldType.AUTO : type;
        configuredEntityClassName = clean(configuredEntityClassName);
        entityDeclarationId = clean(entityDeclarationId);
        entityClassName = clean(entityClassName);
        cardinality = cardinality == null
                ? FieldCardinality.SINGLE
                : cardinality;
        renderMode = renderMode == null
                ? FieldRenderMode.AUTO
                : renderMode;
        expectation = expectation == null
                ? FieldExpectation.NONE
                : expectation;
        edgeMembership = edgeMembership == null
                ? EdgeMembershipMode.INHERIT
                : edgeMembership;
        unit = clean(unit);
        source = source == null ? CompiledFieldSource.from(null) : source;
        nestedFields = nestedFields == null
                ? List.of()
                : List.copyOf(nestedFields);
    }

    public boolean collection() {
        return cardinality.isCollection();
    }

    public boolean entityReference() {
        return type == FieldType.ENTITY;
    }

    public boolean hasValueFilter() {
        return filterOperator != null && filterValue != null;
    }

    public static CompiledField from(
            GeneratedFieldModel field,
            String resolvedEntityClassName,
            List<CompiledField> nestedFields) {

        return new CompiledField(
                field.name(),
                field.type(),
                field.entityClassName(),
                field.entityDeclarationId(),
                resolvedEntityClassName,
                field.cardinality(),
                field.renderMode(),
                field.required(),
                field.expectation(),
                field.filterOperator(),
                field.filterValue(),
                field.edgeMembership(),
                field.unit(),
                CompiledFieldSource.from(field.mapping()),
                nestedFields);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
