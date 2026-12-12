package quiz.web;

import java.util.stream.Stream;

/** The generated play data shared by validation and the web players. */
sealed interface QuizGame permits Quiz, Pairing, SixDegreesGame {
    int itemCount();
    Stream<ViewableView.Field> promptFields();
}
