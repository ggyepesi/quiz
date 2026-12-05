package domain.compile.codegen;

import domain.datasource.schema.FieldType;
import org.junit.jupiter.api.Test;
import domain.runtime.WikidataDynamicObject;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One Wikidata entity may intentionally play two modeled roles with different schemas. */
class SameQidDifferentModeledTypesMappingTest {

    @Test void aBaseClassReferenceUsesTheDisplayedSubclassInstance() throws Exception {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel position = new GeneratedClassModel("Position");
        position.addField("successor", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("Position");
        GeneratedClassModel withHolders = new GeneratedClassModel("PositionWithHolders");
        withHolders.baseClassName("Position");
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        holding.addField("position", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("Position");
        project.rootClass(position);
        project.addClass(withHolders);
        project.addClass(holding);

        WikidataDynamicObject office = object("Q1$holding", "OfficeHolding");
        WikidataDynamicObject reachedPosition = object("Q2", "PositionWithHolders");
        reachedPosition.put("successor", reachedPosition);
        office.put("position", reachedPosition);

        try (GeneratedViewableRuntime runtime =
                     new GeneratedViewableRuntimeBuilder().build(project)) {
            List<objectview.Viewable> mapped = new GeneratedViewableMapper(runtime)
                    .mapRoots(List.of(reachedPosition, office));
            Object mappedOffice = mapped.get(1);
            java.lang.reflect.Field field = mappedOffice.getClass()
                    .getDeclaredField("position");

            assertNotNull(field.get(mappedOffice));
            assertEquals(objectview.Viewable.class, field.getType(),
                    "a base reference with modeled subclasses must accept the final carrier");
            assertEquals("PositionWithHolders",
                    field.get(mappedOffice).getClass().getSimpleName());
            assertSame(mapped.getFirst(), field.get(mappedOffice),
                    "the field and subclass panel must share one navigable instance");
        }
    }

    @Test void aSubclassInstanceReceivesItsBaseClassFields() throws Exception {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel position = new GeneratedClassModel("Position");
        position.addField("holderCount", FieldType.NUMBER, FieldCardinality.SINGLE);
        GeneratedClassModel withHolders = new GeneratedClassModel("PositionWithHolders");
        withHolders.baseClassName("Position");
        project.rootClass(position);
        project.addClass(withHolders);

        WikidataDynamicObject source = object("Q18811", "PositionWithHolders");
        source.put("holderCount", 66L);

        try (GeneratedViewableRuntime runtime =
                     new GeneratedViewableRuntimeBuilder().build(project)) {
            Object mapped = new GeneratedViewableMapper(runtime)
                    .mapRoots(List.of(source)).getFirst();
            java.lang.reflect.Field inherited = mapped.getClass()
                    .getDeclaredField("holderCount");

            assertEquals("66", String.valueOf(inherited.get(mapped)),
                    "a field shown by the effective schema must also be populated");
        }
    }

    @Test void sameQidInDifferentClassesProducesTwoCorrectlyTypedInstances() throws Exception {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel position = new GeneratedClassModel("Position");
        position.addField("superClasses", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Position");
        GeneratedClassModel start = new GeneratedClassModel("PositionDiscoveryStart");
        project.rootClass(position);
        project.addClass(start);

        WikidataDynamicObject startObject = object("Q114962596", "PositionDiscoveryStart");
        WikidataDynamicObject positionObject = object("Q114962596", "Position");
        positionObject.put("superClasses", List.of());

        try (GeneratedViewableRuntime runtime =
                     new GeneratedViewableRuntimeBuilder().build(project)) {
            List<objectview.Viewable> mapped = new GeneratedViewableMapper(runtime)
                    .mapRoots(List.of(startObject, positionObject));

            assertEquals(2, mapped.size());
            assertEquals("PositionDiscoveryStart", mapped.get(0).getClass().getSimpleName());
            assertEquals("Position", mapped.get(1).getClass().getSimpleName());
            assertNotSame(mapped.get(0), mapped.get(1));
        }
    }

    @Test void cyclicReferencesPopulateEachModeledRepresentationOnce() throws Exception {
        var project = new GeneratedProjectModel();
        var mammal = new GeneratedClassModel("Mammal");
        mammal.addField("synonyms", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("TaxonSynonym");
        mammal.addField("relatedMammals", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Mammal");
        project.rootClass(mammal);
        project.addClass(new GeneratedClassModel("TaxonSynonym"));

        var shared = new WikidataDynamicObject("Q1", "Example taxon") {
            private int reads;

            @Override public Object get(String fieldName) {
                if (fieldName.equals("relatedMammals")) {
                    // Fail deterministically if the cycle keeps scheduling the same
                    // merge, without leaving an unbounded worker behind in the test.
                    assertTrue(++reads <= 8, "The Mammal representation was populated repeatedly");
                }
                return super.get(fieldName);
            }
        };
        shared.type("Mammal");
        shared.assignClass("TaxonSynonym");
        shared.put("synonyms", List.of(shared));
        shared.put("relatedMammals", List.of(shared));

        try (var runtime = new GeneratedViewableRuntimeBuilder().build(project)) {
            var mapped = new GeneratedViewableMapper(runtime).mapRoots(List.of(shared)).getFirst();
            var synonyms = (List<?>) mapped.getClass().getDeclaredField("synonyms").get(mapped);
            var related = (List<?>) mapped.getClass().getDeclaredField("relatedMammals").get(mapped);
            assertEquals(1, synonyms.size());
            assertEquals("TaxonSynonym", synonyms.getFirst().getClass().getSimpleName());
            assertNotSame(mapped, synonyms.getFirst());
            assertEquals(1, related.size());
            assertSame(mapped, related.getFirst());
        }
    }

    @Test void anUnrelatedTypedEntityCannotPopulateAFieldMerelyBecauseItsQidExists()
            throws Exception {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel person = new GeneratedClassModel("Person");
        GeneratedClassModel position = new GeneratedClassModel("Position");
        GeneratedClassModel withHolders = new GeneratedClassModel("PositionWithHolders");
        withHolders.baseClassName("Position");
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        holding.addField("predecessor", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("Person");
        project.rootClass(holding);
        project.addClass(person);
        project.addClass(position);
        project.addClass(withHolders);

        WikidataDynamicObject predecessor = object("Q641589", "PositionWithHolders");
        WikidataDynamicObject office = object("Q1$holding", "OfficeHolding");
        office.put("predecessor", predecessor);

        try (GeneratedViewableRuntime runtime =
                     new GeneratedViewableRuntimeBuilder().build(project)) {
            Object mapped = new GeneratedViewableMapper(runtime)
                    .mapRoots(List.of(office, predecessor)).getFirst();
            assertNull(mapped.getClass().getDeclaredField("predecessor").get(mapped),
                    "QID identity must remain constrained by the field's configured type");
        }
    }

    @Test void anUnstampedEntityCannotPopulateAModeledEntityField() throws Exception {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        holding.addField("source", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("PositionHolder");
        project.rootClass(holding);
        project.addClass(new GeneratedClassModel("PositionHolder"));

        WikidataDynamicObject unstamped =
                new WikidataDynamicObject("Q71231", "Charles the Bald");
        WikidataDynamicObject office = object("Q1$holding", "OfficeHolding");
        office.put("source", unstamped);

        try (GeneratedViewableRuntime runtime =
                     new GeneratedViewableRuntimeBuilder().build(project)) {
            Object mapped = new GeneratedViewableMapper(runtime)
                    .mapRoots(List.of(office, unstamped)).getFirst();
            assertNull(mapped.getClass().getDeclaredField("source").get(mapped),
                    "an unclassified QID must not become a reference without a detail type");
        }
    }

    /**
     * Dropping the value is right; dropping it silently is not. A well-formed object is
     * being discarded, so nothing would distinguish the two predecessors History really
     * has from a mis-stamping that emptied the field across the domain.
     */
    @Test void aRefusedReferenceIsCountedAndReported() throws Exception {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        holding.addField("predecessor", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("Person");
        project.rootClass(holding);
        project.addClass(new GeneratedClassModel("Person"));
        project.addClass(new GeneratedClassModel("PositionWithHolders"));

        WikidataDynamicObject predecessor = object("Q641589", "PositionWithHolders");
        WikidataDynamicObject office = object("Q1$holding", "OfficeHolding");
        office.put("predecessor", predecessor);

        java.util.List<String> reported = new java.util.ArrayList<>();
        try (GeneratedViewableRuntime runtime =
                     new GeneratedViewableRuntimeBuilder().build(project)) {
            new domain.build.GenerationPipeline().materialize(
                    runtime, List.of(office, predecessor), reported::add);
        }

        assertEquals(1, reported.size(), "the run hears about it: " + reported);
        assertTrue(reported.getFirst().contains("predecessor")
                        && reported.getFirst().contains("Person")
                        && reported.getFirst().contains("PositionWithHolders"),
                "and hears which field and which two classes: " + reported.getFirst());
    }

    /**
     * The same distinction the saved pool makes, in the materialized objects: a value is
     * refused for the classes the entity does NOT have, never for the one it holds beside
     * its carrier.
     */
    @Test void aReferenceIsStoredForARoleTheEntityHoldsBesideItsCarrier() throws Exception {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel nomination = new GeneratedClassModel("Nomination");
        nomination.addField("nominee", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("Nominee");
        GeneratedClassModel nominee = new GeneratedClassModel("Nominee");
        project.rootClass(nomination);
        project.addClass(nominee);
        project.addClass(new GeneratedClassModel("ForWork"));

        WikidataDynamicObject shared = object("Q184843", "ForWork");
        shared.assignClass("Nominee");
        WikidataDynamicObject record = object("Q1$nomination", "Nomination");
        record.put("nominee", shared);

        java.util.List<String> reported = new java.util.ArrayList<>();
        try (GeneratedViewableRuntime runtime =
                     new GeneratedViewableRuntimeBuilder().build(project)) {
            Object mapped = new domain.build.GenerationPipeline().materialize(
                    runtime, List.of(record, shared), reported::add).getFirst();

            assertNotNull(mapped.getClass().getDeclaredField("nominee").get(mapped),
                    "the entity is configured as Nominee, whatever carries it");
        }
        assertTrue(reported.isEmpty(), "and nothing was refused: " + reported);
    }

    private static WikidataDynamicObject object(String qid, String type) {
        WikidataDynamicObject value = new WikidataDynamicObject(qid, qid);
        value.type(type);
        value.typeKey(type);
        return value;
    }
}
