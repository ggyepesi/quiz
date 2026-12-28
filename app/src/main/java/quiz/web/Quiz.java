package quiz.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import quiz.QuizHints;

import java.util.List;

/**
 * A generated choice quiz, ready to play in the web client.
 *
 * <p>Each question's {@code prompt} reuses {@link ViewableView.Field}, so a
 * prompt can be an image (e.g. a logo), text, or any rendered field — the
 * frontend already knows how to draw it. ABCD questions carry their own options.
 * List and Categorize share the choices across all their questions.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Quiz(
        String type,
        String prompt,
        String ask,
        List<Question> questions,
        List<Choice> choices,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean classAnswer) implements QuizGame {

    public Quiz(String type, String prompt, String ask, List<Question> questions, List<Choice> choices) {
        this(type, prompt, ask, questions, choices, false);
    }

    public Quiz(String type, String prompt, String ask, List<Question> questions) {
        this(type, prompt, ask, questions, null);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Choice(String value, String label, List<String> images, List<ViewableView.Field> fields) { }

    @Override public int itemCount() { return questions.size(); }

    @Override public java.util.stream.Stream<ViewableView.Field> promptFields() {
        return questions.stream().flatMap(item -> item.prompts().stream());
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Question(
            List<ViewableView.Field> prompts,
            List<String> options,
            String answer,
            // When the answer field is image-valued, the image URLs for each
            // option (parallel to {@code options}): a list per option, so a
            // single image is one-element and a collection (e.g. a set of
            // border charts) is many — rendered as a carousel. Null when the
            // answer isn't an image.
            List<List<String>> optionImages,
            QuizHints.Clue<ViewableView.Field> hint,
            List<String> correctAnswers,
            List<List<ViewableView.Field>> optionFields) {

        public Question(List<ViewableView.Field> prompts, List<String> options, String answer,
                        List<List<String>> optionImages, QuizHints.Clue<ViewableView.Field> hint) {
            this(prompts, options, answer, optionImages, hint, null, null);
        }

        public Question(
                List<ViewableView.Field> prompts,
                List<String> options,
                String answer) {
            this(prompts, options, answer, null, null);
        }

        public Question(List<ViewableView.Field> prompts, List<String> options, String answer,
                        List<List<String>> optionImages) {
            this(prompts, options, answer, optionImages, null);
        }
    }
}
