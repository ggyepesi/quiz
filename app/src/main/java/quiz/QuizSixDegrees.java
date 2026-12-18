package quiz;

import objectview.Viewable;
import objectview.field.FieldSchema;
import objectview.group.ViewableGroup;
import objectview.render.Card;
import objectview.utils.swing.GridBagUtils;
import objectview.viewconfig.ViewConfig;
import quiz.graph.ConnectionRule;
import quiz.graph.SixDegreesPaths;
import quiz.ui.QuizCardRole;
import quiz.ui.ShowAnswerAction;
import quiz.ui.HintPanel;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public class QuizSixDegrees extends Quiz {
    private static final int ROUNDS = 10;
    private final Collection<? extends Viewable> loaded;
    private final List<ConnectionRule> connections;
    private Function<Viewable, FieldSchema> schemas = value -> null;
    private List<SixDegreesPaths.Round> rounds;
    private SixDegreesPaths.PlayGraph playGraph;
    private List<SixDegreesPaths.Choice> choices;
    private int roundIndex;
    private SixDegreesPaths.Round current;

    private JPanel pathPanel;
    private JButton revealNextButton;
    private ShowAnswerAction showAnswer;
    private JButton addNodeButton;
    private JButton undoButton;
    private JComboBox<SixDegreesPaths.Choice> nodePicker;
    private JLabel feedback;
    private final List<SixDegreesPaths.Step> path = new ArrayList<>();
    private boolean shown;

    QuizSixDegrees(ViewConfig viewConfig, ViewableGroup<?> group,
                   Map<String, ? extends Viewable> viewables, Collection<? extends Viewable> loaded,
                   List<ConnectionRule> connections) {
        super(viewConfig, viewConfig, group, viewables, true);
        frame.setTitle("Six Degrees");
        this.loaded = loaded;
        this.connections = List.copyOf(connections);
    }

    @Override public String prepareQuiz() {
        if (connections.isEmpty()) return "Select at least one connection field.";
        var endpoints = group == null ? loaded : group.getMembers();
        var game = SixDegreesPaths.game(loaded, endpoints, connections, schemas,
                value -> keyExtractor.cardPaths(value, queryConfig), ROUNDS, random);
        rounds = game.rounds();
        playGraph = game.playGraph();
        choices = SixDegreesPaths.choices(loaded);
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
        path.clear();
        shown = false;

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
        pathPanel.setBorder(BorderFactory.createTitledBorder("Your path"));

        JScrollPane pathScroll = new JScrollPane(pathPanel);

        main.add(pathScroll, GridBagUtils.weighted(
                0, 2, 2.0, 0.55,
                GridBagConstraints.NORTHWEST,
                GridBagConstraints.BOTH,
                new Insets(12, 8, 12, 8)));

        JPanel controls = new JPanel(new BorderLayout());
        JPanel nextNode = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 4));
        nodePicker = new JComboBox<>(choices.toArray(SixDegreesPaths.Choice[]::new));
        nodePicker.setEditable(true);
        nodePicker.setSelectedIndex(-1);
        var nextLabel = new JLabel("Next node");
        nextLabel.setLabelFor(nodePicker);
        addNodeButton = new JButton("Add node");
        addNodeButton.addActionListener(event -> guessNode());
        if (nodePicker.getEditor().getEditorComponent() instanceof JTextField text) {
            text.setColumns(20);
            text.addActionListener(event -> {
                if (!nodePicker.isPopupVisible() && addNodeButton.isEnabled()) guessNode();
            });
        }
        feedback = new JLabel(" ", SwingConstants.CENTER);
        nextNode.add(nextLabel);
        nextNode.add(nodePicker);
        nextNode.add(addNodeButton);
        controls.add(nextNode, BorderLayout.NORTH);
        controls.add(feedback, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 8));
        revealNextButton = new JButton("Reveal next node");
        showAnswer = new ShowAnswerAction(this::revealAll);
        var nextButton = new JButton(roundIndex < rounds.size() ? "Next round" : "Finish");
        undoButton = new JButton("Undo last step");

        revealNextButton.addActionListener(e -> revealNext());
        undoButton.addActionListener(e -> {
            if (path.isEmpty() || shown) return;
            path.removeLast();
            feedback.setText("Last step undone.");
            repaintPath();
        });
        nextButton.addActionListener(e -> drawNextRound());

        var hint = HintPanel.button(leftHint, rightHint);
        if (hint != null) buttons.add(hint);
        buttons.add(revealNextButton);
        buttons.add(undoButton);
        buttons.add(new JButton(showAnswer));
        buttons.add(nextButton);
        controls.add(buttons, BorderLayout.SOUTH);

        main.add(controls, GridBagUtils.weighted(
                0, 3, 2.0, 0.0,
                GridBagConstraints.CENTER,
                GridBagConstraints.HORIZONTAL,
                new Insets(8, 8, 12, 8)));

        frame.add(main, GridBagUtils.weighted(
                0, 0, 1.0, 1.0,
                GridBagConstraints.CENTER,
                GridBagConstraints.BOTH,
                new Insets(0, 0, 0, 0)));

        repaintPath();
    }

    private Card endpointCard(Viewable endpoint) {
        // The selected nested values belong to this prompt. Other graph vertices
        // don't have cards in the round for those fields to navigate to.
        return cardFactory.create(endpoint, queryConfig, QuizCardRole.PROMPT, List.of(),
                keyExtractor.cardPaths(endpoint, queryConfig));
    }

    private void guessNode() {
        Object entry = nodePicker.getEditor().getItem();
        var choice = entry instanceof SixDegreesPaths.Choice selected ? selected
                : choices.stream().filter(value -> value.label().equalsIgnoreCase(
                        java.util.Objects.toString(entry, "").strip())).findFirst().orElse(null);
        if (choice == null) {
            feedback.setText("Choose a card from the list.");
            return;
        }
        extend(choice.key());
    }

    private void revealNext() { extend(null); }

    private void extend(String guess) {
        var travelled = new ArrayList<String>();
        travelled.add(SixDegreesPaths.nodeKey(current.start()));
        for (var step : path) travelled.add(SixDegreesPaths.nodeKey(step.to()));
        try {
            var step = playGraph.next(travelled, SixDegreesPaths.nodeKey(current.end()), guess);
            if (step == null) {
                feedback.setText("Dead end. Undo a step to try another route.");
                return;
            }
            path.add(step);
            nodePicker.setSelectedIndex(-1);
            nodePicker.getEditor().setItem(null);
            feedback.setText(step.to() == current.end() ? "Path complete."
                    : guess == null ? "Next node revealed." : " ");
            repaintPath();
        } catch (IllegalArgumentException failure) {
            feedback.setText(failure.getMessage());
        }
    }

    private void repaintPath() {
        pathPanel.removeAll();
        for (var step : path) {
            for (var reason : step.reasons()) {
                String arrow = reason.undirected() ? " — " : reason.forward() ? " → " : " ← ";
                var label = new JLabel(safeName(step.from()) + arrow + reason.relationship() + arrow + safeName(step.to()));
                label.setFont(label.getFont().deriveFont(Font.PLAIN, 18f));
                label.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
                pathPanel.add(label);
            }
        }
        boolean more = !shown && (path.isEmpty() || path.getLast().to() != current.end());
        revealNextButton.setEnabled(more);
        showAnswer.setEnabled(more);
        addNodeButton.setEnabled(more);
        nodePicker.setEnabled(more);
        undoButton.setEnabled(!shown && !path.isEmpty());
        pathPanel.revalidate();
        pathPanel.repaint();
    }

    private void revealAll() {
        shown = true;
        path.clear();
        path.addAll(current.steps());
        feedback.setText("Shortest path shown.");
        repaintPath();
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
