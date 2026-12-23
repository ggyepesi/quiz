package domain.workbench.modelbuilder.ui;

import domain.config.DatasourceClass;
import domain.config.GeneratedProjectModel;
import domain.datasource.Datasources;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceEffect;
import objectview.utils.swing.GridBagUtils;

import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import java.awt.Component;
import java.awt.GridBagLayout;
import java.util.List;
import java.util.stream.IntStream;

/** Shows the same declaration from its model and from a project that imports it. */
final class DatasourceClassEditor {
    private DatasourceClassEditor() { }

    static String describe(GeneratedProjectModel project, Object selected) {
        if (selected instanceof DatasourceClass.Method method) {
            var owner = method.owner();
            var operation = Datasources.standard().operation(owner.providerId(), method.operationId(),
                    MapViewOperation.class).orElse(null);
            var heading = owner.name() + "." + method.operationId() + "\nDeclared in "
                    + sourceModel(project, owner) + "\n\n";
            if (operation == null) return heading + "The registered method is unavailable.";
            var input = operation.fieldArgument()
                    .map(argument -> argument.label() + " (text from a saved field)")
                    .orElseGet(operation::argumentLabel);
            var related = operation.contextArguments().stream().map(argument -> argument.label()).toList();
            return heading + "Argument: " + input
                    + (related.isEmpty() ? "" : "\nOptional context: " + String.join(", ", related))
                    + "\nResult type: " + operation.outputSchema().kind()
                    + "\nRuns when: " + SourceEffect.Stage.OPEN_MAP.label();
        }
        if (selected instanceof DatasourceClass declaration) {
            return declaration.name() + "\nDeclared in " + sourceModel(project, declaration)
                    + "\nProvider: " + declaration.providerId()
                    + "\n\nMethods\n" + String.join("\n", declaration.methodIds());
        }
        return "Select a datasource class or method to see its declaration.";
    }

    private static String sourceModel(GeneratedProjectModel project, DatasourceClass declaration) {
        if (declaration.isSystem()) {
            return declaration.importedFrom() + " — a system class every project has; edit it in that model";
        }
        return declaration.isImported() ? declaration.importedFrom() : project.name();
    }

    static DatasourceClass edit(Component parent, DatasourceClass original) {
        var registry = Datasources.standard();
        var providerIds = registry.providers().stream().filter(provider -> !mapMethods(provider).isEmpty())
                .map(DatasourceProvider::id).sorted().toArray(String[]::new);
        var name = new JTextField(original == null ? "" : original.name(), 24);
        var providers = new JComboBox<>(providerIds);
        var methods = new JList<String>();
        methods.setVisibleRowCount(4);
        var form = new JPanel(new GridBagLayout());
        GridBagUtils.labeledRow(form, 0, "Class name", name);
        GridBagUtils.labeledRow(form, 1, "Registered provider", providers);
        GridBagUtils.labeledRow(form, 2, "Methods to expose", new JScrollPane(methods));
        Runnable refreshMethods = () -> {
            String providerId = (String) providers.getSelectedItem();
            var ids = registry.provider(providerId).map(DatasourceClassEditor::mapMethods).orElse(List.of());
            methods.setListData(ids.toArray(String[]::new));
            if (original != null && original.providerId().equals(providerId)) {
                methods.setSelectedIndices(IntStream.range(0, ids.size())
                        .filter(index -> original.methodIds().contains(ids.get(index))).toArray());
            }
        };
        providers.addActionListener(event -> refreshMethods.run());
        if (original != null) providers.setSelectedItem(original.providerId());
        refreshMethods.run();
        while (JOptionPane.showConfirmDialog(parent, form, "Datasource class",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            if (!name.getText().isBlank() && !methods.isSelectionEmpty()) {
                return new DatasourceClass(name.getText(), (String) providers.getSelectedItem(),
                        methods.getSelectedValuesList());
            }
            JOptionPane.showMessageDialog(parent, "Enter a class name and select at least one method.");
        }
        return null;
    }

    private static List<String> mapMethods(DatasourceProvider provider) {
        return provider.operations().stream().filter(MapViewOperation.class::isInstance)
                .map(method -> method.id()).toList();
    }
}
