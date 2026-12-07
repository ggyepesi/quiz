package domain.build;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.ModelSourceExecutionPlan;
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
import wikidata.api.ApiHttpException;
import wikidata.api.FactDemand;
import wikidata.api.WikidataApiClient;
import work.CancellationToken;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikidataComputedFieldAcquisitionTest {

    @Test void theNewestDatedQuantityWinsWithinTheBestWikidataRank() throws Exception {
        var model = datedQuantityModel();
        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(model, Datasources.standard());
        var dated = country("Q1");
        var undated = country("Q2");
        var empty = country("Q3");
        empty.put("population", 25L);
        var demand = GenerationFactDemandPlan.compile(model, plan).forClass("Country");
        assertTrue(demand.stream().anyMatch(need -> need.propertyPids().contains("P1082")));

        var api = new WikidataApiClient("test") {
            @Override protected JsonNode getEntitiesBatch(List<String> qids, boolean withClaims)
                    throws IOException {
                assertEquals(List.of("Q1", "Q2", "Q3"), qids);
                assertTrue(withClaims);
                return new ObjectMapper().readTree("""
                        {"entities":{
                          "Q1":{"id":"Q1","claims":{"P1082":[%s]}},
                          "Q2":{"id":"Q2","claims":{"P1082":[%s]}},
                          "Q3":{"id":"Q3","claims":{}}
                        }}
                        """.formatted(String.join(",",
                                quantityClaim(400, "preferred", ""),
                                quantityClaim(100, "preferred", "2020"),
                                quantityClaim(200, "preferred", "2024"),
                                quantityClaim(300, "normal", "2025"),
                                quantityClaim(500, "deprecated", "2026")),
                                quantityClaim(60, "normal", "")));
            }
        };
        var pool = List.of(dated, undated, empty);
        var result = ExternalSourceAcquisition.applySelected(model, pool, pool,
                plan.fieldValues("Country", "population"), StandardExternalSourceFamilies.services(null, api),
                GenerationLog.NOOP, new CancellationToken());

        assertTrue(result.complete(), result.summary());
        assertEquals(200L, dated.get("population"));
        assertEquals("P1082", dated.capturedFieldSource().propertyId());
        assertEquals(60L, undated.get("population"));
        assertNull(empty.get("population"));
        assertTrue(empty.capturedFieldAnswered());
    }

    @Test void populationAcquisitionFailurePreservesThePreviousNumber() throws Exception {
        var model = datedQuantityModel();
        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(model, Datasources.standard());
        var target = country("Q1");
        target.put("population", 25L);
        var api = new WikidataApiClient("test") {
            @Override protected JsonNode getEntitiesBatch(List<String> qids, boolean withClaims) throws Exception {
                throw new ApiHttpException(403, -1, "Wikidata unavailable", null);
            }
        };
        var result = ExternalSourceAcquisition.applySelected(model, List.of(target), List.of(target),
                plan.fieldValues("Country", "population"), StandardExternalSourceFamilies.services(null, api),
                GenerationLog.NOOP, new CancellationToken());

        assertFalse(result.complete());
        assertTrue(result.failures().stream().anyMatch(failure -> failure.contains("Q1")),
                result.failures().toString());
        assertEquals(25L, target.get("population"));
        assertFalse(target.capturedFieldAnswered());
    }

    private static GeneratedProjectModel datedQuantityModel() {
        var model = new GeneratedProjectModel();
        var country = new GeneratedClassModel("Country");
        model.rootClass(country);
        var field = country.addField("population", FieldType.NUMBER, FieldCardinality.SINGLE);
        FieldSourceBindings.put(field, new SourceBinding(
                SourceBindingTarget.fieldValue(country.className(), field.name(), SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe(WikidataDatasourceProvider.ID, WikidataDatasourceProvider.LATEST_DATED_QUANTITY,
                        Map.of("property", "P1082", WikidataDatasourceProvider.DATE_QUALIFIER, "P580"))));
        return model;
    }

    private static WikidataDynamicObject country(String qid) {
        var instance = new WikidataDynamicObject(qid, "Country " + qid);
        instance.type("Country");
        instance.captureFieldSource("population");
        return instance;
    }

    private static String quantityClaim(int amount, String rank, String year) {
        String qualifiers = year.isEmpty() ? "{}" : """
                {"P580":[{"datavalue":{"type":"time","value":{
                   "time":"+%s-00-00T00:00:00Z","precision":9}}}]}
                """.formatted(year);
        return """
                {"rank":"%s","mainsnak":{"snaktype":"value","datavalue":{
                    "type":"quantity","value":{"amount":"+%s","unit":"1"}}},"qualifiers":%s}
                """.formatted(rank, amount, qualifiers);
    }

    @Test void localizedNamesOnAnInheritedFieldReuseTheRootEntityBatch() throws Exception {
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

        AtomicInteger requests = new AtomicInteger();
        var api = new WikidataApiClient("test") {
            @Override protected JsonNode getEntitiesBatch(List<String> qids, boolean withClaims)
                    throws IOException {
                assertEquals(List.of("Q1", "Q2"), qids);
                assertTrue(withClaims, "the labels should ride the existing claims request");
                requests.incrementAndGet();
                return new ObjectMapper().readTree("""
                        {"entities":{
                          "Q1":{"id":"Q1","claims":{},"labels":{
                            "en":{"value":"European beech"},"hu":{"value":"bükk"}}},
                          "Q2":{"id":"Q2","claims":{},"labels":{
                            "en":{"value":"Beech family"},"mul":{"value":"Fagaceae"}}}}}
                        """);
            }
        };
        var demand = GenerationFactDemandPlan.compile(model, plan).forClass("Tree");
        assertEquals(Set.of("en", "hu"), FactDemand.labelLanguages(demand));
        api.getEntities(List.of("Q1", "Q2"), List.of("P105"), Set.of(FactDemand.EntityMetadata.LABEL),
                FactDemand.labelLanguages(demand), (title, url, summary) ->
                        assertTrue(url.contains("languages=en|mul|hu"), url));
        var result = ExternalSourceAcquisition.applySelected(model, List.of(beech, family),
                List.of(beech, family), plan, StandardExternalSourceFamilies.services(null, api),
                GenerationLog.NOOP, new CancellationToken());

        assertTrue(result.complete(), result.summary());
        assertEquals(1, requests.get());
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
        var client = new WikidataApiClient("test") {
            @Override protected JsonNode getEntitiesBatch(List<String> qids, boolean withClaims)
                    throws Exception {
                if (unavailable.get()) throw new ApiHttpException(403, -1, "Wikidata unavailable", null);
                return new ObjectMapper().readTree("""
                        {"entities":{"Q1":{"id":"Q1","labels":{"en":{"value":"Fallback"}}}}}
                        """);
            }
        };
        var failure = assertThrows(IOException.class, () -> WikidataComputedFieldAcquisition.apply(
                model, List.of(member), plan, null, client, GenerationLog.NOOP, new CancellationToken(), List.of(member)));
        assertTrue(failure.getMessage().contains("Q1"), failure.getMessage());
        assertEquals("Previously saved name", member.get(field.name()));
        assertEquals(previousSource, member.capturedFieldSource());
        assertFalse(member.capturedFieldAnswered());

        unavailable.set(false);
        WikidataComputedFieldAcquisition.apply(model, List.of(member), plan, null, client,
                GenerationLog.NOOP, new CancellationToken(), List.of(member));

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
