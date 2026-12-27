package domain.provenance;

import domain.datasource.api.DatasourceInstanceField;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.wikipedia.WikipediaTablePopulationOperation;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Sources gathers the fields whose declarations say they are the instance's own origin.
 * It first chose them by a switch on field names, so a new provider's origin field would
 * have stayed beside the collection unnoticed. Statement and route evidence can appear
 * inside a source entry while retaining their separate provenance fields in storage.
 */
class InstanceOriginsAreDeclaredTest {

    @Test void onlyDeclaredInstanceOriginsAreGatheredIntoSources() {
        assertEquals(Set.of(WikidataDatasourceProvider.SOURCE_FIELD,
                        WikidataDatasourceProvider.WIKIPEDIA_SOURCE_FIELD,
                        // The table row that nominated a population member is its origin too.
                        WikipediaTablePopulationOperation.SOURCE_FIELD,
                        // The Glottolog catalogue record that supplied a language or family.
                        "glottologCatalogueSources",
                        // The Natural Earth feature whose Wikidata identity supplied a landform.
                        "naturalEarthPopulationSources",
                        "worldPortIndexSources",
                        // The saved datasource record a static-record population (a map catalogue) came from.
                        InstanceSources.STATIC_RECORD_ORIGINS.name(),
                        InstanceSources.ACCEPTED_FIELD),
                InstanceSources.originFields());
    }

    @Test void wikidataDeclaresStatementsAndRoutesAsEvidenceInsideItsSourceEntry() {
        var evidenceFields = new WikidataDatasourceProvider().declaredInstanceFields().stream()
                .filter(DatasourceInstanceField::sourceEntryEvidence)
                .map(DatasourceInstanceField::name)
                .collect(Collectors.toSet());
        assertEquals(Set.of(WikidataDatasourceProvider.STATEMENTS_FIELD,
                WikidataDatasourceProvider.ROUTE_MATCHES_FIELD), evidenceFields);
        var origins = InstanceSources.originFields();
        evidenceFields.forEach(field -> assertFalse(origins.contains(field), field));
        assertFalse(origins.contains(WikidataDatasourceProvider.ALIASES_FIELD));
    }
}
