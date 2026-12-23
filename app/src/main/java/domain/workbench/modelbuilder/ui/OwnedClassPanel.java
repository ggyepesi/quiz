package domain.workbench.modelbuilder.ui;

import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.ClassConfigurationProjection;
import domain.config.ClassKind;

import javax.swing.*;
import java.awt.*;
import java.util.function.Consumer;

/** Structural editor for an Owned class. Ownership sites remain field-defined. */
final class OwnedClassPanel extends JPanel {

    private final GeneratedProjectModel project;
    private final ClassConfigurationEditor configuration =
            new ClassConfigurationEditor(ClassKind.OWNED);
    // Name, alias and extends are class facts, so they are the shared header. What is
    // left here is what an OWNED class adds: where it is produced.
    private final ClassHeaderEditor header;
    // A part is an instance of its class like any other, and is named the same way.
    // Ownership says how the data is produced, not what the instances are called; the
    // owner and the site that produced it is what LABEL resolves to here, which is the
    // default rather than a rule that outranks the model.
    private final DisplayNameEditor displayName = new DisplayNameEditor();
    // An owned class is identified like any other — by a key, or by the owner and site
    // its production supplies, which is what the editor reads off the compiled plan.
    private final ClassIdentityEditor identity = new ClassIdentityEditor();
    // The same three words every other kind uses. An owned class describes a triple
    // like the others; what differs is that two of its tags are settled by which field,
    // on which class, declares the ownership — so they are read here, not asked.
    private final TripleEditor triple = new TripleEditor();
    private GeneratedClassModel clazz;
    private Consumer<Void> afterChange = ignored -> {};

    OwnedClassPanel(GeneratedProjectModel project) {
        super(new BorderLayout());
        this.project = project;
        this.header = new ClassHeaderEditor(() -> project);
        buildUi();
    }

    void afterChange(Consumer<Void> consumer) {
        afterChange = consumer == null ? ignored -> {} : consumer;
    }

    void edit(GeneratedClassModel value) {
        clazz = value;
        header.show(value);
        displayName.show(value);
        identity.show(value);
        refreshSites();
        configuration.showClass(project, clazz);
    }

    void refreshDraftControlAvailability() {
        EditableComponents.setEditable(triple, false);
    }

    void applyEdits() {
        if (clazz == null) return;
        if (!header.applyEdits()) return;
        writeProduction(clazz);
        displayName.applyEdits();
        refreshSites();
        configuration.showClass(project, clazz);
        afterChange.accept(null);
    }


    void deferClassEdits() {
        displayName.deferEdits();
        identity.deferEdits();
    }

    ClassHeaderEditor classHeader() { return header; }

    java.util.List<Consumer<GeneratedClassModel>> draftSections() {
        return java.util.List.of(header::writeEdits, identity::writeEdits, displayName::writeEdits);
    }

    private void writeProduction(GeneratedClassModel clazz) {
        clazz.discriminatorPid("");
        clazz.discriminatorQid("");
        clazz.ownedClass(true);
    }

    private void refreshSites() {
        triple.show(clazz, project);
    }

    private void buildUi() {
        configuration.header(header);
        configuration.detail(ClassConfigurationProjection.PRODUCTION, triple);
        configuration.detail(ClassConfigurationProjection.IDENTITY, identity);
        configuration.detail(ClassConfigurationProjection.DISPLAY_NAME, displayName);
        add(configuration, BorderLayout.CENTER);
    }

    ClassConfigurationEditor configurationEditor() { return configuration; }
}
