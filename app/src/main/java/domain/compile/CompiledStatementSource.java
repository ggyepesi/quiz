package domain.compile;

import domain.config.LinkPopulationBound;
import domain.config.StatementClassSource;
import domain.config.StatementMapFields;
import wikidata.QualifierCondition;
import java.util.List;

/**
 * Immutable and class-name-resolved source of a statement class.
 */
public record CompiledStatementSource(
        String configuredSourceClassName,
        String sourceClassId,
        String sourceClassName,
        String propertyPid,
        String propertyLabel,
        QualifierCondition qualifierCondition,
        List<String> excludedTypeQids,
        String subjectField,
        domain.config.EntityBound subjectBound,
        domain.config.EntityBound objectBound,
        domain.config.EntityBound discoveryObjectBound,
        String valueField,
        String valueSelectionId,
        String valueSelectionName,
        String propertyRoleField,
        List<StatementClassSource.PropertyRole> propertyRoles,
        LinkPopulationBound.Publication linkPopulation,
        StatementMapFields maps) {

    public CompiledStatementSource {
        configuredSourceClassName = clean(configuredSourceClassName);
        sourceClassId = clean(sourceClassId);
        sourceClassName = clean(sourceClassName);
        propertyPid = clean(propertyPid);
        propertyLabel = clean(propertyLabel);
        excludedTypeQids = List.copyOf(excludedTypeQids);
        subjectField = clean(subjectField);
        subjectBound = subjectBound == null
                ? domain.config.EntityBound.unbounded() : subjectBound;
        objectBound = objectBound == null
                ? domain.config.EntityBound.unbounded() : objectBound;
        discoveryObjectBound = discoveryObjectBound == null
                ? domain.config.EntityBound.unbounded() : discoveryObjectBound;
        valueField = clean(valueField);
        valueSelectionId = clean(valueSelectionId);
        valueSelectionName = clean(valueSelectionName);
        propertyRoleField = clean(propertyRoleField);
        propertyRoles = propertyRoles == null ? List.of() : List.copyOf(propertyRoles);
    }

    public boolean hasValueSelection() {
        return !valueSelectionName.isBlank();
    }

    /** A statement class is defined by its PROPERTY; the source class is optional
     *  (blank => the reify discovers its subjects). Matches the editable model's
     *  StatementClassSource.isConfigured(). */
    public boolean configured() {
        return propertyPid.matches("(?i)P\\d+");
    }

    public boolean hasSourceClass() {
        return !sourceClassName.isBlank();
    }

    public String displayProperty() {
        return wikidata.LabelledId.display(propertyLabel, propertyPid);
    }

    /**
     * @param subjectField the field that plays the subject role, resolved ONCE at
     *                     compile — see StatementFieldSemantics
     * @param valueField the field that plays the value role, resolved ONCE at compile
     *                   from the explicit value role
     *                   ({@code StatementFieldSemantics.statementValueFieldName}), so
     *                   the reify reads it here instead of re-deriving it. Blank when
     *                   the class has no value field (a validation warning).
     */
    public static CompiledStatementSource from(
            StatementClassSource source,
            String resolvedClassName,
            String subjectField,
            String valueField,
            LinkPopulationBound.Publication linkPopulation, StatementMapFields maps) {
        if (source == null) {
            return null;
        }
        return new CompiledStatementSource(
                source.sourceClassName(),
                source.sourceClassId(),
                resolvedClassName,
                source.propertyPid(),
                source.propertyLabel(),
                source.qualifierCondition(),
                source.excludedTypeQids(),
                subjectField,
                source.subjectBound(),
                source.objectBound(),
                source.discoveryObjectBound(),
                valueField,
                source.valueSelectionId(),
                source.valueSelectionName(),
                source.propertyRoleField(),
                source.propertyRoles(),
                linkPopulation, maps);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
