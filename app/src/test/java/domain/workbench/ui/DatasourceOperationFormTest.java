package domain.workbench.ui;

import domain.datasource.Datasources;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.wikipedia.WikipediaGroupListOperation;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.Arrays;
import java.awt.BorderLayout;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A field-value operation the registry declares is offered with the inputs it declares.
 * Before this form, adding a source meant a new FieldSourceType constant and a branch in
 * every editor that switched on it; a provider now joins by being registered.
 */
class DatasourceOperationFormTest {

    @Test void aRegisteredOperationIsOfferedWithItsDeclaredDefault() {
        DatasourceOperationForm form = new DatasourceOperationForm(
                domain.datasource.Datasources.standard(),
                domain.config.FieldSourceBindings::registryOnly);

        assertTrue(form.hasOperations());
        assertNull(form.recipe(), "nothing is chosen until the modeller chooses it");

        var chooser = (JComboBox<?>) ((BorderLayout) form.getLayout()).getLayoutComponent(BorderLayout.NORTH);
        var pageviews = form.choices().stream().filter(choice -> "wikimedia-pageviews".equals(choice.provider().id()))
                .findFirst().orElseThrow();
        chooser.setSelectedItem(pageviews);

        assertEquals(new SourceRecipe("wikimedia-pageviews", "article-views",
                Map.of("months", "12")), form.recipe());
    }

    @Test void aStoredRecipeIsShownAsStored() {
        DatasourceOperationForm form = new DatasourceOperationForm(
                domain.datasource.Datasources.standard(),
                domain.config.FieldSourceBindings::registryOnly);
        SourceRecipe stored = new SourceRecipe("wikimedia-pageviews", "article-views",
                Map.of("months", "6"));

        form.show(stored);

        assertEquals(stored, form.recipe());
    }

    @Test void anOperationWithItsOwnSourceTypeIsNotOfferedTwice() {
        DatasourceOperationForm form = new DatasourceOperationForm(
                domain.datasource.Datasources.standard(),
                domain.config.FieldSourceBindings::registryOnly);

        form.show(new SourceRecipe("dbpedia", "property", Map.of("property", "country")));

        assertNull(form.recipe());
    }

    @Test void operationsThatOnlyProduceOrRetainEvidenceAreNotPrimaryValueChoices() {
        var form = new DatasourceOperationForm(domain.datasource.Datasources.standard(),
                domain.config.FieldSourceBindings::registryOnly);
        var operations = form.choices().stream().map(choice -> choice.operation().id()).toList();

        for (String review : java.util.List.of("text-passage-instances", "article-introduction-mentions",
                "article-passages", "article-passage-instances", "article-table-column-links",
                "article-table-row-instances", "infobox-row-links", "article-sentence-links")) {
            assertFalse(operations.contains(review), review);
        }
        assertTrue(operations.contains("article-views"));
        assertTrue(operations.contains("relation-routes"));
    }

    @Test void relationRoutesRoundTripThroughTheStructuralParameterControl() {
        DatasourceOperationForm form = new DatasourceOperationForm(
                domain.datasource.Datasources.standard(),
                domain.config.FieldSourceBindings::registryOnly);
        String routes = """
                [{"id":"direct","label":"Direct child","steps":[
                  {"relation":"P40","direction":"OUTGOING"}]}]
                """;
        SourceRecipe stored = new SourceRecipe("wikidata", "relation-routes",
                Map.of("routes", routes));

        form.show(stored);

        assertEquals(domain.datasource.wikidata.WikidataRelationRouteSpec.parse(routes).routes(),
                domain.datasource.wikidata.WikidataRelationRouteSpec.parse(
                        form.recipe().parameter("routes")).routes());
    }
    @Test void aBlankMemberCountShowsAnyWithoutStoringTheLabel() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var registry = Datasources.standard();
            var form = new DatasourceOperationForm(registry, BindingScope.GROUP_POPULATION, null);
            String count = WikipediaGroupListOperation.MEMBERS_PER_ENTRY;
            var recipe = new SourceRecipe("wikipedia", WikipediaGroupListOperation.ID,
                    Map.of(WikipediaGroupListOperation.ARTICLE, "List of groups"));
            form.show(recipe);
            var field = (JTextField) named(form, "domain.datasource.parameter." + count);
            var hint = Arrays.stream(field.getParent().getComponents()).filter(JLabel.class::isInstance)
                    .map(JLabel.class::cast).findFirst().orElseThrow();

            assertEquals("Any", hint.getText());
            assertTrue(hint.isVisible());
            assertEquals("", form.recipe().parameter(count));
            var target = new SourceBindingTarget(BindingScope.GROUP_POPULATION,
                    "Groups", "", SourceBindingSlot.GROUP_POPULATION);
            var operation = recipe.resolve(registry);
            assertTrue(operation.configurationElements(new SourceBinding(target, form.recipe())).stream()
                    .anyMatch(element -> element.caption().equals("Members per entry: Any")));

            field.setText("2");
            assertFalse(hint.isVisible());
            assertEquals("2", form.recipe().parameter(count));
            assertTrue(operation.configurationElements(new SourceBinding(target, form.recipe())).stream()
                    .anyMatch(element -> element.caption().equals("Members per entry: 2")));
            form.show(form.recipe());
            var reopened = (JTextField) named(form, "domain.datasource.parameter." + count);
            assertEquals("2", reopened.getText());
            reopened.setText("");
            assertEquals("Any", reopened.getAccessibleContext().getAccessibleDescription());
            assertEquals("", form.recipe().parameter(count));
        });
    }

    private static Component named(Component component, String name) {
        if (name.equals(component.getName())) return component;
        if (component instanceof Container parent) {
            for (Component child : parent.getComponents()) {
                Component found = named(child, name);
                if (found != null) return found;
            }
        }
        return null;
    }
}
