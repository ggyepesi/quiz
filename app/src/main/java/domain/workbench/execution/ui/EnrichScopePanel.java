package domain.workbench.execution.ui;

import domain.build.StandardExternalSourceFamilies;
import domain.compile.transform.ReferentFieldLoad;
import domain.config.GeneratedProjectModel;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceEffect;
import domain.datasource.api.SourceExecutionPlan;
import domain.workbench.ui.OrderedChoiceList;
import objectview.render.FieldLabels;

import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Selects which prepared field recipes this Enrich run can execute. */
final class EnrichScopePanel extends JPanel {
    private final SourceExecutionPlan sources;
    /** Each field Enrich can fill, with how it reads, in the order the chooser offers them. */
    private final Map<SourceExecutionPlan.Field, String> descriptions;
    private final JRadioButton whole = new JRadioButton("Whole domain", true);
    private final JRadioButton fields = new JRadioButton("Selected fields");
    private final OrderedChoiceList<SourceExecutionPlan.Field> chosen = new OrderedChoiceList<>(false);
    private final JLabel summary = new JLabel();
    private final List<Runnable> changeListeners = new ArrayList<>();
    private volatile SourceExecutionPlan selection;

    EnrichScopePanel(GeneratedProjectModel model, SourceExecutionPlan sources) {
        super(new BorderLayout(8, 8));
        this.sources = sources;
        descriptions = descriptions(model, sources);
        var choices = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var group = new ButtonGroup();
        group.add(whole);
        group.add(fields);
        choices.add(whole);
        choices.add(fields);
        fields.setEnabled(!descriptions.isEmpty());
        whole.addActionListener(event -> updateSelection());
        fields.addActionListener(event -> updateSelection());
        chosen.setName("enrich.fields");
        chosen.title("Fields to enrich");
        chosen.describe(this::describe);
        chosen.show(List.of(), List.copyOf(descriptions.keySet()));
        chosen.onChange(this::updateSelection);
        var notes = new JPanel();
        notes.setLayout(new BoxLayout(notes, BoxLayout.Y_AXIS));
        notes.add(summary);
        notes.add(new JLabel("Self-reference rule: will not run. Enrich adds values without reifying statements."));
        add(choices, BorderLayout.NORTH);
        add(chosen, BorderLayout.CENTER);
        add(notes, BorderLayout.SOUTH);
        updateSelection();
    }

    private static Map<SourceExecutionPlan.Field, String> descriptions(
            GeneratedProjectModel model, SourceExecutionPlan sources) {
        var families = StandardExternalSourceFamilies.create().families();
        var declared = sources.steps(BindingScope.FIELD_VALUE).stream()
                .filter(step -> step.target().slot().suppliesFieldValues())
                .filter(step -> step.effect().at(SourceEffect.Stage.ENRICH).isPresent())
                .map(step -> new SourceExecutionPlan.Field(step.target().className(), step.target().fieldPath()))
                .distinct().toList();
        record Described(SourceExecutionPlan.Field field, String owner, String text) { }
        return declared.stream().map(field -> {
                    var plan = sources.fieldValues(List.of(field));
                    var clazz = model.findClass(field.className());
                    if (clazz == null || !ReferentFieldLoad.hasSelectedClaims(model, plan)
                            && families.stream().noneMatch(family -> family.configured(plan))) return null;
                    String reads = plan.steps().stream().map(step -> step.effect().reads())
                            .filter(text -> !text.isBlank()).distinct().collect(Collectors.joining(", "));
                    String text = clazz.displayClassName() + " · " + FieldLabels.humanize(field.path())
                            + (reads.isEmpty() ? "" : " — reads " + reads);
                    return new Described(field, clazz.displayClassName(), text);
                })
                .filter(java.util.Objects::nonNull)
                .sorted(Comparator.comparing(Described::owner).thenComparing(Described::text))
                .collect(Collectors.toMap(Described::field, Described::text, (a, b) -> a, LinkedHashMap::new));
    }

    /** How a field reads in both halves of the chooser: class, field and what it reads. */
    String describe(SourceExecutionPlan.Field field) {
        return descriptions.getOrDefault(field, String.valueOf(field));
    }

    void onChange(Runnable listener) { changeListeners.add(listener); }
    SourceExecutionPlan selection() { return selection; }
    SourceExecutionPlan effectiveSources() { return selection == null ? sources : selection; }
    boolean executable() { return selection == null || !selection.steps().isEmpty(); }

    private void updateSelection() {
        chosen.setEditingEnabled(fields.isSelected());
        var picked = chosen.chosen();
        selection = whole.isSelected() ? null : sources.fieldValues(picked);
        summary.setText(whole.isSelected() ? "Fill available values across the domain."
                : picked.isEmpty() ? "Add the fields to enrich."
                : "Fields selected for this run: " + picked.size());
        changeListeners.forEach(Runnable::run);
    }
}
