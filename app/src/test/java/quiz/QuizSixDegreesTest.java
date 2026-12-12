package quiz;

import domain.group.ViewableGroup;
import objectview.ViewableAdapter;
import objectview.annotations.Reference;
import objectview.field.FieldPath;
import objectview.field.ViewableContractFieldSet;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class QuizSixDegreesTest {
    @Test void desktopRevealsSeparateStepsUsingTheSamePathFinderAsPlay() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        var first = new Character("First");
        var parent = new Character("Parent");
        var last = new Character("Last");
        first.father = parent;
        last.mother = parent;
        var group = new ViewableGroup("Endpoints");
        group.addMember(first, false);
        group.addMember(last, false);
        var config = new ViewConfig();
        config.setAllFields(false);
        config.addField(ViewableContractFieldSet.DISPLAY_KEY, ViewConfig.leaf());
        var ref = new AtomicReference<QuizSixDegrees>();
        SwingUtilities.invokeAndWait(() -> ref.set(new QuizSixDegrees(config, group,
                Map.of("First", first, "Parent", parent, "Last", last), List.of(first, parent, last),
                List.of(FieldPath.of("father"), FieldPath.of("mother")))));
        var quiz = ref.get();
        try {
            assertNull(quiz.prepareQuiz());
            quiz.run();
            SwingUtilities.invokeAndWait(() -> {
                assertTrue(steps(quiz).isEmpty());
                button(quiz, "Reveal next step").doClick(0);
                assertEquals(1, steps(quiz).size());
                assertTrue(steps(quiz).getFirst().endsWith("→ Parent"));
                button(quiz, "Reveal full path").doClick(0);
                assertEquals(2, steps(quiz).size());
                assertTrue(steps(quiz).getLast().startsWith("Parent ←"));
                assertFalse(button(quiz, "Reveal next step").isEnabled());
                assertFalse(button(quiz, "Reveal full path").isEnabled());
            });
        } finally {
            SwingUtilities.invokeAndWait(quiz.frame::dispose);
        }
    }

    private static List<String> steps(QuizSixDegrees quiz) {
        return descendants(quiz.frame).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                .map(JLabel::getText).filter(value -> value != null && (value.contains(" → ") || value.contains(" ← ")))
                .toList();
    }

    private static JButton button(QuizSixDegrees quiz, String label) {
        return descendants(quiz.frame).filter(JButton.class::isInstance).map(JButton.class::cast)
                .filter(button -> label.equals(button.getText())).findFirst().orElseThrow();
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

        Character(String label) { this.label = label; }

        @Override public String getDisplayName() { return label; }
        @Override public String getIdentifier() { return label; }
    }
}
