package quiz.ui;

import javax.swing.AbstractAction;
import java.awt.event.ActionEvent;

/** Reveals this round's solution once. Scoring stays with the player's own actions. */
public final class ShowAnswerAction extends AbstractAction {
    private final Runnable reveal;

    public ShowAnswerAction(Runnable reveal) {
        super("Show answer");
        this.reveal = reveal;
    }

    @Override public void actionPerformed(ActionEvent event) {
        if (!isEnabled()) return;
        reveal.run();
        setEnabled(false);
    }
}
