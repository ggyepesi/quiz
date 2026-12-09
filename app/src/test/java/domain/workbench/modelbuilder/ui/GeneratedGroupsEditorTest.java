package domain.workbench.modelbuilder.ui;

import domain.config.EntityBound;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedGroupRule;
import domain.config.GeneratedProjectModel;
import domain.config.GroupClassSpec;
import domain.datasource.schema.FieldType;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A group class's generated groups are configured children: they were edited in a modal
 * dialog around a hand-built list, out of sight of the class they belong to. They are now
 * the shared configured-construct list, with the selected group's settings beside it, and
 * applying the class writes them with its other settings.
 */
class GeneratedGroupsEditorTest {
    @Test void theClassEditorListsItsGroupsAndAppliesAnEditedOneUnderItsOwnIdentity() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var project = project();
            var people = project.findClass("People");
            var existing = people.groupSpec().generatedGroups().getFirst();
            var editor = new ClassHeaderEditor(() -> project);
            editor.show(people);

            assertEquals("Jötnar", text(editor, "generatedGroup.name").getText());
            text(editor, "generatedGroup.name").setText("Giants");
            @SuppressWarnings("unchecked") var kind = (JComboBox<Object>) find(editor, "configured.construct.kind");
            kind.setSelectedItem(GeneratedGroupRuleForm.Members.ALL);
            ((JButton) find(editor, "configured.construct.add")).doClick(0);
            text(editor, "generatedGroup.name").setText("Everyone");
            @SuppressWarnings("unchecked") var memberClass = (JComboBox<Object>) find(editor, "generatedGroup.memberClass");
            memberClass.setSelectedItem("Character");

            assertTrue(editor.applyEdits());
            var rules = people.groupSpec().generatedGroups();
            assertEquals(List.of("Giants", "Everyone"), rules.stream().map(GeneratedGroupRule::name).toList());
            assertEquals(existing.id(), rules.getFirst().id(), "renaming a group keeps the group it fills");
            assertEquals(existing.population(), rules.getFirst().population());
            assertEquals(new GeneratedGroupRule.MemberPopulation("Character", null), rules.get(1).population());
            assertTrue(!rules.get(1).id().isBlank() && !rules.get(1).id().equals(existing.id()));
        });
    }

    private static GeneratedProjectModel project() {
        var model = new GeneratedProjectModel();
        model.name("Mythology");
        model.rootClass().className("Character");
        var groups = new GeneratedClassModel("People");
        groups.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Character");
        groups.groupSpec(new GroupClassSpec("members").withGeneratedGroups(List.of(
                new GeneratedGroupRule("Jötnar", "", new GeneratedGroupRule.MemberPopulation(
                        "Character", EntityBound.relation("P31", List.of("Q24267081"), true))))));
        model.addClass(groups);
        return model;
    }

    private static JTextField text(Container root, String name) {
        return (JTextField) find(root, name);
    }

    private static Component find(Container root, String name) {
        for (Component child : root.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container container) {
                var found = find(container, name);
                if (found != null) return found;
            }
        }
        return null;
    }
}
