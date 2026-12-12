package quiz;

import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.field.FieldSchema;
import objectview.group.ViewableGroup;
import objectview.render.Card;
import objectview.utils.swing.GridBagUtils;
import objectview.viewconfig.ViewConfig;
import quiz.graph.SixDegreesPaths;
import quiz.ui.QuizCardRole;
import quiz.ui.ShowAnswerAction;
import quiz.ui.HintPanel;

import javax.swing.*;
import java.awt.*;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public class QuizSixDegrees extends Quiz {
    private static final int ROUNDS = 10;
    private final Collection<? extends Viewable> loaded;
    private final List<FieldPath> connections;
    private Function<Viewable, FieldSchema> schemas = value -> null;
    private List<SixDegreesPaths.Round> rounds;
    private int roundIndex;
    private SixDegreesPaths.Round current;

    private JPanel pathPanel;
    private JButton revealNextButton;
    private ShowAnswerAction showAnswer;
    private JButton nextButton;

    private int revealedEdges = 0;

    QuizSixDegrees(ViewConfig viewConfig, ViewableGroup<?> group,
                   Map<String, ? extends Viewable> viewables, Collection<? extends Viewable> loaded,
                   List<FieldPath> connections) {
        super(viewConfig, viewConfig, group, viewables, true);
        frame.setTitle("Six Degrees");
        this.loaded = loaded;
        this.connections = List.copyOf(connections);
    }

    @Override public String prepareQuiz() {
        if (connections.isEmpty()) return "Select at least one connection field.";
        var endpoints = group == null ? loaded : group.getMembers();
        rounds = SixDegreesPaths.rounds(loaded, endpoints, connections, schemas,
                value -> keyExtractor.cardPaths(value, queryConfig), ROUNDS, random);
        return rounds.isEmpty() ? "No pairs are connected in two to six steps using these fields and group." : null;
    }

    @Override void setSchemas(Function<Viewable, FieldSchema> valueSchemas, Function<String, FieldSchema> typeSchemas) {
        super.setSchemas(valueSchemas, typeSchemas);
        schemas = valueSchemas;
    }

    @Override public void run() {
        String problem = rounds == null ? prepareQuiz() : null;
        SwingUtilities.invokeLater(() -> {
            frame.setLayout(new GridBagLayout());
            if (problem == null) drawNextRound();
            else showDone(problem);
            frame.setVisible(true);
        });
    }

    private void drawNextRound() {
        if (roundIndex == rounds.size()) {
            showDone("All connections explored.");
            return;
        }

        current = rounds.get(roundIndex++);
        revealedEdges = 0;

        frame.getContentPane().removeAll();

        JPanel main = new JPanel(new GridBagLayout());

        JLabel title = new JLabel("Find the connection", SwingConstants.CENTER);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 28f));

        main.add(title, GridBagUtils.spanning(
                0, 0, 2, 0.0, 0.0,
                GridBagConstraints.CENTER,
                GridBagConstraints.HORIZONTAL,
                new Insets(12, 12, 20, 12)));

        Card left = endpointCard(current.start());
        Card right = endpointCard(current.end());
        var leftHint = hintFor(current.start());
        var rightHint = hintFor(current.end());

        main.add(HintPanel.withClue(left, leftHint), GridBagUtils.weighted(
                0, 1, 1.0, 0.35,
                GridBagConstraints.NORTHWEST,
                GridBagConstraints.BOTH,
                new Insets(8, 8, 8, 8)));

        main.add(HintPanel.withClue(right, rightHint), GridBagUtils.weighted(
                1, 1, 1.0, 0.35,
                GridBagConstraints.NORTHWEST,
                GridBagConstraints.BOTH,
                new Insets(8, 8, 8, 8)));

        pathPanel = new JPanel();
        pathPanel.setLayout(new BoxLayout(pathPanel, BoxLayout.Y_AXIS));
        pathPanel.setBorder(BorderFactory.createTitledBorder("Shortest path"));

        JScrollPane pathScroll = new JScrollPane(pathPanel);

        main.add(pathScroll, GridBagUtils.weighted(
                0, 2, 2.0, 0.55,
                GridBagConstraints.NORTHWEST,
                GridBagConstraints.BOTH,
                new Insets(12, 8, 12, 8)));

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 8));

        revealNextButton = new JButton("Reveal next step");
        showAnswer = new ShowAnswerAction(this::revealAll);
        nextButton = new JButton("Next");

        revealNextButton.addActionListener(e -> revealNext());
        nextButton.addActionListener(e -> drawNextRound());

        var hint = HintPanel.button(leftHint, rightHint);
        if (hint != null) buttons.add(hint);
        buttons.add(revealNextButton);
        buttons.add(new JButton(showAnswer));
        buttons.add(nextButton);

        main.add(buttons, GridBagUtils.weighted(
                0, 3, 2.0, 0.0,
                GridBagConstraints.CENTER,
                GridBagConstraints.HORIZONTAL,
                new Insets(8, 8, 12, 8)));

        frame.add(main, GridBagUtils.weighted(
                0, 0, 1.0, 1.0,
                GridBagConstraints.CENTER,
                GridBagConstraints.BOTH,
                new Insets(0, 0, 0, 0)));

        frame.revalidate();
        frame.repaint();
    }

    private Card endpointCard(Viewable endpoint) {
        // The selected nested values belong to this prompt. Other graph vertices
        // don't have cards in the round for those fields to navigate to.
        return cardFactory.create(endpoint, queryConfig, QuizCardRole.PROMPT, List.of(),
                keyExtractor.cardPaths(endpoint, queryConfig));
    }

    private void revealNext() {
        if (revealedEdges == current.steps().size()) return;

        var step = current.steps().get(revealedEdges++);
        String arrow = step.forward() ? " → " : " ← ";
        var label = new JLabel(safeName(step.from()) + arrow + step.relationship() + arrow + safeName(step.to()));
        label.setFont(label.getFont().deriveFont(Font.PLAIN, 18f));
        label.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
        pathPanel.add(label);
        pathPanel.revalidate();
        pathPanel.repaint();

        boolean more = revealedEdges < current.steps().size();
        revealNextButton.setEnabled(more);
        showAnswer.setEnabled(more);
    }

    private void revealAll() {
        while (revealedEdges < current.steps().size()) revealNext();
    }

    private void showDone(String text) {
        frame.getContentPane().removeAll();

        JLabel label = new JLabel(text, SwingConstants.CENTER);
        label.setFont(label.getFont().deriveFont(Font.BOLD, 28f));

        frame.add(label, GridBagUtils.weighted(
                0, 0, 1.0, 1.0,
                GridBagConstraints.CENTER,
                GridBagConstraints.BOTH,
                new Insets(20, 20, 20, 20)));

        frame.revalidate();
        frame.repaint();
    }
}
