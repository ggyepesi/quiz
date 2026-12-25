package quiz;

import domain.workbench.ui.SimpleDocumentListener;
import objectview.Viewable;
import objectview.field.FieldSchema;
import objectview.group.ViewableGroup;
import objectview.render.Card;
import objectview.utils.swing.GridBagUtils;
import objectview.viewconfig.ViewConfig;
import quiz.graph.ConnectionRule;
import quiz.graph.SixDegreesPaths;
import quiz.graph.SixDegreesPaths.MoveMode;
import quiz.graph.SixDegreesPaths.MoveStatus;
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
    private final MoveMode moveMode;
    private Function<Viewable, FieldSchema> schemas = value -> null;
    private List<SixDegreesPaths.Round> rounds;
    private SixDegreesPaths.PlayGraph playGraph;
    private List<SixDegreesPaths.Choice> choices;
    private int roundIndex;
    private SixDegreesPaths.Round current;
    private SixDegreesPaths.Position position;

    private JPanel pathPanel;
    private JPanel movePanel;
    private JButton revealNextButton;
    private ShowAnswerAction showAnswer;
    private JButton addNodeButton;
    private JButton undoButton;
    private JComboBox<SixDegreesPaths.Choice> nodePicker;
    private JTextField moveSearch;
    private JList<SixDegreesPaths.Choice> moveList;
    private JLabel progress;
    private JLabel feedback;
    private final List<SixDegreesPaths.Step> path = new ArrayList<>();
    private boolean shown;

    QuizSixDegrees(ViewConfig viewConfig, ViewableGroup<?> group,
                   Map<String, ? extends Viewable> viewables, Collection<? extends Viewable> loaded,
                   List<ConnectionRule> connections) {
        this(viewConfig, group, viewables, loaded, connections, MoveMode.FREE);
    }

    QuizSixDegrees(ViewConfig viewConfig, ViewableGroup<?> group,
                   Map<String, ? extends Viewable> viewables, Collection<? extends Viewable> loaded,
                   List<ConnectionRule> connections, MoveMode moveMode) {
        super(viewConfig, viewConfig, group, viewables, true);
        frame.setTitle("Six Degrees");
        this.loaded = loaded;
        this.connections = List.copyOf(connections);
        this.moveMode = moveMode;
    }

    @Override public String prepareQuiz() {
        if (connections.isEmpty()) return "Select at least one connection field.";
        var endpoints = group == null ? loaded : group.getMembers();
        var game = SixDegreesPaths.game(loaded, endpoints, connections, schemas,
                value -> keyExtractor.cardPaths(value, queryConfig), ROUNDS, random);
        rounds = game.rounds();
        playGraph = game.playGraph();
        choices = moveMode == MoveMode.FREE ? SixDegreesPaths.choices(loaded) : List.of();
        return rounds.isEmpty() ? SixDegreesPaths.noRounds() : null;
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
        position = playGraph.position(travelled(), destination(), moveMode);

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
        movePanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 4));
        configureMoveControls();
        progress = new JLabel("", SwingConstants.CENTER);
        feedback = new JLabel(" ", SwingConstants.CENTER);
        controls.add(movePanel, BorderLayout.NORTH);
        var statusPanel = new JPanel(new GridLayout(0, 1));
        statusPanel.add(progress);
        statusPanel.add(feedback);
        controls.add(statusPanel, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 8));
        revealNextButton = new JButton("Reveal next node");
        showAnswer = new ShowAnswerAction(this::revealAll);
        showAnswer.putValue(Action.NAME, "Show solution");
        var nextButton = new JButton(roundIndex < rounds.size() ? "Next round" : "Finish");
        undoButton = new JButton("Undo last move");

        revealNextButton.addActionListener(e -> revealNext());
        undoButton.addActionListener(e -> {
            if (path.isEmpty() || shown) return;
            path.removeLast();
            position = playGraph.position(travelled(), destination(), moveMode);
            feedback.setText("Last move undone.");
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

    private void configureMoveControls() {
        if (moveMode == MoveMode.ABCD) return;
        addNodeButton = new JButton("Add node");
        if (moveMode == MoveMode.LIST) {
            moveSearch = new JTextField(16);
            var searchLabel = new JLabel("Find a connected card");
            searchLabel.setLabelFor(moveSearch);
            moveList = new JList<>();
            moveList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            moveList.setVisibleRowCount(4);
            moveList.getAccessibleContext().setAccessibleName("Connected cards");
            moveList.addListSelectionListener(event -> addNodeButton.setEnabled(moveList.getSelectedValue() != null));
            moveSearch.getDocument().addDocumentListener(SimpleDocumentListener.of(this::filterMoves));
            addNodeButton.addActionListener(event -> {
                var choice = moveList.getSelectedValue();
                if (choice != null) extend(choice.key());
            });
            movePanel.add(searchLabel);
            movePanel.add(moveSearch);
            movePanel.add(new JScrollPane(moveList));
        } else {
            nodePicker = new JComboBox<>(choices.toArray(SixDegreesPaths.Choice[]::new));
            nodePicker.setEditable(true);
            nodePicker.setSelectedIndex(-1);
            var nextLabel = new JLabel("Next node");
            nextLabel.setLabelFor(nodePicker);
            addNodeButton.addActionListener(event -> guessNode());
            if (nodePicker.getEditor().getEditorComponent() instanceof JTextField text) {
                text.setColumns(20);
                text.addActionListener(event -> {
                    if (!nodePicker.isPopupVisible() && addNodeButton.isEnabled()) guessNode();
                });
            }
            movePanel.add(nextLabel);
            movePanel.add(nodePicker);
        }
        movePanel.add(addNodeButton);
    }

    private void filterMoves() {
        var term = moveSearch.getText().strip().toLowerCase(java.util.Locale.ROOT);
        moveList.setListData(position.choices().stream()
                .filter(choice -> choice.label().toLowerCase(java.util.Locale.ROOT).contains(term))
                .toArray(SixDegreesPaths.Choice[]::new));
        addNodeButton.setEnabled(false);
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

    private List<String> travelled() {
        var travelled = new ArrayList<String>();
        travelled.add(SixDegreesPaths.nodeKey(current.start()));
        for (var step : path) travelled.add(SixDegreesPaths.nodeKey(step.to()));
        return travelled;
    }

    private String destination() { return SixDegreesPaths.nodeKey(current.end()); }

    private void extend(String guess) {
        if (shown || position.status() != MoveStatus.PLAYING) return;
        try {
            var move = playGraph.move(travelled(), destination(), guess, moveMode);
            position = move.position();
            if (move.step() != null) path.add(move.step());
            if (moveMode == MoveMode.FREE) {
                nodePicker.setSelectedIndex(-1);
                nodePicker.getEditor().setItem(null);
            }
            feedback.setText(moveFeedback(move, guess));
            repaintPath();
        } catch (IllegalArgumentException failure) {
            feedback.setText(failure.getMessage());
        }
    }

    private String moveFeedback(SixDegreesPaths.Move move, String guess) {
        return switch (move.position().status()) {
            case DEAD_END -> "Dead end. This attempt failed. Undo the last move or show the solution.";
            case COMPLETE -> "Path complete.";
            case PLAYING -> {
                if (move.step() == null) yield "That card is not connected to the current card.";
                if (guess == null) yield "Next node revealed.";
                yield moveMode == MoveMode.ABCD && !move.shortest() ? "That move takes a detour." : " ";
            }
        };
    }

    private void repaintPath() {
        progress.setText(pathProgress());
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
        boolean more = !shown && position.status() == MoveStatus.PLAYING;
        revealNextButton.setEnabled(more);
        showAnswer.setEnabled(!shown && position.status() != MoveStatus.COMPLETE);
        movePanel.setVisible(more);
        switch (moveMode) {
            case FREE -> {
                addNodeButton.setEnabled(more);
                nodePicker.setEnabled(more);
            }
            case LIST -> {
                moveSearch.setText("");
                filterMoves();
            }
            case ABCD -> showChoices();
        }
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

    private String pathProgress() {
        int shortest = current.steps().size();
        String text = "Shortest from start: " + shortest + " steps";
        if (shown) return text;
        int taken = path.size();
        text += " · Steps taken: " + taken;
        Integer remaining = position.stepsRemaining();
        if (remaining == null || taken == 0) return text;
        if (remaining > 0) text += " · Shortest from here: " + remaining;
        int extra = taken + remaining - shortest;
        if (extra > 0) text += (remaining > 0 ? " · At least " : " · ")
                + extra + (extra == 1 ? " extra step" : " extra steps");
        return text;
    }

    private void showChoices() {
        movePanel.removeAll();
        var options = position.choices();
        for (int index = 0; index < options.size(); index++) {
            var choice = options.get(index);
            var button = new JButton("ABCD".charAt(index) + ". " + choice.label());
            button.addActionListener(event -> extend(choice.key()));
            movePanel.add(button);
        }
    }
}
