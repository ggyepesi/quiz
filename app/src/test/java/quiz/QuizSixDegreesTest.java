package quiz;

import domain.group.ViewableGroup;
import objectview.ViewableAdapter;
import objectview.annotations.Reference;
import objectview.field.FieldPath;
import quiz.graph.ConnectionRule;
import objectview.field.ViewableContractFieldSet;
import objectview.render.Card;
import objectview.render.TextBlock;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class QuizSixDegreesTest {
    private static ConnectionRule relation(String field) {
        return new ConnectionRule(FieldPath.of(field), ConnectionRule.Kind.RELATION);
    }

    @Test void desktopAcceptsGuessesAndCanUndoADeadEndBeforeRevealingTheNextNode() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        var first = new Character("First");
        var parent = new Character("Parent");
        var last = new Character("Last");
        first.father = parent;
        last.mother = parent;
        var deadEnd = new Character("Dead end");
        parent.father = deadEnd;
        var group = new ViewableGroup("Endpoints");
        group.addMember(first, false);
        group.addMember(last, false);
        var config = new ViewConfig();
        config.setAllFields(false);
        config.addField(ViewableContractFieldSet.DISPLAY_KEY, ViewConfig.leaf());
        var ref = new AtomicReference<QuizSixDegrees>();
        SwingUtilities.invokeAndWait(() -> ref.set(new QuizSixDegrees(config, group,
                Map.of("First", first, "Parent", parent, "Last", last), List.of(first, parent, last, deadEnd),
                List.of(relation("father"), relation("mother")))));
        var quiz = ref.get();
        try {
            assertNull(quiz.prepareQuiz());
            quiz.run();
            SwingUtilities.invokeAndWait(() -> {
                assertTrue(steps(quiz).isEmpty());
                enter(quiz, "Parent");
                assertEquals(1, steps(quiz).size());
                assertTrue(steps(quiz).getFirst().endsWith("→ Parent"));
                enter(quiz, "Dead end");
                assertEquals(2, steps(quiz).size());
                button(quiz, "Reveal next node").doClick(0);
                assertTrue(labels(quiz).anyMatch(label -> label.contains("Dead end. Undo a step")));
                button(quiz, "Undo last step").doClick(0);
                assertEquals(1, steps(quiz).size());
                button(quiz, "Reveal next node").doClick(0);
                assertEquals(2, steps(quiz).size());
                assertTrue(steps(quiz).getLast().startsWith("Parent ←"));
                assertFalse(button(quiz, "Reveal next node").isEnabled());
                assertFalse(button(quiz, "Show answer").isEnabled());
            });
        } finally {
            SwingUtilities.invokeAndWait(quiz.frame::dispose);
        }
    }

    @Test void desktopSkipsBlankEndpointCardsAndKeepsUnselectedNamesHiddenUntilReveal() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        var first = new Character("First endpoint");
        var middle = new Character("Middle");
        var last = new Character("Last endpoint");
        first.father = middle;
        last.father = middle;
        first.clue = "First clue";
        var config = ViewConfig.leaf();
        config.addField("clue", ViewConfig.leaf());
        var ref = new AtomicReference<QuizSixDegrees>();
        SwingUtilities.invokeAndWait(() -> ref.set(new QuizSixDegrees(config, null, Map.of(),
                List.of(first, middle, last), List.of(relation("father")))));
        var quiz = ref.get();
        try {
            assertNotNull(quiz.prepareQuiz());
            last.clue = "Last clue";
            assertNull(quiz.prepareQuiz());
            quiz.run();
            SwingUtilities.invokeAndWait(() -> {
                assertTrue(showsClue(quiz, "First clue"));
                assertTrue(showsClue(quiz, "Last clue"));
                var cards = descendants(quiz.frame).filter(Card.class::isInstance).map(Card.class::cast).toList();
                assertEquals(2, cards.size());
                assertTrue(cards.stream().allMatch(card -> card.getTitle().isEmpty()));
                assertTrue(labels(quiz).noneMatch(label -> label.contains("endpoint")));
                button(quiz, "Show answer").doClick(0);
                assertEquals(2, steps(quiz).size());
            });
        } finally {
            SwingUtilities.invokeAndWait(quiz.frame::dispose);
        }
    }

    private static List<String> steps(QuizSixDegrees quiz) {
        return labels(quiz).filter(value -> value.contains(" → ") || value.contains(" ← "))
                .toList();
    }

    private static Stream<String> labels(QuizSixDegrees quiz) {
        return descendants(quiz.frame).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                .map(JLabel::getText).filter(Objects::nonNull);
    }

    private static boolean showsClue(QuizSixDegrees quiz, String text) {
        return descendants(quiz.frame).filter(TextBlock.class::isInstance).map(TextBlock.class::cast)
                .anyMatch(block -> block.hasMatchingRow(FieldPath.of("clue"), List.of(text), true));
    }

    private static JButton button(QuizSixDegrees quiz, String label) {
        return descendants(quiz.frame).filter(JButton.class::isInstance).map(JButton.class::cast)
                .filter(button -> label.equals(button.getText())).findFirst().orElseThrow();
    }

    private static void enter(QuizSixDegrees quiz, String name) {
        var picker = descendants(quiz.frame).filter(JComboBox.class::isInstance)
                .map(JComboBox.class::cast).findFirst().orElseThrow();
        picker.getEditor().setItem(name);
        button(quiz, "Add node").doClick(0);
    }

    private static Stream<Component> descendants(Component component) {
        return component instanceof Container container
                ? Stream.concat(Stream.of(component), Arrays.stream(container.getComponents()).flatMap(QuizSixDegreesTest::descendants))
                : Stream.of(component);
    }

    private static final class Character extends ViewableAdapter {
        private final String label;
        @Reference private Character father;
        @Reference private Character mother;
        private String clue;

        Character(String label) { this.label = label; }

        @Override public String getDisplayName() { return label; }
        @Override public String getIdentifier() { return label; }
    }
}
