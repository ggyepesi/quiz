package domain.workbench.modelbuilder.ui;

import dataset.DomainStorage;
import domain.config.DeclarationIds;
import domain.config.DomainReference;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GroupedMapTemplate;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.WikidataDynamicObjectJsonStore;
import objectview.utils.swing.GridBagUtils;
import process.swing.Dialogs;

import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Authors the shared map fields and binds them to an existing input map in a class. */
final class GroupedMapEditor {
    private static final String TEMPLATE_TITLE = "Map template";
    private static final String USE_TITLE = "Use map template";

    private GroupedMapEditor() { }

    private record Groups(TemplateGroupSnapshot snapshot) {
        @Override public String toString() { return snapshot.name(); }
    }

    private record Group(String id, String label) {
        @Override public String toString() { return label; }
    }

    static GroupedMapTemplate editTemplate(Component parent, GeneratedProjectModel project,
                                           DomainStorage storage, GroupedMapTemplate original) {
        try {
            var form = templateForm(project, readGroups(storage, project.name()), original);
            while (Dialogs.confirmResizable(parent, form, TEMPLATE_TITLE, null, null) == JOptionPane.OK_OPTION) {
                try {
                    return form.value();
                } catch (IllegalArgumentException problem) {
                    warning(parent, TEMPLATE_TITLE, problem.getMessage());
                }
            }
        } catch (IOException | IllegalArgumentException problem) {
            warning(parent, TEMPLATE_TITLE, problem.getMessage());
        }
        return null;
    }

    static TemplateForm templateForm(GeneratedProjectModel project, List<TemplateGroupSnapshot> groups,
                                     GroupedMapTemplate original) {
        return new TemplateForm(project, groups, original);
    }

    static final class TemplateForm extends JPanel {
        private final JTextField name = new JTextField(24);
        private final JComboBox<Groups> groupTemplate;
        private final JLabel keyType = new JLabel();
        private final JPanel rows = new JPanel();
        private final List<OutputRow> outputs = new ArrayList<>();
        private final String id;

        TemplateForm(GeneratedProjectModel project, List<TemplateGroupSnapshot> groups, GroupedMapTemplate original) {
            super(new BorderLayout(6, 6));
            id = original == null ? DeclarationIds.create() : original.id();
            var available = groups.stream().filter(group -> project.findGroupTemplate(group.templateId()) != null)
                    .map(Groups::new).toArray(Groups[]::new);
            if (available.length == 0) throw new IllegalArgumentException("This project has no saved groups to choose from.");
            groupTemplate = new JComboBox<>(available);
            if (original != null) {
                name.setText(original.name());
                var existing = java.util.Arrays.stream(available)
                        .filter(group -> group.snapshot().templateId().equals(original.groupTemplateId())).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("The template’s saved groups are unavailable."));
                groupTemplate.setSelectedItem(existing);
            }
            var header = new JPanel(new GridBagLayout());
            var c = constraints();
            GridBagUtils.labeledRow(header, c, 0, "Template name", name);
            GridBagUtils.labeledRow(header, c, 1, "Groups from", groupTemplate);
            GridBagUtils.labeledRow(header, c, 2, "Output type", keyType);
            add(header, BorderLayout.NORTH);
            rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
            var scroll = new JScrollPane(rows);
            scroll.setPreferredSize(new Dimension(560, 335));
            add(scroll, BorderLayout.CENTER);
            var addOutput = new JButton("Add map field");
            addOutput.addActionListener(event -> addOutput("", List.of()));
            add(addOutput, BorderLayout.SOUTH);
            if (original == null) addOutput("", List.of());
            else original.outputs().forEach(output -> addOutput(output.field(), output.groups()));
            groupTemplate.addActionListener(event -> {
                outputs.forEach(output -> output.groups(currentGroups(), List.of()));
                showType(project);
            });
            showType(project);
        }

        private void showType(GeneratedProjectModel project) {
            var group = project.findGroupTemplate(currentGroups().templateId());
            var member = group == null ? null : group.memberClass(project);
            keyType.setText("Map<" + (member == null ? "group member" : member.className()) + ", T> · T comes from the input map");
        }

        private TemplateGroupSnapshot currentGroups() { return ((Groups) groupTemplate.getSelectedItem()).snapshot(); }

        private void addOutput(String field, List<String> groups) {
            var row = new OutputRow(field);
            row.groups(currentGroups(), groups);
            outputs.add(row);
            rows.add(row);
            row.remove.addActionListener(event -> {
                outputs.remove(row);
                rows.remove(row);
                rows.revalidate();
                rows.repaint();
            });
            rows.revalidate();
            rows.repaint();
        }

        GroupedMapTemplate value() {
            return new GroupedMapTemplate(id, name.getText(), currentGroups().templateId(),
                    outputs.stream().map(OutputRow::value).toList());
        }
    }

    private static final class OutputRow extends JPanel {
        private final JTextField name;
        private final JList<Group> groups = new JList<>();
        private final JButton remove = new JButton("Remove map field");

        OutputRow(String field) {
            super(new GridBagLayout());
            name = new JTextField(field, 18);
            groups.setVisibleRowCount(3);
            var c = constraints();
            GridBagUtils.labeledRow(this, c, 0, "Field name", name);
            GridBagUtils.labeledRow(this, c, 1, "Keep keys in", new JScrollPane(groups));
            GridBagUtils.labeledRow(this, c, 2, "", remove);
        }

        void groups(TemplateGroupSnapshot snapshot, List<String> selected) {
            var choices = new ArrayList<>(snapshot.nodes().stream().map(node -> new Group(node.id(), node.label())).toList());
            for (String id : selected) {
                if (choices.stream().noneMatch(group -> group.id().equals(id))) choices.add(new Group(id, "Unavailable saved group (" + id + ")"));
            }
            groups.setListData(choices.toArray(Group[]::new));
            for (int i = 0; i < choices.size(); i++) {
                if (selected.contains(choices.get(i).id())) groups.addSelectionInterval(i, i);
            }
        }

        GroupedMapTemplate.Output value() {
            return new GroupedMapTemplate.Output(name.getText(), groups.getSelectedValuesList().stream().map(Group::id).toList());
        }
    }

    private record Input(GeneratedClassModel owner, GeneratedFieldModel field) {
        @Override public String toString() { return owner.className() + "." + field.name() + " · " + field.displayType(); }
    }

    static GroupedMapTemplate.Use editUse(Component parent, GeneratedProjectModel project, DomainStorage storage,
                                         GroupedMapTemplate.Use original) {
        var choices = project.declaredClasses().stream().filter(owner -> !owner.isImported())
                .flatMap(owner -> owner.effectiveFields(project).stream()
                        .filter(field -> field.cardinality() == FieldCardinality.MAP).map(field -> new Input(owner, field)))
                .toArray(Input[]::new);
        if (choices.length == 0) {
            warning(parent, USE_TITLE, "This project has no typed map fields.");
            return null;
        }
        var form = new JPanel(new GridBagLayout());
        var c = constraints();
        var input = new JComboBox<>(choices);
        var name = new JTextField(original == null ? "" : original.field(), 24);
        var templates = new JComboBox<GroupedMapTemplate>();
        var templateProject = new JLabel();
        var output = new JLabel();
        var projects = new HashMap<String, GeneratedProjectModel>();
        projects.put(project.name(), project);
        Runnable refresh = () -> {
            var choice = (Input) input.getSelectedItem();
            String source = groupProject(project, choice.field());
            templateProject.setText(source);
            templates.removeAllItems();
            try {
                var model = projects.get(source);
                if (model == null) {
                    model = new GeneratedProjectModelStore().load(storage.modelFileOf(source));
                    projects.put(source, model);
                }
                for (var template : model.groupedMapTemplates()) {
                    if (project.isSameOrSubclass(choice.field().mapKeyClassName(), template.keyClass(model, project))) {
                        templates.addItem(template);
                    }
                }
                output.setText(templates.getItemCount() == 0 ? "No compatible map templates" : choice.field().displayType());
            } catch (IOException unavailable) {
                output.setText("Cannot open " + source + " to read its map templates");
            }
        };
        if (original != null) {
            for (var choice : choices) {
                if (choice.owner().declarationId().equals(original.ownerClassId())
                        && choice.field().name().equals(original.inputMap())) input.setSelectedItem(choice);
            }
        }
        refresh.run();
        if (original != null) {
            for (int i = 0; i < templates.getItemCount(); i++) {
                if (templates.getItemAt(i).id().equals(original.templateId())) templates.setSelectedIndex(i);
            }
        }
        input.addActionListener(event -> refresh.run());
        GridBagUtils.labeledRow(form, c, 0, "Input map", input);
        GridBagUtils.labeledRow(form, c, 1, "Field name", name);
        GridBagUtils.labeledRow(form, c, 2, "Template project", templateProject);
        GridBagUtils.labeledRow(form, c, 3, "Map template", templates);
        GridBagUtils.labeledRow(form, c, 4, "Output field type", output);
        while (Dialogs.confirmResizable(parent, form, USE_TITLE, null, null) == JOptionPane.OK_OPTION) {
            try {
                var chosen = (Input) input.getSelectedItem();
                var template = (GroupedMapTemplate) templates.getSelectedItem();
                if (template == null) throw new IllegalArgumentException("Choose a compatible map template.");
                return new GroupedMapTemplate.Use(chosen.owner().declarationId(), name.getText(), chosen.field().name(),
                        groupProject(project, chosen.field()), template.id());
            } catch (IllegalArgumentException problem) {
                warning(parent, USE_TITLE, problem.getMessage());
            }
        }
        return null;
    }

    static String describe(GeneratedProjectModel project, DomainStorage storage, Object selection) {
        try {
            if (selection instanceof GroupedMapTemplate template) {
                return describeTemplate(template, readGroups(storage, project.name()));
            }
            if (selection instanceof GroupedMapTemplate.Use use) {
                var owner = use.owner(project);
                var input = use.input(project);
                var from = use.templateProject().equals(project.name()) ? project
                        : new GeneratedProjectModelStore().load(storage.modelFileOf(use.templateProject()));
                var template = from.groupedMapTemplate(use.templateId());
                return (owner == null ? "" : owner.className() + ".") + use.field()
                        + "\nInput map · " + use.inputMap()
                        + "\nOutput field type · " + (input == null ? "Input map unavailable" : input.displayType())
                        + "\nTemplate project · " + use.templateProject() + "\n\n"
                        + (template == null ? "Map template unavailable" : describeTemplate(template, readGroups(storage, from.name())));
            }
            return "A map template creates fields from the membership of saved groups. Use it with an existing typed map.";
        } catch (IOException unavailable) {
            return "Could not read the template or its saved groups.\n" + unavailable.getMessage();
        }
    }

    private static String describeTemplate(GroupedMapTemplate template, List<TemplateGroupSnapshot> graphs) {
        var graph = graphs.stream().filter(group -> group.templateId().equals(template.groupTemplateId())).findFirst().orElse(null);
        Map<String, String> labels = new HashMap<>();
        if (graph != null) graph.nodes().forEach(node -> labels.put(node.id(), node.label()));
        var text = new StringBuilder(template.name()).append("\nGroups from · ")
                .append(graph == null ? "Saved groups unavailable" : graph.name()).append("\n\n");
        for (var field : template.outputs()) {
            text.append(field.field()).append(" · ");
            text.append(String.join(", ", field.groups().stream().map(id -> labels.getOrDefault(id, "Unavailable group (" + id + ")")).toList()));
            text.append('\n');
        }
        return text.toString();
    }

    private static List<TemplateGroupSnapshot> readGroups(DomainStorage storage, String project) throws IOException {
        var file = storage.snapshotFileOf(project);
        return file.isFile() ? new WikidataDynamicObjectJsonStore().loadTemplateGroups(file) : List.of();
    }

    private static String groupProject(GeneratedProjectModel project, GeneratedFieldModel input) {
        return DomainReference.of(input.mapKeyClassName()).map(DomainReference::domainName).orElse(project.name());
    }

    private static void warning(Component parent, String title, String text) {
        Dialogs.showMessage(parent, Objects.toString(text, "Cannot configure the map template."), title, JOptionPane.WARNING_MESSAGE);
    }

    private static GridBagConstraints constraints() {
        var c = new GridBagConstraints();
        c.insets = new Insets(3, 5, 3, 5);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        return c;
    }
}
