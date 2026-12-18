package domain.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import wikidata.WikidataIds;

/** One criterion in the order used to select the top related instances. */
public record RelatedRankCriterion(Kind kind, @JsonInclude(JsonInclude.Include.NON_EMPTY) String field,
                                   @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean descending) {
    public enum Kind { TYPE, FIELD, PRESENT }

    public RelatedRankCriterion {
        field = field == null ? "" : field.trim();
    }

    public static RelatedRankCriterion typeOrder() {
        return new RelatedRankCriterion(Kind.TYPE, "", false);
    }

    public static RelatedRankCriterion value(String field, boolean descending) {
        return new RelatedRankCriterion(Kind.FIELD, field, descending);
    }

    public static RelatedRankCriterion present(String field) {
        return new RelatedRankCriterion(Kind.PRESENT, field, false);
    }

    public static boolean canRankBy(GeneratedFieldModel field) {
        return field != null && !field.isNameField() && field.cardinality() == FieldCardinality.SINGLE
                && field.mapping().sourceType() == FieldSourceType.SPARQL
                && (field.mapping().productionKind() == FieldProductionKind.AUTO
                        || field.mapping().productionKind() == FieldProductionKind.INLINE_VALUE)
                && WikidataIds.isPid(field.mapping().propertyPid())
                && field.mapping().qualifierPid().isBlank();
    }

}
