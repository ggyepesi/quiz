package quiz.ocr.app;

import quiz.ocr.LogoMaskBlurEditor;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/** Desktop composition root for authoring quiz image masks. */
public final class LogoMaskBlurEditorApp {
    private LogoMaskBlurEditorApp() { }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            var window = new JFrame("Logo Mask Blur Editor");
            window.setContentPane(new LogoMaskBlurEditor());
            window.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            window.setSize(1500, 850);
            window.setLocationByPlatform(true);
            window.setVisible(true);
        });
    }
}
