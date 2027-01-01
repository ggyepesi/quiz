package quiz.ui;

import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.plan.LiteralPaths;
import objectview.plan.TypeShape;
import objectview.plan.ViewConfigDesugar;
import objectview.search.SortConfigEditor;
import quiz.ordering.QuizSort;
import quiz.ordering.SortDirection;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Search's Sort Config with a direction for every selected quiz field. */
final class QuizSortConfig extends JPanel {
    private final SortConfigEditor picker;
    private final TypeShape shape;
    private final JPanel directions = new JPanel(new GridLayout(0, 3, 8, 4));
    private final Map<String, SortDirection> direction = new LinkedHashMap<>();
    private final Map<String, String> labels = new LinkedHashMap<>();
    private final SortDirection initialDirection;
    private final Set<String> unavailable = new LinkedHashSet<>();
    private final List<String> priority = new ArrayList<>();
    private List<String> previouslyChecked;

    QuizSortConfig(Viewable sample, TypeShape shape, List<QuizSort.Choice> choices,
                   List<QuizSort.Field> saved, SortDirection initialDirection, Runnable changed) {
        super(new BorderLayout(0, 8));
        this.shape = shape;
        this.initialDirection = initialDirection;
        choices.forEach(choice -> labels.put(choice.field(), choice.label()));
        for (var field : saved) {
            direction.put(field.field(), field.direction());
            if (!labels.containsKey(field.field())) unavailable.add(field.field());
            priority.add(field.field());
        }
        var config = SavedQuizEditor.selection(saved.stream().map(QuizSort.Field::field).toList());
        picker = new SortConfigEditor(config, sample, false);
        picker.setConfigRows(config, sample, TypeShape.fieldTypes(shape), Set.of());
        var offered = labels.keySet().stream().map(FieldPath::parse).toList();
        var excluded = new LinkedHashSet<FieldPath>();
        exclude(shape, FieldPath.ROOT, offered, excluded);
        picker.setExcludedFieldPaths(excluded);
        previouslyChecked = checked();
        priority.removeIf(field -> !unavailable.contains(field) && !previouslyChecked.contains(field));
        add(picker, BorderLayout.CENTER);
        add(directions, BorderLayout.SOUTH);
        picker.setChangeListener(() -> {
            updatePriority();
            showDirections(changed);
            changed.run();
        });
        showDirections(changed);
    }

    private static void exclude(TypeShape shape, FieldPath parent, List<FieldPath> offered, Set<FieldPath> excluded) {
        if (shape == null) return;
        for (var field : shape.fields()) {
            var path = parent.append(field.name());
            if (offered.stream().noneMatch(candidate -> candidate.startsWith(path))) excluded.add(path);
            else if (!offered.contains(path)) exclude(shape.nested(field), path, offered, excluded);
        }
    }

    private List<String> checked() {
        var config = ViewConfigDesugar.preparedSelection(picker.getConfig(), shape);
        return LiteralPaths.leaves(config, shape).stream().map(path -> path.path().dotted())
                .filter(labels::containsKey).toList();
    }

    private void updatePriority() {
        var checked = checked();
        var now = new LinkedHashSet<>(checked);
        var before = new LinkedHashSet<>(previouslyChecked);
        if (now.equals(before) && !checked.equals(previouslyChecked)) {
            priority.clear();
            priority.addAll(checked);
            priority.addAll(unavailable);
        } else {
            priority.removeIf(field -> !now.contains(field) && !unavailable.contains(field));
            checked.stream().filter(field -> !priority.contains(field)).forEach(priority::add);
        }
        previouslyChecked = checked;
    }

    List<QuizSort.Field> sort() {
        return priority.stream().map(field -> new QuizSort.Field(field, direction.getOrDefault(field, initialDirection)))
                .toList();
    }

    private void showDirections(Runnable changed) {
        directions.removeAll();
        for (String field : priority) {
            if (unavailable.contains(field)) {
                directions.add(new JLabel(field + " (unavailable)"));
                var remove = new JButton("Remove");
                remove.addActionListener(event -> {
                    unavailable.remove(field);
                    priority.remove(field);
                    showDirections(changed);
                    changed.run();
                });
                directions.add(remove);
                directions.add(new JLabel());
                continue;
            }
            var select = new JComboBox<>(SortDirection.values());
            select.setSelectedItem(direction.getOrDefault(field, initialDirection));
            select.addActionListener(event -> direction.put(field, (SortDirection) select.getSelectedItem()));
            var label = new JLabel("Direction for " + labels.get(field));
            label.setLabelFor(select);
            directions.add(label);
            directions.add(select);
            var moves = new JPanel(new GridLayout(1, 2, 4, 0));
            moves.add(moveButton(field, -1, "up", changed));
            moves.add(moveButton(field, 1, "down", changed));
            directions.add(moves);
        }
        directions.revalidate();
        directions.repaint();
    }

    private JButton moveButton(String field, int offset, String movement, Runnable changed) {
        var move = new JButton("Move " + movement);
        move.getAccessibleContext().setAccessibleName("Move " + labels.get(field) + " " + movement);
        int target = priority.indexOf(field) + offset;
        move.setEnabled(target >= 0 && target < priority.size());
        move.addActionListener(event -> {
            int index = priority.indexOf(field);
            Collections.swap(priority, index, index + offset);
            showDirections(changed);
        });
        return move;
    }
}
