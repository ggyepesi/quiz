package domain.workbench.modelbuilder.ui;

import domain.datasource.schema.FieldType;

import domain.compile.codegen.GeneratedViewableSourceGenerator;
import domain.config.*;

import javax.swing.*;
import javax.swing.event.TreeSelectionListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.*;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class SingleRootClassModelPanel extends JPanel {

    public enum ConfigurationSection {
        VOCABULARIES("Vocabularies / populations"),
        TEXT_SOURCES("Text sources"),
        SUBCLASSES("Subclasses"),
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

    private final JButton renameClassButton = new JButton("Rename class");
    private final JButton addClassButton = new JButton("Add class");
    // Copy takes the selected class and asks nothing: the class being copied is the one
    // in front of the reader. Paste is where a decision is made, so it is the one with
    // the dialog.
    private final JButton copyClassButton = new JButton("Copy class");
    private final JButton pasteClassButton = new JButton("Paste class…");
    private final JButton importClassButton = new JButton("Import class…");
    private final JButton addFieldButton = new JButton("Add field");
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

    public void addTreeSelectionListener(TreeSelectionListener listener) {
        if (listener != null) selectionListeners.add(listener);
    }

    /** The owner receives every completed structural command exactly once. */
    public void onModelChanged(Runnable action) {
        modelChanged = action == null ? () -> { } : action;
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
        if (action != null) copyClassButton.addActionListener(e -> action.run());
    }

    public void onPasteClass(Runnable action) {
        for (java.awt.event.ActionListener listener
                : pasteClassButton.getActionListeners()) {
            pasteClassButton.removeActionListener(listener);
        }
        if (action != null) pasteClassButton.addActionListener(e -> action.run());
    }

    /** Whether anything can be pasted here — the frame owns the copied class. */
    public void pasteAvailable(java.util.function.BooleanSupplier available) {
        this.pasteAvailable = available;
        updateActionState();
    }

    public void onImportClass(Runnable action) {
        for (java.awt.event.ActionListener listener
                : importClassButton.getActionListeners()) {
            importClassButton.removeActionListener(listener);
        }
        if (action != null) importClassButton.addActionListener(e -> action.run());
    }

    public Object selectedUserObject() {
        DefaultMutableTreeNode n =
                (DefaultMutableTreeNode) tree.getLastSelectedPathComponent();
        return n == null ? null : n.getUserObject();
    }

    /** Only model leaves have configuration editors. The domain and grouping rows
     * are navigation context and selecting them must not blank or flush an editor. */
    public static boolean isConfigurable(Object value) {
        return value instanceof GeneratedClassModel
                || value instanceof GeneratedFieldModel
                || value instanceof Selection
                // Only the vocabulary section opens an editor. Uses reports what was
                // imported and configures nothing, so it is inspection, not a surface.
                || value == ConfigurationSection.VOCABULARIES
                || value instanceof domain.config.TextSource
                || value == ConfigurationSection.TEXT_SOURCES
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
            } else if (selSection == ConfigurationSection.SUBCLASSES) {
                selectClassByName(selClassName);
                var owner = (DefaultMutableTreeNode) tree.getLastSelectedPathComponent();
                var branch = findNodeForUserObject(owner, ConfigurationSection.SUBCLASSES);
                if (branch != null) selectNode(branch);
            } else if (selSection != null) {
                selectSection(selSection);
            } else if (selSelectionName != null) {
                selectSelectionByName(selSelectionName);
            } else if (selTextSourceId != null) {
                domain.config.TextSource text = projectModel.findTextSourceById(selTextSourceId);
                if (text != null) selectTextSource(text);
                else selectSection(ConfigurationSection.TEXT_SOURCES);
            } else if (selFieldName != null) {
                selectFieldByName(selClassName, selFieldName);
            } else if (selClassName != null) {
                selectClassByName(selClassName);
            } else {
                selectClass(projectModel.rootClass());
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
        if (selected instanceof GeneratedFieldModel || selected == ConfigurationSection.SUBCLASSES) {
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
        for (GeneratedClassModel cls : projectModel.classes()) {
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

    public void selectConstruct(Object target) {
        switch (target) {
            case GeneratedProjectModel project when project == projectModel -> selectNode(rootTreeNode);
            case GeneratedClassModel clazz -> selectClass(clazz);
            case GeneratedFieldModel field -> selectField(field);
            case Selection selection -> selectSelection(selection);
            case domain.config.TextSource text -> selectTextSource(text);
            default -> { }
        }
    }

    private void selectSection(ConfigurationSection section) {
        DefaultMutableTreeNode node = findNodeForUserObject(rootTreeNode, section);
        if (node != null) selectNode(node);
    }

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

        renameClassButton.setText(vocabulary ? "Rename vocabulary"
                : textSource ? "Rename text source" : "Rename class");
        addClassButton.setText(vocabularyContext ? "Add vocabulary"
                : textSourceContext ? "Add text source" : "Add class");
        removeButton.setText(population ? "Remove population"
                : textSource ? "Remove text source" : "Remove");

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
                editingEnabled && (classContext || vocabulary || textSource) && !imported);
        addClassButton.setEnabled(editingEnabled);
        // Copying needs a class to copy. Pasting needs something copied and somewhere to
        // put it, and neither is about what happens to be selected.
        copyClassButton.setEnabled(editingEnabled && classContext);
        pasteClassButton.setEnabled(editingEnabled && pasteAvailable.getAsBoolean());
        importClassButton.setEnabled(editingEnabled && classContext);
        addFieldButton.setEnabled(editingEnabled && classContext && !imported);
        removeButton.setEnabled(editingEnabled
                && (classContext || selectionContext || textSource)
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

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        buttons.add(renameClassButton);
        buttons.add(addClassButton);
        buttons.add(copyClassButton);
        buttons.add(pasteClassButton);
        buttons.add(importClassButton);
        buttons.add(addFieldButton);
        buttons.add(removeButton);

        // This panel lives in the narrow left split, so the button row would
        // otherwise wrap and clip "Add field"/"Remove". Keep them reachable
        // via a horizontal scrollbar.
        add(objectview.utils.swing.ScrollPaneUtils.horizontalOnly(buttons), BorderLayout.SOUTH);

        renameClassButton.addActionListener(e -> renameSelected());
        addClassButton.addActionListener(e -> addSelectedKind());
        addFieldButton.addActionListener(e -> addField());
        removeButton.addActionListener(e -> removeSelected());
    }

    private void renameSelected() {
        if (selectedUserObject() instanceof VocabularySelection vocabulary) {
            renameVocabulary(vocabulary);
        } else if (selectedUserObject() instanceof domain.config.TextSource text) {
            renameTextSource(text);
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
        } else {
            addClass();
        }
    }

    private void renameVocabulary(VocabularySelection vocabulary) {
        String name = JOptionPane.showInputDialog(
                this, "Vocabulary name:", vocabulary.name());
        if (name == null) return;
        try {
            if (!projectModel.renameSelection(vocabulary.name(), name)) {
                JOptionPane.showMessageDialog(this,
                        "A class or vocabulary/population named '" + name.trim()
                                + "' already exists, or the name is blank.",
                        "Cannot rename vocabulary", JOptionPane.WARNING_MESSAGE);
                return;
            }
        } catch (IllegalStateException imported) {
            // Say the actual reason: reporting an ownership refusal as a name clash
            // sends the reader looking for a conflict that does not exist.
            JOptionPane.showMessageDialog(this, imported.getMessage(),
                    "Cannot rename vocabulary", JOptionPane.WARNING_MESSAGE);
            return;
        }
        refresh();
        selectSelection(vocabulary);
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

    private DefaultMutableTreeNode buildTree() {
        DefaultMutableTreeNode projectNode =
                new DefaultMutableTreeNode(projectModel);

        Map<GeneratedClassModel, DefaultMutableTreeNode> classes = new LinkedHashMap<>();
        Map<GeneratedClassModel, GeneratedClassModel> declaredBases = new LinkedHashMap<>();
        for (GeneratedClassModel cls : projectModel.classes()) {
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

            classes.put(cls, classNode);
            declaredBases.put(cls, projectModel.resolveClass(cls.baseClassId(), cls.baseClassName()));
        }
        var usesNode = new DefaultMutableTreeNode(ConfigurationSection.USES);
        Map<String, DefaultMutableTreeNode> imports = new LinkedHashMap<>();
        for (ModelUse use : ModelUse.of(projectModel)) {
            var node = new DefaultMutableTreeNode(use);
            imports.put(use.modelName(), node);
            usesNode.add(node);
        }
        var superclasses = classes.keySet().stream()
                .filter(clazz -> clazz != projectModel.rootClass() && MembershipPattern.superclassOnlyInConfiguration(
                        clazz, projectModel) && !inheritanceCycleContains(clazz, declaredBases))
                .collect(java.util.stream.Collectors.toSet());

        Map<GeneratedClassModel, DefaultMutableTreeNode> branches = new LinkedHashMap<>();
        classes.forEach((clazz, node) -> {
            if (clazz.isImported()) {
                var importedModel = imports.computeIfAbsent(clazz.importedFrom(), name -> {
                    var model = new DefaultMutableTreeNode(new ModelUse(name, List.of()));
                    usesNode.add(model);
                    return model;
                });
                importedModel.add(node);
                return;
            }
            if (superclasses.contains(clazz)) {
                usesNode.add(node);
                return;
            }
            GeneratedClassModel base = declaredBases.get(clazz);
            if (!classes.containsKey(base) || base.isImported() || superclasses.contains(base)
                    || inheritanceCycleContains(clazz, declaredBases)) {
                // Invalid declarations remain reachable so the editor can repair them.
                projectNode.add(node);
                return;
            }
            branches.computeIfAbsent(base, owner -> {
                var branch = new DefaultMutableTreeNode(ConfigurationSection.SUBCLASSES);
                classes.get(owner).add(branch);
                return branch;
            }).add(node);
        });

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

        if (usesNode.getChildCount() != 0) projectNode.add(usesNode);

        return projectNode;
    }

    private static boolean inheritanceCycleContains(GeneratedClassModel clazz,
            Map<GeneratedClassModel, GeneratedClassModel> bases) {
        Set<GeneratedClassModel> seen = new HashSet<>();
        for (var base = bases.get(clazz); base != null && seen.add(base); base = bases.get(base)) {
            if (base == clazz) return true;
        }
        return false;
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

    private void addClass() {
        String s =
                JOptionPane.showInputDialog(
                        this,
                        "New class name:",
                        "Star");

        if (s == null || s.isBlank()) {
            return;
        }

        GeneratedClassModel cls =
                projectModel.getOrCreateClass(
                        GeneratedViewableSourceGenerator
                                .sanitizeClassName(s));

        refresh();
        selectClass(cls);
        modelChanged.run();
    }

    private void addField() {
        GeneratedClassModel cls = selectedClassOrRoot();

        String name = "field";
        while (true) {
            name = JOptionPane.showInputDialog(this, "Field name:", name);
            if (name == null || name.isBlank()) return;
            if (!GeneratedClassModel.isReservedFieldName(name)) break;
            JOptionPane.showMessageDialog(this,
                    "'" + name.trim() + "' already exists as a built-in "
                            + (name.trim().equalsIgnoreCase("name")
                                    ? "display-name" : "identity-QID")
                            + " field. Choose a different field name.",
                    "Reserved field name", JOptionPane.INFORMATION_MESSAGE);
        }

        GeneratedFieldModel f =
                cls.addField(
                        name,
                        FieldType.AUTO,
                        FieldCardinality.SINGLE);

        refresh();
        selectField(f);
        modelChanged.run();
    }

    private void removeSelected() {
        Object selected = selectedUserObject();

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
            // The `name` field is vestigial now (identity/display comes from the
            // CanonicalSpec + the generated @Hidden name), so it's freely
            // removable — and won't be re-added (ensureNameField is gone).
            if (owner != null) {
                owner.fields().remove(f);
            }

            refresh();
            modelChanged.run();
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

        if (node.getUserObject() == target) {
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
            if (uo instanceof GeneratedProjectModel model) {
                // The kind names itself. Spelling it here made the tree call every
                // project a Domain, including the models the New… dialog had just
                // asked the user to choose.
                setText(model.projectKind() + ": " + model.name());
                setFont(getFont().deriveFont(Font.BOLD));
            } else if (uo instanceof GeneratedClassModel cls) {
                // The display alias when set; the real className follows in
                // parentheses so the identity stays visible.
                StringBuilder t = new StringBuilder(cls.displayClassName());
                if (!cls.alias().isBlank()) {
                    t.append(" (").append(cls.className()).append(')');
                }
                if (cls.hasBase()) {
                    t.append("   ").append(ClassConfigurationProjection.SUPERCLASS_LABEL)
                            .append(": ").append(cls.baseClassName());
                }
                if (cls.isImported()) {
                    t.append("   imported from ").append(cls.importedFrom()).append(" (read-only)");
                }
                boolean superclassEntry = value instanceof DefaultMutableTreeNode node
                        && node.getParent() instanceof DefaultMutableTreeNode parent
                        && parent.getUserObject() == ConfigurationSection.USES && !cls.isImported();
                t.append("   [").append(superclassEntry ? ClassConfigurationProjection.SUPERCLASS_LABEL : MembershipPattern.describe(cls, project)).append(']');
                setText(t.toString());
                setForeground(sel ? getTextSelectionColor()
                        : new Color(60, 90, 120));
            } else if (uo instanceof ModelUse use) {
                setText(leaf && !use.classNames().isEmpty()
                        ? use.modelName() + "   [" + String.join(", ", use.classNames()) + "]" : use.modelName());
                setForeground(sel ? getTextSelectionColor()
                        : new Color(110, 110, 110));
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
