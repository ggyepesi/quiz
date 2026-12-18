package domain.transform.pipeline.ui;

import domain.DomainField;
import domain.config.GeneratedClassModel;
import domain.config.TransformationClassSource;
import domain.curation.ScopeFilter;
import domain.transform.EditableGroup;
import domain.transform.RelationClosureGroup;
import domain.transform.FilterCondition;
import domain.transform.OperationGroup;
import domain.transform.ui.GroupEditingActions;
import domain.transform.ui.FieldCoverageColumns;
import domain.transform.ui.PartOfGroupPreviewAction;
import domain.transform.ui.ProjectBacking;
import domain.transform.ui.RelationClosurePathAction;
import domain.transform.ui.TransformController;
import domain.workbench.execution.ui.SwingQueryRunner;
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
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Group operations and the class/field view that supplies their shared selection. */
public final class FilterGroupsPanel extends JPanel implements AutoCloseable {
    private final TransformController controller;
    private final BooleanSupplier mayCreate;
    private final BooleanSupplier mayEditGroups;
    private final Consumer<GeneratedClassModel> created;
    private final Consumer<String> groupsChanged;
    private final Predicate<DomainField> canEditField;
    private GroupEditingActions groupActions;
    private final TransformFieldPicker fields;
    private final FilterGroupEditor filter;
    private final JPanel classes = new JPanel(new BorderLayout(4, 4));
    private final JPanel classCards = new JPanel(new BorderLayout());
    private final JLabel classScope = new JLabel();
    private final JButton wholeClass = new JButton("Use all instances");
    private final JButton editField = new JButton("Edit field…");
    private final PartOfGroupPreviewAction partOfPreview;
    // Why the last Edit field… had no effect; cleared by the next field choice.
    private final JLabel editFieldStatus = new JLabel();
    private final JLabel groupClass = new JLabel();
    private final JLabel groupField = new JLabel();
    private final JPanel groupsHolder = new JPanel(new BorderLayout());
    private final JTextField className = new JTextField(18);
    private final JButton promote = new JButton("Create transformed class");
    private final JTextArea status = new JTextArea();
    private GroupMembersView groups;
    private EditableGroup root;
    private String rootType;
    private ViewableGroup<?> selection;
    private SearchableView activeMembers;
    private SearchableView activeClassCards;
    private ScopeFilter valueScope = ScopeFilter.ALL;
    private boolean classesActive;

    public FilterGroupsPanel(TransformController controller, BooleanSupplier mayCreate,
            BooleanSupplier mayEditGroups, Consumer<GeneratedClassModel> created,
            Consumer<String> groupsChanged, Runnable chooseField, Predicate<DomainField> canEditField,
            Function<DomainField, String> editFieldAction) {
        this(controller, mayCreate, mayEditGroups, created, groupsChanged, chooseField, canEditField,
                editFieldAction, null);
    }

    public FilterGroupsPanel(TransformController controller, BooleanSupplier mayCreate,
            BooleanSupplier mayEditGroups, Consumer<GeneratedClassModel> created,
            Consumer<String> groupsChanged, Runnable chooseField, Predicate<DomainField> canEditField,
            Function<DomainField, String> editFieldAction, SwingQueryRunner queries) {
        super(new BorderLayout(4, 4));
        this.controller = controller;
        this.mayCreate = mayCreate;
        this.mayEditGroups = mayEditGroups;
        this.created = created;
        this.groupsChanged = groupsChanged;
        this.canEditField = canEditField;
        partOfPreview = queries == null ? null : new PartOfGroupPreviewAction(this, controller, queries);
        fields = new TransformFieldPicker(controller, this::scopedMembers);
        filter = new FilterGroupEditor(controller, this::addFilter);
        classes.setName("transform.classes");

        JPanel classHeader = fields.classRow();
        classHeader.add(classScope);
        classHeader.add(wholeClass);
        classHeader.add(editField);
        if (partOfPreview != null) classHeader.add(partOfPreview.button());
        wholeClass.addActionListener(event -> groups.selectGroup(root, true));
        editFieldStatus.setName("transform.editFieldStatus");
        classHeader.add(editFieldStatus);
        // The action names why it could not open the field; success shows Curate field.
        editField.addActionListener(event -> {
            String reason = editFieldAction.apply(fields.currentField());
            editFieldStatus.setText(reason == null ? "" : reason);
        });
        classes.add(classHeader, BorderLayout.NORTH);
        var classSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                fields.fieldBlock((field, scope) -> {
                    valueScope = scope;
                    refreshClassCards();
                }), classCards);
        classSplit.setResizeWeight(0.45);
        classSplit.setContinuousLayout(true);
        classes.add(classSplit, BorderLayout.CENTER);

        JPanel groupHeader = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 3));
        groupHeader.add(groupClass);
        groupHeader.add(groupField);
        JButton choose = new JButton("Choose field…");
        choose.addActionListener(event -> chooseField.run());
        groupHeader.add(choose);
        add(groupHeader, BorderLayout.NORTH);
        add(groupsHolder, BorderLayout.CENTER);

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
        footer.add(filter, BorderLayout.NORTH);
        footer.add(controls, BorderLayout.CENTER);
        footer.add(status, BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);
        fields.onChange(this::fieldChanged, this::showClass);
        showClass();
    }

    public JPanel classesPanel() { return classes; }

    public void classesActive(boolean active) {
        if (classesActive == active) return;
        classesActive = active;
        if (active) fields.refreshWorkingSet();
        refreshClassCards();
    }

    private Collection<? extends Viewable> scopedMembers() {
        String type = controller.selectedType();
        if (type == null) return List.of();
        return selection != null && Objects.equals(rootType, type)
                ? selection.getMembers() : controller.domain().instancesOf(type);
    }

    private void refreshClassCards() {
        if (activeClassCards != null) activeClassCards.dispose();
        activeClassCards = null;
        classCards.removeAll();
        String type = controller.selectedType();
        Collection<? extends Viewable> members = List.of();
        if (classesActive && type != null) {
            members = scopedMembers();
            var field = fields.currentField();
            if (field != null && valueScope != ScopeFilter.ALL) {
                members = FieldCoverageColumns.select(controller.domain(), members,
                        field.type(), field.fieldPath(), valueScope);
            }
            activeClassCards = instanceCards(controller, type, members, new RenderContext());
            classCards.add(activeClassCards, BorderLayout.CENTER);
        }
        if (partOfPreview != null) {
            var project = controller.domain().capability(ProjectBacking.class);
            partOfPreview.update(project == null ? null : project.projectModel(), type, List.copyOf(members));
        }
        classCards.revalidate();
        classCards.repaint();
    }

    private void fieldChanged() {
        var selected = fields.currentField();
        groupField.setText(selected == null ? "No field selected" : "Field: " + selected.displayPath());
        editFieldStatus.setText("");
        filter.edit(selected);
        updateActions();
    }

    private void showClass() {
        String type = controller.selectedType();
        if (type == null) return;
        rootType = type;
        groupClass.setText("Class: " + type);
        root = (EditableGroup) controller.groupRoot(type);
        showGroups(root);
        status.setText("Edit groups over the loaded " + type + " instances. "
                + "Use Save to keep the groups with the project.");
    }

    private void showGroups(ViewableGroup<?> selected) {
        disposeGroupView();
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
        }, JSplitPane.VERTICAL_SPLIT, false, 0.45, true, context);
        groups.setSelectionHandler(this::groupSelected);
        groups.showMemberScope(type);
        groupActions = new GroupEditingActions(this, controller, () -> selection,
                fields::currentField, this::canEditGroups, this::changeGroup);
        groupActions.addCreationControls(groups.groups(), type, root);
        groupActions.addRemoveControl(groups.groups(), type, root);
        groupActions.enabled(canEditGroups());
        groupsHolder.add(groups, BorderLayout.CENTER);
        if (groups.groups().selectedGroup() == selected) {
            groupSelected(selected);
            groups.showGroup(selected);
        } else groups.selectGroup(selected, false);
        groupsHolder.revalidate();
        groupsHolder.repaint();
    }

    private void groupSelected(ViewableGroup<?> group) {
        selection = group;
        if (controller.selectGroup(group)) fields.refreshSchema();
        fields.refreshWorkingSet();
        refreshClassCards();
        updateActions();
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
        boolean scoped = selection != null && selection != root;
        classScope.setText(scoped ? "Group: " + selection.getDisplayName() : "All instances");
        wholeClass.setVisible(scoped);
        var field = fields.currentField();
        editField.setEnabled(isEnabled() && canEditField.test(field));
        editField.setToolTipText(field == null ? "Choose a field to edit its values."
                : editField.isEnabled() ? "Open " + field.displayPath() + " in Curate field."
                : isEnabled() ? field.displayPath() + " is not a field declared on the class and "
                        + "loaded with its current definition."
                : "Wait for the running work to finish.");
        promote.setEnabled(isEnabled() && selection instanceof OperationGroup
                && !selection.getMembers().isEmpty());
    }

    public void editingEnabled(boolean enabled) {
        setEnabled(enabled);
        fields.classSelectionEnabled(enabled);
        if (partOfPreview != null) partOfPreview.enabled(enabled);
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
        classesActive(false);
        if (partOfPreview != null) partOfPreview.close();
        disposeGroupView();
    }

    private void disposeGroupView() {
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
