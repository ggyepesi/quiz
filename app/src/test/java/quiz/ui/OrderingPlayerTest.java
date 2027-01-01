package quiz.ui;

import domain.transform.ui.ReflectionDomain;
import objectview.ViewableAdapter;
import org.junit.jupiter.api.Test;
import quiz.ordering.SortDirection;
import quiz.web.OrderingGame;
import quiz.web.SavedQuizzes;
import quiz.web.ViewableJson;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderingPlayerTest {
    @Test void moveAndCheckRevealTheBirthDatesAndAcceptTiedPainters() throws Exception {
        var round = List.of(painter("Painter C", 2, "1564-01-02"), painter("Painter A", 1, "1452-04-15"),
                painter("Painter B", 2, "1564-01-02"), painter("Painter D", 3, "1571-09-29"),
                painter("Painter E", 4, "1593-07-08"), painter("Painter F", 5, "1606-07-15"));
        var game = new OrderingGame(List.of(new OrderingGame.Criterion("Birth date", SortDirection.ASCENDING)),
                List.of(round));
        var domain = new ReflectionDomain(round.stream().map(OrderingGame.Item::viewable).toList());
        var quiz = ViewableJson.mapper().readValue("""
                {"name":"Birth dates","className":"Painter","mode":"ORDERING",
                 "queryFields":["@view:display"],"size":1,
                 "ordering":{"sort":[{"field":"dateOfBirth","direction":"ASCENDING"}],"cardsPerRound":6}}
                """, SavedQuizzes.Definition.class);
        var closed = new AtomicBoolean();
        SwingUtilities.invokeAndWait(() -> {
            var panel = OrderingPlayer.panel(domain, quiz, game, () -> closed.set(true));
            assertFalse(panel.isAdvanceEnabled());
            assertEquals(6, buttons(panel, "Move up").count());
            assertEquals(0, labels(panel, "1564-01-02").count());
            buttons(panel, "Move up").skip(1).findFirst().orElseThrow().doClick();
            buttons(panel, "Check").findFirst().orElseThrow().doClick();
            assertTrue(panel.isAdvanceEnabled());
            assertEquals(1, labels(panel, "Correct.").count());
            assertEquals(2, labels(panel, "1564-01-02").count());
            buttons(panel, "Finish").findFirst().orElseThrow().doClick();
            assertEquals(1, labels(panel, "1 of 1 rounds correct").count());
            buttons(panel, "Close quiz").findFirst().orElseThrow().doClick();
            assertTrue(closed.get());
        });
    }

    private static OrderingGame.Item painter(String name, int rank, String date) {
        var painter = new ViewableAdapter() {
            @Override public String getIdentifier() { return name; }
            @Override public String getDisplayName() { return name; }
        };
        return new OrderingGame.Item(name, List.of(), rank, List.of(date), painter);
    }

    private static Stream<JButton> buttons(Container panel, String text) {
        return descendants(panel, JButton.class).filter(button -> text.equals(button.getText()));
    }

    private static Stream<JLabel> labels(Container panel, String text) {
        return descendants(panel, JLabel.class).filter(label -> label.isVisible() && text.equals(label.getText()));
    }

    private static <T extends Component> Stream<T> descendants(Container panel, Class<T> type) {
        return Arrays.stream(panel.getComponents()).flatMap(child -> Stream.concat(
                type.isInstance(child) ? Stream.of(type.cast(child)) : Stream.empty(),
                child instanceof Container nested ? descendants(nested, type) : Stream.empty()));
    }
}
