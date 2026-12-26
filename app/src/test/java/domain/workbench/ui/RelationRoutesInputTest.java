package domain.workbench.ui;

import domain.workbench.modelbuilder.ui.EditableComponents;
import domain.datasource.wikidata.WikidataRelationRouteSpec;
import domain.membership.CorroboratedMembership.Kind;
import org.junit.jupiter.api.Test;
import wikidata.ui.WikidataIdText;

import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The route editor previews the exact routes and the requests each step makes. */
class RelationRoutesInputTest {

    @Test void statementValuesKeepTheirQualifierFilterWhenTheEditorReopens() {
        var editor = new RelationRoutesInput.RouteTableModel(WikidataRelationRouteSpec.parse("""
                [{"id":"countries","label":"Countries","steps":[
                  {"relation":"statement-value:P17:P582","direction":"OUTGOING"}]}]
                """).routes());
        int qualifier = RelationRoutesInput.RouteTableModel.ABSENT_QUALIFIER;
        assertTrue(editor.isCellEditable(0, qualifier));
        assertEquals("P582", editor.getValueAt(0, qualifier));
        assertTrue(RelationRoutesInput.preview(editor).contains("P17 without P582"));
        var recipe = new WikidataRelationRouteSpec(editor.routes()).toJson();
        assertEquals("statement-value:P17:P582", WikidataRelationRouteSpec.parse(recipe)
                .routes().getFirst().steps().getFirst().relation().relationId());
    }

    @Test void readOnlyConfigurationListsTheRelationshipsWithoutOpeningTheEditor() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var input = new RelationRoutesInput("wikidata", """
                    [{"id":"list","label":"Listed members","steps":[
                        {"relation":"P527","direction":"OUTGOING"}],"membershipClaimKind":"GROUP_LIST"},
                     {"id":"part","label":"Part of the group","steps":[
                        {"relation":"P361","direction":"INCOMING"}],"membershipClaimKind":"MEMBER_CLAIM"},
                     {"id":"member","label":"Member of the group","steps":[
                        {"relation":"P463","direction":"INCOMING"}],"membershipClaimKind":"MEMBER_CLAIM"},
                     {"id":"chain","label":"Qualified child","steps":[
                        {"relation":"statement:P40","direction":"OUTGOING"},
                        {"relation":"qualifier:P3831","direction":"OUTGOING"}]}]
                    """, () -> { throw new AssertionError("Inspection must not edit the routes"); });
            String saved = input.value();
            EditableComponents.setEditable(input, false);
            var layout = (BorderLayout) input.getLayout();
            var summary = (WikidataIdText) layout.getLayoutComponent(BorderLayout.CENTER);
            var button = (JButton) ((JPanel) layout.getLayoutComponent(BorderLayout.SOUTH)).getComponent(0);

            assertTrue(summary.isVisible());
            assertEquals("""
                    Listed members (Group-side list): This record → P527 → related record
                    Part of the group (Member-side claim): Related record → P361 → this record
                    Member of the group (Member-side claim): Related record → P463 → this record
                    Qualified child
                    Step 1: This record → P40 statement → related record
                    Step 2: This record → P3831 qualifier → related record""", summary.plainText());
            assertTrue(summary.getText().contains("https://www.wikidata.org/wiki/Property:P527"));
            assertTrue(summary.getText().contains("https://www.wikidata.org/wiki/Property:P361"));
            assertTrue(summary.getText().contains("https://www.wikidata.org/wiki/Property:P463"));
            assertEquals("Edit Wikidata relationships…", button.getText());
            assertFalse(button.isEnabled());
            EditableComponents.setEditable(input, true);
            assertTrue(button.isEnabled());
            assertFalse(summary.isEditable(), "the inline list itself is never an editor");
            assertEquals(saved, input.value());
        });
    }

    @Test void eachRouteOwnsItsExplicitClaimKindAcrossEditsAndRecipeRoundTrip() {
        var editor = new RelationRoutesInput.RouteTableModel(WikidataRelationRouteSpec.parse("""
                [{"id":"list","label":"Listed members","steps":[
                   {"relation":"P527","direction":"OUTGOING"},
                   {"relation":"P527","direction":"OUTGOING"}]},
                 {"id":"claim","label":"Members claiming part of","steps":[
                   {"relation":"P361","direction":"INCOMING"}]}]
                """).routes());
        int claimColumn = RelationRoutesInput.RouteTableModel.CLAIM;
        assertEquals("Not set", editor.getValueAt(0, claimColumn));
        assertNull(editor.routes().getFirst().membershipClaimKind(), "P527 does not imply any claim kind");
        assertFalse(editor.isCellEditable(1, claimColumn));
        editor.setValueAt("Group-side list", 0, claimColumn);
        editor.setValueAt("Member-side claim", 2, claimColumn);
        editor.remove(0);
        var saved = WikidataRelationRouteSpec.parse(new WikidataRelationRouteSpec(editor.routes()).toJson());
        assertEquals(Kind.GROUP_LIST, saved.routes().getFirst().membershipClaimKind());
        assertEquals(Kind.MEMBER_CLAIM, saved.routes().getLast().membershipClaimKind());
        var reopened = new RelationRoutesInput.RouteTableModel(saved.routes());
        assertEquals("Group-side list", reopened.getValueAt(0, claimColumn));
        reopened.setValueAt("Not set", 0, claimColumn);
        assertNull(reopened.routes().getFirst().membershipClaimKind());
    }

    @Test void thePreviewNamesEveryStepAndItsRequests() {
        var routes = WikidataRelationRouteSpec.parse("""
                [{"id":"direct","label":"Direct child","steps":[
                   {"relation":"P40","direction":"OUTGOING"}]},
                 {"id":"father","label":"Father of","steps":[
                   {"relation":"P22","direction":"INCOMING"}]},
                 {"id":"group","label":"Qualified child group","steps":[
                   {"relation":"statement:P40","direction":"OUTGOING"},
                   {"relation":"qualifier:P3831","direction":"OUTGOING"},
                   {"relation":"P527","direction":"OUTGOING"}]}]
                """).routes();

        String preview = RelationRoutesInput.preview(
                new RelationRoutesInput.RouteTableModel(routes));

        assertEquals("""
                Direct child
                  Step 1 — outgoing Property P40: 1 Wikidata entity request per 50 owners
                Father of
                  Step 1 — incoming Property P22: 1 SPARQL query per 50 owners
                Qualified child group
                  Step 1 — outgoing Statement P40: 1 Wikidata entity request per 50 owners
                  Step 2 — outgoing Qualifier P3831: no request: read from the statements \
                step 1 fetched
                  Step 3 — outgoing Property P527: 1 Wikidata entity request per 50 \
                entities reached by step 2
                Adjacency an earlier route already read is not requested again.""",
                preview);
    }

    /** The dialog used to check only each step's direction, so it accepted a route
     *  starting at a qualifier that configuration then refused. */
    @Test void anInvalidStepOrderIsShownBeforeTheRoutesAreUsed() {
        var model = new RelationRoutesInput.RouteTableModel(WikidataRelationRouteSpec.parse("""
                [{"id":"r","label":"R","steps":[
                   {"relation":"P40","direction":"OUTGOING"}]}]
                """).routes());
        model.setValueAt(domain.datasource.wikidata.WikidataRouteRelation.Kind.QUALIFIER, 0, 2);

        assertEquals("Not valid yet: Wikidata relation route 'R', step 1: Qualifier P40 "
                        + "requires a statement node but the previous step yields entity",
                RelationRoutesInput.preview(model));
    }

    @Test void anInvalidDirectionIsShownBeforeTheRoutesAreUsed() {
        var model = new RelationRoutesInput.RouteTableModel(WikidataRelationRouteSpec.parse("""
                [{"id":"r","label":"R","steps":[
                   {"relation":"statement:P40","direction":"OUTGOING"},
                   {"relation":"qualifier:P3831","direction":"OUTGOING"}]}]
                """).routes());
        model.setValueAt(domain.datasource.graph.GraphTraversalDirection.INCOMING, 0, 4);

        assertEquals("Not valid yet: Statement P40 steps support outgoing traversal only",
                RelationRoutesInput.preview(model));
    }
}
