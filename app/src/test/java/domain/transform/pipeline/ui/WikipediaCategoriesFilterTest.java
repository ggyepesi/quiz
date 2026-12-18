package domain.transform.pipeline.ui;

import dataset.DomainStorage;
import domain.config.ClassSourceBindings;
import domain.config.GeneratedProjectModelStore;
import domain.curation.ScopeFilter;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.evidence.CategoryMembership;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaCategoryPopulationOperation;
import domain.datasource.wikipedia.WikipediaTablePopulationOperation;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.FilterCondition;
import domain.transform.FilterOperator;
import domain.transform.FilterPredicates;
import domain.transform.app.DomainCatalog;
import domain.transform.app.ViewableToWdo;
import domain.transform.ui.TransformController;
import objectview.field.FieldRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.io.File;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikipediaCategoriesFilterTest {
    @Test
    void transformOffersAFilterOverBothFormsOfRetainedCategoryEvidence(@TempDir File directory)
            throws Exception {
        // Copy the saved models into a private storage and declare there the binding that
        // offers the field, so the test does not depend on how Trees happens to be populated.
        var saved = DomainStorage.in(new File("../data/wikidata"));
        var storage = DomainStorage.in(new File(directory, "data"));
        var store = new GeneratedProjectModelStore();
        store.save(store.load(saved.modelFile("Taxonomy")), storage.modelFile("Taxonomy"));
        var model = store.load(saved.modelFile("Trees"));
        ClassSourceBindings.additionalPopulationSources(model.findClass("Tree"),
                List.of(new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaTablePopulationOperation.ID,
                        Map.of("article", "List of trees", "column", "Scientific name"))));
        var modelFile = storage.modelFile("Trees");
        store.save(model, modelFile);
        var bunya = tree("Q782275", "Araucaria bidwillii");
        bunya.wikipediaArticleEvidence(new WikipediaArticle(document("Araucaria bidwillii"),
                "", List.of("Trees of Australia", "Ornamental trees"), List.of()), true);
        var lilac = tree("Q6565319", "Syringa vulgaris");
        lilac.categoryMemberships(List.of(new CategoryMembership("Flora of Europe", document("Syringa vulgaris"))));
        var unread = tree("Q1", "Unread tree");
        var snapshot = new File(directory, "trees.snapshot.json");
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(bunya, lilac, unread), snapshot, model);

        var domain = DomainCatalog.open(snapshot, modelFile, storage);
        var controller = new TransformController(domain, null);
        String path = WikipediaDatasourceProvider.CATEGORIES_FIELD;
        var field = domain.fieldSchema("Tree").field(path);
        assertNotNull(field);
        assertEquals("Wikipedia categories", field.label());
        assertEquals(FieldRole.PROVENANCE, field.role());
        assertTrue(field.collection());
        assertEquals(3, domain.instancesOf("Tree").size());

        SwingUtilities.invokeAndWait(() -> {
            var picker = new TransformFieldPicker(controller, () -> domain.instancesOf("Tree"));
            picker.refreshTypes("Tree");
            picker.selectField(path, ScopeFilter.ALL);
            var picked = picker.currentField();
            assertNotNull(picked);
            assertEquals(path, picked.field());
            assertTrue(picked.collection());
            for (var value : domain.instancesOf("Tree")) {
                assertEquals("Q782275".equals(value.getIdentifier()), FilterPredicates.matches(value,
                        new FilterCondition(picked, FilterOperator.CONTAINS, "Trees of Australia", null)));
                assertEquals("Q6565319".equals(value.getIdentifier()), FilterPredicates.matches(value,
                        new FilterCondition(picked, FilterOperator.CONTAINS, "Flora of Europe", null)));
                assertEquals("Q1".equals(value.getIdentifier()), FilterPredicates.matches(value,
                        new FilterCondition(picked, FilterOperator.IS_EMPTY, null, null)));
                assertFalse(((WikidataDynamicObject) value).dynamicFieldValues().containsKey(path));
            }
        });

        var savedAgain = ViewableToWdo.pool(domain.instancesOf("Tree"));
        for (var value : savedAgain) {
            assertFalse(value.dynamicFieldValues().containsKey(path));
            if (value.qid().equals(bunya.qid())) {
                assertEquals(bunya.wikipediaArticle().categories(), value.wikipediaArticle().categories());
            }
            if (value.qid().equals(lilac.qid())) {
                assertEquals(lilac.categoryMemberships(), value.categoryMemberships());
            }
        }
    }

    @Test
    void aCategoryPopulationDoesNotOfferCategoriesItNeverRetains() {
        var provider = new WikipediaDatasourceProvider();
        var population = new SourceBinding(SourceBindingTarget.classPopulation("Tree"),
                new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaCategoryPopulationOperation.ID,
                        Map.of(WikipediaCategoryPopulationOperation.CATEGORY, "Trees of Australia")));
        assertTrue(provider.instanceFields(population).isEmpty());
    }

    private static WikidataDynamicObject tree(String qid, String name) {
        var tree = new WikidataDynamicObject(qid, name);
        tree.type("Tree");
        tree.put("scientificName", name);
        return tree;
    }

    private static SourceDocument document(String title) {
        return new SourceDocument("Wikipedia (English)", title, title,
                "https://en.wikipedia.org/wiki/Special:PermanentLink/123", "123", null,
                "2026-01-01T00:00:00Z");
    }
}
