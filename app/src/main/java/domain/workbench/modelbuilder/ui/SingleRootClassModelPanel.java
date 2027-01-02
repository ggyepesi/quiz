package domain.workbench.modelbuilder.ui;

import domain.datasource.schema.FieldType;

import domain.compile.codegen.GeneratedViewableSourceGenerator;
import domain.config.*;
import domain.workbench.ui.ProjectManagement;
import objectview.Viewable;
import objectview.utils.swing.GridBagUtils;
import process.swing.Dialogs;

import javax.swing.*;
import javax.swing.event.TreeSelectionListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.*;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

public class SingleRootClassModelPanel extends JPanel {

    public enum ConfigurationSection {
        VOCABULARIES("Vocabularies / populations"),
        TEXT_SOURCES("Text sources"),
        PAGE_MAPS("Page maps"),
        WEB_PAGE_SOURCES("Web page sources"),
        DATASOURCE_CLASSES("Datasource classes"),
        GROUP_TEMPLATES("Group templates"),
        MAP_TEMPLATES("Map templates"),
        USES("Uses");
        private final String label;
        ConfigurationSection(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    private final GeneratedProjectModel projectModel;
    private java.util.function.BooleanSupplier pasteAvailable = () -> false;
    private DefaultMutableTreeNode rootTreeNode;
    private final DefaultTreeModel treeModel;
    private final JTree tree;
    private final List<TreeSelectionListener> selectionListeners = new ArrayList<>();
    /** Tree-model replacement temporarily clears selection. That is Swing layout state,
     * not a user navigation, and must never make an editor apply stale values. */
    private boolean refreshing;
    private boolean editingEnabled = true;
    private Runnable modelChanged = () -> { };
    private java.util.function.BiConsumer<String, Runnable> command = (label, action) -> action.run();
    private Supplier<? extends Collection<? extends Viewable>> sourceInstances = List::of;

    private final JButton renameClassButton = new JButton("Rename class");
    private final JButton addClassButton = new JButton("Add class");
    // Copy takes the selected class and asks nothing: the class being copied is the one
    // in front of the reader. Paste is where a decision is made, so it is the one with
    // the dialog.
    private final JButton copyClassButton = new JButton("Copy class");
    private final JButton pasteClassButton = new JButton("Paste class…");
    private final JButton importClassButton = new JButton("Import class…");
    private final JButton addPopulationButton = new JButton("Add population…");
    private final JButton addFieldButton = new JButton("Add field");
    private final JButton addMembershipFieldButton = new JButton("Add field from groups…");
    private final JButton addRelationshipFieldsButton = new JButton("Add reciprocal fields…");
    private final JButton removeButton = new JButton("Remove");

    public SingleRootClassModelPanel(GeneratedProjectModel projectModel) {
        this(projectModel, true);
    }

    public SingleRootClassModelPanel(GeneratedProjectModel projectModel, boolean structuralEdits) {
        super(new BorderLayout(4, 4));

        this.projectModel =
                projectModel == null
                        ? GeneratedProjectModel.constellationDemo()
                        : projectModel;

        this.rootTreeNode = buildTree();
        this.treeModel = new DefaultTreeModel(rootTreeNode);
        this.tree = new JTree(treeModel);
        this.tree.addTreeSelectionListener(event -> {
            if (selectedUserObject() instanceof GeneratedClassModel) {
                tree.expandPath(tree.getSelectionPath());
            }
            if (refreshing) return;
            updateActionState();
            for (TreeSelectionListener listener : List.copyOf(selectionListeners)) {
                listener.valueChanged(event);
            }
        });

        buildUi(structuralEdits);
        setEditingEnabled(structuralEdits);
        refresh();
    }

    public GeneratedProjectModel projectModel() {
        return projectModel;
    }

    public GeneratedClassModel rootClass() {
        return projectModel.rootClass();
    }

    public void sourceInstances(Supplier<? extends Collection<? extends Viewable>> instances) {
        sourceInstances = instances;
    }

    public void addTreeSelectionListener(TreeSelectionListener listener) {
        if (listener != null) selectionListeners.add(listener);
    }

    /** The owner receives every completed structural command exactly once. */
    public void onModelChanged(Runnable action) {
        modelChanged = action == null ? () -> { } : action;
    }

    private java.util.function.ToIntBiFunction<java.util.Set<String>, String> curatedEntries = (types, field) -> 0;

    /** How many saved curation entries the host keeps under a field of the given classes. */
    public void curatedEntries(java.util.function.ToIntBiFunction<java.util.Set<String>, String> count) {
        curatedEntries = count;
    }

    /** Lets the host settle its current editor before a structural command runs. */
    public void onCommand(java.util.function.BiConsumer<String, Runnable> command) {
        this.command = command;
    }

    private void runCommand(JButton button, Runnable action) {
        if (editingEnabled) command.accept(button.getText(), action);
    }

    /** Keeps the model tree navigable while preventing structural edits. */
    public void setEditingEnabled(boolean enabled) {
        editingEnabled = enabled;
        addClassButton.setEnabled(enabled);
        copyClassButton.setEnabled(enabled);
        pasteClassButton.setEnabled(enabled);
        importClassButton.setEnabled(enabled);
        updateActionState();
    }

    public void onCopyClass(Runnable action) {
        for (java.awt.event.ActionListener listener
                : copyClassButton.getActionListeners()) {
            copyClassButton.removeActionListener(listener);
        }
        if (action != null) copyClassButton.addActionListener(e -> runCommand(copyClassButton, action));
    }

    public void onPasteClass(Runnable action) {
        for (java.awt.event.ActionListener listener
                : pasteClassButton.getActionListeners()) {
            pasteClassButton.removeActionListener(listener);
        }
        if (action != null) pasteClassButton.addActionListener(e -> runCommand(pasteClassButton, action));
    }

    public void pasteAvailable(java.util.function.BooleanSupplier available) {
        pasteAvailable = available;
        updateActionState();
    }

    public void onImportClass(Runnable action) {
        for (java.awt.event.ActionListener listener
                : importClassButton.getActionListeners()) {
            importClassButton.removeActionListener(listener);
        }
        if (action != null) importClassButton.addActionListener(e -> runCommand(importClassButton, action));
    }

    void configurationTransferred(Object selected) {
        refresh();
        selectConstruct(selected);
        modelChanged.run();
    }

    public Object selectedUserObject() {
        DefaultMutableTreeNode n =
                (DefaultMutableTreeNode) tree.getLastSelectedPathComponent();
        return n == null ? null : n.getUserObject();
    }

    /** Project settings and editable constructs have editors. Inspection headings
     * such as Uses must not blank or flush an editor. */
    public static boolean isConfigurable(Object value) {
        return value instanceof GeneratedClassModel
                || value instanceof GeneratedFieldModel
                || value instanceof Selection
                // Only the vocabulary section opens an editor. Uses reports what was
                // imported and configures nothing, so it is inspection, not a surface.
                || value == ConfigurationSection.VOCABULARIES
                || value instanceof domain.config.TextSource
                || value == ConfigurationSection.TEXT_SOURCES
                || value instanceof PageMap
                || value == ConfigurationSection.PAGE_MAPS
                || value instanceof domain.config.WebPageSource
                || value == ConfigurationSection.WEB_PAGE_SOURCES
                || value == ConfigurationSection.DATASOURCE_CLASSES
                || value instanceof DatasourceClass
                || value instanceof DatasourceClass.Method
                || value instanceof GroupTemplate
                || value == ConfigurationSection.GROUP_TEMPLATES
                || value == ConfigurationSection.MAP_TEMPLATES
                || value instanceof GroupedMapTemplate
                || value instanceof GroupedMapTemplate.Use
                || value instanceof GeneratedProjectModel;
    }

    public GeneratedClassModel selectedClassOrRoot() {
        Object selected = selectedUserObject();

        if (selected instanceof GeneratedClassModel c) {
            return c;
        }

        if (selected instanceof GeneratedFieldModel f) {
            return owningClassOf(f);
        }

        return projectModel.rootClass();
    }

    public void refresh() {
        Object selected = selectedUserObject();
        // Capture the selection by NAME, not object identity: refresh() runs right
        // after copyContentsFrom (load/reload), which swaps in FRESH model objects.
        // Re-selecting the old instance by identity silently fails, leaving the field
        // editor bound to an ORPHANED old field — so edits land on the orphan while
        // save serializes the new model, and they're lost. Re-selecting by name
        // re-binds the editor to the live object.
        String selClassName = selectedClassName(selected);
        String selFieldName = selected instanceof GeneratedFieldModel f ? f.name() : null;
        String selSelectionName = selected instanceof Selection selection
                ? selection.name() : null;
        String selTextSourceId = selected instanceof domain.config.TextSource text
                ? text.declarationId() : null;
        String selGroupTemplateId = selected instanceof GroupTemplate template ? template.id() : null;
        String selMapTemplateId = selected instanceof GroupedMapTemplate template ? template.id() : null;
        ConfigurationSection selSection = selected instanceof ConfigurationSection section
                ? section : null;
        boolean selDomain = selected instanceof GeneratedProjectModel;

        java.util.Set<java.util.List<String>> expanded = expandedPaths();

        refreshing = true;
        try {
            rootTreeNode = buildTree();
            treeModel.setRoot(rootTreeNode);
            treeModel.reload();

            restoreExpanded(expanded);

            if (selDomain) {
                selectNode(rootTreeNode);
            } else if (selSection != null) {
                selectSection(selSection);
            } else if (selSelectionName != null) {
                selectSelectionByName(selSelectionName);
            } else if (selTextSourceId != null) {
                domain.config.TextSource text = projectModel.findTextSourceById(selTextSourceId);
                if (text != null) selectTextSource(text);
                else selectSection(ConfigurationSection.TEXT_SOURCES);
            } else if (selected instanceof PageMap map) {
                selectPageMap(map);
            } else if (selected instanceof domain.config.WebPageSource source) {
                var node = findNodeForUserObject(rootTreeNode, source);
                if (node == null) selectSection(ConfigurationSection.WEB_PAGE_SOURCES);
                else selectNode(node);
            } else if (selGroupTemplateId != null) {
                var template = projectModel.findGroupTemplate(selGroupTemplateId);
                if (template != null) selectGroupTemplate(template);
                else selectSection(ConfigurationSection.GROUP_TEMPLATES);
            } else if (selected instanceof DatasourceClass || selected instanceof DatasourceClass.Method) {
                selectDatasourceNode(selected);
            } else if (selMapTemplateId != null) {
                selectMapNode(projectModel.groupedMapTemplate(selMapTemplateId));
            } else if (selected instanceof GroupedMapTemplate.Use use) {
                selectMapNode(projectModel.groupedMapUses().stream().filter(use::equals).findFirst().orElse(null));
            } else if (selFieldName != null) {
                selectFieldByName(selClassName, selFieldName);
            } else if (selClassName != null) {
                selectClassByName(selClassName);
            } else {
                if (projectModel.rootClass() != null) selectClass(projectModel.rootClass());
                else if (!projectModel.datasourceClasses().isEmpty()) selectSection(ConfigurationSection.DATASOURCE_CLASSES);
                else selectNode(rootTreeNode);
            }
        } finally {
            refreshing = false;
        }

        // Consumers care about the selected model object after refresh, not the
        // transient clear/reselect events used to rebuild the JTree. Publish exactly
        // that stable state even when Swing considers its row path unchanged.
        TreePath selectedPath = tree.getSelectionPath();
        if (selectedPath != null) {
            javax.swing.event.TreeSelectionEvent stable =
                    new javax.swing.event.TreeSelectionEvent(
                            tree, selectedPath, true, null, selectedPath);
            for (TreeSelectionListener listener : List.copyOf(selectionListeners)) {
                listener.valueChanged(stable);
            }
        }
        updateActionState();
    }

    // The class name of the current selection: a class node directly, or the class
    // owning a selected field (read off the tree path, since the field's owner may
    // already have been replaced in the model by a preceding copyContentsFrom).
    private String selectedClassName(Object selected) {
        if (selected instanceof GeneratedClassModel c) {
            return c.className();
        }
        if (selected instanceof GeneratedFieldModel) {
            javax.swing.tree.TreePath path = tree.getSelectionPath();
            if (path != null && path.getPathCount() >= 2) {
                Object parent = ((DefaultMutableTreeNode)
                        path.getPathComponent(path.getPathCount() - 2)).getUserObject();
                if (parent instanceof GeneratedClassModel c) {
                    return c.className();
                }
            }
        }
        return null;
    }

    private void selectFieldByName(String className, String fieldName) {
        for (GeneratedClassModel cls : projectModel.declaredClasses()) {
            if (className != null && !className.equals(cls.className())) {
                continue;
            }
            for (GeneratedFieldModel f : cls.fields()) {
                if (fieldName.equals(f.name())) {
                    selectField(f);
                    return;
                }
            }
        }
    }

    private void selectClassByName(String className) {
        GeneratedClassModel c = projectModel.findClass(className);
        if (c != null) {
            selectClass(c);
        } else {
            selectClass(projectModel.rootClass());
        }
    }

    private void selectSelectionByName(String name) {
        Selection selection = projectModel.findSelection(name);
        if (selection != null) {
            selectSelection(selection);
        } else {
            selectClass(projectModel.rootClass());
        }
    }

    public void selectField(GeneratedFieldModel field) {
        DefaultMutableTreeNode node =
                findNodeForUserObject(rootTreeNode, field);
        if (node != null) {
            selectNode(node);
        }
    }

    public void selectClass(GeneratedClassModel cls) {
        DefaultMutableTreeNode node =
                findNodeForUserObject(rootTreeNode, cls);
        if (node != null) {
            selectNode(node);
        }
    }

    public void selectSelection(Selection selection) {
        DefaultMutableTreeNode node = findNodeForUserObject(rootTreeNode, selection);
        if (node != null) selectNode(node);
    }

    public void selectTextSource(domain.config.TextSource text) {
        DefaultMutableTreeNode node = findNodeForUserObject(rootTreeNode, text);
        if (node != null) selectNode(node);
    }

    private void selectPageMap(PageMap map) {
        var node = map == null ? null : findNodeForUserObject(rootTreeNode, map);
        if (node == null) selectSection(ConfigurationSection.PAGE_MAPS);
        else selectNode(node);
    }

    private void selectGroupTemplate(GroupTemplate template) {
        var node = findNodeForUserObject(rootTreeNode, template);
        if (node != null) selectNode(node);
    }

    private void selectMapNode(Object value) {
        var node = value == null ? null : findNodeForUserObject(rootTreeNode, value);
        if (node == null) selectSection(ConfigurationSection.MAP_TEMPLATES);
        else selectNode(node);
    }

    private void selectDatasourceNode(Object declaration) {
        var node = findNodeForUserObject(rootTreeNode, declaration);
        if (node == null) selectSection(ConfigurationSection.DATASOURCE_CLASSES);
        else selectNode(node);
    }

    public void selectConstruct(Object target) {
        switch (target) {
            case null -> { }
            case GeneratedProjectModel project when project == projectModel -> selectNode(rootTreeNode);
            case GeneratedClassModel clazz -> selectClass(clazz);
            case GeneratedFieldModel field -> selectField(field);
            case Selection selection -> selectSelection(selection);
            case domain.config.TextSource text -> selectTextSource(text);
            case PageMap map -> selectPageMap(map);
            case domain.config.WebPageSource source -> {
                var node = findNodeForUserObject(rootTreeNode, source);
                if (node == null) selectSection(ConfigurationSection.WEB_PAGE_SOURCES);
                else selectNode(node);
            }
            case GroupTemplate template -> selectGroupTemplate(template);
            case DatasourceClass declaration -> selectDatasourceNode(declaration);
            case DatasourceClass.Method method -> selectDatasourceNode(method);
            case GroupedMapTemplate template -> selectMapNode(template);
            case GroupedMapTemplate.Use use -> selectMapNode(use);
            case ConfigurationSection section -> selectSection(section);
            default -> { }
        }
    }

    private void selectSection(ConfigurationSection section) {
        DefaultMutableTreeNode node = findNodeForUserObject(rootTreeNode, section);
        if (node != null) selectNode(node);
    }

    public void refreshAvailableCommands() { updateActionState(); }

    private void updateActionState() {
        Object selected = selectedUserObject();
        boolean classContext = selected instanceof GeneratedClassModel
                || selected instanceof GeneratedFieldModel;
        boolean vocabulary = selected instanceof VocabularySelection;
        boolean population = selected instanceof PopulationSelection;
        boolean selectionContext = selected instanceof Selection;
        boolean vocabularyContext = vocabulary
                || selected == ConfigurationSection.VOCABULARIES;
        boolean textSource = selected instanceof domain.config.TextSource;
        boolean textSourceContext = textSource
                || selected == ConfigurationSection.TEXT_SOURCES;
        boolean pageMap = selected instanceof PageMap;
        boolean template = selected instanceof GroupTemplate;
        boolean templatesContext = template || selected == ConfigurationSection.GROUP_TEMPLATES;
        boolean mapTemplate = selected instanceof GroupedMapTemplate;
        boolean mapUse = selected instanceof GroupedMapTemplate.Use;
        boolean mapsContext = mapTemplate || mapUse || selected == ConfigurationSection.MAP_TEMPLATES;
        boolean datasource = selected instanceof DatasourceClass declaration && !declaration.isImported();
        boolean datasourceContext = datasource || selected == ConfigurationSection.DATASOURCE_CLASSES;
        boolean membershipField = selected instanceof GeneratedFieldModel field && !field.membershipTemplateId().isBlank();

        renameClassButton.setText(vocabulary ? "Rename vocabulary"
                : population ? "Rename population"
                : textSource ? "Rename text source"
                : pageMap ? "Edit page map…"
                : template ? "Edit group template…"
                : mapTemplate ? "Edit map template…"
                : mapUse ? "Edit map template use…"
                : datasource ? "Edit datasource class…"
                : membershipField ? "Edit field from groups…"
                : selected instanceof GeneratedFieldModel ? "Rename field" : "Rename class");
        addClassButton.setText(vocabularyContext ? "Add vocabulary"
                : textSourceContext ? "Add text source" : templatesContext ? "Add group template…"
                : mapsContext ? "Add map template…"
                : datasourceContext ? "Add datasource class…" : "Add class");
        removeButton.setText(population ? "Remove population"
                : textSource ? "Remove text source" : pageMap ? "Remove page map" : template ? "Remove group template" : "Remove");

        // An imported class is owned by the model it comes from and is not edited
        // here. Removing it is still this project's decision: dropping an import ends
        // the use, which is the one thing about it this project does decide.
        GeneratedClassModel owningClass = selected instanceof GeneratedClassModel c
                ? c
                : selected instanceof GeneratedFieldModel f ? owningClassOf(f) : null;
        boolean imported = owningClass != null && owningClass.isImported();
        boolean derivedOwner = selected instanceof GeneratedFieldModel field
                && domain.config.OwnedClassSemantics
                        .isOwnerReferenceField(owningClass, field);
        if (selected instanceof domain.config.Selection selection) {
            imported = selection.isImported();
        }
        if (selected instanceof domain.config.TextSource text) {
            imported = text.isImported();
        }

        renameClassButton.setEnabled(
                editingEnabled && (classContext || selectionContext || textSource || pageMap || template || mapTemplate || mapUse || datasource)
                        && !imported && !derivedOwner);
        addClassButton.setEnabled(editingEnabled);
        addPopulationButton.setVisible(vocabularyContext || population);
        addPopulationButton.setEnabled(editingEnabled && !projectModel.classes().isEmpty());
        // Copying needs a class to copy. Pasting needs something copied and somewhere to
        // put it, and neither is about what happens to be selected.
        copyClassButton.setEnabled(editingEnabled && classContext);
        pasteClassButton.setEnabled(editingEnabled && pasteAvailable.getAsBoolean());
        importClassButton.setEnabled(editingEnabled);
        addFieldButton.setText(mapsContext ? "Use map template…" : "Add field");
        addFieldButton.setEnabled(editingEnabled && (mapsContext || classContext && !imported));
        addMembershipFieldButton.setVisible(owningClass != null && !imported
                && !membershipTemplates(owningClass).isEmpty());
        addMembershipFieldButton.setEnabled(editingEnabled);
        addRelationshipFieldsButton.setVisible(owningClass != null && !imported
                && owningClass.classKind() == ClassKind.STATEMENT);
        addRelationshipFieldsButton.setEnabled(editingEnabled);
        removeButton.setEnabled(editingEnabled
                && (classContext || selectionContext || textSource || pageMap || template || mapTemplate || mapUse)
                && !derivedOwner
                && !(imported && (selected instanceof GeneratedFieldModel
                        || selected instanceof domain.config.Selection || textSource)));
    }

    private void buildUi(boolean structuralEdits) {
        tree.setRootVisible(true);
        tree.setShowsRootHandles(true);
        // Double-click expands, the Swing default. Nothing here claims double-click, and
        // with 0 the ONLY way to open a class was the expand handle — invisible in some
        // themes, which makes a class with fields look like a class with none.
        tree.setToggleClickCount(2);
        tree.setRowHeight(28);
        tree.setFont(tree.getFont().deriveFont(14f));
        tree.setCellRenderer(new ClassPatternTreeRenderer(projectModel));

        JScrollPane outline = new JScrollPane(tree);
        outline.setBorder(BorderFactory.createTitledBorder("Project"));
        add(outline, BorderLayout.CENTER);
        if (!structuralEdits) return;

        JPanel buttons = new JPanel(new objectview.utils.swing.WrapLayout(FlowLayout.LEFT, 4, 2));
        buttons.add(renameClassButton);
        buttons.add(addClassButton);
        buttons.add(addPopulationButton);
        buttons.add(copyClassButton);
        buttons.add(pasteClassButton);
        buttons.add(importClassButton);
        buttons.add(addFieldButton);
        buttons.add(addMembershipFieldButton);
        buttons.add(addRelationshipFieldsButton);
        buttons.add(removeButton);

        add(buttons, BorderLayout.SOUTH);

        renameClassButton.addActionListener(e -> runCommand(renameClassButton, this::renameSelected));
        addClassButton.addActionListener(e -> runCommand(addClassButton, this::addSelectedKind));
        addPopulationButton.addActionListener(e -> runCommand(addPopulationButton, this::addPopulation));
        addFieldButton.addActionListener(e -> runCommand(addFieldButton, () -> {
            var selected = selectedUserObject();
            if (selected == ConfigurationSection.MAP_TEMPLATES || selected instanceof GroupedMapTemplate
                    || selected instanceof GroupedMapTemplate.Use) editMapUse(null);
            else addField();
        }));
        addMembershipFieldButton.addActionListener(e -> runCommand(addMembershipFieldButton,
                () -> editMembershipField(selectedClassOrRoot(), null)));
        addRelationshipFieldsButton.addActionListener(e -> runCommand(addRelationshipFieldsButton,
                this::addRelationshipFields));
        removeButton.addActionListener(e -> runCommand(removeButton, this::removeSelected));
    }

    private void addRelationshipFields() {
        var statement = selectedClassOrRoot();
        String title = "Add reciprocal fields";
        StatementRelationships.Ends ends;
        try {
            ends = StatementRelationships.ends(projectModel, statement);
        } catch (IllegalArgumentException incomplete) {
            Dialogs.showMessage(this, incomplete.getMessage(), title, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        var subjectField = new JTextField(22);
        var objectField = new JTextField(22);
        var form = new JPanel(new GridBagLayout());
        var constraints = new GridBagConstraints();
        constraints.insets = new Insets(3, 5, 3, 5);
        boolean selfRelationship = ends.subject().type() == ends.object().type();
        GridBagUtils.labeledRow(form, constraints, 0,
                "Field on " + ends.subject().type().displayClassName()
                        + (selfRelationship ? " (subject)" : ""), subjectField);
        GridBagUtils.labeledRow(form, constraints, 1,
                "Field on " + ends.object().type().displayClassName()
                        + (selfRelationship ? " (object)" : ""), objectField);
        while (Dialogs.confirmResizable(this, form, title, null, null) == JOptionPane.OK_OPTION) {
            try {
                var candidate = projectModel.copy();
                StatementRelationships.addFields(candidate, candidate.findClass(statement.className()),
                        subjectField.getText(), objectField.getText());
                var errors = GeneratedProjectModelValidator.introducedErrors(projectModel, candidate);
                if (!errors.isEmpty()) throw new IllegalArgumentException(errors.getFirst().toString());
                StatementRelationships.addFields(projectModel, statement, subjectField.getText(), objectField.getText());
                refresh();
                selectClass(statement);
                modelChanged.run();
                return;
            } catch (IllegalArgumentException invalid) {
                Dialogs.showMessage(this, invalid.getMessage(), title, JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    private void renameSelected() {
        if (selectedUserObject() instanceof Selection selection) {
            renameSelection(selection);
        } else if (selectedUserObject() instanceof GeneratedFieldModel field) {
            if (field.membershipTemplateId().isBlank()) renameField(field);
            else editMembershipField(owningClassOf(field), field);
        } else if (selectedUserObject() instanceof domain.config.TextSource text) {
            renameTextSource(text);
        } else if (selectedUserObject() instanceof PageMap map) {
            editPageMap(map);
        } else if (selectedUserObject() instanceof GroupTemplate template) {
            editGroupTemplate(template);
        } else if (selectedUserObject() instanceof DatasourceClass declaration) {
            editDatasourceClass(declaration);
        } else if (selectedUserObject() instanceof GroupedMapTemplate template) {
            editMapTemplate(template);
        } else if (selectedUserObject() instanceof GroupedMapTemplate.Use use) {
            editMapUse(use);
        } else {
            renameClass();
        }
    }

    private void addSelectedKind() {
        Object selected = selectedUserObject();
        if (selected instanceof VocabularySelection
                || selected == ConfigurationSection.VOCABULARIES) {
            addVocabulary();
        } else if (selected instanceof domain.config.TextSource
                || selected == ConfigurationSection.TEXT_SOURCES) {
            addTextSource();
        } else if (selected instanceof GroupTemplate || selected == ConfigurationSection.GROUP_TEMPLATES) {
            editGroupTemplate(null);
        } else if (selected == ConfigurationSection.DATASOURCE_CLASSES
                || selected instanceof DatasourceClass declaration && !declaration.isImported()) {
            editDatasourceClass(null);
        } else if (selected instanceof GroupedMapTemplate || selected instanceof GroupedMapTemplate.Use
                || selected == ConfigurationSection.MAP_TEMPLATES) {
            editMapTemplate(null);
        } else {
            addClass();
        }
    }

    private void renameSelection(Selection selection) {
        String label = selection instanceof PopulationSelection ? "population" : "vocabulary";
        String name = JOptionPane.showInputDialog(this, "New " + label + " name:", selection.name());
        if (name == null) return;
        try {
            if (!projectModel.renameSelection(selection.name(), name)) {
                JOptionPane.showMessageDialog(this,
                        "A class or vocabulary/population named '" + name.trim()
                                + "' already exists, or the name is blank.",
                        "Cannot rename " + label, JOptionPane.WARNING_MESSAGE);
                return;
            }
        } catch (IllegalStateException imported) {
            // Say the actual reason: reporting an ownership refusal as a name clash
            // sends the reader looking for a conflict that does not exist.
            JOptionPane.showMessageDialog(this, imported.getMessage(),
                    "Cannot rename " + label, JOptionPane.WARNING_MESSAGE);
            return;
        }
        refresh();
        selectSelection(selection);
        modelChanged.run();
    }

    private void renameTextSource(domain.config.TextSource text) {
        String name = JOptionPane.showInputDialog(this, "Text source name:", text.name());
        if (name == null) return;
        try {
            if (!projectModel.renameTextSource(text.name(), name)) {
                JOptionPane.showMessageDialog(this, "Another text source is named '"
                                + name.trim() + "', or the name is blank.",
                        "Cannot rename text source", JOptionPane.WARNING_MESSAGE);
                return;
            }
        } catch (IllegalStateException imported) {
            JOptionPane.showMessageDialog(this, imported.getMessage(),
                    "Cannot rename text source", JOptionPane.WARNING_MESSAGE);
            return;
        }
        refresh();
        selectTextSource(text);
        modelChanged.run();
    }

    private void addTextSource() {
        String name = JOptionPane.showInputDialog(this, "New text source name:", "Text");
        if (name == null || name.isBlank()) return;
        if (projectModel.findTextSource(name) != null) {
            JOptionPane.showMessageDialog(this, "A text source named '" + name.trim()
                            + "' already exists.",
                    "Cannot add text source", JOptionPane.WARNING_MESSAGE);
            return;
        }
        domain.config.TextSource created = new domain.config.TextSource(name.trim());
        projectModel.addTextSource(created);
        refresh();
        selectTextSource(created);
        modelChanged.run();
    }

    private void addVocabulary() {
        String name = JOptionPane.showInputDialog(
                this, "New vocabulary name:", "Vocabulary");
        if (name == null || name.isBlank()) return;
        String clean = name.trim();
        if (projectModel.findClass(clean) != null
                || projectModel.findSelection(clean) != null) {
            JOptionPane.showMessageDialog(this,
                    "A class or vocabulary/population named '" + clean
                            + "' already exists.",
                    "Cannot add vocabulary", JOptionPane.WARNING_MESSAGE);
            return;
        }
        VocabularySelection created = new VocabularySelection(clean);
        projectModel.addSelection(created);
        refresh();
        selectSelection(created);
        modelChanged.run();
    }

    private void addPopulation() {
        String[] classes = projectModel.declaredClasses().stream()
                .map(GeneratedClassModel::className).toArray(String[]::new);
        if (classes.length == 0) return;
        var selected = selectedUserObject();
        Object chosen = JOptionPane.showInputDialog(this, "Class of the population:",
                "Add population", JOptionPane.PLAIN_MESSAGE, null, classes,
                selected instanceof PopulationSelection population ? population.className() : classes[0]);
        if (chosen == null) return;
        String requested = JOptionPane.showInputDialog(this, "Population name:", chosen + "Population");
        if (requested == null || requested.isBlank()) return;
        String name = requested.trim();
        if (projectModel.findClass(name) != null || projectModel.findSelection(name) != null
                || projectModel.findDatasourceClass(name) != null) {
            JOptionPane.showMessageDialog(this, "A declaration already uses " + name + ".",
                    "Cannot add population", JOptionPane.WARNING_MESSAGE);
            return;
        }
        List<String> qids = SelectionViewerPanel.chooseQids(this, "Add QIDs to " + name);
        if (qids.isEmpty()) return;
        var population = new PopulationSelection(name);
        population.className(chosen.toString());
        population.instanceQids(qids);
        projectModel.addSelection(population);
        refresh();
        selectSelection(population);
        modelChanged.run();
    }

    private DefaultMutableTreeNode buildTree() {
        DefaultMutableTreeNode projectNode =
                new DefaultMutableTreeNode(projectModel);

        var usesNode = new DefaultMutableTreeNode(ConfigurationSection.USES);
        Map<String, DefaultMutableTreeNode> imports = new LinkedHashMap<>();
        for (ModelUse use : ModelUse.of(projectModel)) {
            var node = new DefaultMutableTreeNode(use);
            imports.put(use.modelName(), node);
            usesNode.add(node);
        }
        for (GeneratedClassModel cls : projectModel.declaredClasses()) {
            DefaultMutableTreeNode classNode =
                    new DefaultMutableTreeNode(cls);

            for (GeneratedFieldModel f : cls.fields()) {
                DefaultMutableTreeNode fieldNode =
                        new DefaultMutableTreeNode(f);

                for (GeneratedFieldModel child : f.fields()) {
                    fieldNode.add(new DefaultMutableTreeNode(child));
                }

                classNode.add(fieldNode);
            }

            if (cls.isImported()) {
                var importedModel = imports.computeIfAbsent(cls.importedFrom(), name -> {
                    var model = new DefaultMutableTreeNode(new ModelUse(name, List.of()));
                    usesNode.add(model);
                    return model;
                });
                importedModel.add(classNode);
            } else {
                projectNode.add(classNode);
            }
        }

        var datasourceClasses = new DefaultMutableTreeNode(ConfigurationSection.DATASOURCE_CLASSES);
        for (var declaration : projectModel.datasourceClasses()) {
            var node = new DefaultMutableTreeNode(declaration);
            declaration.methods().forEach(method -> node.add(new DefaultMutableTreeNode(method)));
            if (declaration.isImported() && !declaration.isSystem()) {
                imports.computeIfAbsent(declaration.importedFrom(), name -> {
                    var names = projectModel.datasourceClasses().stream()
                            .filter(source -> source.importedFrom().equals(name)).map(DatasourceClass::name).toList();
                    var model = new DefaultMutableTreeNode(new ModelUse(name, names));
                    usesNode.add(model);
                    return model;
                }).add(node);
            } else {
                datasourceClasses.add(node);
            }
        }
        if (projectModel.isModel() || datasourceClasses.getChildCount() != 0) projectNode.add(datasourceClasses);

        // Always present: this is also how an empty domain creates its FIRST
        // vocabulary now that configuration lives in the tree rather than a header button.
        DefaultMutableTreeNode selectionsNode = new DefaultMutableTreeNode(
                ConfigurationSection.VOCABULARIES);
        for (Selection s : projectModel.selections()) {
            selectionsNode.add(new DefaultMutableTreeNode(s));
        }
        projectNode.add(selectionsNode);

        // Always present, like vocabularies: it is where a project's first text is added.
        DefaultMutableTreeNode textsNode =
                new DefaultMutableTreeNode(ConfigurationSection.TEXT_SOURCES);
        for (domain.config.TextSource text : projectModel.textSources()) {
            textsNode.add(new DefaultMutableTreeNode(text));
        }
        projectNode.add(textsNode);

        // Page maps are added from Discovery, so the section appears once there is one.
        if (!projectModel.pageMaps().isEmpty()) {
            var pageMapsNode = new DefaultMutableTreeNode(ConfigurationSection.PAGE_MAPS);
            projectModel.pageMaps().forEach(map -> pageMapsNode.add(new DefaultMutableTreeNode(map)));
            projectNode.add(pageMapsNode);
        }

        // Web page sources are added and edited in Discovery; the outline shows them.
        if (!projectModel.webPageSources().isEmpty()) {
            var sourcesNode = new DefaultMutableTreeNode(ConfigurationSection.WEB_PAGE_SOURCES);
            projectModel.webPageSources().forEach(source -> sourcesNode.add(new DefaultMutableTreeNode(source)));
            projectNode.add(sourcesNode);
        }

        var templates = new DefaultMutableTreeNode(ConfigurationSection.GROUP_TEMPLATES);
        projectModel.groupTemplates().forEach(template -> templates.add(new DefaultMutableTreeNode(template)));
        projectNode.add(templates);

        var mapTemplates = new DefaultMutableTreeNode(ConfigurationSection.MAP_TEMPLATES);
        projectModel.groupedMapTemplates().forEach(template -> mapTemplates.add(new DefaultMutableTreeNode(template)));
        projectModel.groupedMapUses().forEach(use -> mapTemplates.add(new DefaultMutableTreeNode(use)));
        projectNode.add(mapTemplates);

        if (usesNode.getChildCount() != 0) projectNode.add(usesNode);

        return projectNode;
    }

    private void renameClass() {
        Object selected = selectedUserObject();
        if (!(selected instanceof GeneratedClassModel)
                && !(selected instanceof GeneratedFieldModel)) return;
        GeneratedClassModel cls = selectedClassOrRoot();

        String s =
                JOptionPane.showInputDialog(
                        this,
                        "Class name:",
                        cls.className());

        if (s == null) {
            return;
        }
        if (s.isBlank()) {
            JOptionPane.showMessageDialog(this, "A class name is required.",
                    "Cannot rename class", JOptionPane.WARNING_MESSAGE);
            return;
        }

        String requested = GeneratedViewableSourceGenerator.sanitizeClassName(s);
        if (!renameSelectedClassTo(requested)) {
            JOptionPane.showMessageDialog(this,
                    "A class or vocabulary/population named '" + requested
                            + "' already exists.",
                    "Cannot rename class", JOptionPane.WARNING_MESSAGE);
            return;
        }

    }

    boolean renameSelectedClassTo(String requested) {
        GeneratedClassModel cls = selectedClassOrRoot();
        if (cls == null || requested == null || requested.isBlank()) return false;
        // Through the project, so every field target, base class and kind rule that
        // names this class follows the rename instead of dangling.
        if (!projectModel.renameClass(cls.className(), requested)) return false;
        refresh();
        selectClass(cls);
        modelChanged.run();
        return true;
    }

    private void renameField(GeneratedFieldModel field) {
        String name = JOptionPane.showInputDialog(this, "New field name:", field.name());
        if (name == null || name.trim().equals(field.name())) return;
        try {
            renameFieldTo(field, name);
        } catch (IllegalArgumentException refusal) {
            JOptionPane.showMessageDialog(this, refusal.getMessage(),
                    "Cannot rename field", JOptionPane.WARNING_MESSAGE);
        }
    }

    void renameFieldTo(GeneratedFieldModel field, String requested) {
        var owner = owningClassOf(field);
        String name = requested.trim();
        if (owner == null || owner.isImported()
                || domain.config.OwnedClassSemantics.isOwnerReferenceField(owner, field)) {
            throw new IllegalArgumentException("Only a locally declared field can be renamed.");
        }
        // The field reaches every subclass too, so the new name must be free in each of them.
        var reached = projectModel.classes().stream().filter(type -> inherits(type, owner)).toList();
        if (!name.matches("[A-Za-z_$][A-Za-z0-9_$]*")
                || GeneratedClassModel.isReservedFieldName(name)
                || reached.stream().anyMatch(type -> type.effectiveFields(projectModel).stream()
                        .anyMatch(existing -> existing != field && existing.name().equals(name)))) {
            throw new IllegalArgumentException("Enter a field name that is a Java identifier and is not already "
                    + "used by " + owner.className() + " or a class that extends it.");
        }
        var types = reached.stream().map(GeneratedClassModel::className)
                .collect(java.util.stream.Collectors.toSet());
        int curated = curatedEntries.applyAsInt(types, field.name());
        if (curated > 0) {
            throw new IllegalArgumentException("Saved curation keeps " + curated + " "
                    + (curated == 1 ? "entry" : "entries") + " under " + owner.className() + "." + field.name()
                    + ". Renaming the field would leave them unused, so it is not renamed.\n"
                    + "Create the field under its new name, move the curated values, then remove this field. "
                    + "Saved View, Search and Sort settings name the field too.");
        }
        var references = domain.config.ConfigurationReferenceInventory.of(projectModel)
                .referencesToField(field);
        if (!references.isEmpty()) {
            throw new IllegalArgumentException("Change these settings first. They still use "
                    + owner.className() + "." + field.name() + ".\n"
                    + String.join("\n", references.stream()
                            .map(reference -> reference.source().displayName()).distinct().toList()));
        }
        if (field.type() == FieldType.ENTITY || !field.fields().isEmpty()) {
            throw new IllegalArgumentException("Create the field under its new name and update any field paths "
                    + "that go through it before removing this field.");
        }
        var candidate = projectModel.copy();
        var copy = candidate.findClass(owner.className()).fields().stream()
                .filter(value -> value.name().equals(field.name())).findFirst().orElseThrow();
        copy.name(name);
        domain.config.FieldSourceBindings.synchronizeForSave(candidate);
        var errors = domain.config.GeneratedProjectModelValidator.introducedErrors(projectModel, candidate);
        if (!errors.isEmpty()) throw new IllegalArgumentException(errors.getFirst().toString());
        field.name(name);
        domain.config.FieldSourceBindings.synchronizeForSave(projectModel);
        refresh();
        selectField(field);
        modelChanged.run();
    }

    private void addClass() {
        String s =
                JOptionPane.showInputDialog(
                        this,
                        "New class name:",
                        "Star");

        if (s == null || s.isBlank()) {
            return;
        }

        String name = GeneratedViewableSourceGenerator.sanitizeClassName(s);
        if (projectModel.findClass(name) != null || projectModel.findSelection(name) != null) {
            JOptionPane.showMessageDialog(this, "A declaration already uses " + name + ".",
                    "Cannot add class", JOptionPane.WARNING_MESSAGE);
            return;
        }
        addClassNamed(name);
    }

    void addClassNamed(String name) {
        GeneratedClassModel cls = projectModel.getOrCreateClass(name);

        refresh();
        selectClass(cls);
        modelChanged.run();
    }

    private void addField() {
        GeneratedClassModel cls = selectedClassOrRoot();
        var name = new JTextField("field", 20);
        name.selectAll();
        var plainField = new JPanel(new FlowLayout(FlowLayout.LEFT));
        var label = new JLabel("Field name:");
        label.setLabelFor(name);
        plainField.add(label);
        plainField.add(name);

        var relationship = new QualifiedRelationshipEditor(projectModel, cls);
        var choices = new JTabbedPane();
        choices.addTab("Field", plainField);
        choices.addTab("Qualified relationship", relationship);
        while (Dialogs.confirmResizable(this, choices, "Add field", null, null) == JOptionPane.OK_OPTION) {
            try {
                if (choices.getSelectedComponent() == relationship) {
                    var definition = relationship.definition();
                    var candidate = projectModel.copy();
                    StatementRelationships.create(candidate, definition);
                    var errors = GeneratedProjectModelValidator.introducedErrors(projectModel, candidate);
                    if (!errors.isEmpty()) throw new IllegalArgumentException(errors.getFirst().toString());
                    var field = StatementRelationships.create(projectModel, definition);
                    refresh();
                    selectField(field);
                    modelChanged.run();
                    return;
                }
                String fieldName = name.getText().trim();
                if (fieldName.isBlank()) return;
                if (GeneratedClassModel.isReservedFieldName(fieldName)) {
                    throw new IllegalArgumentException("'" + fieldName
                            + "' is a built-in identity or display field. Choose a different name.");
                }
                if (cls.effectiveFields(projectModel).stream().anyMatch(field -> field.name().equals(fieldName))) {
                    throw new IllegalArgumentException(cls.className() + " already has a field named " + fieldName + ".");
                }
                addFieldNamed(cls, fieldName);
                return;
            } catch (IllegalArgumentException invalid) {
                Dialogs.showMessage(this, invalid.getMessage(), "Cannot add field", JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    /** Edits a page map's name and both link rules; a name or rules another page map has are refused. */
    private void editPageMap(PageMap original) {
        var name = new JTextField(original.name(), 28);
        var entry = new JTextField(original.rules().entryLinks(), 28);
        var profile = new JTextField(original.rules().profileLinks(), 28);
        entry.setToolTipText("CSS rule for the entry links on the list page.");
        profile.setToolTipText("CSS rule for the Wikipedia article link on each entry profile.");
        var form = new JPanel(new GridBagLayout());
        var constraints = new GridBagConstraints();
        GridBagUtils.labeledRow(form, constraints, 0, "Page map name", name);
        GridBagUtils.labeledRow(form, constraints, 1, "Entry link rule", entry);
        GridBagUtils.labeledRow(form, constraints, 2, "Profile link rule", profile);
        while (Dialogs.choose(this, "Edit page map", form, new String[]{"Apply", "Cancel"}, 1) == 0) {
            try {
                var edited = new PageMap(name.getText(),
                        new domain.datasource.text.PageLinkMap.Rules(entry.getText().strip(), profile.getText().strip()));
                if (edited.equals(original)) return;
                applyPageMapEdit(original, edited);
                return;
            } catch (IllegalArgumentException invalid) {
                Dialogs.showMessage(this, invalid.getMessage(), "Cannot apply page map", JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    void applyPageMapEdit(PageMap original, PageMap edited) {
        projectModel.replacePageMap(original, edited);
        refresh();
        selectPageMap(edited);
        modelChanged.run();
    }

    private void editGroupTemplate(GroupTemplate original) {
        var template = GroupTemplateEditor.edit(this, projectModel, original, sourceInstances.get());
        if (template == null) return;
        var candidate = projectModel.copy();
        candidate.putGroupTemplate(template);
        var problems = GeneratedProjectModelValidator.introducedErrors(projectModel, candidate);
        if (!problems.isEmpty()) {
            Dialogs.showMessage(this, problems.getFirst().toString(),
                    "Cannot apply group template", JOptionPane.WARNING_MESSAGE);
            return;
        }
        projectModel.putGroupTemplate(template);
        refresh();
        selectGroupTemplate(template);
        modelChanged.run();
    }

    private void editMapTemplate(GroupedMapTemplate original) {
        var template = GroupedMapEditor.editTemplate(this, projectModel, dataset.DomainStorage.inDefaultLocation(), original);
        if (template == null) return;
        var candidate = projectModel.copy();
        candidate.putGroupedMapTemplate(template);
        applyMapChange(candidate, template, () -> projectModel.putGroupedMapTemplate(template));
    }

    private void editDatasourceClass(DatasourceClass original) {
        var declaration = DatasourceClassEditor.edit(this, original);
        if (declaration == null) return;
        try {
            var candidate = projectModel.copy();
            candidate.replaceDatasourceClass(original, declaration);
            var errors = GeneratedProjectModelValidator.introducedErrors(projectModel, candidate);
            if (!errors.isEmpty()) throw new IllegalArgumentException(errors.getFirst().toString());
            projectModel.replaceDatasourceClass(original, declaration);
            configurationTransferred(declaration);
        } catch (IllegalArgumentException invalid) {
            Dialogs.showMessage(this, invalid.getMessage(), "Cannot apply datasource class", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void editMapUse(GroupedMapTemplate.Use original) {
        var use = GroupedMapEditor.editUse(this, projectModel, dataset.DomainStorage.inDefaultLocation(), original);
        if (use == null) return;
        var candidate = projectModel.copy();
        candidate.putGroupedMapUse(original, use);
        applyMapChange(candidate, use, () -> projectModel.putGroupedMapUse(original, use));
    }

    private void applyMapChange(GeneratedProjectModel candidate, Object selected, Runnable change) {
        var errors = GeneratedProjectModelValidator.introducedErrors(projectModel, candidate);
        if (!errors.isEmpty()) {
            Dialogs.showMessage(this, errors.getFirst().toString(), "Cannot apply map template", JOptionPane.WARNING_MESSAGE);
            return;
        }
        change.run();
        refresh();
        selectMapNode(selected);
        modelChanged.run();
    }

    private List<GroupTemplate> membershipTemplates(GeneratedClassModel clazz) {
        return projectModel.groupTemplates().stream()
                .filter(template -> template.acceptsMemberClass(projectModel, clazz.className())
                        || !template.membershipMapFields(projectModel, clazz).isEmpty()).toList();
    }

    private void editMembershipField(GeneratedClassModel clazz, GeneratedFieldModel existing) {
        if (clazz == null || clazz.isImported()) return;
        var templates = membershipTemplates(clazz);
        if (templates.isEmpty()) return;
        var form = new MembershipFieldForm(projectModel, clazz, templates, existing);
        var title = existing == null ? "Add field from groups" : "Edit field from groups";
        while (GroupTemplateEditor.confirm(this, form.panel, title)) {
            String name = form.fieldName.getText().trim();
            var template = (GroupTemplate) form.templateBox.getSelectedItem();
            boolean available = existing != null || clazz.effectiveFields(projectModel).stream()
                    .noneMatch(field -> field.name().equals(name));
            if (template != null && name.matches("[A-Za-z_$][A-Za-z0-9_$]*")
                    && !GeneratedClassModel.isReservedFieldName(name) && available) {
                var field = existing == null ? GeneratedFieldModel.groupMembership(name, template) : existing;
                field.groupMembershipSource(template, form.valueField.getSelectedIndex() == 0 ? ""
                        : (String) form.valueField.getSelectedItem());
                field.membershipMapField(form.memberInput.getSelectedIndex() < 0
                        ? "" : ((MemberInput) form.memberInput.getSelectedItem()).mapField());
                if (existing == null) clazz.fields().add(field);
                refresh();
                selectField(field);
                modelChanged.run();
                return;
            }
            Dialogs.showMessage(this, "Choose a group template and an unused field name.",
                    title, JOptionPane.WARNING_MESSAGE);
        }
    }

    private record MemberInput(String mapField) {
        @Override public String toString() {
            return mapField.isEmpty() ? "This instance" : mapField + " keys";
        }
    }

    static final class MembershipFieldForm {
        final JPanel panel = GroupTemplateEditor.form();
        final JTextField fieldName;
        final JComboBox<GroupTemplate> templateBox;
        final JComboBox<MemberInput> memberInput = new JComboBox<>();
        final JComboBox<String> valueField = new JComboBox<>();

        MembershipFieldForm(GeneratedProjectModel project, GeneratedClassModel owner,
                            List<GroupTemplate> templates, GeneratedFieldModel existing) {
            fieldName = new JTextField(existing == null ? "memberOf" : existing.name(), 24);
            fieldName.setEditable(existing == null);
            templateBox = new JComboBox<>(templates.toArray(GroupTemplate[]::new));
            if (existing != null && templates.contains(project.findGroupTemplate(existing.membershipTemplateId()))) {
                templateBox.setSelectedItem(project.findGroupTemplate(existing.membershipTemplateId()));
            }
            Runnable refreshInputs = () -> {
                var template = (GroupTemplate) templateBox.getSelectedItem();
                memberInput.removeAllItems();
                valueField.removeAllItems();
                valueField.addItem("Links to groups");
                if (template != null) {
                    if (template.acceptsMemberClass(project, owner.className())) {
                        memberInput.addItem(new MemberInput(""));
                    }
                    template.membershipMapFields(project, owner)
                            .forEach(field -> memberInput.addItem(new MemberInput(field.name())));
                    template.groupTextFields().forEach(valueField::addItem);
                }
            };
            templateBox.addActionListener(event -> refreshInputs.run());
            refreshInputs.run();
            if (existing != null) {
                memberInput.setSelectedItem(new MemberInput(existing.membershipMapField()));
                if (!existing.membershipValueField().isEmpty()) {
                    if (((DefaultComboBoxModel<String>) valueField.getModel())
                            .getIndexOf(existing.membershipValueField()) < 0) {
                        valueField.addItem(existing.membershipValueField());
                    }
                    valueField.setSelectedItem(existing.membershipValueField());
                }
            }
            var c = GroupTemplateEditor.constraints();
            GridBagUtils.labeledRow(panel, c, 0, "Field name", fieldName);
            GridBagUtils.labeledRow(panel, c, 1, "Group template", templateBox);
            GridBagUtils.labeledRow(panel, c, 2, "Members from", memberInput);
            GridBagUtils.labeledRow(panel, c, 3, "Read", valueField);
        }
    }

    void addFieldNamed(GeneratedClassModel cls, String name) {
        GeneratedFieldModel field = cls.addField(name, FieldType.AUTO, FieldCardinality.SINGLE);
        refresh();
        selectField(field);
        modelChanged.run();
    }

    private void removeSelected() {
        Object selected = selectedUserObject();

        if (selected instanceof PageMap map) {
            var saveAction = ProjectManagement.saveAction(projectModel.projectKind());
            if (Dialogs.choose(this, "Remove page map", Dialogs.wrapped("Remove page map " + map.name()
                    + "? Discovery no longer offers it. " + saveAction + " writes the change."),
                    new String[]{"Remove page map", "Cancel"}, 1) != 0) return;
            removePageMap(map);
            return;
        }

        if (selected instanceof GroupedMapTemplate template) {
            if (projectModel.groupedMapUses().stream().anyMatch(use -> use.templateProject().equals(projectModel.name())
                    && use.templateId().equals(template.id()))) {
                Dialogs.showMessage(this, "Remove the fields using this template first.", "Cannot remove map template",
                        JOptionPane.WARNING_MESSAGE);
            } else if (Dialogs.confirmPersistence(this, "Remove map template", template.name())) {
                projectModel.removeGroupedMapTemplate(template);
                refresh();
                modelChanged.run();
            }
            return;
        }

        if (selected instanceof GroupedMapTemplate.Use use) {
            if (Dialogs.confirmPersistence(this, "Remove field from map template", use.field())) {
                projectModel.removeGroupedMapUse(use);
                refresh();
                modelChanged.run();
            }
            return;
        }

        if (selected instanceof GroupTemplate template) {
            if (Dialogs.confirmPersistence(this, "Remove group template", template.name())) {
                if (projectModel.removeGroupTemplate(template.id())) {
                    refresh();
                    modelChanged.run();
                } else {
                    Dialogs.showMessage(this, "A field uses groups from " + template.name() + ".",
                            "Cannot remove group template", JOptionPane.WARNING_MESSAGE);
                }
            }
            return;
        }

        if (selected instanceof Selection selection) {
            String kind = selection instanceof PopulationSelection
                    ? "population" : "vocabulary";
            int answer = JOptionPane.showConfirmDialog(this,
                    "Delete " + kind + " " + selection.name() + "?",
                    "Delete " + kind, JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE);
            if (answer != JOptionPane.OK_OPTION) return;
            try {
                if (!removeSelection(selection)) {
                    JOptionPane.showMessageDialog(this,
                            "Cannot delete " + selection.name()
                                    + ": the model still references it.",
                            "Cannot delete " + kind, JOptionPane.WARNING_MESSAGE);
                    return;
                }
            } catch (IllegalStateException imported) {
                JOptionPane.showMessageDialog(this, imported.getMessage(),
                        "Cannot delete " + kind, JOptionPane.WARNING_MESSAGE);
                return;
            }
            return;
        }

        if (selected instanceof domain.config.TextSource text) {
            var uses = domain.config.ConfigurationReferenceInventory.of(projectModel)
                    .referencesToTextSource(text);
            if (!uses.isEmpty()) {
                String recipes = String.join("\n", uses.stream()
                        .map(reference -> reference.source().displayName()).distinct().toList());
                JOptionPane.showMessageDialog(this, "Cannot delete " + text.name()
                                + " while these recipes use it. Open them from Used by.\n\n"
                                + recipes,
                        "Cannot delete text source", JOptionPane.WARNING_MESSAGE);
                return;
            }
            int answer = JOptionPane.showConfirmDialog(this,
                    "Delete text source " + text.name() + "?", "Delete text source",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            if (answer != JOptionPane.OK_OPTION) return;
            try {
                if (!removeTextSource(text)) {
                    JOptionPane.showMessageDialog(this, "Cannot delete " + text.name()
                                    + ". Check Used by for recipes that still read it.",
                            "Cannot delete text source", JOptionPane.WARNING_MESSAGE);
                }
            } catch (IllegalStateException imported) {
                JOptionPane.showMessageDialog(this, imported.getMessage(),
                        "Cannot delete text source", JOptionPane.WARNING_MESSAGE);
            }
            return;
        }

        if (selected instanceof GeneratedFieldModel f) {
            GeneratedClassModel owner = owningClassOf(f);
            if (domain.config.OwnedClassSemantics
                    .isOwnerReferenceField(owner, f)) {
                return;
            }
            var references = domain.config.ConfigurationReferenceInventory.of(projectModel)
                    .referencesToField(f);
            if (!references.isEmpty()) {
                JOptionPane.showMessageDialog(this, "Open Used by and update the settings that still use "
                                + f.name() + " before removing it.",
                        "Cannot remove field", JOptionPane.WARNING_MESSAGE);
                return;
            }
            removeField(f);
            return;
        }

        if (selected instanceof GeneratedClassModel c) {
            if (c == projectModel.rootClass()) {
                JOptionPane.showMessageDialog(
                        this,
                        "The root class cannot be removed.");
                return;
            }

            if (c.isImported()) {
                projectModel.removeImportedClass(c.importedFrom(), c.className());
            }
            projectModel.removeClass(c);
            refresh();
            modelChanged.run();
            return;
        }
    }

    /** Whether {@code type} is {@code base} or extends it through declared base classes. */
    private boolean inherits(GeneratedClassModel type, GeneratedClassModel base) {
        var seen = new java.util.HashSet<GeneratedClassModel>();
        for (var at = type; at != null && seen.add(at); at = at.baseClassName() == null ? null
                : projectModel.findClass(at.baseClassName())) {
            if (at == base) return true;
        }
        return false;
    }

    void removeField(GeneratedFieldModel field) {
        var owner = owningClassOf(field);
        if (owner == null || owner.isImported() || !owner.fields().remove(field)) return;
        refresh();
        selectClass(owner);
        modelChanged.run();
    }

    /** The mutation behind the confirmed Remove command for a page map. */
    boolean removePageMap(PageMap map) {
        if (map == null || !projectModel.removePageMap(map)) return false;
        refresh();
        modelChanged.run();
        return true;
    }

    /** The mutation behind the confirmed Remove command for a text source. */
    boolean removeTextSource(domain.config.TextSource text) {
        if (text == null || !projectModel.removeTextSource(text.name())) return false;
        refresh();
        modelChanged.run();
        return true;
    }

    /** The mutation behind the confirmed Remove command; exposed for its lifecycle test. */
    boolean removeSelection(Selection selection) {
        if (selection == null || !projectModel.removeSelection(selection.name())) return false;
        refresh();
        modelChanged.run();
        return true;
    }

    private GeneratedClassModel owningClassOf(GeneratedFieldModel f) {
        if (f == null) {
            return null;
        }

        return projectModel.declaringClass(f);
    }

    private void selectNode(DefaultMutableTreeNode node) {
        TreePath path = new TreePath(node.getPath());
        tree.setSelectionPath(path);
        tree.scrollPathToVisible(path);
    }

    private DefaultMutableTreeNode findNodeForUserObject(
            DefaultMutableTreeNode node,
            Object target) {

        if (node == null || target == null) {
            return null;
        }

        if (node.getUserObject() == target
                || (target instanceof DatasourceClass || target instanceof DatasourceClass.Method)
                        && target.equals(node.getUserObject())) {
            return node;
        }

        for (int i = 0; i < node.getChildCount(); i++) {
            DefaultMutableTreeNode found =
                    findNodeForUserObject(
                            (DefaultMutableTreeNode) node.getChildAt(i),
                            target);

            if (found != null) {
                return found;
            }
        }

        return null;
    }

    private void expandAll() {
        for (int i = 0; i < tree.getRowCount(); i++) {
            tree.expandRow(i);
        }
    }

    // The currently-expanded paths, keyed by their node labels — so expansion
    // survives a refresh() rebuild (which creates fresh node instances).
    private java.util.Set<java.util.List<String>> expandedPaths() {
        java.util.Set<java.util.List<String>> out = new java.util.HashSet<>();
        for (int i = 0; i < tree.getRowCount(); i++) {
            TreePath p = tree.getPathForRow(i);
            if (p != null && tree.isExpanded(p)) {
                out.add(pathLabels(p));
            }
        }
        return out;
    }

    private static java.util.List<String> pathLabels(TreePath p) {
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (Object o : p.getPath()) {
            labels.add(String.valueOf(o));
        }
        return labels;
    }

    // Re-expand the paths that were open before the rebuild; collapsed branches
    // stay collapsed. First build (nothing captured) expands all as a default.
    private void restoreExpanded(java.util.Set<java.util.List<String>> expanded) {
        if (expanded.isEmpty()) {
            expandAll();
            return;
        }
        int i = 0;
        boolean restoredAny = false;
        while (i < tree.getRowCount()) {
            TreePath p = tree.getPathForRow(i);
            if (p != null && expanded.contains(pathLabels(p))) {
                tree.expandPath(p);
                restoredAny = true;
            }
            i++;
        }
        // Remembering what was open only means something within the SAME tree. Loading
        // another domain rebuilds it from different classes, so nothing matches and every
        // class ends up shut — the first build's expand-all is the honest default there.
        if (!restoredAny) {
            expandAll();
            return;
        }
        if (tree.getRowCount() > 0) {
            tree.expandRow(0); // always show the domain's classes
        }
    }

    // Shows each class node's membership PATTERN (and extends base) inline, so the
    // configuration shape — "Multi-target relation", "Type + subtypes", … — is
    // visible without opening the class. Display-only: the node's userObject (and
    // toString, used for expansion-path keys) is untouched.
    private static final class ClassPatternTreeRenderer
            extends javax.swing.tree.DefaultTreeCellRenderer {
        // Held so a referenced-only class can be labelled by the field that derives
        // it (e.g. "Derived from Nomination.forWork (P1686)") instead of
        // "Unconfigured". The project's identity is stable across reloads (its
        // contents are replaced in place), so a single reference is safe.
        private final GeneratedProjectModel project;

        ClassPatternTreeRenderer(GeneratedProjectModel project) {
            this.project = project;
        }

        @Override public Component getTreeCellRendererComponent(
                JTree tree, Object value, boolean sel, boolean expanded,
                boolean leaf, int row, boolean focus) {
            super.getTreeCellRendererComponent(
                    tree, value, sel, expanded, leaf, row, focus);
            Object uo = value instanceof DefaultMutableTreeNode dn
                    ? dn.getUserObject() : null;
            if (uo instanceof GeneratedProjectModel) {
                setText("Classes");
                setFont(getFont().deriveFont(Font.BOLD));
            } else if (uo instanceof GeneratedClassModel cls) {
                StringBuilder t = new StringBuilder(cls.className());
                if (cls.hasBase()) {
                    t.append("   ").append(ClassConfigurationProjection.SUPERCLASS_LABEL)
                            .append(": ").append(cls.baseClassName());
                }
                if (!cls.alias().isBlank()) {
                    t.append("   · ").append(cls.alias());
                }
                if (cls.isImported()) {
                    t.append("   imported from ").append(cls.importedFrom()).append(" (read-only)");
                }
                t.append("   [").append(MembershipPattern.describe(cls, project)).append(']');
                setText(t.toString());
                setForeground(sel ? getTextSelectionColor()
                        : new Color(60, 90, 120));
            } else if (uo instanceof ModelUse use) {
                setText(leaf && !use.classNames().isEmpty()
                        ? use.modelName() + "   [" + String.join(", ", use.classNames()) + "]" : use.modelName());
                setForeground(sel ? getTextSelectionColor()
                        : new Color(110, 110, 110));
            } else if (uo instanceof GroupedMapTemplate.Use use) {
                var owner = use.owner(project);
                setText((owner == null ? "" : owner.className() + ".") + use.field());
            } else if (uo instanceof Selection seln) {
                String detail;
                if (seln instanceof VocabularySelection v) {
                    detail = "vocabulary · " + v.valueQids().size() + " value(s)";
                } else if (seln instanceof PopulationSelection p) {
                    detail = "population · " + p.className() + " · "
                            + p.instanceQids().size() + " instance(s)";
                } else {
                    detail = String.valueOf(seln.kind());
                }
                setText("◇ " + seln.name() + "   [" + detail + "]");
                setForeground(sel ? getTextSelectionColor()
                        : new Color(90, 110, 60));
            } else if (uo instanceof DatasourceClass declaration) {
                setText(declaration.name() + (declaration.isSystem() ? "   system class (read-only)"
                        : "   Datasource class" + (declaration.isImported() ? " (read-only)" : "")));
                setForeground(sel ? getTextSelectionColor()
                        : new Color(60, 90, 120));
            } else if (uo instanceof PageMap map) {
                setText(map.name() + "   Page map");
            } else if (uo instanceof domain.config.WebPageSource source) {
                setText(source.name() + "   Web page source");
            } else if (uo instanceof domain.config.TextSource text) {
                setText("¶ " + text.name() + "   [" + text.description() + "]"
                        + (text.isImported() ? "   imported from " + text.importedFrom() : ""));
                setForeground(sel ? getTextSelectionColor()
                        : new Color(110, 80, 50));
            }
            return this;
        }
    }
}
