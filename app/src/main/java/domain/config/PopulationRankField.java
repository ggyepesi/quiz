package domain.config;

import domain.datasource.schema.FieldType;

import java.util.List;

/** The measure used for a field that shows a card's position in its class. */
public final class PopulationRankField {
    private PopulationRankField() { }

    public static boolean isRank(GeneratedFieldModel field) {
        return field != null && field.mapping().productionKind() == FieldProductionKind.POPULATION_RANK;
    }

    public static List<String> measures(GeneratedProjectModel model, GeneratedClassModel owner,
            GeneratedFieldModel output) {
        if (owner == null || model == null) return List.of();
        return owner.effectiveFields(model).stream()
                .filter(field -> !field.name().equals(output.name()) && !isRank(field) && !OnDemandFields.isOnDemand(field)
                        && field.type() == FieldType.NUMBER && field.cardinality() == FieldCardinality.SINGLE)
                .map(GeneratedFieldModel::name).toList();
    }
}
