package domain.datasource.graphhistory.app;

import domain.datasource.graph.execution.QualifiedGraphClosure.Decision;
import domain.datasource.graphhistory.HistoryClosureProject;
import domain.datasource.graphhistory.ui.HistoryClosurePanel;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import java.nio.file.Path;
import java.util.Arrays;

public final class HistoryClosureApp {
    private HistoryClosureApp() {}

    public static void main(String[] args) throws Exception {
        var paths = Arrays.stream(args).filter(arg -> !arg.equals("--check")).toList();
        if (paths.size() != 2) throw new IllegalArgumentException("Supply the saved model and evidence file.");
        Path model = Path.of(paths.getFirst());
        Path evidence = Path.of(paths.getLast());
        System.out.println("Loading " + model + " and " + evidence);
        var project = HistoryClosureProject.load(model, evidence);
        if (Arrays.asList(args).contains("--check")) {
            var result = project.run();
            System.out.printf("%d rulers, %d pairs expanded%n", result.rulers().size(), result.expanded().size());
            for (Decision decision : Decision.values()) {
                long count = result.candidates().values().stream().filter(row -> row.decision() == decision).count();
                System.out.printf("%s · %d%n", decision, count);
            }
            return;
        }
        SwingUtilities.invokeLater(() -> {
            var frame = new JFrame(project.projectName());
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            frame.setContentPane(new HistoryClosurePanel(project));
            frame.setSize(1190, 780);
            frame.setLocationByPlatform(true);
            frame.setVisible(true);
        });
    }
}
