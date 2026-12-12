package quiz.ui;

import quiz.pairing.PairingModel;

import javax.swing.*;
import java.awt.*;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Swing adapter for {@link PairingModel}. The model owns interaction rules;
 * this class maps its states and match identities to SelectableCard styling
 * and reports completion to the enclosing round shell.
 */
public class PairingManager {

    private final PairingModel<SelectableCard, SelectableCard> model;
    private final Map<SelectableCard, SelectableCard> solution = new LinkedHashMap<>();
    private Consumer<Boolean> onSolvedChanged = ignored -> {};
    private boolean answerShown;

    private static final Color[] COLORS = {
            Color.RED,
            Color.BLUE,
            Color.GREEN.darker(),
            Color.MAGENTA,
            Color.ORANGE,
            Color.CYAN.darker(),
            new Color(200, 100, 0)
    };

    public PairingManager(int expectedPairs) {
        model = new PairingModel<>(expectedPairs);
    }

    public void onSolvedChanged(Consumer<Boolean> callback) {
        onSolvedChanged = callback == null ? ignored -> {} : callback;
        onSolvedChanged.accept(model.isSolved());
    }

    public void registerPair(SelectableCard left, SelectableCard right) {
        solution.put(left, right);
        registerPanel(left, true);
        registerPanel(right, false);
        render();
    }

    public void showAnswer() {
        answerShown = true;
        model.showSolution(solution);
        render();
    }

    public boolean answerShown() {
        return answerShown;
    }

    private void registerPanel(SelectableCard panel, boolean isLeft) {
        panel.setState(CardSelectionState.IDLE);
        panel.onSelected(ignored -> processClick(panel, isLeft));
    }

    private void processClick(SelectableCard clicked, boolean isLeft) {
        if (model.isSolved()) {
            return;
        }

        if (isLeft) {
            model.chooseLeft(clicked);
        } else {
            model.chooseRight(clicked);
        }

        render();
        repaintParent(clicked);
    }

    private void render() {
        for (SelectableCard card : solution.keySet()) {
            render(card, model.leftState(card), model.leftMatch(card).orElse(null));
        }
        for (SelectableCard card : solution.values()) {
            render(card, model.rightState(card), model.rightMatch(card).orElse(null));
        }
        onSolvedChanged.accept(model.isSolved());
    }

    private static void render(
            SelectableCard card,
            PairingModel.ChoiceState state,
            PairingModel.Match<SelectableCard, SelectableCard> match) {
        switch (state) {
            case IDLE -> card.setState(CardSelectionState.IDLE);
            case SELECTED -> card.setState(CardSelectionState.SELECTED);
            case MATCHED -> {
                card.setMatchColor(colorFor(match.number()));
                card.setState(CardSelectionState.MATCHED);
            }
        }
    }

    private static Color colorFor(int matchNumber) {
        return COLORS[(matchNumber - 1) % COLORS.length];
    }

    private void repaintParent(SelectableCard p) {
        SwingUtilities.invokeLater(() -> {
            Container parent = p.getParent();

            if (parent != null) {
                parent.revalidate();
                parent.repaint();
            }

            p.revalidate();
            p.repaint();
        });
    }
}
