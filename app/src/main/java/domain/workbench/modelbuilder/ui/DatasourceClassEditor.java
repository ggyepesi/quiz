package domain.workbench.modelbuilder.ui;

import domain.config.DatasourceClass;
import domain.config.GeneratedProjectModel;
import domain.datasource.Datasources;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.MapGeometryLayers;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceEffect;
import domain.datasource.api.SourceValueKind;
import objectview.utils.swing.GridBagUtils;
import objectview.utils.BrowserLauncher;
import process.swing.Dialogs;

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
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Font;
import java.awt.GridBagLayout;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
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
        if (operation instanceof MapViewOperation.Layered) {
            var geometry = section(content, "Geometry layers");
            showGeometryLayers(geometry, method.geometryLayers(), MapGeometryLayers.Layer::sourceUrl,
                    layer -> BrowserLauncher.open(layer.sourceUrl()));
        }
    }

    static void showGeometryLayers(JPanel geometry, List<MapGeometryLayers.Layer> layers,
            Function<MapGeometryLayers.Layer, String> tooltip, Consumer<MapGeometryLayers.Layer> open) {
        geometry.removeAll();
        for (int row = 0; row < layers.size(); row++) {
            var layer = layers.get(row);
            var link = new JButton(layer.name());
            link.setName("datasource.geometry-layer." + layer.resource());
            link.setToolTipText(tooltip.apply(layer));
            link.addActionListener(event -> open.accept(layer));
            GridBagUtils.labeledRow(geometry, row, "Priority " + layer.priority(), link);
        }
        if (layers.isEmpty()) GridBagUtils.labeledRow(geometry, 0, "", new JLabel("None declared"));
        geometry.revalidate();
        geometry.repaint();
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
        var layersByProvider = new LinkedHashMap<String, LinkedHashMap<String, List<MapGeometryLayers.Layer>>>();
        if (original != null) layersByProvider.put(original.providerId(), new LinkedHashMap<>(original.geometryLayers()));
        var geometryMethods = new JComboBox<String>();
        var editGeometry = new JButton("Edit layers…");
        var geometry = new JPanel(new BorderLayout(6, 0));
        geometry.add(geometryMethods, BorderLayout.CENTER);
        geometry.add(editGeometry, BorderLayout.EAST);
        var geometryLabel = new JLabel("Geometry layers");
        GridBagUtils.labeledRow(form, 4, geometryLabel, geometry);
        editGeometry.addActionListener(event -> {
            var provider = (String) providers.getSelectedItem();
            var method = (String) geometryMethods.getSelectedItem();
            if (method == null) return;
            var drafts = layersByProvider.computeIfAbsent(provider, ignored -> new LinkedHashMap<>());
            var factory = registry.require(provider, method, MapViewOperation.Layered.class);
            var revised = editLayers(form, factory, drafts.getOrDefault(method, List.of()));
            if (revised != null) drafts.put(method, revised);
        });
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
            var previousMethod = geometryMethods.getSelectedItem();
            geometryMethods.removeAllItems();
            methods.getSelectedValuesList().stream()
                    .filter(id -> registry.operation(provider, id, MapViewOperation.Layered.class).isPresent())
                    .forEach(geometryMethods::addItem);
            if (previousMethod != null) geometryMethods.setSelectedItem(previousMethod);
            geometry.setVisible(geometryMethods.getItemCount() > 0);
            geometryLabel.setVisible(geometry.isVisible());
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
                var provider = (String) providers.getSelectedItem();
                var selectedMethods = methods.getSelectedValuesList();
                var layers = new LinkedHashMap<>(layersByProvider.getOrDefault(provider, new LinkedHashMap<>()));
                layers.keySet().retainAll(selectedMethods);
                var result = new DatasourceClass(name.getText(), provider, selectedMethods,
                        "", fields.getSelectedValuesList(), false, layers);
                try {
                    for (var method : result.methods()) method.resolve(registry, DatasourceOperation.class);
                    return result;
                } catch (IllegalArgumentException invalid) {
                    Dialogs.showMessage(form, invalid.getMessage(), "Datasource class", JOptionPane.WARNING_MESSAGE);
                    continue;
                }
            }
            JOptionPane.showMessageDialog(parent, "Enter a class name and select at least one method.");
        }
        return null;
    }

    private static List<MapGeometryLayers.Layer> editLayers(Component parent, MapViewOperation.Layered factory,
            List<MapGeometryLayers.Layer> layers) {
        var rows = new DefaultTableModel(new String[]{"Priority", "Layer", "Bundled file", "Source link"}, 0);
        layers.forEach(layer -> rows.addRow(new Object[]{layer.priority(), layer.name(), layer.resource(), layer.sourceUrl()}));
        var table = new JTable(rows);
        table.setPreferredScrollableViewportSize(new Dimension(710, 125));
        var panel = new JPanel(new BorderLayout(0, 6));
        panel.add(new JLabel("Priority 1 is checked first. Layers with the same priority are checked together."), BorderLayout.NORTH);
        panel.add(new JScrollPane(table), BorderLayout.CENTER);
        var actions = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEADING));
        var add = new JButton("Add layer");
        add.addActionListener(event -> rows.addRow(new Object[]{1, "", "", ""}));
        var remove = new JButton("Remove layer");
        remove.setEnabled(false);
        table.getSelectionModel().addListSelectionListener(event -> remove.setEnabled(table.getSelectedRow() >= 0));
        remove.addActionListener(event -> {
            if (table.isEditing()) table.getCellEditor().cancelCellEditing();
            int row = table.getSelectedRow();
            if (row >= 0) rows.removeRow(row);
        });
        actions.add(add);
        actions.add(remove);
        panel.add(actions, BorderLayout.SOUTH);
        String title = factory.displayName() + " geometry layers";
        while (Dialogs.confirmResizable(parent, panel, title, null, null) == JOptionPane.OK_OPTION) {
            if (table.isEditing() && !table.getCellEditor().stopCellEditing()) continue;
            try {
                var configured = new ArrayList<MapGeometryLayers.Layer>();
                for (int row = 0; row < rows.getRowCount(); row++) {
                    configured.add(new MapGeometryLayers.Layer(Integer.parseInt(rows.getValueAt(row, 0).toString().strip()),
                            rows.getValueAt(row, 1).toString(), rows.getValueAt(row, 2).toString(), rows.getValueAt(row, 3).toString()));
                }
                var ordered = MapGeometryLayers.ordered(configured);
                factory.withGeometryLayers(ordered);
                return ordered;
            } catch (NumberFormatException invalid) {
                Dialogs.showMessage(parent, "Enter a whole number for each priority.", title, JOptionPane.WARNING_MESSAGE);
            } catch (IllegalArgumentException invalid) {
                Dialogs.showMessage(parent, invalid.getMessage(), title, JOptionPane.WARNING_MESSAGE);
            }
        }
        return null;
    }

    private static List<String> declaredMethods(DatasourceProvider provider) {
        return provider.operations().stream().filter(operation -> operation.methodDeclaration().isPresent())
                .map(method -> method.id()).toList();
    }
}
