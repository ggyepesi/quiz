package domain.provenance;

import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.wikipedia.WikipediaTablePopulationOperation;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Sources gathers the fields whose declarations say they are the instance's own origin.
 * It first chose them by a switch on field names, so a new provider's origin field would
 * have stayed beside the collection unnoticed, and nothing stated why statement and route
 * evidence were left out. The provider declaration now states it; field and relation
 * evidence keep their own provenance fields.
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
                        // The saved datasource record a static-record population (a map catalogue) came from.
                        InstanceSources.STATIC_RECORD_ORIGINS.name(),
                        InstanceSources.ACCEPTED_FIELD),
                InstanceSources.originFields());
    }

    @Test void statementAndRouteEvidenceStayInTheirOwnFields() {
        var origins = InstanceSources.originFields();
        for (String evidence : new String[] {WikidataDatasourceProvider.STATEMENTS_FIELD,
                WikidataDatasourceProvider.ROUTE_MATCHES_FIELD,
                WikidataDatasourceProvider.ALIASES_FIELD}) {
            assertEquals(false, origins.contains(evidence), evidence);
        }
    }
}
