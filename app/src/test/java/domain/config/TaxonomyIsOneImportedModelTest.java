package domain.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Trees and Mammals each held an identical copy of Taxon (fields, group setup and
 * name operations) that differed only in its declaration id. A fix to one copy would
 * not reach the other. Taxon now lives once in the Taxonomy model and both domains
 * import it, so their species classes extend the same declaration.
 */
class TaxonomyIsOneImportedModelTest {
    private static final File DATA = new File("../data/wikidata");

    @ParameterizedTest
    @ValueSource(strings = {"trees/trees.model.json", "mammals/mammals.model.json"})
    void aTaxonomyDomainImportsTaxonInsteadOfDeclaringIt(String path) throws Exception {
        var store = new GeneratedProjectModelStore();
        var file = new File(DATA, path);
        var authored = store.loadRaw(file);
        assertNull(authored.findClass("Taxon"), "Taxon is imported, not copied");
        assertTrue(authored.imports().stream().anyMatch(reference ->
                reference.modelName().equals("Taxonomy")
                        && reference.classNames().contains("Taxon")));

        var taxonomy = store.loadRaw(new File(DATA, "taxonomy/taxonomy.model.json"));
        assertTrue(taxonomy.isModel());
        var effective = store.load(file);
        var taxon = effective.findClass("Taxon");
        assertTrue(taxon.isImported());
        assertEquals(taxonomy.findClass("Taxon").declarationId(), taxon.declarationId());
        assertEquals(taxon.declarationId(), effective.rootClass().baseClassId(),
                "the species class extends the imported declaration");
    }

    @Test
    void catsKeepsTheFelidaeSeedsOfTheExpandedMammalsProject() throws Exception {
        var store = new GeneratedProjectModelStore();
        var cats = store.loadRaw(new File("../demo/cats.model.json"));
        var mammals = store.load(new File(DATA, "mammals/mammals.model.json"));

        var catsSeeds = Set.copyOf(cats.rootClass().seedQids());
        var mammalsSeeds = Set.copyOf(mammals.rootClass().seedQids());
        assertEquals(46, catsSeeds.size());
        assertEquals(86, mammalsSeeds.size());
        assertEquals(86, mammals.rootClass().instanceMapping().limit());
        assertTrue(mammalsSeeds.containsAll(catsSeeds));
        assertTrue(mammalsSeeds.containsAll(Set.of("Q8332", "Q18498", "Q20717272")),
                "the live project includes red fox, wolf and domestic dog");
    }
}
