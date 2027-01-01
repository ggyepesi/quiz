package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.StatementMapRefresh;
import domain.build.StandardExternalSourceFamilies;
import domain.compile.CompiledProjectModel;
import process.PhaseExplanation;
import domain.compile.transform.ReferentFieldLoad;
import domain.config.GeneratedProjectModel;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceEffect;
import domain.datasource.api.SourceExecutionPlan;
import domain.workbench.ui.OrderedChoiceList;

import javax.swing.ButtonGroup;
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
    /** Each field Enrich can fill, with how it reads. */
    private final Map<SourceExecutionPlan.Field, String> descriptions;
    private final Map<SourceExecutionPlan.Field, PhaseExplanation.PhaseExample> relationships;
    private final JRadioButton whole = new JRadioButton("Whole domain", true);
    private final JRadioButton fields = new JRadioButton("Selected fields");
    private final OrderedChoiceList<SourceExecutionPlan.Field> chosen;
    private final List<Runnable> changeListeners = new ArrayList<>();
    private volatile SourceExecutionPlan selection;
    private volatile List<SourceExecutionPlan.Field> relationshipFields = List.of();

    EnrichScopePanel(GeneratedProjectModel model, CompiledProjectModel compiled,
            SourceExecutionPlan sources, DomainStorage storage) {
        super(new BorderLayout(8, 8));
        this.sources = sources;
        relationships = StatementMapRefresh.available(model, compiled).stream().collect(Collectors.toMap(
                StatementMapRefresh.Selection::field,
                entry -> StatementMapRefresh.describe(model, compiled, entry, storage),
                (first, second) -> first, LinkedHashMap::new));
        descriptions = descriptions(model, sources);
        relationships.forEach((field, example) -> descriptions.put(field,
                model.findClass(field.className()).displayClassName() + " · "
                        + field.path() + " — replace values and rebuild backlinks"));
        var choices = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var group = new ButtonGroup();
        group.add(whole);
        group.add(fields);
        choices.add(whole);
        choices.add(fields);
        fields.setEnabled(!descriptions.isEmpty());
        whole.addActionListener(event -> updateSelection());
        fields.addActionListener(event -> updateSelection());
        var fieldOrder = Comparator.comparing((SourceExecutionPlan.Field field) ->
                model.findClass(field.className()).displayClassName())
                .thenComparing(SourceExecutionPlan.Field::path)
                .thenComparing(SourceExecutionPlan.Field::className);
        chosen = new OrderedChoiceList<>("Available fields", "Fields to enrich", fieldOrder);
        chosen.setName("enrich.fields");
        chosen.describe(this::describe);
        chosen.show(List.of(), List.copyOf(descriptions.keySet()));
        chosen.onChange(this::updateSelection);
        add(choices, BorderLayout.NORTH);
        add(chosen, BorderLayout.CENTER);
        updateSelection();
    }

    private static Map<SourceExecutionPlan.Field, String> descriptions(
            GeneratedProjectModel model, SourceExecutionPlan sources) {
        var families = StandardExternalSourceFamilies.create().families();
        var declared = sources.steps(BindingScope.FIELD_VALUE).stream()
                .filter(SourceExecutionPlan.Step::contributesEnrichedValues)
                .filter(step -> step.effect().at(SourceEffect.Stage.ENRICH).isPresent())
                .map(step -> new SourceExecutionPlan.Field(step.target().className(), step.target().fieldPath()))
                .distinct().toList();
        record Described(SourceExecutionPlan.Field field, String text) { }
        return declared.stream().map(field -> {
                    var plan = sources.fieldValues(List.of(field));
                    var clazz = model.findClass(field.className());
                    if (clazz == null || !ReferentFieldLoad.hasSelectedClaims(model, plan)
                            && families.stream().noneMatch(family -> family.configured(plan))) return null;
                    String reads = plan.steps().stream().map(step -> step.effect().reads())
                            .filter(text -> !text.isBlank()).distinct().collect(Collectors.joining(", "));
                    String text = clazz.displayClassName() + " · " + field.path()
                            + (reads.isEmpty() ? "" : " — reads " + reads);
                    return new Described(field, text);
                })
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toMap(Described::field, Described::text, (a, b) -> a, LinkedHashMap::new));
    }

    /** How a field reads in both halves of the chooser: class, field and what it reads. */
    String describe(SourceExecutionPlan.Field field) {
        return descriptions.getOrDefault(field, String.valueOf(field));
    }

    void onChange(Runnable listener) { changeListeners.add(listener); }
    SourceExecutionPlan selection() { return selection; }
    SourceExecutionPlan effectiveSources() { return selection == null ? sources : selection; }
    List<SourceExecutionPlan.Field> relationshipFields() { return relationshipFields; }
    List<PhaseExplanation.PhaseExample> relationshipPlan() {
        return relationshipFields.stream().map(relationships::get).toList();
    }
    boolean executable() {
        return selection == null || !selection.steps().isEmpty() || !relationshipFields.isEmpty();
    }

    private void updateSelection() {
        chosen.setVisible(fields.isSelected());
        selection = whole.isSelected() ? null : sources.fieldValues(chosen.chosen().stream()
                .filter(field -> !relationships.containsKey(field)).toList());
        relationshipFields = whole.isSelected() ? List.of()
                : chosen.chosen().stream().filter(relationships::containsKey).toList();
        changeListeners.forEach(Runnable::run);
    }
}
