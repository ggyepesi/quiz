package quiz.ui;

import domain.DomainModel;
import objectview.field.FieldPath;
import process.swing.Dialogs;
import quiz.data.ViewableKeyExtractor;
import quiz.ordering.SortDirection;
import quiz.round.RoundProgress;
import quiz.web.OrderingGame;
import quiz.web.SavedQuizzes.Definition;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/** Ordering uses the same prepared cards and tie ranks as web play. */
final class OrderingPlayer {
    private final OrderingGame game;
    private final RoundProgress progress;
    private final RoundShell shell = new RoundShell();
    private final JPanel rows = new JPanel();
    private final JLabel feedback = new JLabel(" ");
    private final JButton check = new JButton("Check");
    private final List<Row> current = new ArrayList<>();
    private int correct;
    private boolean revealed;

    private record Row(OrderingGame.Item item, JPanel panel, JLabel values, JButton up, JButton down) { }

    static void show(Component owner, DomainModel domain, Definition quiz, OrderingGame game) {
        var dialog = Dialogs.reviewDialog(owner, quiz.name().isBlank() ? "Ordering quiz" : quiz.name());
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setContentPane(panel(domain, quiz, game, dialog::dispose));
        dialog.setSize(new Dimension(690, 650));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    static RoundShell panel(DomainModel domain, Definition quiz, OrderingGame game, Runnable close) {
        return new OrderingPlayer(domain, quiz, game, close).shell;
    }

    private OrderingPlayer(DomainModel domain, Definition quiz, OrderingGame game, Runnable close) {
        this.game = game;
        progress = new RoundProgress(game.rounds().size());
        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        var title = game.sort().stream().map(term -> term.label() + " (" + term.direction() + ")")
                .collect(Collectors.joining(", then "));
        var content = new JPanel(new BorderLayout(0, 6));
        content.add(new JLabel("Order the cards by " + title), BorderLayout.NORTH);
        content.add(new JScrollPane(rows), BorderLayout.CENTER);
        var actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        actions.add(check);
        var quit = new JButton("Quit quiz");
        quit.addActionListener(event -> close.run());
        actions.add(quit);
        actions.add(feedback);
        content.add(actions, BorderLayout.SOUTH);
        var cards = new QuizCardFactory(List.of());
        cards.setSchemas(value -> domain.fieldSchema(value.typeName()), domain::fieldSchema);
        var keys = new ViewableKeyExtractor();
        keys.setSchemas(value -> domain.fieldSchema(value.typeName()), domain::fieldSchema);
        var config = SavedQuizEditor.selection(quiz.queryFields());
        config.instanceTextLinksVisible(!quiz.hideQueryLinks());
        var reveal = quiz.queryFields().stream().map(FieldPath::parse).toList();
        Runnable start = () -> {
            var round = game.rounds().get(progress.currentIndex());
            current.clear();
            for (var item : round) {
                var pane = new JPanel(new BorderLayout(6, 2));
                var buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT));
                var up = new JButton("Move up");
                var down = new JButton("Move down");
                var values = new JLabel();
                buttonPanel.add(up);
                buttonPanel.add(down);
                var row = new Row(item, pane, values, up, down);
                up.addActionListener(event -> move(row, -1));
                down.addActionListener(event -> move(row, 1));
                var clue = keys.contentObject(item.viewable(), config, reveal, List.of());
                pane.add(cards.create(clue.object(), clue.viewConfig(), QuizCardRole.TIMELINE_ENTRY, List.of(), clue.paths()),
                        BorderLayout.CENTER);
                pane.add(buttonPanel, BorderLayout.EAST);
                pane.add(values, BorderLayout.SOUTH);
                current.add(row);
            }
            feedback.setText(" ");
            revealed = false;
            check.setEnabled(true);
            redisplay();
        };
        start.run();
        Runnable next = new Runnable() {
            @Override public void run() {
                if (!progress.advance()) {
                    shell.showCompletion(correct + " of " + game.rounds().size() + " rounds correct");
                    var leave = new JButton("Close quiz");
                    leave.addActionListener(event -> close.run());
                    shell.add(leave, BorderLayout.SOUTH);
                    shell.revalidate();
                    return;
                }
                start.run();
                shell.showRound(progress.snapshot(), content, this);
            }
        };
        shell.showRound(progress.snapshot(), content, next);
        check.addActionListener(event -> checkOrder());
    }

    private void move(Row row, int direction) {
        int index = current.indexOf(row);
        int target = index + direction;
        if (revealed || target < 0 || target >= current.size()) return;
        Collections.swap(current, index, target);
        redisplay();
        JButton focus = direction < 0 ? row.up() : row.down();
        (focus.isEnabled() ? focus : direction < 0 ? row.down() : row.up()).requestFocusInWindow();
    }

    private void checkOrder() {
        boolean correctOrder = OrderingGame.inOrder(current.stream().map(Row::item).toList());
        if (correctOrder) correct++;
        feedback.setText(correctOrder ? "Correct." : "Correct order shown above.");
        revealed = true;
        check.setEnabled(false);
        current.sort(Comparator.comparingInt(row -> row.item().rank()));
        redisplay();
        shell.setAdvanceEnabled(true);
    }

    private void redisplay() {
        rows.removeAll();
        for (int i = 0; i < current.size(); i++) {
            var row = current.get(i);
            row.up().setEnabled(!revealed && i > 0);
            row.down().setEnabled(!revealed && i + 1 < current.size());
            row.values().setVisible(revealed);
            if (revealed) row.values().setText(String.join(" · ", row.item().sortValues()));
            rows.add(row.panel());
        }
        rows.revalidate();
        rows.repaint();
    }
}
