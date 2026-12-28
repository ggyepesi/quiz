package domain.runtime;

import batch.BatchPolicy;
import domain.build.PopulationSourceExecution;
import domain.compile.rule.RuleEdge;
import domain.compile.rule.RuleIncludedField;
import domain.compile.rule.RuleNode;
import domain.config.GeneratedClassModel;
import domain.config.ParentRankLimit;
import domain.config.RuleDirection;
import domain.datasource.Datasources;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.SourceRecipe;
import domain.datasource.wikidata.CatalogueReferenceFallback;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.provenance.InstanceSources;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.FakeWikidataApiClient;

import java.net.http.HttpTimeoutException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A batch can share candidate discovery without sharing the parents' limits or
 * reading the details of discarded candidates. */
class RuleTreeExtractorParentRankLimitsTest {
    @Test void orderedSavedCandidatesUseTheirInputOrderForWorkLimits() throws Exception {
        var parent = rule();
        PopulationSourceExecution.applyExact(parent, List.of("Q22", "Q11", "Q44"));
        parent.orderedExplicitPopulation(true);
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) {
                if (!query.contains("VALUES ?parent")) return List.of(root("Q44"), root("Q11"), root("Q22"));
                return List.of(child("Q22", "Q301", 2), child("Q22", "Q302", 8), child("Q22", "Q303", 5),
                        child("Q11", "Q201", 2), child("Q11", "Q202", 8), child("Q11", "Q203", 3),
                        child("Q44", "Q101", 1), child("Q44", "Q103", 9));
            }
        }) {
            var extractor = new RuleTreeExtractor(client).api(new FakeWikidataApiClient()).deferLabels(true);
            var roots = extractor.load(parent, 1);
            assertEquals(List.of("Q22", "Q11", "Q44"), roots.stream().map(WikidataDynamicObject::qid).toList());
            assertEquals(List.of("Q302", "Q303", "Q301"), links(roots.get(0)));
            assertEquals(List.of("Q202", "Q203"), links(roots.get(1)));
            assertEquals(List.of("Q103"), links(roots.get(2)));
        }
    }

    @Test void separateCatalogueBatchesCompeteInTheSameRankingAndKeepTheSource(@TempDir Path temp) throws Exception {
        var parent = ruleWithCatalogueFallback();
        var candidateQueries = new ConcurrentLinkedQueue<String>();
        String catalogueRecord = "http://example.org/works/verified";
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) {
                if (!query.contains("VALUES ?parent")) return List.of(root("Q11"), root("Q44"), root("Q22"));
                candidateQueries.add(query);
                assertTrue(query.contains("VALUES ?parent { wd:Q11 wd:Q44 wd:Q22 }"), query);
                if (query.contains("prov:wasDerivedFrom")) {
                    assertTrue(query.contains("FILTER NOT EXISTS { ?value_article schema:about ?value"), query);
                    var work = catalogueChild("Q11", "Q201", 10, "https://example.org/works/first");
                    return List.of(work, work, catalogueChild("Q22", "Q301", 0, catalogueRecord),
                            catalogueChild("Q22", "Q302", 0, "https://example.org/works/below-limit"),
                            catalogueChild("Q44", "Q104", 1, "https://example.org/works/last"));
                }
                assertFalse(query.contains("OPTIONAL { ?value_article"), query);
                assertTrue(query.contains("?value_article schema:about ?value"), query);
                return List.of(child("Q11", "Q202", 8), child("Q11", "Q203", 2),
                        child("Q22", "Q303", 0), child("Q44", "Q101", 3));
            }
        }) {
            var extractor = new RuleTreeExtractor(client).api(new FakeWikidataApiClient()).deferLabels(true);
            var roots = extractor.load(parent, 1);
            assertEquals(2, candidateQueries.size());
            assertEquals(1, candidateQueries.stream().filter(query -> query.contains("prov:wasDerivedFrom")).count());
            assertEquals(List.of("Q201", "Q202", "Q203"), links(roots.get(0)));
            assertEquals(List.of("Q101", "Q104"), links(roots.get(1)));
            assertEquals(List.of("Q301"), links(roots.get(2)));
            var snapshot = temp.resolve("works.snapshot.json").toFile();
            var store = new WikidataDynamicObjectJsonStore();
            store.save(roots, snapshot);
            var reopened = store.load(snapshot);
            var owner = reopened.stream().filter(value -> value.qid().equals("Q22")).findFirst().orElseThrow();
            assertEquals(List.of("Q301"), links(owner));
            var work = (WikidataDynamicObject) ((List<?>) owner.get("related")).getFirst();
            assertEquals(catalogueRecord, work.populationSources().getFirst().id());
            var origin = new WikidataDatasourceProvider().instanceFields().stream()
                    .filter(field -> field.name().equals(WikidataDatasourceProvider.SOURCE_FIELD))
                    .findFirst().orElseThrow();
            var catalogue = ((List<?>) origin.value(work)).stream().filter(InstanceSources.Entry.class::isInstance)
                    .map(InstanceSources.Entry.class::cast).findFirst().orElseThrow();
            var fields = FieldSet.of(catalogue);
            assertEquals(List.of("https://example.org/works/verified"),
                    ((LinkedTextSequence) fields.read(fields.displayField().name())).urls());
        }
    }

    @Test void aBatchKeepsTheRankedSliceForEachParentAndOnlyReadsThoseDetails() throws Exception {
        var parent = rule();
        var childrenQueries = new ArrayList<String>();
        var details = new ArrayList<String>();
        var api = new FakeWikidataApiClient() {
            @Override
            public Map<String, ApiEntity> getEntities(List<String> qids, List<String> claims, BatchLog log) {
                if (claims.contains("P186")) details.addAll(qids);
                return super.getEntities(qids, claims, log);
            }
        };
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) {
                if (query.contains("VALUES ?parent")) {
                    childrenQueries.add(query);
                    assertTrue(query.contains("VALUES ?parent { wd:Q44 wd:Q11 wd:Q22 }"), query);
                    assertFalse(query.contains("wdt:P186"), query);
                    return List.of(child("Q22", "Q301", 2), child("Q22", "Q302", 8),
                            child("Q11", "Q201", 2), child("Q11", "Q202", 8), child("Q11", "Q203", 3),
                            child("Q44", "Q101", 1), child("Q44", "Q103", 9),
                            child("Q44", "Q102", 9), child("Q44", "Q104", 3));
                }
                assertTrue(query.contains("ASC(STR(?value))"), query);
                if (query.contains("?rankMeasure >= 64")) return List.of(root("Q44"));
                assertTrue(query.contains("?rankMeasure < 64"), query);
                return List.of(root("Q11"), root("Q22"));
            }
        }) {
            var extractor = new RuleTreeExtractor(client).api(api).deferLabels(true);
            var roots = extractor.load(parent, 1);
            assertEquals(List.of("Q44", "Q11", "Q22"), roots.stream().map(WikidataDynamicObject::qid).toList());
            assertEquals(List.of("Q102", "Q103", "Q104"), links(roots.get(0)));
            assertEquals(List.of("Q202", "Q203"), links(roots.get(1)));
            assertEquals(List.of("Q302"), links(roots.get(2)));
            assertEquals(1, childrenQueries.size());
            assertEquals(Set.of("Q102", "Q103", "Q104", "Q202", "Q203", "Q302"), Set.copyOf(details));
            assertEquals(6, details.size());
        }
    }

    @Test void candidateBatchesApplyTheGlobalTieBreakAndRankBandsBeforeFetchingChildren() throws Exception {
        var parent = rule();
        parent.limit(3);
        parent.allowedTypeQids().add("Q5");
        parent.excludedQids().add("Q90");
        parent.includedQids().addAll(List.of("Q30", "Q40", "Q20", "Q10", "Q90"));
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) {
                if (query.contains("WHERE {") && query.contains("VALUES ?root")) {
                    assertTrue(query.contains("wd:Q5") && query.contains("NOT IN") && query.contains("wd:Q90"), query);
                    assertTrue(query.indexOf("VALUES ?value") < query.indexOf("VALUES ?root"), query);
                    if (query.contains("wd:Q30 wd:Q40")) return List.of(member("Q30", 5), member("Q40", 3));
                    if (query.contains("wd:Q20 wd:Q10")) return List.of(member("Q10", 8), member("Q20", 5));
                    return List.of();
                }
                assertTrue(query.contains("VALUES ?parent { wd:Q10 wd:Q20 wd:Q30 }"), query);
                return List.of(child("Q10", "Q101", 1), child("Q10", "Q102", 3), child("Q10", "Q103", 2),
                        child("Q20", "Q201", 1), child("Q20", "Q202", 3), child("Q20", "Q203", 2),
                        child("Q30", "Q301", 2), child("Q30", "Q302", 1));
            }
        }) {
            var extractor = new RuleTreeExtractor(client).api(new FakeWikidataApiClient()).deferLabels(true)
                    .memberFieldBatchSize(2);
            var roots = extractor.load(parent, 1);
            assertEquals(List.of("Q10", "Q20", "Q30"), roots.stream().map(WikidataDynamicObject::qid).toList());
            assertEquals(List.of("Q102", "Q103", "Q101"), links(roots.get(0)));
            assertEquals(List.of("Q202", "Q203"), links(roots.get(1)));
            assertEquals(List.of("Q301"), links(roots.get(2)));
        }
    }

    private static WikidataBinding member(String qid, int sitelinks) {
        return new WikidataBinding(Map.of("value", qid, "sitelinkCount", Integer.toString(sitelinks)));
    }

    @Test void additionalPopulationUsesTheLastBandAndKeepsExistingRankedLists() throws Exception {
        var plan = SourceExecutionPlan.compile(List.of(new SourceBinding(
                SourceBindingTarget.additionalClassPopulation("Parent"),
                new SourceRecipe("wikidata", "seed-list", Map.of("ids", "Q11,Q33")))),
                Datasources.standard());
        var additional = PopulationSourceExecution.additionalPopulation(new GeneratedClassModel("Parent"),
                plan, RuleTreeExtractorParentRankLimitsTest::rule, null, GenerationLog.NOOP);
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) {
                if (query.contains("VALUES ?parent { wd:Q33 }")) {
                    return List.of(child("Q33", "Q199", 2), child("Q33", "Q198", 9));
                }
                if (query.contains("VALUES ?parent")) {
                    assertFalse(query.contains("wd:Q33"), query);
                    return List.of(child("Q11", "Q101", 1), child("Q11", "Q103", 9),
                            child("Q11", "Q102", 9));
                }
                if (query.contains("VALUES ?value { wd:Q11 wd:Q33 }")) return List.of(root("Q11"), root("Q33"));
                return List.of(root("Q11"), root("Q22"), root("Q44"));
            }
        }) {
            var extractor = new RuleTreeExtractor(client).api(new FakeWikidataApiClient()).deferLabels(true);
            extractor.load(rule(), 1);
            var extra = extractor.load(additional.plans().getFirst(), 1);
            assertEquals(List.of("Q102", "Q103", "Q101"), links(extra.get(0)));
            assertEquals(List.of("Q198"), links(extra.get(1)));
        }
    }

    @Test void rerunningReplacesLinksAndClearsASuccessfulEmptyList() throws Exception {
        var rerun = new AtomicBoolean();
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) {
                if (!query.contains("VALUES ?parent")) return List.of(root("Q11"), root("Q22"), root("Q44"));
                if (rerun.get()) return List.of(child("Q11", "Q103", 1));
                return List.of(child("Q11", "Q101", 1), child("Q22", "Q102", 1));
            }
        }) {
            var extractor = new RuleTreeExtractor(client).api(new FakeWikidataApiClient()).deferLabels(true);
            var first = extractor.load(rule(), 1);
            assertEquals(List.of("Q101"), links(first.get(0)));
            assertEquals(List.of("Q102"), links(first.get(1)));
            rerun.set(true);
            var second = extractor.load(rule(), 1);
            assertEquals(List.of("Q103"), links(second.get(0)));
            assertEquals(List.of(), links(second.get(1)));
        }
    }

    @Test void aFailedCandidateBatchMakesTheResultPartialAndKeepsSuccessfulParents() throws Exception {
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) throws Exception {
                if (!query.contains("VALUES ?parent")) return List.of(root("Q11"), root("Q22"), root("Q44"));
                if (query.contains("wd:Q22")) throw new HttpTimeoutException("Candidate lookup timed out");
                if (query.contains("wd:Q11")) return List.of(child("Q11", "Q101", 1));
                return List.of(child("Q44", "Q104", 1));
            }
        }) {
            var extractor = new RuleTreeExtractor(client).api(new FakeWikidataApiClient()).deferLabels(true)
                    .batchPolicy(new BatchPolicy(1, 2, 0, false));
            var log = new StringBuffer();
            var roots = extractor.load(rule(), 1, GenerationLog.of(log::append));
            assertEquals(1, extractor.childQueryFailures());
            assertTrue(log.toString().contains("the result is PARTIAL for those parents"));
            assertEquals(List.of("Q101"), links(roots.get(0)));
            assertEquals(List.of("Q104"), links(roots.get(2)));
        }
    }

    @Test void aCatalogueFailureDoesNotPublishAnArticleOnlyRankingForThatParent() throws Exception {
        try (var client = new WikidataSparqlClient("test") {
            @Override public List<WikidataBinding> query(String query) throws Exception {
                if (!query.contains("VALUES ?parent")) return List.of(root("Q11"), root("Q22"), root("Q44"));
                if (query.contains("prov:wasDerivedFrom")) {
                    if (query.contains("wd:Q22")) throw new HttpTimeoutException("Catalogue lookup timed out");
                    return List.of();
                }
                return List.of(child("Q11", "Q101", 1), child("Q22", "Q102", 1), child("Q44", "Q104", 1));
            }
        }) {
            var extractor = new RuleTreeExtractor(client).api(new FakeWikidataApiClient()).deferLabels(true)
                    .batchPolicy(new BatchPolicy(1, 2, 0, false));
            var roots = extractor.load(ruleWithCatalogueFallback(), 1);
            assertEquals(1, extractor.childQueryFailures());
            assertEquals(List.of("Q101"), links(roots.get(0)));
            assertNull(roots.get(1).get("related"));
            assertEquals(List.of("Q104"), links(roots.get(2)));
        }
    }

    private static RuleNode ruleWithCatalogueFallback() {
        var parent = rule();
        var related = parent.edges().getFirst().childNode();
        related.requireSitelink(true);
        related.catalogueReferenceFallback(new CatalogueReferenceFallback("P31",
                List.of("http://example.org/works/", "https://example.org/works/")));
        return parent;
    }

    private static RuleNode rule() {
        var parent = new RuleNode("Parent", "parent");
        parent.sourceQid("Q5");
        parent.propertyPid("P31");
        parent.rankBySitelinks(true);
        parent.limit(3);
        var child = new RuleNode("Related", "related");
        child.propertyPid("P170");
        child.direction(RuleDirection.ITEM_TO_ROOT);
        child.limit(3);
        child.parentRankLimits(List.of(
                new ParentRankLimit(1, 3), new ParentRankLimit(2, 2), new ParentRankLimit(3, 1)));
        var material = new RuleIncludedField("material", "P186", "", RuleIncludedField.FieldKind.ENTITY, true);
        material.direction(RuleDirection.ROOT_TO_ITEM);
        child.addIncludedField(material);
        parent.addEdge(new RuleEdge("related", child));
        return parent;
    }

    private static WikidataBinding root(String id) {
        return new WikidataBinding(Map.of("value", id));
    }

    private static WikidataBinding child(String parent, String work, int sitelinks) {
        return new WikidataBinding(Map.of("parent", parent, "value", work,
                "sitelinks", Integer.toString(sitelinks)));
    }

    private static WikidataBinding catalogueChild(String parent, String work, int sitelinks, String record) {
        return new WikidataBinding(Map.of("parent", parent, "value", work,
                "sitelinks", Integer.toString(sitelinks), "catalogueRecord", record));
    }

    private static List<String> links(WikidataDynamicObject parent) {
        return ((List<?>) parent.get("related")).stream().map(WikidataDynamicObject.class::cast)
                .map(WikidataDynamicObject::qid).toList();
    }
}
