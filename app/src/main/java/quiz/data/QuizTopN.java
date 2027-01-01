package quiz.data;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import quiz.ordering.QuizSort;
import quiz.ordering.SortDirection;

import java.util.List;

/** Limits the candidate pool before a quiz checks its question and answer values. */
public record QuizTopN(List<QuizSort.Field> sort, int limit) {
    public QuizTopN {
        sort = sort == null ? List.of() : List.copyOf(sort);
    }

    @JsonCreator
    static QuizTopN read(@JsonProperty("sort") List<QuizSort.Field> sort,
                         @JsonProperty("limit") int limit,
                         @JsonProperty("field") String previousField) {
        if (sort == null && previousField != null) {
            sort = List.of(new QuizSort.Field(previousField, SortDirection.DESCENDING));
        }
        return new QuizTopN(sort, limit);
    }
}
