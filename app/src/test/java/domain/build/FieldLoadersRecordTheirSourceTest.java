package domain.build;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Enrich loaders record where acquired values came from on the staged copy, either for
 * the field as a whole or for its individual contributions. Every family that writes
 * values names its loader here so this guard can check that it records sources.
 */
class FieldLoadersRecordTheirSourceTest {

    /** Family (its implementation's simple name) → the loader that writes its field values,
     *  or "" when the family writes no field values at all. */
    private static final Map<String, String> WRITERS = Map.ofEntries(
            Map.entry("WikidataRelationRoutes", "domain/build/WikidataRelationRouteFieldAcquisition.java"),
            Map.entry("WikidataComputed", "domain/build/WikidataComputedFieldAcquisition.java"),
            Map.entry("Dbpedia", "domain/runtime/DBpediaEnrichment.java"),
            Map.entry("Categories", ""),   // retains category memberships as evidence; writes no field
            Map.entry("Infobox", "domain/build/WikipediaInfoboxAcquisition.java"),
            Map.entry("ArticleIntroductions", "domain/build/WikipediaArticleIntroductionAcquisition.java"),
            Map.entry("WikipediaArticleSectionAcquisition", "domain/build/WikipediaArticleSectionAcquisition.java"),
            Map.entry("WikipediaTableReferenceFieldAcquisition", "domain/build/WikipediaTableReferenceFieldAcquisition.java"),
            Map.entry("Pageviews", "domain/build/PageviewsFieldAcquisition.java"),
            Map.entry("NaturalEarthOutlines", "domain/build/NaturalEarthOutlineAcquisition.java"),
            Map.entry("RegionMapAcquisition", "domain/build/RegionMapAcquisition.java"),
            Map.entry("ImageStatementAcquisition", "domain/build/ImageStatementAcquisition.java"));

    @Test void everyRegisteredFamilyNamesTheLoaderThatWritesItsValues() {
        Set<String> registered = StandardExternalSourceFamilies.create().families().stream()
                .map(family -> family.getClass().getSimpleName())
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(new TreeSet<>(WRITERS.keySet()), registered,
                "a new source family must say here which loader writes its values");
    }

    @Test void everyValueWritingLoaderRecordsTheSourceOfWhatItWrites() throws Exception {
        var loaders = new ArrayList<String>(WRITERS.values());
        loaders.add("domain/compile/transform/ReferentFieldLoad.java");   // Wikidata claims
        for (String loader : loaders) {
            if (loader.isEmpty()) continue;
            String source = Files.readString(Path.of("src/main/java", loader));
            assertTrue(source.contains("AcquiredFieldSource.") || source.contains("recordFieldSource(")
                            || source.contains("recordFieldClaim("),
                    loader + " writes field values but records no source for review");
        }
    }
}
