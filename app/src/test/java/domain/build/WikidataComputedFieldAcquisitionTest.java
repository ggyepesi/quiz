package domain.build;

import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.datasource.Datasources;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.SourceRecipe;
import domain.datasource.schema.FieldType;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.runtime.AcquiredFieldSource;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikidataComputedFieldAcquisitionTest {

    @Test void localizedNamesApplyToTaxaAndTreesWithoutLanguageFallback() throws Exception {
        var taxon = new GeneratedClassModel("Taxon");
        var tree = new GeneratedClassModel("Tree");
        tree.baseClassName("Taxon");
        var model = new GeneratedProjectModel();
        model.rootClass(tree);
        model.addClass(taxon);
        for (var language : Map.of("englishName", "en", "hungarianName", "hu").entrySet()) {
            var field = taxon.addField(language.getKey(), FieldType.STRING, FieldCardinality.SINGLE);
            FieldSourceBindings.put(field, new SourceBinding(
                    SourceBindingTarget.fieldValue(taxon.className(), field.name(),
                            SourceBindingSlot.PRIMARY_FIELD_VALUE),
                    new SourceRecipe("wikidata", "entity-label", Map.of("language", language.getValue()))));
        }
        var plan = SourceExecutionPlan.compile(
                FieldSourceBindings.collect(model), Datasources.standard());
        var beech = new WikidataDynamicObject("Q1", "European beech");
        beech.type("Tree");
        var family = new WikidataDynamicObject("Q2", "Beech family");
        family.type("Taxon");

        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String sparql) {
                assertTrue(sparql.contains("VALUES ?entity { wd:Q1 wd:Q2 }"), sparql);
                if (sparql.contains("FILTER(LANG(?label) = \"hu\")")) {
                    return List.of(
                            new WikidataBinding(Map.of("entity", "http://www.wikidata.org/entity/Q1",
                                    "label", "bükk")),
                            new WikidataBinding(Map.of("entity", "http://www.wikidata.org/entity/Q2")));
                }
                assertTrue(sparql.contains("FILTER(LANG(?label) = \"en\")"), sparql);
                return List.of(
                        new WikidataBinding(Map.of("entity", "http://www.wikidata.org/entity/Q1",
                                "label", "European beech")),
                        new WikidataBinding(Map.of("entity", "http://www.wikidata.org/entity/Q2",
                                "label", "Beech family")));
            }
        }) {
            WikidataComputedFieldAcquisition.apply(model, List.of(beech, family), plan, client,
                    GenerationLog.NOOP);
        }

        assertEquals("European beech", beech.get("englishName"));
        assertEquals("bükk", beech.get("hungarianName"));
        assertEquals("Beech family", family.get("englishName"));
        assertNull(family.get("hungarianName"));
    }

    @Test void anExaminedEmptyLabelClearsThePreviousValueAndSourceButAFailureKeepsThem()
            throws Exception {
        var model = new GeneratedProjectModel();
        var taxon = new GeneratedClassModel("Taxon");
        model.rootClass(taxon);
        var field = taxon.addField("hungarianName", FieldType.STRING, FieldCardinality.SINGLE);
        var plan = SourceExecutionPlan.compile(List.of(new SourceBinding(
                SourceBindingTarget.fieldValue(taxon.className(), field.name(),
                        SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe("wikidata", "entity-label", Map.of("language", "hu")))),
                Datasources.standard());
        var member = new WikidataDynamicObject("Q1", "Test taxon");
        member.type("Taxon");
        member.put(field.name(), "Previously saved name");
        member.captureFieldSource(field.name());
        AcquiredFieldSource.wikidata(member, field.name(), "", "ENTITY_LABEL", "hu");
        var previousSource = member.capturedFieldSource();
        assertNotNull(previousSource);

        var unavailable = new AtomicBoolean(true);
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String sparql) {
                if (unavailable.get()) throw new IllegalStateException("Wikidata unavailable");
                return List.of(new WikidataBinding(Map.of("entity", "http://www.wikidata.org/entity/Q1")));
            }
        }) {
            assertThrows(IOException.class, () -> WikidataComputedFieldAcquisition.apply(
                    model, List.of(member), plan, client, GenerationLog.NOOP));
            assertEquals("Previously saved name", member.get(field.name()));
            assertEquals(previousSource, member.capturedFieldSource());
            assertFalse(member.capturedFieldAnswered());

            unavailable.set(false);
            WikidataComputedFieldAcquisition.apply(model, List.of(member), plan, client,
                    GenerationLog.NOOP);
        }

        assertNull(member.get(field.name()));
        assertNull(member.capturedFieldSource());
        assertTrue(member.capturedFieldAnswered());
    }

    @Test void sitelinkCountReadsTheStoredWikidataMeasureForABoundedBatch() {
        String query = WikidataComputedFieldAcquisition.query(List.of("Q1", "Q2"),
                new WikidataDatasourceProvider.ComputedFieldSpec(
                        WikidataDatasourceProvider.ComputedFieldSpec.Kind.SITELINKS, ""));

        assertTrue(query.contains("VALUES ?entity { wd:Q1 wd:Q2 }"), query);
        assertTrue(query.contains("?entity wikibase:sitelinks ?sitelinks"), query);
        assertTrue(query.contains("COALESCE(?sitelinks, 0)"), query);
    }

    @Test void holderCountCountsDistinctIncomingP39SubjectsAndKeepsZeroes() {
        String query = WikidataComputedFieldAcquisition.query(List.of("Q11696"),
                new WikidataDatasourceProvider.ComputedFieldSpec(
                        WikidataDatasourceProvider.ComputedFieldSpec.Kind.INCOMING_RELATION,
                        "P39"));

        assertTrue(query.contains("OPTIONAL { ?source wdt:P39 ?entity . }"), query);
        assertTrue(query.contains("COUNT(DISTINCT ?source)"), query);
        assertTrue(query.contains("GROUP BY ?entity"), query);
    }

    @Test void inheritedHolderCountCountsDistinctHoldersOfStrictSubclasses() {
        String query = WikidataComputedFieldAcquisition.inheritedQuery(
                List.of("Q11696"),
                new WikidataDatasourceProvider.ComputedFieldSpec(
                        WikidataDatasourceProvider.ComputedFieldSpec.Kind
                                .INHERITED_INCOMING_RELATION,
                        "P39"));

        assertTrue(query.contains("VALUES ?descendant { wd:Q11696 }"), query);
        assertTrue(query.contains("?source wdt:P39 ?descendant"), query);
        assertTrue(query.contains("?descendant wdt:P279+ ?entity"), query);
        assertTrue(query.contains("SELECT DISTINCT ?descendant ?entity ?source"), query);
        assertTrue(query.contains("} UNION {"),
                "holder and ancestor edges must not be multiplied at WDQS: " + query);
        assertTrue(query.contains("hint:Query hint:optimizer \"None\""), query);
        assertTrue(!query.contains("VALUES ?entity"),
                "the endpoint must start from the bounded loaded descendants, not scan "
                        + "all holdings toward target ancestors");
    }

    @Test void inheritedHolderCountJoinsEdgesLocallyAndCountsSharedHolderOnce()
            throws Exception {
        var model = new domain.config.GeneratedProjectModel();
        var position = new domain.config.GeneratedClassModel("Position");
        position.addField("inheritedHolderCount", domain.datasource.schema.FieldType.NUMBER,
                domain.config.FieldCardinality.SINGLE);
        model.rootClass(position);
        var binding = new domain.datasource.api.SourceBinding(
                domain.datasource.api.SourceBindingTarget.fieldValue("Position",
                        "inheritedHolderCount",
                        domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new domain.datasource.api.SourceRecipe("wikidata",
                        "inherited-incoming-relation-count", Map.of("property", "P39")));
        var plan = domain.datasource.api.SourceExecutionPlan.compile(
                List.of(binding), domain.datasource.Datasources.standard());
        var first = position("Q101");
        var second = position("Q102");
        var ancestor = position("Q200");

        try (var client = new wikidata.WikidataSparqlClient("test") {
            @Override public List<wikidata.WikidataBinding> query(String sparql) {
                return List.of(
                        row("Q101", null, "Q900"),
                        row("Q101", "Q200", null),
                        row("Q102", null, "Q900"),
                        row("Q102", null, "Q901"),
                        row("Q102", "Q200", null));
            }
        }) {
            WikidataComputedFieldAcquisition.apply(model,
                    List.of(first, second, ancestor), plan, client,
                    domain.runtime.GenerationLog.NOOP);
        }

        assertEquals(2L, ancestor.get("inheritedHolderCount"),
                "one holder occupying two descendants must count once at the ancestor");
        assertEquals(0L, first.get("inheritedHolderCount"));
        assertEquals(0L, second.get("inheritedHolderCount"));
    }

    @Test void aFailedComputedFieldDoesNotPreventTheNextFieldFromRunning()
            throws Exception {
        var model = new domain.config.GeneratedProjectModel();
        var position = new domain.config.GeneratedClassModel("Position");
        position.addField("sitelinkCount", domain.datasource.schema.FieldType.NUMBER,
                domain.config.FieldCardinality.SINGLE);
        position.addField("holderCount", domain.datasource.schema.FieldType.NUMBER,
                domain.config.FieldCardinality.SINGLE);
        model.rootClass(position);
        var bindings = List.of(
                new domain.datasource.api.SourceBinding(
                        domain.datasource.api.SourceBindingTarget.fieldValue("Position",
                                "sitelinkCount",
                                domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE),
                        new domain.datasource.api.SourceRecipe("wikidata", "sitelink-count",
                                Map.of())),
                new domain.datasource.api.SourceBinding(
                        domain.datasource.api.SourceBindingTarget.fieldValue("Position",
                                "holderCount",
                                domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE),
                        new domain.datasource.api.SourceRecipe("wikidata",
                                "incoming-relation-count", Map.of("property", "P39"))));
        var plan = domain.datasource.api.SourceExecutionPlan.compile(
                bindings, domain.datasource.Datasources.standard());
        var object = new domain.runtime.WikidataDynamicObject("Q1", "one");
        object.type("Position");

        try (var client = new wikidata.WikidataSparqlClient("test") {
            @Override public List<wikidata.WikidataBinding> query(String sparql) {
                if (sparql.contains("wikibase:sitelinks")) {
                    throw new IllegalStateException("sitelinks unavailable");
                }
                return List.of(new wikidata.WikidataBinding(Map.of(
                        "entity", "http://www.wikidata.org/entity/Q1", "count", "7")));
            }
        }) {
            assertThrows(java.io.IOException.class,
                    () -> WikidataComputedFieldAcquisition.apply(model, List.of(object),
                            plan, client, domain.runtime.GenerationLog.NOOP));
        }
        assertEquals(7L, object.get("holderCount"),
                "holderCount must run even when the preceding sitelink field fails");
    }

    @Test void batchesUseTheSparqlClientsConfiguredParallelism() throws Exception {
        var model = new domain.config.GeneratedProjectModel();
        var position = new domain.config.GeneratedClassModel("Position");
        position.addField("holderCount", domain.datasource.schema.FieldType.NUMBER,
                domain.config.FieldCardinality.SINGLE);
        model.rootClass(position);
        var binding = new domain.datasource.api.SourceBinding(
                domain.datasource.api.SourceBindingTarget.fieldValue("Position", "holderCount",
                        domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new domain.datasource.api.SourceRecipe("wikidata", "incoming-relation-count",
                        Map.of("property", "P39")));
        var plan = domain.datasource.api.SourceExecutionPlan.compile(
                List.of(binding), domain.datasource.Datasources.standard());
        List<domain.runtime.WikidataDynamicObject> objects =
                new java.util.ArrayList<>();
        for (int i = 1; i <= 100; i++) {
            var object = new domain.runtime.WikidataDynamicObject("Q" + i, "Q" + i);
            object.type("Position");
            objects.add(object);
        }
        var entered = new java.util.concurrent.CountDownLatch(2);
        var active = new java.util.concurrent.atomic.AtomicInteger();
        var maximum = new java.util.concurrent.atomic.AtomicInteger();

        try (var client = new wikidata.WikidataSparqlClient("test", 2) {
            @Override public List<wikidata.WikidataBinding> query(String sparql)
                    throws Exception {
                int now = active.incrementAndGet();
                maximum.accumulateAndGet(now, Math::max);
                entered.countDown();
                entered.await(2, java.util.concurrent.TimeUnit.SECONDS);
                active.decrementAndGet();
                return List.of();
            }
        }) {
            WikidataComputedFieldAcquisition.apply(model, objects, plan, client,
                    domain.runtime.GenerationLog.NOOP);
        }
        assertEquals(2, maximum.get(), "the two 50-QID batches should overlap");
    }

    private static domain.runtime.WikidataDynamicObject position(String qid) {
        var object = new domain.runtime.WikidataDynamicObject(qid, qid);
        object.type("Position");
        return object;
    }

    private static wikidata.WikidataBinding row(
            String descendant, String ancestor, String source) {
        Map<String, String> values = new java.util.LinkedHashMap<>();
        values.put("descendant", "http://www.wikidata.org/entity/" + descendant);
        if (ancestor != null) {
            values.put("entity", "http://www.wikidata.org/entity/" + ancestor);
        }
        if (source != null) {
            values.put("source", "http://www.wikidata.org/entity/" + source);
        }
        return new wikidata.WikidataBinding(values);
    }
}
