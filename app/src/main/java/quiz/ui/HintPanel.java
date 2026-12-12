package quiz.ui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.util.Arrays;
import java.util.Objects;

/** Reveals existing quiz cards without submitting a guess. */
public final class HintPanel {
    private HintPanel() { }

    public static JButton button(JComponent... clues) {
        var available = Arrays.stream(clues).filter(Objects::nonNull).toList();
        if (available.isEmpty()) return null;
        available.forEach(clue -> clue.setVisible(false));
        var button = new JButton("Hint");
        button.addActionListener(event -> {
            available.forEach(clue -> clue.setVisible(true));
            button.setEnabled(false);
        });
        return button;
    }

    public static JComponent attach(JComponent prompt, JComponent clue) {
        if (clue == null) return prompt;
        var content = new JPanel(new BorderLayout());
        content.add(withClue(prompt, clue), BorderLayout.CENTER);
        content.add(button(clue), BorderLayout.SOUTH);
        return content;
    }

    public static JComponent withClue(JComponent prompt, JComponent clue) {
        if (clue == null) return prompt;
        var content = new JPanel(new BorderLayout());
        content.add(prompt, BorderLayout.CENTER);
        content.add(clue, BorderLayout.SOUTH);
        return content;
    }

    public static JComponent label(JComponent card, boolean example) {
        var content = new JPanel(new BorderLayout());
        content.setBorder(BorderFactory.createTitledBorder(example ? "Clue for one possible answer" : "Hint"));
        content.add(card);
        return content;
    }
}
