package domain.workbench.modelbuilder.ui;

import objectview.utils.swing.GridBagUtils;
import domain.config.ClassConfigurationProjection;
import domain.config.DatasourceClass;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.ClassExtensionRules;
import domain.config.OpenMapBinding;
import domain.datasource.Datasources;
import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceRecipe;
import process.swing.Dialogs;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JList;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JOptionPane;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The class settings shared by all production kinds.
 *
 * <p>Four kind editors each decided independently how many of these to show. A Statement
 * class had a name and no alias or base; an Aggregate class had none of the three, so it
 * could not be renamed at all — {@code RenameClass} is used by the Source, Statement and
 * Owned panels and by nothing else, which is why renaming an aggregate was not merely
 * hidden but absent. Nothing in the model or the validator restricts alias or a base by
 * kind. Which bases are legal is a model rule shared with validation, not a choice each
 * kind editor reconstructs.
 *
 * <p>These are class facts, not kind facts. Each panel keeps only what its kind adds.
 */
final class ClassHeaderEditor extends JPanel {

    private static final String NO_BASE = "(none)";

    private final JTextField className = new JTextField(18);
    private final JTextField alias = new JTextField(18);
    private final JComboBox<String> baseClass = new JComboBox<>();
    private final JCheckBox excludeFromQuiz = new JCheckBox("Hide as quiz input");
    private final JCheckBox groupMembersOnly = new JCheckBox("Show only in groups");
    private final JComboBox<String> mapMethod = new JComboBox<>();
    private final JButton mapDeclaration = new JButton("Open method declaration");
    private FormRow mapDeclarationRow;
    private Consumer<DatasourceClass.Method> onMapDeclaration = ignored -> { };
    private final JComboBox<String> mapArgumentField = new JComboBox<>();
    private final JLabel mapArgument = new JLabel("Argument");
    private final JLabel mapIdentity = new JLabel();
    private FormRow mapIdentityRow;
    private final JLabel mapResultLabel = new JLabel("Result type");
    private final JLabel mapResult = new JLabel();
    private final JLabel mapTriggerLabel = new JLabel("Runs when");
    private final JLabel mapTrigger = new JLabel();
    private final DatasourceRegistry datasources = Datasources.standard();
    private final Map<String, MapMethod> mapMethods = new LinkedHashMap<>();
    private final Map<String, ContextChoice> mapContextChoices = new LinkedHashMap<>();

    private record ContextChoice(JComboBox<String> field, FormRow row) { }


    private record MapMethod(DatasourceClass.Method declaration, MapViewOperation operation) { }

    private final Supplier<GeneratedProjectModel> project;
    private Consumer<Boolean> baseSelectionChanged = ignored -> { };
    private GeneratedClassModel clazz;

    /**
     * @param project the model that owns both the edited class and its possible bases
     */
    ClassHeaderEditor(Supplier<GeneratedProjectModel> project) {
        super(new GridBagLayout());
        this.project = project == null ? () -> null : project;
        buildUi();
    }

    private void buildUi() {
        setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 4, 3, 4);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;

        className.setToolTipText(
                "The name everything references. Use Rename class in the class tree to change it.");
        EditableComponents.keepReadOnly(className);
        GridBagUtils.labeledRow(this, c, 0, "Class name:", className);
        alias.setName("class.alias");
        alias.setToolTipText("<html>Display alias: what the UI shows for this class "
                + "instead of its name. Pure presentation — the class name stays the "
                + "identity everything references, so aliasing never breaks the "
                + "model.</html>");
        GridBagUtils.labeledRow(this, c, 1, "Alias:", alias);
        baseClass.setName("class.superclass");
        baseClass.setToolTipText("<html>Extend another class: this class inherits its "
                + "fields and adds its own.</html>");
        baseClass.addActionListener(event -> {
            baseSelectionChanged.accept(hasSelectedBase());
            reloadMapArgumentFields((String) mapArgumentField.getSelectedItem());
            reloadMapContextFields(contextParameters());
        });
        GridBagUtils.labeledRow(this, c, 2, ClassConfigurationProjection.SUPERCLASS_LABEL + ":", baseClass);

        excludeFromQuiz.setName("class.excludeFromQuiz");
        excludeFromQuiz.setToolTipText("Hide this class in desktop QuizApp. Its instances, fields and groups stay available elsewhere.");
        GridBagUtils.labeledRow(this, c, 3, "QuizApp:", excludeFromQuiz);
        groupMembersOnly.setName("class.groupMembersOnly");
        groupMembersOnly.setToolTipText("Show these records in their groups. Hide the standalone class in the instances window, web app and QuizApp.");
        GridBagUtils.labeledRow(this, c, 4, "Instances:", groupMembersOnly);

        mapMethod.setName("class.openMap.method");
        mapMethod.setToolTipText("Choose a map method from this project's datasource classes. Use Import class… to bring in a datasource class.");
        mapMethod.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean selected, boolean focused) {
                var choice = mapMethods.get(value);
                Object caption = choice == null ? value : choice.declaration().owner().name() + "." + choice.declaration().operationId();
                return super.getListCellRendererComponent(list, caption, index, selected, focused);
            }
        });
        mapMethod.addActionListener(event -> refreshQuizAvailability());
        GridBagUtils.labeledRow(this, c, 5, "Open map method", mapMethod);
        mapArgumentField.setName("class.openMap.argumentField");
        mapArgument.setLabelFor(mapArgumentField);
        GridBagUtils.labeledRow(this, c, 6, mapArgument, mapArgumentField);
        mapIdentityRow = FormRow.add(this, c, 6, "Argument", mapIdentity);
        GridBagUtils.labeledRow(this, c, 7, mapResultLabel, mapResult);
        GridBagUtils.labeledRow(this, c, 8, mapTriggerLabel, mapTrigger);
        mapDeclaration.setName("class.openMap.declaration");
        mapDeclaration.addActionListener(event -> {
            var method = mapMethods.get(mapMethod.getSelectedItem());
            if (method != null) onMapDeclaration.accept(method.declaration());
        });
        mapDeclarationRow = FormRow.add(this, c, 9, "Declaration", mapDeclaration);
        mapDeclarationRow.applicable(false);
        int row = 10;
        for (var provider : datasources.providers()) {
            for (var operation : provider.operations()) {
                if (!(operation instanceof MapViewOperation map)) continue;
                for (var argument : map.contextArguments()) {
                    if (mapContextChoices.containsKey(argument.key())) continue;
                    var field = new JComboBox<String>();
                    field.setName("class.openMap." + argument.key());
                    field.setToolTipText(argument.help());
                    var contextRow = FormRow.add(this, c, row++, argument.label(), field);
                    contextRow.applicable(false);
                    mapContextChoices.put(argument.key(), new ContextChoice(field, contextRow));
                }
            }
        }
    }

    void onBaseSelectionChanged(Consumer<Boolean> listener) {
        baseSelectionChanged = listener == null ? ignored -> { } : listener;
    }

    void onMapDeclaration(Consumer<DatasourceClass.Method> listener) {
        onMapDeclaration = listener;
    }

    boolean hasSelectedBase() {
        return !selectedBase().isEmpty();
    }

    private String selectedBase() {
        Object selected = baseClass.getSelectedItem();
        return selected == null || NO_BASE.equals(selected) ? "" : selected.toString();
    }

    void show(GeneratedClassModel value) {
        clazz = value;
        className.setText(value == null ? "" : value.className());
        alias.setText(value == null ? "" : value.alias());

        var bases = new DefaultComboBoxModel<String>();
        bases.addElement(NO_BASE);
        String self = value == null ? "" : value.className();
        for (GeneratedClassModel candidate :
                ClassExtensionRules.candidates(project.get(), value)) {
            String name = candidate.className();
            if (!name.isBlank() && !name.equals(self)) bases.addElement(name);
        }
        String base = value == null ? "" : value.baseClassName();
        bases.setSelectedItem(base.isBlank() ? NO_BASE : base);
        baseClass.setModel(bases);
        baseSelectionChanged.accept(hasSelectedBase());

        boolean graph = value != null && value.classKind().identityFromClassifiedCandidate();
        excludeFromQuiz.setSelected(graph || value != null && value.excludeFromQuiz());
        groupMembersOnly.setSelected(value != null && value.groupMembersOnly());
        var binding = OpenMapBinding.of(value);
        String selectedMethod = binding == null ? NO_BASE
                : binding.recipe().providerId() + "." + binding.recipe().operationId();
        mapMethods.clear();
        var model = project.get();
        if (model != null) {
            for (var source : model.datasourceClasses()) {
                for (var declaration : source.methods()) {
                    datasources.operation(source.providerId(), declaration.operationId(), MapViewOperation.class)
                            .ifPresent(method -> mapMethods.put(declaration.reference(),
                                    new MapMethod(declaration, method)));
                }
            }
        }
        var choices = new DefaultComboBoxModel<String>();
        choices.addElement(NO_BASE);
        mapMethods.keySet().forEach(choices::addElement);
        if (!NO_BASE.equals(selectedMethod) && !mapMethods.containsKey(selectedMethod)) {
            choices.addElement(selectedMethod);
        }
        choices.setSelectedItem(selectedMethod);
        mapMethod.setModel(choices);
        var method = mapMethods.get(selectedMethod);
        reloadMapArgumentFields(method == null ? null : method.operation().fieldArgument()
                .map(argument -> binding.recipe().parameter(argument.key())).orElse(null));
        reloadMapContextFields(binding == null ? Map.of() : binding.recipe().parameters());
        refreshQuizAvailability();
    }

    private void reloadMapContextFields(Map<String, String> parameters) {
        var draft = clazz == null ? null : clazz.copy();
        if (draft != null) draft.baseClassName(selectedBase());
        var fields = OpenMapBinding.referenceFields(project.get(), draft);
        mapContextChoices.forEach((key, choice) -> {
            var values = new DefaultComboBoxModel<String>();
            values.addElement(NO_BASE);
            fields.forEach(values::addElement);
            values.setSelectedItem(parameters.getOrDefault(key, NO_BASE));
            choice.field().setModel(values);
        });
    }

    private Map<String, String> contextParameters() {
        var parameters = new LinkedHashMap<String, String>();
        mapContextChoices.forEach((key, choice) -> addSelectedField(parameters, key, choice.field()));
        return parameters;
    }

    private static void addSelectedField(Map<String, String> parameters, String key, JComboBox<String> chooser) {
        if (chooser.getSelectedItem() instanceof String field && !NO_BASE.equals(field) && !field.isBlank()) {
            parameters.put(key, field);
        }
    }

    private void reloadMapArgumentFields(String selected) {
        var choices = new DefaultComboBoxModel<String>();
        choices.addElement(NO_BASE);
        var draft = clazz == null ? null : clazz.copy();
        if (draft != null) draft.baseClassName(selectedBase());
        OpenMapBinding.textFields(project.get(), draft).forEach(choices::addElement);
        choices.setSelectedItem(selected == null || selected.isBlank() ? NO_BASE : selected);
        mapArgumentField.setModel(choices);
    }

    void refreshQuizAvailability() {
        boolean editable = clazz != null && !clazz.isImported()
                && !clazz.classKind().identityFromClassifiedCandidate();
        excludeFromQuiz.setEnabled(editable);
        groupMembersOnly.setEnabled(editable);
        mapMethod.setEnabled(editable && mapMethod.getItemCount() > 1);
        String selected = (String) mapMethod.getSelectedItem();
        var method = mapMethods.get(selected);
        boolean configured = selected != null && !NO_BASE.equals(selected);
        mapDeclarationRow.applicable(method != null);
        mapDeclaration.setEnabled(method != null);
        var field = method == null ? null : method.operation().fieldArgument().orElse(null);
        mapArgument.setVisible(field != null);
        mapArgumentField.setVisible(field != null);
        mapIdentityRow.applicable(method != null && field == null);
        mapIdentity.setText(method == null ? "" : method.operation().argumentLabel());
        mapResultLabel.setVisible(method != null);
        mapResult.setVisible(method != null);
        mapTriggerLabel.setVisible(configured);
        mapTrigger.setVisible(configured);
        mapArgumentField.setEnabled(editable && field != null);
        var context = method == null ? List.<String>of()
                : method.operation().contextArguments().stream().map(argument -> argument.key()).toList();
        mapContextChoices.forEach((key, choice) -> {
            choice.row().applicable(context.contains(key));
            choice.field().setEnabled(editable && context.contains(key));
        });
        mapArgument.setText(field == null ? "" : field.label());
        mapArgumentField.setToolTipText(field == null ? null : field.help());
        mapResult.setText(method == null ? "" : method.operation().outputSchema().kind().toString());
        if (method != null && clazz != null) {
            var draft = mapBinding(clazz, method);
            mapTrigger.setText(method.operation().effect(draft).runsDuringText());
        } else {
            mapTrigger.setText(configured ? "Method unavailable" : "");
        }
    }

    private SourceBinding mapBinding(GeneratedClassModel owner, MapMethod method) {
        var operation = method.operation();
        var parameters = new LinkedHashMap<String, String>();
        operation.fieldArgument().ifPresent(argument -> addSelectedField(parameters, argument.key(), mapArgumentField));
        operation.contextArguments().forEach(argument ->
                addSelectedField(parameters, argument.key(), mapContextChoices.get(argument.key()).field()));
        return OpenMapBinding.bind(owner, new SourceRecipe(method.declaration().owner().providerId(), operation.id(), parameters));
    }

    /**
     * Writes the editable alias and base back. The class name is displayed here but
     * authored only by the tree's explicit Rename class action.
     */
    boolean applyEdits() {
        try {
            writeEdits(clazz);
            return true;
        } catch (IllegalArgumentException invalid) {
            Dialogs.showMessage(this, invalid.getMessage(), "Class settings", JOptionPane.WARNING_MESSAGE);
            return false;
        }
    }

    void writeEdits(GeneratedClassModel clazz) {
        if (clazz == null || clazz.isImported()) return;
        String selectedBase = selectedBase();
        boolean ordinaryClass = !clazz.classKind().identityFromClassifiedCandidate();
        SourceBinding openMap = null;
        if (ordinaryClass && mapMethod.getSelectedItem() != null && !NO_BASE.equals(mapMethod.getSelectedItem())) {
            var method = mapMethods.get(mapMethod.getSelectedItem());
            if (method == null) throw new IllegalArgumentException("The selected Open map method is unavailable.");
            openMap = mapBinding(clazz, method);
            var candidate = clazz.copy();
            candidate.baseClassName(selectedBase);
            OpenMapBinding.validate(project.get(), candidate, openMap, datasources);
        }
        clazz.alias(alias.getText());
        if (!selectedBase.equals(clazz.baseClassName())) {
            clazz.baseClassName(selectedBase);
            var projectModel = project.get();
            var declaration = projectModel == null ? null : projectModel.findClass(selectedBase);
            if (declaration != null) clazz.baseClassId(declaration.declarationId());
        }
        if (ordinaryClass) {
            clazz.excludeFromQuiz(excludeFromQuiz.isSelected());
            clazz.groupMembersOnly(groupMembersOnly.isSelected());
            OpenMapBinding.replace(clazz, openMap);
        }
    }
}
