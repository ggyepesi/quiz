package quiz.ordering;

import java.util.List;

/** The sort tells the player what order to produce. Cards per round sets the round size. */
public record OrderingSettings(List<QuizSort.Field> sort, int cardsPerRound) {
    public OrderingSettings {
        sort = sort == null ? List.of() : List.copyOf(sort);
    }
}
