package quiz.ui;

import objectview.field.FieldPath;
import quiz.QuizInputs.ConnectionField;
import quiz.graph.ConnectionRule;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class QuizConnectionEditor extends JPanel {
    private final Map<FieldPath, JComboBox<Object>> choices = new LinkedHashMap<>();

    public QuizConnectionEditor(List<ConnectionField> fields) {
        super(new BorderLayout());
        var rows = new JPanel(new GridLayout(0, 2, 8, 4));
        for (var field : fields) {
            var options = new ArrayList<Object>(List.of("No connection"));
            for (var kind : ConnectionRule.Kind.values()) {
                if (kind.supports(field.field())) options.add(kind);
            }
            if (options.size() == 1) continue;
            var picker = new JComboBox<>(options.toArray());
            var label = new JLabel(field.label());
            label.setLabelFor(picker);
            rows.add(label);
            rows.add(picker);
            choices.put(field.path(), picker);
        }
        add(rows, BorderLayout.NORTH);
    }

    public void onChange(Runnable change) {
        choices.values().forEach(picker -> picker.addActionListener(event -> change.run()));
    }

    public void selectRules(List<ConnectionRule> rules) {
        for (var rule : rules) {
            var picker = choices.get(rule.field());
            if (picker == null) continue;
            for (int i = 0; i < picker.getItemCount(); i++) {
                if (picker.getItemAt(i) == rule.kind()) picker.setSelectedIndex(i);
            }
        }
    }

    public List<ConnectionRule> rules() {
        var selected = new ArrayList<ConnectionRule>();
        choices.forEach((field, picker) -> {
            if (picker.getSelectedItem() instanceof ConnectionRule.Kind kind) {
                selected.add(new ConnectionRule(field, kind));
            }
        });
        return List.copyOf(selected);
    }
}
