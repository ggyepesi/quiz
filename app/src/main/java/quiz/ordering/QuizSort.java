package quiz.ordering;

import domain.config.FieldDefinitions;
import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.plan.TypeShape;
import quiz.QuizInputs;
import quiz.data.ViewableKeyExtractor;

import java.util.ArrayList;
import java.util.List;

/** The saved field order and schema choices shared by both quiz sorts. */
public final class QuizSort {
    private QuizSort() { }

    public record Field(String field, SortDirection direction) {
        public Field {
            field = field == null ? "" : field.strip();
            direction = direction == null ? SortDirection.ASCENDING : direction;
        }
    }

    public record Choice(String field, String label, OrderValueType type) { }

    public static List<Choice> choices(TypeShape shape) {
        var choices = new ArrayList<Choice>();
        for (var candidate : QuizInputs.connectionFields(shape)) {
            if (QuizInputs.collectionPath(shape, candidate.path())) continue;
            var type = valueType(candidate.field());
            if (type != null) choices.add(new Choice(candidate.path().dotted(), candidate.label(), type));
        }
        return List.copyOf(choices);
    }

    public static List<OrderingQuizGenerator.Term> terms(List<Field> fields, List<Choice> choices,
                                                         String purpose, ViewableKeyExtractor extractor) {
        if (fields.isEmpty()) throw new IllegalArgumentException("Choose a Sort for " + purpose + ".");
        if (fields.stream().map(Field::field).distinct().count() != fields.size()) {
            throw new IllegalArgumentException("Choose each sort field once for " + purpose + ".");
        }
        return fields.stream().map(field -> {
            var choice = choices.stream().filter(option -> option.field().equals(field.field())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Choose an available sort field for " + purpose + ". Unavailable field “" + field.field() + "”."));
            return new OrderingQuizGenerator.Term(
                    new OrderKey(choice.field(), choice.type()), field.direction(), extractor);
        }).toList();
    }

    private static OrderValueType valueType(FieldRef field) {
        return switch (FieldDefinitions.fromFieldRef(field).type()) {
            case DATE -> OrderValueType.DATE;
            case NUMBER -> OrderValueType.NUMBER;
            case STRING, TEXT -> OrderValueType.TEXT;
            default -> null;
        };
    }

    public static boolean overlaps(String sortField, FieldPath clue) {
        var path = FieldPath.parse(sortField);
        return !path.isRoot() && (path.startsWith(clue) || clue.startsWith(path));
    }
}
