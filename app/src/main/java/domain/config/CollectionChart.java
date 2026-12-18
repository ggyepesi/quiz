package domain.config;

import domain.datasource.schema.FieldType;

import java.util.List;

/** Optional card presentation of a collection of records. */
public record CollectionChart(String labelField, String leftField, String rightField, String unit) {
    public CollectionChart {
        labelField = clean(labelField);
        leftField = clean(leftField);
        rightField = clean(rightField);
        unit = clean(unit);
    }

    public static boolean supports(FieldDefinition field) {
        return field.type() == FieldType.ENTITY && field.cardinality() == FieldCardinality.COLLECTION
                && !field.entityClassName().isBlank();
    }

    public static boolean labelCandidate(GeneratedFieldModel field) {
        return !field.collection() && switch (field.type()) {
            case STRING, TEXT, ENTITY, NUMBER, DATE, BOOLEAN -> true;
            default -> false;
        };
    }

    public static boolean numberCandidate(GeneratedFieldModel field) {
        return !field.collection() && field.type() == FieldType.NUMBER;
    }

    public static List<GeneratedFieldModel> memberFields(GeneratedProjectModel model, String memberClass) {
        var target = model == null ? null : model.findClass(memberClass);
        return target == null ? List.of() : target.effectiveFields(model);
    }

    public String problem(FieldDefinition collection, List<GeneratedFieldModel> memberFields) {
        if (!supports(collection)) return "A collection chart needs a list of instances of a declared class.";
        if (memberFields.stream().filter(CollectionChart::labelCandidate)
                .noneMatch(field -> labelField.equals(field.name()))) {
            return "Choose a single-valued label field of the collection's member class.";
        }
        var numbers = memberFields.stream().filter(CollectionChart::numberCandidate)
                .map(GeneratedFieldModel::name).toList();
        if (leftField.equals(rightField) || !numbers.contains(leftField) || !numbers.contains(rightField)) {
            return "Choose two different single-valued Number fields for the collection chart.";
        }
        return null;
    }

    private static String clean(String value) { return value == null ? "" : value.strip(); }
}
