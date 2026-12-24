package domain.workbench.modelbuilder.ui;

import domain.config.DatasourceClass;
import domain.config.GeneratedProjectModel;
import domain.datasource.Datasources;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceEffect;
import domain.datasource.api.SourceValueKind;
import objectview.utils.swing.GridBagUtils;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Font;
import java.awt.GridBagLayout;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Collectors;

/** Shows the same declaration from its model and from a project that imports it. */
final class DatasourceClassEditor extends JPanel {
    private Consumer<Object> navigate = ignored -> { };

    DatasourceClassEditor() {
        super(new BorderLayout());
        setName("datasource.declaration");
    }

    void onNavigate(Consumer<Object> handler) {
        navigate = handler;
    }

    void showDeclaration(GeneratedProjectModel project, Object selected) {
        removeAll();
        var content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(5, 6, 5, 6));
        if (selected instanceof DatasourceClass declaration) {
            showClass(project, declaration, content);
        } else if (selected instanceof DatasourceClass.Method method) {
            showMethod(project, method, content);
        } else {
            content.add(new JLabel("Select a datasource class or method to see its declaration."));
        }
        for (var child : content.getComponents()) {
            ((JComponent) child).setAlignmentX(LEFT_ALIGNMENT);
        }
        add(content, BorderLayout.NORTH);
        revalidate();
        repaint();
    }

    private void showClass(GeneratedProjectModel project, DatasourceClass declaration, JPanel content) {
        content.add(declarationText("datasource " + declaration.name()));
        content.add(new JLabel("Declared in " + sourceModel(project, declaration)));
        content.add(new JLabel("Provider " + declaration.providerId()));
        var fields = declaration.instanceFields(Datasources.standard());
        var declarations = declaration.methods();
        var operations = declarations.stream().map(DatasourceClassEditor::operation).toList();
        boolean factoriesOnly = operations.stream().allMatch(MapViewOperation.class::isInstance);
        if (factoriesOnly || !fields.isEmpty()) showFields(content, "Instance fields", fields);

        var methods = section(content, factoriesOnly ? "Factory methods" : "Methods");
        for (int row = 0; row < operations.size(); row++) {
            var method = declarations.get(row);
            var operation = operations.get(row);
            var link = methodLink();
            link.setName("datasource.method." + method.operationId());
            link.setText(signature(declaration.name(), operation, method.operationId()));
            link.addActionListener(event -> navigate.accept(method));
            String modifier = operation instanceof MapViewOperation ? "static " + declaration.name() : "static";
            GridBagUtils.labeledRow(methods, row, declarationText(modifier), link);
        }
    }

    private void showMethod(GeneratedProjectModel project, DatasourceClass.Method method, JPanel content) {
        var operation = operation(method);
        var declaration = operation == null ? null : operation.methodDeclaration().orElse(null);
        content.add(declarationText(signature(method.owner().name(), operation, method.operationId())));
        content.add(new JLabel("Declared in " + sourceModel(project, method.owner())));
        if (declaration == null) {
            content.add(new JLabel("The registered method is unavailable."));
            return;
        }
        var arguments = section(content, "Arguments");
        for (int row = 0; row < declaration.arguments().size(); row++) {
            var argument = declaration.arguments().get(row);
            var label = declarationText(argument.declaration() + (argument.optional() ? " (optional)" : ""));
            label.setToolTipText(argument.help());
            GridBagUtils.labeledRow(arguments, row, label, new JLabel(argument.description()));
        }
        var output = section(content, "Result");
        int row = 0;
        if (operation instanceof MapViewOperation) {
            GridBagUtils.labeledRow(output, row++, "Returns an instance of", new JLabel(method.owner().name()));
        }
        var kind = operation.outputSchema().kind();
        GridBagUtils.labeledRow(output, row++, "Result type", new JLabel(
                kind == SourceValueKind.MODEL_VALUE ? "Set by the destination field" : kind.toString()));
        GridBagUtils.labeledRow(output, row, "Runs when", new JLabel(timing(
                SourceEffect.forSlot(declaration.defaultSlot(), "", operation.outputSchema()))));
        if (operation instanceof MapViewOperation factory) {
            showFields(content, "Fields it fills", method.owner().instanceFields(Datasources.standard()).stream()
                    .filter(factory.instanceFields()::contains).toList());
        }
    }

    private static void showFields(JPanel content, String title, List<MapViewOperation.InstanceField> fields) {
        var section = section(content, title);
        if (fields.isEmpty()) {
            GridBagUtils.labeledRow(section, 0, "", new JLabel("None declared"));
        }
        for (int i = 0; i < fields.size(); i++) {
            var field = fields.get(i);
            GridBagUtils.labeledRow(section, i,
                    declarationText(field.kind().typeLabel()), declarationText(field.name()));
        }
    }

    private static JPanel section(JPanel content, String title) {
        var panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createTitledBorder(title));
        content.add(panel);
        return panel;
    }

    static JButton methodLink() {
        var link = new JButton();
        link.setFont(codeFont(link.getFont()));
        link.setHorizontalAlignment(JButton.LEADING);
        link.setToolTipText("Open the datasource method declaration");
        return link;
    }

    static String signature(String className, DatasourceOperation operation, String operationId) {
        var declaration = operation == null ? null : operation.methodDeclaration().orElse(null);
        if (declaration == null) return className + "." + operationId;
        var arguments = declaration.arguments().stream().filter(argument -> !argument.optional())
                .map(DatasourceOperation.MethodArgument::declaration).collect(Collectors.joining(", "));
        if (declaration.arguments().stream().anyMatch(DatasourceOperation.MethodArgument::optional)) {
            arguments += arguments.isEmpty() ? "…" : ", …";
        }
        return className + "." + declaration.name() + "(" + arguments + ")";
    }

    static String timing(SourceEffect effect) {
        return effect.runsDuring().stream()
                .map(stage -> stage == SourceEffect.Stage.GENERATE ? "Generate project in Build" : stage.label())
                .collect(Collectors.joining(", "));
    }

    private static DatasourceOperation operation(DatasourceClass.Method method) {
        return Datasources.standard().operation(method.owner().providerId(), method.operationId(),
                DatasourceOperation.class).orElse(null);
    }

    private static JLabel declarationText(String text) {
        var label = new JLabel(text);
        label.setFont(codeFont(label.getFont()));
        return label;
    }

    private static Font codeFont(Font base) {
        return new Font(Font.MONOSPACED, Font.PLAIN, base.getSize());
    }

    private static String sourceModel(GeneratedProjectModel project, DatasourceClass declaration) {
        if (declaration.isSystem()) {
            return declaration.importedFrom() + " — a system class every project has; edit it in that model";
        }
        return declaration.isImported() ? declaration.importedFrom() : project.name();
    }

    static DatasourceClass edit(Component parent, DatasourceClass original) {
        var registry = Datasources.standard();
        var providerIds = registry.providers().stream().filter(provider -> !declaredMethods(provider).isEmpty())
                .map(DatasourceProvider::id).sorted().toArray(String[]::new);
        var name = new JTextField(original == null ? "" : original.name(), 24);
        var providers = new JComboBox<>(providerIds);
        var methods = new JList<String>();
        methods.setVisibleRowCount(4);
        var fields = new JList<String>();
        fields.setVisibleRowCount(6);
        fields.getAccessibleContext().setAccessibleName("Instance fields");
        var form = new JPanel(new GridBagLayout());
        GridBagUtils.labeledRow(form, 0, "Class name", name);
        GridBagUtils.labeledRow(form, 1, "Registered provider", providers);
        GridBagUtils.labeledRow(form, 2, "Methods", new JScrollPane(methods));
        var fieldLabel = new JLabel("Instance fields");
        var fieldChoices = new JScrollPane(fields);
        GridBagUtils.labeledRow(form, 3, fieldLabel, fieldChoices);
        Runnable refreshFields = () -> {
            var provider = (String) providers.getSelectedItem();
            var offered = new DatasourceClass(name.getText(), provider, methods.getSelectedValuesList())
                    .availableInstanceFields(registry).stream().map(MapViewOperation.InstanceField::name).toList();
            var selected = fields.getSelectedValuesList();
            var previouslyOffered = IntStream.range(0, fields.getModel().getSize())
                    .mapToObj(index -> fields.getModel().getElementAt(index)).toList();
            fields.setListData(offered.toArray(String[]::new));
            fieldLabel.setVisible(!offered.isEmpty());
            fieldChoices.setVisible(!offered.isEmpty());
            fields.setSelectedIndices(IntStream.range(0, offered.size())
                    .filter(index -> selected.contains(offered.get(index)) || !previouslyOffered.contains(offered.get(index)))
                    .toArray());
        };
        methods.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) refreshFields.run();
        });
        Runnable refreshMethods = () -> {
            String providerId = (String) providers.getSelectedItem();
            var ids = registry.provider(providerId).map(DatasourceClassEditor::declaredMethods).orElse(List.of());
            methods.setListData(ids.toArray(String[]::new));
            if (original != null && original.providerId().equals(providerId)) {
                methods.setSelectedIndices(IntStream.range(0, ids.size())
                        .filter(index -> original.methodIds().contains(ids.get(index))).toArray());
            }
        };
        providers.addActionListener(event -> refreshMethods.run());
        if (original != null) providers.setSelectedItem(original.providerId());
        refreshMethods.run();
        refreshFields.run();
        if (original != null) {
            fields.setSelectedIndices(IntStream.range(0, fields.getModel().getSize())
                    .filter(index -> original.instanceFieldIds().contains(fields.getModel().getElementAt(index))).toArray());
        }
        while (JOptionPane.showConfirmDialog(parent, form, "Datasource class",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            if (!name.getText().isBlank() && !methods.isSelectionEmpty()) {
                return new DatasourceClass(name.getText(), (String) providers.getSelectedItem(),
                        methods.getSelectedValuesList(), "", fields.getSelectedValuesList());
            }
            JOptionPane.showMessageDialog(parent, "Enter a class name and select at least one method.");
        }
        return null;
    }

    private static List<String> declaredMethods(DatasourceProvider provider) {
        return provider.operations().stream().filter(operation -> operation.methodDeclaration().isPresent())
                .map(method -> method.id()).toList();
    }
}
