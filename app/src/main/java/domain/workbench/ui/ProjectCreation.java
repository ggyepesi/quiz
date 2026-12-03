package domain.workbench.ui;

import domain.compile.codegen.GeneratedViewableSourceGenerator;
import domain.config.GeneratedProjectModel;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.Component;
import java.awt.GridLayout;

/** The shared starting point for authoring a domain or model. */
public final class ProjectCreation {
    private ProjectCreation() { }

    public static GeneratedProjectModel choose(Component owner) {
        var name = new JTextField(22);
        var kind = new JComboBox<>(GeneratedProjectModel.ProjectKind.values());
        var form = new JPanel(new GridLayout(0, 2, 6, 6));
        form.add(new JLabel("Name:"));
        form.add(name);
        form.add(new JLabel("Kind:"));
        form.add(kind);
        if (JOptionPane.showConfirmDialog(owner, form, "New domain or model",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE)
                        != JOptionPane.OK_OPTION || name.getText().isBlank()) return null;

        var project = new GeneratedProjectModel();
        project.name(name.getText().trim());
        project.projectKind((GeneratedProjectModel.ProjectKind) kind.getSelectedItem());
        project.rootClass().className(GeneratedViewableSourceGenerator.sanitizeClassName(project.name()));
        return project;
    }
}
