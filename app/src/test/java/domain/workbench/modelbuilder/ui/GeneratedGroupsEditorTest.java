package domain.workbench.modelbuilder.ui;

import domain.config.EntityBound;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedGroupRule;
import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;
import domain.datasource.schema.FieldType;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A group template's generated groups are configured children: they were edited in a modal
 * dialog around a hand-built list, out of sight of what they belong to. They are the shared
 * configured-construct list, with the selected group's settings beside it, in the template
 * editor's Generated groups dialog; confirming the template writes them with its other settings.
 */
class GeneratedGroupsEditorTest {
    @Test void theTemplateListsItsGroupsAndKeepsAnEditedOneUnderItsOwnIdentity() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var project = project();
            var existing = RULES.getFirst();
            var groups = GroupTemplateEditor.generatedGroups(project, RULES);
            var editor = groups.panel();

            assertEquals("Jötnar", text(editor, "generatedGroup.name").getText());
            text(editor, "generatedGroup.name").setText("Giants");
            @SuppressWarnings("unchecked") var kind = (JComboBox<Object>) find(editor, "configured.construct.kind");
            kind.setSelectedItem(GeneratedGroupRuleForm.Members.ALL);
            ((JButton) find(editor, "configured.construct.add")).doClick(0);
            text(editor, "generatedGroup.name").setText("Everyone");
            @SuppressWarnings("unchecked") var memberClass = (JComboBox<Object>) find(editor, "generatedGroup.memberClass");
            memberClass.setSelectedItem("Character");

            var rules = groups.list().values();
            groups.form().validateDrafts(rules);
            assertEquals(List.of("Giants", "Everyone"), rules.stream().map(GeneratedGroupRule::name).toList());
            assertEquals(existing.id(), rules.getFirst().id(), "renaming a group keeps the group it fills");
            assertEquals(existing.population(), rules.getFirst().population());
            assertEquals(new GeneratedGroupRule.MemberPopulation("Character", null), rules.get(1).population());
            assertTrue(!rules.get(1).id().isBlank() && !rules.get(1).id().equals(existing.id()));
        });
    }

    @Test void switchingRulesPreservesAnIncompleteStatementDraft() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var editor = GroupTemplateEditor.generatedGroups(project(), RULES).panel();
            text(editor, "generatedGroup.values").setText("");
            text(editor, "generatedGroup.property").setText("P361");
            var kinds = (JComboBox<?>) find(editor, "configured.construct.kind");
            kinds.setSelectedItem(GeneratedGroupRuleForm.Members.ALL);
            ((JButton) find(editor, "configured.construct.add")).doClick(0);
            ((JList<?>) find(editor, "configured.constructs")).setSelectedIndex(0);

            var members = (JComboBox<?>) find(editor, "generatedGroup.members");
            assertEquals(GeneratedGroupRuleForm.Members.STATEMENT, members.getSelectedItem());
            assertEquals("P361", text(editor, "generatedGroup.property").getText());
            assertEquals("", text(editor, "generatedGroup.values").getText());
        });
    }

    @Test void confirmingRefusesTheWholeRuleWhenOneMemberIdIsInvalid() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var groups = GroupTemplateEditor.generatedGroups(project(), RULES);
            var values = text(groups.panel(), "generatedGroup.values");
            values.setText("Q42, typoo");

            var refusal = assertThrows(IllegalArgumentException.class,
                    () -> groups.form().validateDrafts(groups.list().values()));
            assertTrue(refusal.getMessage().contains("typoo"));
            // The refused draft stays as typed; the template keeps its stored rule until confirmed.
            assertEquals("Q42, typoo", values.getText());
            values.setText("Q42, Q43");
            groups.form().validateDrafts(groups.list().values());
            assertEquals(List.of("Q42", "Q43"),
                    groups.list().values().getFirst().population().matching().qids());
        });
    }

    private static final List<GeneratedGroupRule> RULES = List.of(
            new GeneratedGroupRule("Jötnar", "", new GeneratedGroupRule.MemberPopulation(
                    "Character", EntityBound.relation("P31", List.of("Q24267081"), true))));

    private static GeneratedProjectModel project() {
        var model = new GeneratedProjectModel();
        model.name("Mythology");
        model.rootClass().className("Character");
        var groups = new GeneratedClassModel("People");
        groups.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Character");
        model.addClass(groups);
        model.putGroupTemplate(new GroupTemplate("People groups", groups, "", "members", "")
                .withGeneratedGroups(RULES));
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
