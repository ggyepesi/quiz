package domain.transform.pipeline.ui;

import domain.config.GeneratedClassModel;
import domain.config.TransformationClassSource;
import domain.transform.EditableGroup;
import domain.transform.RelationClosureGroup;
import domain.transform.FilterCondition;
import domain.transform.OperationGroup;
import domain.transform.ui.GroupEditingActions;
import domain.transform.ui.ProjectBacking;
import domain.transform.ui.RelationClosurePathAction;
import domain.transform.ui.TransformController;
import objectview.Viewable;
import objectview.group.ViewableGroup;
import objectview.render.GroupMembersView;
import objectview.render.RenderContext;
import objectview.utils.swing.WrapLayout;
import objectview.view.SearchableView;
import wikidata.ui.WikidataLinks;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.Collection;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Edit local groups and declare a reproducible class from a filter group. */
public final class FilterGroupsPanel extends JPanel implements AutoCloseable {
    private final TransformController controller;
    private final BooleanSupplier mayCreate;
    private final BooleanSupplier mayEditGroups;
    private final Consumer<GeneratedClassModel> created;
    private final Consumer<String> groupsChanged;
    private GroupEditingActions groupActions;
    private final TransformFieldPicker fields;
    private final FilterGroupEditor filter;
    private final JPanel groupsHolder = new JPanel(new BorderLayout());
    private final JTextField className = new JTextField(18);
    private final JButton promote = new JButton("Create transformed class");
    private final JTextArea status = new JTextArea();
    private GroupMembersView groups;
    private EditableGroup root;
    private ViewableGroup<?> selection;
    private SearchableView activeMembers;

    public FilterGroupsPanel(TransformController controller, BooleanSupplier mayCreate,
            BooleanSupplier mayEditGroups, Consumer<GeneratedClassModel> created,
            Consumer<String> groupsChanged) {
        super(new BorderLayout(4, 4));
        this.controller = controller;
        this.mayCreate = mayCreate;
        this.mayEditGroups = mayEditGroups;
        this.created = created;
        this.groupsChanged = groupsChanged;
        fields = new TransformFieldPicker(controller,
                () -> selection == null ? List.of() : selection.getMembers());
        filter = new FilterGroupEditor(controller, this::addFilter);
        fields.onChange(() -> filter.edit(fields.currentField()), this::showClass);
        JPanel editor = new JPanel(new BorderLayout(6, 6));
        editor.add(fields.classRow(), BorderLayout.NORTH);
        editor.add(fields.fieldBlock(), BorderLayout.CENTER);
        editor.add(filter, BorderLayout.SOUTH);
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, editor, groupsHolder);
        split.setResizeWeight(0.43);
        add(split, BorderLayout.CENTER);

        JPanel controls = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 3));
        JLabel label = new JLabel("Output class name:");
        label.setLabelFor(className);
        className.setName("transform.outputClass");
        controls.add(label);
        controls.add(className);
        controls.add(promote);
        promote.addActionListener(event -> promote());
        status.setEditable(false);
        status.setOpaque(false);
        status.setLineWrap(true);
        status.setWrapStyleWord(true);
        JPanel footer = new JPanel(new BorderLayout());
        footer.add(controls, BorderLayout.NORTH);
        footer.add(status, BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);
        showClass();
    }

    private void showClass() {
        String type = controller.selectedType();
        if (type == null) return;
        root = (EditableGroup) controller.groupRoot(type);
        showGroups(root);
        status.setText("Edit groups over the loaded " + type + " instances. "
                + "Use Save to keep the groups with the project.");
    }

    private void showGroups(ViewableGroup<?> selected) {
        close();
        String type = controller.selectedType();
        RenderContext context = new RenderContext();
        var path = new RelationClosurePathAction(this, controller);
        context.setSelectionEnabled(true);
        context.setMultipleSelectionEnabled(true);
        context.addSelectionSetListener(values -> path.update(selection,
                values.stream().filter(Viewable.class::isInstance)
                        .map(Viewable.class::cast).toList()));
        groups = new GroupMembersView(root, group -> {
            disposeMemberView();
            context.clearSelection();
            path.update(group, List.of());
            activeMembers = instanceCards(controller, type, group.getMembers(), context);
            if (!(group instanceof RelationClosureGroup)) return activeMembers;
            var tools = new JPanel(new WrapLayout(FlowLayout.LEFT, 5, 3));
            tools.add(path.button());
            var detail = new JPanel(new BorderLayout());
            detail.add(tools, BorderLayout.NORTH);
            detail.add(activeMembers, BorderLayout.CENTER);
            return detail;
        }, JSplitPane.HORIZONTAL_SPLIT, false, 0.35, true, context);
        groups.setSelectionHandler(group -> {
            selection = group;
            if (controller.selectGroup(group)) fields.refreshFields();
            fields.refreshWorkingSet();
            updateActions();
        });
        groupActions = new GroupEditingActions(this, controller, () -> selection,
                fields::currentField, this::canEditGroups, this::changeGroup);
        groupActions.addCreationControls(groups.groups(), type, root);
        groupActions.addRemoveControl(groups.groups(), type, root);
        groupActions.enabled(canEditGroups());
        groupsHolder.add(groups, BorderLayout.CENTER);
        // Keep the filter's scope and the visible cards in step.
        selection = selected;
        if (groups.groups().selectedGroup() == selected) groups.showGroup(selected);
        else groups.selectGroup(selected, false);
        fields.refreshWorkingSet();
        updateActions();
        groupsHolder.revalidate();
        groupsHolder.repaint();
    }

    private void addFilter(String name, FilterCondition condition) {
        if (!canEditGroups() || root == null) return;
        if (selection != root && !(selection instanceof OperationGroup)) {
            status.setText("Select the class root or a filter group under it first.");
            return;
        }
        var parent = (EditableGroup) selection;
        if (parent.getChild(name) != null) {
            status.setText("A group named “" + name + "” already exists here.");
            return;
        }
        var group = controller.addFilterGroup(controller.selectedType(), parent, name, condition);
        changeGroup(group);
        status.setText("“" + name + "” matches " + group.getMembers().size() + " of "
                + parent.getMembers().size() + " instances. No files were written.");
    }

    private void changeGroup(ViewableGroup<?> group) {
        if (group == null) return;
        showGroups(group);
        groupsChanged.accept(controller.selectedType());
    }

    private void promote() {
        if (!isEnabled() || !(selection instanceof OperationGroup group) || !mayCreate.getAsBoolean()) return;
        try {
            GeneratedClassModel output = controller.declareTransformedClass(className.getText(), group);
            String publication = TransformationClassSource.filterPublicationName(output.className());
            ProjectBacking project = controller.domain().capability(ProjectBacking.class);
            status.setText("Created " + output.className() + " and " + publication
                    + " in the open configuration. Preview population uses the loaded inputs. "
                    + "In the build, put Run transformation " + output.className()
                    + " and Publish population " + publication
                    + " after their inputs and before Save project. Then save "
                    + project.modelFile().getPath() + ".");
            created.accept(output);
        } catch (IllegalArgumentException refused) {
            status.setText(refused.getMessage());
        }
    }

    private boolean canEditGroups() { return isEnabled() && mayEditGroups.getAsBoolean(); }

    private void updateActions() {
        promote.setEnabled(isEnabled() && selection instanceof OperationGroup
                && !selection.getMembers().isEmpty());
    }

    public void editingEnabled(boolean enabled) {
        setEnabled(enabled);
        fields.classSelectionEnabled(enabled);
        filter.creationEnabled(canEditGroups());
        className.setEditable(enabled);
        if (groupActions != null) groupActions.enabled(canEditGroups());
        updateActions();
    }

    public static SearchableView instanceCards(TransformController controller, String type,
            Collection<? extends Viewable> members, RenderContext context) {
        var domain = controller.domain();
        return SearchableView.builder(List.copyOf(members))
                .sample(domain.configSample(type))
                .hiddenFields(domain.structuralFields(type))
                .fieldTypes(domain.fieldTypes(type))
                .fieldSchemas(value -> controller.renderedFieldSchema(value, type))
                .typeSchemas(domain::fieldSchema)
                .subtypeConfigs(controller.subtypeConfigs(type))
                .valueLinker(WikidataLinks.valueLinker())
                .renderContext(context)
                .emptyMessage("No matching instances.")
                .collapsible(true).build();
    }

    public void filterGroupNamePrompt(Supplier<String> prompt) {
        filter.filterGroupNamePrompt(prompt);
    }

    @Override public void close() {
        disposeMemberView();
        if (groups != null) {
            groups.dispose();
            groupsHolder.remove(groups);
            groups = null;
        }
    }

    private void disposeMemberView() {
        if (activeMembers != null) {
            activeMembers.dispose();
            activeMembers = null;
        }
    }
}
