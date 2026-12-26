package domain.workbench.modelbuilder.ui;

import domain.config.PopulationRecipe;
import domain.workbench.ui.SimpleDocumentListener;
import objectview.utils.swing.GridBagUtils;
import process.swing.Dialogs;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.WindowConstants;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.function.Consumer;

/** Names a population lookup in the owning editor's draft. */
final class PopulationRecipeEditor extends JPanel {
    private final PopulationRecipe.Input input;
    private final Runnable changed;
    private final JLabel caption = new JLabel();
    private final JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
    private final JButton save = new JButton("Save as recipe…");
    private final JButton remove = new JButton("Remove recipe");
    private PopulationRecipe recipe;
    private String inputLabel = "";
    private String unavailable = "";
    private String saveRefusal;
    private boolean available;
    private boolean editable = true;
    private Runnable editAction;

    PopulationRecipeEditor(PopulationRecipe.Input input, String buttonName, Runnable changed) {
        this.input = input;
        this.changed = changed;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        caption.setAlignmentX(LEFT_ALIGNMENT);
        actions.setAlignmentX(LEFT_ALIGNMENT);
        save.setName(buttonName);
        save.addActionListener(event -> editAction.run());
        remove.addActionListener(event -> show(null, inputLabel));
        actions.add(save);
        actions.add(remove);
        add(caption);
        add(actions);
        refresh();
    }

    void offerEditing(Runnable action) {
        editAction = action;
        refresh();
    }

    void editingEnabled(boolean enabled) {
        editable = enabled;
        refresh();
    }

    void availability(boolean available, String unavailable, String saveRefusal) {
        this.available = available;
        this.unavailable = unavailable;
        this.saveRefusal = saveRefusal;
        refresh();
    }

    void show(PopulationRecipe recipe, String inputLabel) {
        this.recipe = recipe;
        this.inputLabel = inputLabel;
        refresh();
        changed.run();
    }

    PopulationRecipe configuredRecipe() {
        return available ? recipe : null;
    }

    private void refresh() {
        setVisible(recipe != null || editAction != null && available);
        caption.setVisible(recipe != null);
        caption.setText(recipe == null ? "" : available
                ? "Recipe " + recipe.name() + " · Input " + inputLabel : unavailable);
        actions.setVisible(editAction != null && (available || recipe != null));
        save.setVisible(available);
        save.setText(recipe == null ? "Save as recipe…" : "Edit recipe…");
        save.setToolTipText(saveRefusal);
        save.setEnabled(editAction != null && available && editable && saveRefusal == null);
        remove.setVisible(recipe != null);
        remove.setEnabled(editAction != null && editable);
    }

    void open(Component parent, String defaultName, String example, String help, Runnable saved) {
        var dialog = Dialogs.reviewDialog(parent, recipe == null ? "Save as recipe" : "Edit recipe");
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setContentPane(form(input, defaultName, inputLabel, example, help, recipe, value -> {
            show(value, inputLabel);
            saved.run();
            dialog.dispose();
        }, dialog::dispose));
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    static JPanel form(PopulationRecipe.Input inputKind, String defaultName, String inputLabel,
            String example, String help, PopulationRecipe existing, Consumer<PopulationRecipe> save, Runnable cancel) {
        var form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        var constraints = new GridBagConstraints();
        constraints.insets = new Insets(3, 4, 3, 4);
        var name = new JTextField(existing == null ? defaultName : existing.name(), 24);
        name.setName("populationRecipe.name");
        var input = new JCheckBox("Use " + inputLabel + " as the recipe input", existing != null);
        input.setName("populationRecipe.input");
        var accept = new JButton("Save recipe to draft");
        var close = new JButton("Cancel");
        Runnable refresh = () -> accept.setEnabled(input.isSelected() && !name.getText().isBlank());
        name.getDocument().addDocumentListener(SimpleDocumentListener.of(refresh));
        input.addItemListener(event -> refresh.run());
        accept.addActionListener(event -> save.accept(new PopulationRecipe(name.getText(), inputKind)));
        close.addActionListener(event -> cancel.run());
        refresh.run();
        int row = 0;
        GridBagUtils.labeledRow(form, constraints, row++, "Recipe name", name);
        if (!example.isBlank()) {
            GridBagUtils.labeledRow(form, constraints, row++, "Example", new JLabel(example));
        }
        GridBagUtils.wideRow(form, row++, input);
        GridBagUtils.wideRow(form, row++, new JLabel(help));
        var actions = new JPanel(new FlowLayout(FlowLayout.TRAILING, 4, 0));
        actions.add(accept);
        actions.add(close);
        GridBagUtils.wideRow(form, row, actions);
        return form;
    }
}
