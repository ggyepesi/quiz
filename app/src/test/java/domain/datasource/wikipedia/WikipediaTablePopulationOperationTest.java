package domain.datasource.wikipedia;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.build.GenerationPipeline;
import domain.build.GenerationRun;
import domain.build.PopulationSourceExecution;
import domain.build.RunSteps;
import domain.compile.transform.PoolCopy;
import domain.compile.transform.ProductCompiler;
import domain.config.EntityBound;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.EntityRef;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.SourceRecipe;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.execution.GraphDiscoveryExecutor;
import domain.datasource.graph.store.GraphAdjacencyCoverage;
import domain.datasource.graph.store.GraphAdjacencyDemand;
import domain.datasource.graph.store.GraphEdge;
import domain.datasource.graph.store.InMemoryGraphStore;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.provenance.InstanceSources;
import domain.transform.app.ViewableToWdo;
import objectview.Viewable;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikipedia.WikipediaArticleClient;
import work.LogKind;
import work.LogNode;
import work.Query;
import work.QueryContext;
import work.WorkflowRecorder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class WikipediaTablePopulationOperationTest {
    private static final String TITLE = "List of trees and shrubs by taxonomic family";
    private static final String BUNYA = "Araucaria bidwillii";
    private static final EntityRef BUNYA_QID = EntityRef.wikidata("Q782275");
    private static final EntityRef GENUS = EntityRef.wikidata("Q181218");
    private static final EntityRef VASCULAR_PLANTS = EntityRef.wikidata("Q27133");
    private static final EntityRef SPECIES = EntityRef.wikidata("Q7432");

    @Test void countriesAdmitsSomalilandFromAnUnscopedHeaderInTheNameColumn() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/countries/countries.model.json"));
        var recipe = ModelSourceExecutionPlan.compileStored(model, Datasources.standard())
                .steps(SourceBindingTarget.additionalClassPopulation("Country")).stream()
                .map(SourceExecutionPlan.Step::recipe)
                .filter(binding -> binding.parameter("article").equals("List of states with limited recognition"))
                .findFirst().orElseThrow();
        var expected = Map.of("Abkhazia", "Q31354462", "Northern Cyprus", "Q23681", "Somaliland", "Q34754",
                "South Ossetia", "Q23427", "Transnistria", "Q907112");
        var operation = new WikipediaTablePopulationOperation(new WikipediaArticleClient(uri -> page("""
                <h2>United Nations non-member states</h2>
                <table class="wikitable">
                  <caption>Non-UN member states recognised by at least one UN member state</caption>
                  <tr><th>Name</th><th scope="col">Other claimants</th></tr>
                  <tr><th scope="row"><a href="/wiki/Abkhazia">Abkhazia</a></th><td>Georgia</td></tr>
                  <tr><th scope="row"><a href="/wiki/Northern_Cyprus">Northern Cyprus</a></th><td>Cyprus</td></tr>
                  <tr><th scope="row"><a href="/wiki/Sahrawi_Arab_Democratic_Republic">SADR</a></th>
                      <td><a href="/wiki/Western_Sahara">Western Sahara</a></td></tr>
                  <tr><th><a href="/wiki/Somaliland">Somaliland</a></th><td>Somalia</td></tr>
                  <tr><th scope="row"><a href="/wiki/South_Ossetia">South Ossetia</a></th><td>Georgia</td></tr>
                  <tr><th scope="row"><a href="/wiki/Taiwan">Taiwan</a></th><td>China</td></tr>
                </table>
                <table class="wikitable">
                  <caption>Non-UN member states recognised only by other non-UN member states</caption>
                  <tr><th scope="col">Name</th><th scope="col">Other claimants</th></tr>
                  <tr><th scope="row"><a href="/wiki/Transnistria">Transnistria</a></th><td>Moldova</td></tr>
                </table>
                """)), titles -> new Query<>() {
            @Override public String purpose() { return "Resolve fixture links"; }
            @Override public String skeleton() { return "Fixture titles"; }
            @Override public Map<String, String> parameters() { return Map.of(); }
            @Override public int rowCount(Map<String, String> result) { return result.size(); }

            @Override public Map<String, String> execute(QueryContext context) {
                assertEquals(List.of("Abkhazia", "Northern Cyprus", "Somaliland", "South Ossetia", "Transnistria"),
                        List.copyOf(titles));
                return expected;
            }
        });

        var result = operation.acquisition(recipe).query().execute(new QueryContext());
        assertEquals(List.of("Q31354462", "Q23681", "Q34754", "Q23427", "Q907112").stream()
                .map(EntityRef::wikidata).toList(), result.members());
        assertTrue(result.unresolvedSourceRecords().isEmpty());
    }

    @Test void filtersRowsUsingAnExactCellValueEvenWhenItSpansSeveralRows() throws Exception {
        var operation = new WikipediaTablePopulationOperation(new WikipediaArticleClient(uri -> page("""
                <h2>Entries</h2>
                <table class="wikitable">
                <tr><th scope="col">Name</th><th scope="col">Status</th></tr>
                <tr><th scope="row"><a href="/wiki/First">First</a></th><td rowspan="2">Current</td></tr>
                <tr><th scope="row"><a href="/wiki/Second">Second</a></th></tr>
                <tr><th scope="row"><a href="/wiki/Third">Third</a></th><td>Formerly current</td></tr>
                </table>
                """)), requested -> new Query<>() {
            @Override public String purpose() { return "Resolve fixture links"; }
            @Override public String skeleton() { return "Fixture titles"; }
            @Override public Map<String, String> parameters() { return Map.of(); }
            @Override public int rowCount(Map<String, String> result) { return result.size(); }
            @Override public Map<String, String> execute(QueryContext context) throws Exception {
                assertEquals(List.of("First", "Second"), List.copyOf(requested));
                return context.step("Resolve fixture links", "", skeleton(), parameters(),
                        step -> Map.of("First", "Q1", "Second", "Q2"));
            }
        });
        var recipe = new SourceRecipe("wikipedia", WikipediaTablePopulationOperation.ID, Map.of(
                "article", "Roster", "column", "Name", "filterColumn", "Status", "filterValues", "current"));
        var root = new LogNode(LogKind.WORKFLOW, "Build Countries");
        var recorder = new WorkflowRecorder(root);
        var progress = new ArrayList<String>();
        recorder.setListener((log, added, terminal) -> log.steps().forEach(step -> progress.add(step.summary())));
        var population = operation.acquisition(recipe).query()
                .execute(new QueryContext().withRecorder(recorder));
        assertEquals(List.of(EntityRef.wikidata("Q1"), EntityRef.wikidata("Q2")), population.members());
        assertTrue(population.unresolvedSourceRecords().isEmpty());
        var table = root.steps().iterator().next();
        assertEquals("Read the Name column in Roster", table.title());
        assertEquals(List.of("Read Wikipedia (English) page — Roster", "Resolve fixture links"),
                table.steps().stream().map(LogNode::title).toList());
        assertTrue(progress.contains("1 of 2 — Read the Wikipedia article"));
        assertTrue(progress.contains("2 of 2 — Resolve 2 linked articles"));
        assertEquals("2 of 2 linked articles resolved", table.summary());
    }

    @Test void filtersByLinkedArticleOrExcludedCellTextAcrossWrappedHeaders() throws Exception {
        var requested = new ArrayList<String>();
        var operation = new WikipediaTablePopulationOperation(new WikipediaArticleClient(uri -> page("""
                <table class="wikitable">
                <tr><th>Common<br>name</th><th>Code</th></tr>
                <tr><td><a href="/wiki/First">First country</a><sup>[1]</sup></td><td>AA</td></tr>
                <tr><td><a href="/wiki/Name_in_the_standard">Second country</a></td><td>BB</td></tr>
                <tr><td><a href="/wiki/Category_explainer">Other territories</a></td></tr>
                </table>
                """)), titles -> {
            requested.addAll(titles);
            return resolvedFixtureLinks();
        });
        var byCode = new SourceRecipe("wikipedia", operation.id(), Map.of(
                "article", TITLE, "column", "Common name", "filterColumn", "Code",
                "filterComparison", "Exclude cell text", "filterValues", "BB"));
        var byTitle = new SourceRecipe("wikipedia", operation.id(), Map.of(
                "article", TITLE, "column", "Common name", "filterColumn", "Common name",
                "filterComparison", "Linked article title", "filterValues", "First"));
        for (var recipe : List.of(byCode, byTitle)) {
            var population = operation.acquisition(recipe).query().execute(new QueryContext());
            assertEquals(List.of(EntityRef.wikidata("Q1")), population.members());
        }
        assertEquals(List.of("First", "First"), requested);
    }

    @Test void additionalRecipesMergeIdentityAndKeepBothCitations() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/countries/countries.model.json"));
        var country = model.rootClass();
        var target = SourceBindingTarget.additionalClassPopulation(country.className());
        var operation = new WikipediaTablePopulationOperation(new WikipediaArticleClient(uri ->
                page(uri.toString().contains("First%20roster") ? 123 : 456, """
                        <table class="wikitable"><tr><th>Names</th></tr>
                        <tr><td><a href="/wiki/First">First</a></td></tr>
                        </table>
                        """)), titles -> resolvedFixtureLinks());
        var plan = SourceExecutionPlan.compile(List.of("First roster", "Second roster").stream().map(title ->
                new SourceBinding(target, new SourceRecipe("wikipedia", operation.id(),
                        Map.of("article", title, "column", "Names")))).toList(), tableRegistry(operation));
        var pipeline = new GenerationPipeline();
        var additional = PopulationSourceExecution.additionalPopulation(country, plan, () -> pipeline.plan(model),
                new QueryContext(), GenerationLog.NOOP);
        assertEquals(1, additional.plans().size());
        assertEquals(Set.of("Q1"), additional.plans().getFirst().includedQids());
        assertEquals(List.of("https://en.wikipedia.org/wiki/Special:PermanentLink/123#:~:text=First",
                        "https://en.wikipedia.org/wiki/Special:PermanentLink/456#:~:text=First"),
                additional.sources().get(EntityRef.wikidata("Q1")).stream()
                        .map(source -> source.url()).toList());
    }

    @Test
    void theShippedSecondSourceSuppliesBunyaToTheExistingTreeHierarchy(@TempDir File directory) throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/trees/trees.model.json"));
        var tree = model.findClass("Tree");
        var target = SourceBindingTarget.additionalClassPopulation(tree.className());
        var binding = tree.sourceBindings().stream().filter(source -> source.target().equals(target))
                .findFirst().orElseThrow();
        var filename = new ArrayList<String>();
        var titles = new ArrayList<String>();
        var operation = new WikipediaTablePopulationOperation(new WikipediaArticleClient(uri -> {
            filename.add(uri.toString());
            return page("""
                    <h2>Gymnosperms</h2>
                    <table class="wikitable">
                    <caption>Conifer species</caption>
                    <tr><th>Scientific name</th><th>Common name</th><th>Family</th></tr>
                    <tr><th colspan="3"><a href="/wiki/Araucaria">Araucaria</a></th></tr>
                    <tr><th scope="row"><a href="/wiki/Araucaria_bidwillii">Araucaria bidwillii</a></th>
                        <td>bunya-bunya</td><td><a href="/wiki/Araucariaceae">Araucariaceae</a></td></tr>
                    <tr><td><a href="/wiki/Araucaria_bidwillii">Araucaria bidwillii</a></td>
                        <td>bunya pine</td><td><a href="/wiki/Araucariaceae">Araucariaceae</a></td></tr>
                    </table>
                    <h2>Angiosperms</h2>
                    <table class="wikitable">
                    <tr><th>Scientific name</th><th>Common name</th></tr>
                    <tr><td><a href="/wiki/Unresolved_tree">Unresolved tree</a></td><td>Tree</td></tr>
                    </table>
                    """);
        }), requested -> {
            titles.addAll(requested);
            return new Query<>() {
                @Override public String purpose() { return "Resolve fixture links"; }
                @Override public String skeleton() { return "Fixture titles"; }
                @Override public Map<String, String> parameters() { return Map.of(); }
                @Override public int rowCount(Map<String, String> result) { return result.size(); }
                @Override public Map<String, String> execute(QueryContext context) {
                    return Map.of(BUNYA, BUNYA_QID.id());
                }
            };
        });
        var plan = SourceExecutionPlan.compile(List.of(binding), tableRegistry(operation));
        assertEquals("Q10884", tree.membership().qids().getFirst());
        var pipeline = new GenerationPipeline();
        var log = new ArrayList<String>();
        var additional = PopulationSourceExecution.additionalPopulation(tree, plan,
                () -> pipeline.plan(model), new QueryContext(), GenerationLog.of(log::add));
        assertEquals(1, filename.size());
        assertTrue(filename.getFirst().contains("List%20of%20trees%20and%20shrubs%20by%20taxonomic%20family"));
        assertEquals(List.of(BUNYA, "Unresolved tree"), titles);
        assertTrue(log.stream().anyMatch(line -> line.contains("Unresolved tree")));
        assertEquals(1, additional.plans().size());
        var root = additional.plans().getFirst();
        assertEquals(Set.of(BUNYA_QID.id()), root.includedQids());
        assertTrue(root.sourceQid().isBlank());
        assertTrue(root.includedFields().stream().anyMatch(field ->
                field.fieldName().equals("scientificName") && !field.optional()));

        var seeded = model.copy();
        seeded.rootClass().membership(EntityBound.unbounded());
        seeded.rootClass().seedQids().add(GENUS.id());
        assertEquals(Set.of(BUNYA_QID.id()), PopulationSourceExecution.additionalPopulation(
                seeded.rootClass(), plan, () -> pipeline.plan(seeded), new QueryContext(), null)
                .plans().getFirst().includedQids(), "The primary seed list must not restrict the additional source");
        seeded.rootClass().instanceMapping().allowedQids().add(GENUS.id());
        assertTrue(PopulationSourceExecution.additionalPopulation(seeded.rootClass(), plan,
                () -> pipeline.plan(seeded), new QueryContext(), null).plans().isEmpty(),
                "The class's explicit allowed QIDs still apply");

        var hierarchy = model.rootClass().populationHierarchy().configurationFor(model, model.rootClass());
        assertEquals(List.of(VASCULAR_PLANTS), hierarchy.hierarchyScope().roots());
        assertEquals(List.of(SPECIES), hierarchy.hierarchyScope().limits());
        assertEquals(2, hierarchy.hierarchyScope().depth());
        var facts = List.of(new GraphEdge(BUNYA_QID, new GraphRelation("wikidata", "P171"), GENUS, ""),
                new GraphEdge(GENUS, new GraphRelation("wikidata", "P171"), VASCULAR_PLANTS, ""),
                new GraphEdge(BUNYA_QID, new GraphRelation("wikidata", "P105"), SPECIES, ""));
        try (var store = new InMemoryGraphStore()) {
            var result = GraphDiscoveryExecutor.execute(store, hierarchy,
                    root.includedQids().stream().map(EntityRef::wikidata).toList(), (local, demand) -> {
                        for (var candidate : demand.nodes()) {
                            local.commitAdjacency(new GraphAdjacencyDemand(List.of(candidate),
                                            demand.relation(), demand.direction()),
                                    facts.stream().filter(fact -> fact.source().equals(candidate)
                                            && fact.relation().equals(demand.relation())).toList(),
                                    GraphAdjacencyCoverage.COMPLETE);
                        }
                    });
            assertEquals(List.of(BUNYA_QID), result.nodes().getFirst().accepted());
            assertFalse(result.nodes().getFirst().rejected().contains(BUNYA_QID));
        }

        var bunya = new WikidataDynamicObject(BUNYA_QID.id(), BUNYA);
        bunya.type("Tree");
        bunya.put("scientificName", BUNYA);
        var wikidataOnly = new WikidataDynamicObject("Q1", "Wikidata candidate");
        wikidataOnly.type("Tree");
        wikidataOnly.put("scientificName", "Wikidata candidate");
        var members = List.of(bunya, wikidataOnly);
        PopulationSourceExecution.retainSources(members, additional.sources());
        assertEquals(1, bunya.populationSources().size(), "Rows of the same table produce one citation");
        assertTrue(wikidataOnly.populationSources().isEmpty());

        var store = new WikidataDynamicObjectJsonStore();
        var snapshot = new File(directory, "trees.snapshot.json");
        store.saveWithFieldGraph(PoolCopy.deepCopy(members), snapshot, model);
        var loaded = new ArrayList<>(store.loadAllWithFieldGraph(snapshot).objects());
        ProductCompiler.compile(model, loaded);
        assertSources(loaded);
        assertEquals(bunya.populationSources(), ViewableToWdo.pool(loaded).stream()
                .filter(value -> BUNYA_QID.id().equals(value.qid())).findFirst().orElseThrow().populationSources());
        var previous = new GenerationRun(model, 1, null, loaded, null, List.of());
        var remapped = pipeline.remap(previous, model, GenerationLog.NOOP, RunSteps.SILENT);
        try (var runtime = remapped.runtime()) {
            assertSources(remapped.instances());
        }
    }

    private static void assertSources(List<? extends Viewable> instances) {
        var tree = instances.stream().filter(value -> BUNYA_QID.id().equals(value.getIdentifier()))
                .findFirst().orElseThrow();
        var sources = assertInstanceOf(List.class, FieldSet.of(tree).read(InstanceSources.FIELD));
        var captions = new java.util.ArrayList<LinkedTextSequence>();
        for (Object value : sources) {
            FieldSet fields = FieldSet.of(assertInstanceOf(InstanceSources.Entry.class, value));
            captions.add(assertInstanceOf(LinkedTextSequence.class, fields.read(fields.displayField().name())));
        }
        assertTrue(captions.stream().anyMatch(caption -> caption.urls().contains(
                "https://www.wikidata.org/wiki/Q782275")));
        assertEquals(List.of("https://en.wikipedia.org/wiki/Special:PermanentLink/123#:~:text=Conifer%20species"),
                captions.stream().filter(caption -> caption.text().startsWith("Found in Wikipedia"))
                        .flatMap(caption -> caption.urls().stream()).toList());
        var other = instances.stream().filter(value -> "Q1".equals(value.getIdentifier())).findFirst().orElseThrow();
        var otherSources = assertInstanceOf(List.class, FieldSet.of(other).read(InstanceSources.FIELD));
        assertFalse(otherSources.stream().anyMatch(value -> ((Viewable) value).getDisplayName().startsWith("Found in Wikipedia")));
    }

    @Test
    void aMissingColumnStopsAcquisitionInsteadOfReturningAnEmptyPopulation() throws Exception {
        var operation = new WikipediaTablePopulationOperation(
                new WikipediaArticleClient(uri -> page("<p>The table was removed.</p>")),
                titles -> { throw new AssertionError("There are no links to resolve."); });
        var recipe = new SourceRecipe("wikipedia", operation.id(),
                Map.of("article", TITLE, "column", "Scientific name"));
        var error = assertThrows(IOException.class,
                () -> operation.acquisition(recipe).query().execute(new QueryContext()));
        assertTrue(error.getMessage().contains("no table column named Scientific name"));
    }

    private static Query<Map<String, String>> resolvedFixtureLinks() {
        return new Query<>() {
            @Override public String purpose() { return "Resolve fixture links"; }
            @Override public String skeleton() { return "Fixture titles"; }
            @Override public Map<String, String> parameters() { return Map.of(); }
            @Override public int rowCount(Map<String, String> result) { return result.size(); }
            @Override public Map<String, String> execute(QueryContext context) { return Map.of("First", "Q1"); }
        };
    }

    private static DatasourceRegistry tableRegistry(WikipediaTablePopulationOperation operation) {
        return new DatasourceRegistry(List.of(new DatasourceProvider() {
            @Override public String id() { return "wikipedia"; }
            @Override public String displayName() { return "Wikipedia"; }
            @Override public List<DatasourceOperation> operations() { return List.of(operation); }
        }));
    }

    private static String page(String html) throws Exception {
        return page(123, html);
    }

    private static String page(int revision, String html) throws Exception {
        return new ObjectMapper().writeValueAsString(Map.of("parse",
                Map.of("title", TITLE, "text", html, "revid", revision)));
    }
}
