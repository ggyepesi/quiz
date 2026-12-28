package quiz.data;

import domain.config.FieldDefinitions;
import domain.datasource.schema.FieldType;
import domain.runtime.PopulationRanking;
import objectview.Viewable;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import quiz.QuizInputs;

import java.util.Collection;
import java.util.List;
import java.util.function.Function;

/** Limits the candidate pool before a quiz checks its question and answer values. */
public record QuizTopN(String field, int limit) {
    public static boolean offers(FieldRef field) {
        return QuizInputs.offersField(field) && field.role().domainValue() && !field.collection()
                && FieldDefinitions.fromFieldRef(field).type() == FieldType.NUMBER;
    }

    public List<Viewable> select(Collection<Viewable> candidates, Function<Viewable, FieldSchema> schemas) {
        return PopulationRanking.descending(candidates, field, schemas).stream().limit(limit).toList();
    }
}
