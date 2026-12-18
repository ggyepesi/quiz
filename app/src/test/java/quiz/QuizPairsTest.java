package quiz;

import objectview.ViewableAdapter;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;
import quiz.ui.CardSelectionState;
import quiz.ui.SelectableCard;

import javax.swing.JButton;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class QuizPairsTest {
    @Test void showingThePairsAllowsFinishingWithoutUsingTheAnswers() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        var ref = new AtomicReference<QuizPairs>();
        SwingUtilities.invokeAndWait(() -> ref.set(new QuizPairs(selected("question"), selected("answer"),
                null, Map.of("One", new Item("One", "First"), "Two", new Item("Two", "Second")))));
        var quiz = ref.get();
        try {
            quiz.run();
            SwingUtilities.invokeAndWait(() -> {
                var finish = button(quiz.frame, "Finish");
                assertFalse(finish.isEnabled());
                button(quiz.frame, "Show answer").doClick(0);
                assertTrue(finish.isEnabled());
                var cards = descendants(quiz.frame).filter(SelectableCard.class::isInstance)
                        .map(SelectableCard.class::cast).toList();
                assertEquals(4, cards.size());
                assertTrue(cards.stream().allMatch(card -> card.state() == CardSelectionState.MATCHED));
                finish.doClick(0);
                assertTrue(quiz.exhaustionUsage.isEmpty());
            });
        } finally {
            SwingUtilities.invokeAndWait(quiz.frame::dispose);
        }
    }

    private static ViewConfig selected(String field) {
        var config = ViewConfig.leaf();
        config.addField(field, ViewConfig.leaf());
        return config;
    }

    private static JButton button(Container root, String text) {
        return descendants(root).filter(JButton.class::isInstance).map(JButton.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElseThrow();
    }

    private static Stream<Component> descendants(Container root) {
        return Arrays.stream(root.getComponents()).flatMap(child -> child instanceof Container nested
                ? Stream.concat(Stream.of(child), descendants(nested)) : Stream.of(child));
    }

    private static final class Item extends ViewableAdapter {
        private final String question;
        private final String answer;

        Item(String question, String answer) {
            this.question = question;
            this.answer = answer;
        }

        @Override public String getIdentifier() { return question; }
        @Override public String getDisplayName() { return question; }
    }
}
