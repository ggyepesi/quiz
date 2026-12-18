package domain.workbench.modelbuilder.ui;

import objectview.utils.swing.GridBagUtils;
import domain.config.GeneratedProjectModel;

import javax.swing.*;
import java.awt.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Project-level configuration and status shown for the tree root. */
final class DomainOverviewPanel extends JPanel {
    record Status(boolean modelSaved, boolean snapshotSaved, int generatedObjects) {
        static final Status EMPTY = new Status(false, false, 0);
    }

    private final GeneratedProjectModel project;
    private Supplier<Status> status = () -> Status.EMPTY;
    private Consumer<Void> afterChange = ignored -> { };
    private final JLabel projectName = new JLabel();
    private final JComboBox<GeneratedProjectModel.ProjectKind> projectKind =
            new JComboBox<>(GeneratedProjectModel.ProjectKind.values());
    private final JLabel rootClass = new JLabel();
    private final JLabel classes = new JLabel();
    private final JLabel selections = new JLabel();
    private final JLabel kinds = new JLabel();
    private final JLabel modelFile = new JLabel();
    private final JLabel snapshot = new JLabel();
    private final JLabel generated = new JLabel();
    private final JLabel standaloneBuild = new JLabel();
    private final BuildStepsPanel build;
    private boolean refreshing;

    DomainOverviewPanel(GeneratedProjectModel project) {
        super(new GridBagLayout());
        this.project = project;
        build = new BuildStepsPanel(project);
        build.afterChange(() -> {
            refreshBuildStatus();
            afterChange.accept(null);
        });
        projectKind.setName("project.kind");
        projectKind.addActionListener(event -> changeKind());
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(5, 5, 5, 5);
        c.anchor = GridBagConstraints.NORTHWEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        int row = 0;
        JLabel title = new JLabel("Project overview");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 17f));
        GridBagUtils.wideRow(this, row++, title);
        GridBagUtils.labeledRow(this, c, row++, "Name:", projectName);
        GridBagUtils.labeledRow(this, c, row++, "Kind:", projectKind);
        standaloneBuild.setName("project.standaloneBuild");
        GridBagUtils.labeledRow(this, c, row++, "Standalone build:", standaloneBuild);
        GridBagUtils.labeledRow(this, c, row++, "Root class:", rootClass);
        GridBagUtils.labeledRow(this, c, row++, "Classes:", classes);
        GridBagUtils.labeledRow(this, c, row++, "Vocabularies / populations:", selections);
        GridBagUtils.labeledRow(this, c, row++, "Entity-kind rules:", kinds);
        GridBagUtils.labeledRow(this, c, row++, "Model:", modelFile);
        GridBagUtils.labeledRow(this, c, row++, "Snapshot:", snapshot);
        GridBagUtils.labeledRow(this, c, row++, "Current generated objects:", generated);
        GridBagUtils.wideRow(this, row++, build);
        GridBagUtils.wideRow(this, row++, new JLabel(
                "Select a class, field, or vocabulary below the domain to configure it."));
        GridBagConstraints filler = new GridBagConstraints();
        filler.gridy = row;
        filler.weighty = 1;
        add(new JLabel(), filler);
        refresh();
    }

    void status(Supplier<Status> supplier) {
        status = supplier == null ? () -> Status.EMPTY : supplier;
        refresh();
    }

    void afterChange(Consumer<Void> consumer) {
        afterChange = consumer == null ? ignored -> { } : consumer;
    }

    void setEditingEnabled(boolean kindEditable, boolean buildEditable) {
        projectKind.setEnabled(kindEditable);
        if (build.getParent() == this) build.setEditingEnabled(buildEditable);
    }

    private void changeKind() {
        if (refreshing || !projectKind.isEnabled()) return;
        GeneratedProjectModel.ProjectKind selected =
                (GeneratedProjectModel.ProjectKind) projectKind.getSelectedItem();
        if (selected == null || selected == project.projectKind()) return;
        project.projectKind(selected);
        refresh();
        afterChange.accept(null);
    }

    BuildStepsPanel takeBuildEditor(Runnable changed) {
        remove(build);
        build.afterChange(() -> {
            refreshBuildStatus();
            changed.run();
        });
        return build;
    }

    private void refreshBuildStatus() {
        standaloneBuild.setText(project.buildOperations().isEmpty() ? "not configured" : "configured");
    }

    void refresh() {
        refreshing = true;
        try {
            Status current = status.get();
            if (current == null) current = Status.EMPTY;
            projectName.setText(project.name());
            projectKind.setSelectedItem(project.projectKind());
            refreshBuildStatus();
            rootClass.setText(project.rootClass() == null
                    ? "—" : project.rootClass().className());
            classes.setText(Integer.toString(project.declaredClasses().size()));
            selections.setText(Integer.toString(project.selections().size()));
            long configuredKinds = project.entityKindRules().stream()
                    .filter(rule -> rule != null && rule.isConfigured()).count();
            kinds.setText(configuredKinds + " configured / " + project.entityKindRules().size());
            modelFile.setText(current.modelSaved() ? "saved" : "not saved yet");
            snapshot.setText(current.snapshotSaved() ? "saved" : "not saved yet");
            generated.setText(Integer.toString(current.generatedObjects()));
            if (build.getParent() == this) build.refresh();
        } finally {
            refreshing = false;
        }
    }
}
