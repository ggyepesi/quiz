package quiz.app;

import objectview.utils.swing.SwingWindowActivation;
import quiz.QuizFactory;

import javax.swing.SwingUtilities;

/** Desktop composition root for choosing a built domain and starting a quiz. */
public final class QuizApp {
    private QuizApp() { }

    public static void main(String[] args) {
        SwingWindowActivation.rememberApplicationWindows();
        SwingUtilities.invokeLater(QuizFactory::showQuizSelector);
    }
}
