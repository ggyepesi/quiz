package quiz;

import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.viewconfig.ViewConfig;
import objectview.field.FieldPath;
import org.junit.jupiter.api.Test;
import quiz.data.ViewableKeyExtractor;
import quiz.ui.ChoiceBoard;
import quiz.ui.QuizCardRole;
import quiz.ui.SearchableChoiceBoard;
import quiz.ui.RoundShell;
import quiz.round.RoundProgress;
import objectview.field.FieldSet;
import objectview.render.Card;

import javax.swing.JScrollPane;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.GridBagLayout;
import java.awt.Container;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ABCD chooses four cards once. Removing exhausted keys afterwards made later
 * rounds visibly shrink, even though those answers remained valid distractors. */
class QuizListABCDTest {

    @Test
    void exhaustedAnswersRemainAvailableAsDistractorsInFourChoiceRounds() {
        QuizListABCD quiz = quiz(QuizAnswerType.ABCD);
        quiz.exhaustedAnswers.add(List.of("a2"));
        quiz.exhaustedAnswers.add(List.of("a3"));

        List<Viewable> choices = quiz.buildAnswerOptions(List.of("q1"));

        assertEquals(4, choices.size());
        assertEquals(4, choices.stream().map(Viewable::getIdentifier).distinct().count());
        assertTrue(choices.stream().anyMatch(item -> "two".equals(item.getIdentifier())),
                "an exhausted answer remains usable as a distractor");
        assertEquals(1, choices.stream()
                .filter(item -> "one".equals(item.getIdentifier())).count(),
                "the current question still has exactly one correct choice");
        quiz.frame.dispose();
    }

    @Test
    void listUsesTheSameOptionConstructionAndMarksRatherThanRemovesExhaustedAnswers() {
        QuizListABCD quiz = quiz(QuizAnswerType.LIST);
        quiz.exhaustedAnswers.add(List.of("a2"));

        List<Viewable> choices = quiz.buildAnswerOptions(List.of("q1"));

        assertEquals(4, choices.size());
        assertTrue(choices.stream().anyMatch(item -> "two".equals(item.getIdentifier())));
        quiz.frame.dispose();
    }

    @Test
    void listSearchSortAndViewStartWithTheAnswerConfiguration() {
        QuizListABCD quiz = quiz(QuizAnswerType.LIST);

        SearchableChoiceBoard board =
                quiz.createListAnswerBoard(List.of("q1"));
        var state = board.search().configState();
        ViewableKeyExtractor extractor = new ViewableKeyExtractor();
        List<FieldPath> expected = List.of(FieldPath.of("answer"));

        assertEquals(expected, extractor.paths(state.search()));
        assertEquals(expected, extractor.paths(state.sort()));
        assertEquals(expected, extractor.paths(state.view()));
        quiz.frame.dispose();
    }

    @Test
    void listAnswerBoardKeepsSyntheticDisplayAsTheCaption() {
        Map<String, Item> items = new LinkedHashMap<>();
        items.put("one", new Item("one", "q1", "a1"));
        items.put("two", new Item("two", "q2", "a2"));
        ViewConfig display = ViewConfig.of(Item.class);
        display.setAllFields(false);
        display.addField(
                objectview.field.ViewableContractFieldSet.DISPLAY_KEY,
                ViewConfig.leaf());
        QuizListABCD quiz = new QuizListABCD(
                selected("question"), display, QuizAnswerType.LIST,
                null, items);
        objectview.field.FieldSchema sourceTypeSchema =
                () -> new objectview.field.ReflectionFieldSet(items.get("one")).fields();
        quiz.setSchemas(ignored -> sourceTypeSchema, ignored -> sourceTypeSchema);

        SearchableChoiceBoard board = quiz.createListAnswerBoard(List.of("q1"));
        ChoiceBoard.CardItem item = quiz.answerCardItem(List.of("one"));
        assertNotNull(item);
        Card rendered = quiz.cardFactory.create(
                item.content(), board.search().getViewConfig(),
                QuizCardRole.OPTION, List.of(item.content()), item.reveal());

        assertEquals("one", rendered.getTitle());
        assertFalse(rendersText(rendered,
                        objectview.field.ViewableContractFieldSet.DISPLAY_KEY),
                "the List answer board must not turn the display address into a body field");
        quiz.frame.dispose();
    }

    @Test
    void listKeepsSearchControlsCompactAndGivesTheScrollableQueryLessHeight() throws Exception {
        QuizListABCD quiz = quiz(QuizAnswerType.LIST);
        javax.swing.JComponent[] content = new javax.swing.JComponent[1];
        SwingUtilities.invokeAndWait(() ->
                content[0] = quiz.createRoundContent(List.of("q1")).panel());

        Component[] sections = content[0].getComponents();
        assertEquals(2, sections.length);
        JScrollPane query = (JScrollPane) sections[0];
        assertTrue(query.getViewport().getView() instanceof Card,
                "the query card must have its own scroll boundary");
        var answerArea = (JPanel) sections[1];
        SearchableChoiceBoard answers = (SearchableChoiceBoard) answerArea.getComponent(0);
        assertTrue(!answers.controlsExpanded(),
                "Search / sort / view starts collapsed so answers remain visible");

        GridBagLayout layout = (GridBagLayout) content[0].getLayout();
        double queryWeight = layout.getConstraints(query).weighty;
        double answerWeight = layout.getConstraints(answerArea).weighty;
        assertTrue(answerWeight > queryWeight,
                "the answer browser must receive more height than the query");
        quiz.frame.dispose();
    }

    @Test
    void showAnswerInListAndMultipleChoiceUnlocksAdvanceWithoutUsingTheAnswer() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (var type : List.of(QuizAnswerType.LIST, QuizAnswerType.ABCD)) {
                var quiz = quiz(type);
                try {
                    var round = quiz.createRoundContent(List.of("q1"));
                    var shell = new RoundShell();
                    shell.showRound(new RoundProgress(2).snapshot(), round.panel(), () -> {});
                    shell.setSolution(round.reveal());
                    assertFalse(shell.isAdvanceEnabled());
                    var show = findButton(shell, "Show answer");
                    assertNotNull(show);
                    show.doClick(0);
                    assertTrue(shell.isAdvanceEnabled());
                    assertFalse(show.isEnabled());
                    var answerArea = (JPanel) round.panel().getComponent(1);
                    var card = (Card) ((JScrollPane) answerArea.getComponent(0)).getViewport().getView();
                    assertEquals("a1", FieldSet.of(card.renderedInstance()).read("answer"));
                    assertTrue(quiz.exhaustionUsage.isEmpty());
                } finally {
                    quiz.frame.dispose();
                }
            }
        });
    }

    private static JButton findButton(Container root, String text) {
        for (Component component : root.getComponents()) {
            if (component instanceof JButton button && text.equals(button.getText())) return button;
            if (component instanceof Container child) {
                var found = findButton(child, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test void hintForAnAmbiguousPromptRevealsANewValueWithoutAdvancing() throws Exception {
        var items = new LinkedHashMap<String, Item>();
        items.put("one", new Item("one", "shared", "a1", " "));
        items.put("two", new Item("two", "shared", "a2", "A usable clue"));
        items.put("three", new Item("three", "other", "a3", "Other clue"));
        SwingUtilities.invokeAndWait(() -> {
            var quiz = new QuizListABCD(selected("question"), selected("answer"),
                    QuizAnswerType.LIST, null, items, true);
            try {
                quiz.setHint(FieldPath.of("clue"), selected("clue"));
                assertEquals(null, quiz.prepareQuiz());
                var round = quiz.createRoundContent(List.of("shared"));
                var shell = new RoundShell();
                shell.showRound(new RoundProgress(2).snapshot(), round.panel(), () -> {});
                var hint = findButton(shell, "Hint");
                assertNotNull(hint);
                var prompt = (Container) ((JScrollPane) round.panel().getComponent(0)).getViewport().getView();
                var content = (Container) prompt.getComponent(0);
                var clue = (JPanel) content.getComponent(1);
                assertFalse(clue.isVisible());
                hint.doClick(0);
                assertTrue(clue.isVisible());
                assertFalse(hint.isEnabled());
                assertFalse(shell.isAdvanceEnabled());
                var rendered = (Card) clue.getComponent(0);
                assertEquals("A usable clue", FieldSet.of(rendered.renderedInstance()).read("clue"));
            } finally {
                quiz.frame.dispose();
            }
        });
    }

    private static QuizListABCD quiz(QuizAnswerType type) {
        Map<String, Item> items = new LinkedHashMap<>();
        items.put("one", new Item("one", "q1", "a1"));
        items.put("two", new Item("two", "q2", "a2"));
        items.put("three", new Item("three", "q3", "a3"));
        items.put("four", new Item("four", "q4", "a4"));
        return new QuizListABCD(
                selected("question"), selected("answer"), type, null, items);
    }

    private static ViewConfig selected(String field) {
        ViewConfig config = ViewConfig.of(Item.class);
        config.setAllFields(false);
        config.addField(field, ViewConfig.leaf());
        return config;
    }

    private static boolean rendersText(java.awt.Container root, String expected) {
        for (java.awt.Component component : root.getComponents()) {
            if (component instanceof objectview.render.TextRow row
                    && row.matchesRenderedText(List.of(expected), true)) return true;
            if (component instanceof javax.swing.JLabel label
                    && expected.equals(label.getText())) return true;
            if (component instanceof java.awt.Container child
                    && rendersText(child, expected)) return true;
        }
        return false;
    }

    @SuppressWarnings("unused")
    private static final class Item extends ViewableAdapter {
        private final String id;
        private final String question;
        private final String answer;
        private final String clue;

        private Item(String id, String question, String answer) {
            this(id, question, answer, null);
        }

        private Item(String id, String question, String answer, String clue) {
            this.id = id;
            this.question = question;
            this.answer = answer;
            this.clue = clue;
        }

        @Override public String getIdentifier() { return id; }
        @Override public String getDisplayName() { return id; }
    }
}
