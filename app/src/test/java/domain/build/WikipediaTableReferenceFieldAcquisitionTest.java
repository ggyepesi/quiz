package domain.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import domain.compile.rule.RuleNode;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceRecipe;
import dataset.DomainStorage;
import domain.curation.ManualCuration;
import domain.curation.TableRecordCuration;
import domain.curation.TableRecordCuration.Record;
import domain.datasource.wikipedia.WikipediaPairRecordTable;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import objectview.field.FieldPath;
import objectview.plan.TypeShape;
import quiz.QuizInputs;
import quiz.graph.ConnectionRule;
import quiz.graph.SixDegreesPaths;
import quiz.web.ViewableHttpServer;
import quiz.web.ViewableJson;
import quiz.web.ViewableStore;
import quiz.web.sources.DomainModelSource;
import wikipedia.WikipediaArticleClient;
import work.CancellationToken;
import work.Query;
import work.QueryContext;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikipediaTableReferenceFieldAcquisitionTest {
    private static final String FAMILY = WikipediaTableReferenceFieldOperation.FAMILY;
    @TempDir File directory;

    @Test void theCountriesPlanFillsBothFieldsFromOneArticleWithoutCuration() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/countries/countries.model.json"));
        // A caller can still ask for the original reference collection without map details.
        var countryClass = model.findClass("Country");
        for (var field : countryClass.fields()) {
            var binding = FieldSourceBindings.binding(field, SourceBindingSlot.PRIMARY_FIELD_VALUE);
            if (!WikipediaTableReferenceFieldOperation.readsReferences(binding)) continue;
            var parameters = new java.util.LinkedHashMap<>(binding.recipe().parameters());
            for (var key : List.of(WikipediaTableReferenceFieldOperation.ENDPOINT_ITEM,
                    WikipediaTableReferenceFieldOperation.ENDPOINT_VALUE, WikipediaTableReferenceFieldOperation.RECORD_SOURCE,
                    WikipediaTableReferenceFieldOperation.RECORD_TABLES)) {
                parameters.remove(key);
            }
            field.cardinality(FieldCardinality.COLLECTION);
            field.mapKeyClassName("");
            field.entityClassName(countryClass.className());
            field.entityDeclarationId(countryClass.declarationId());
            FieldSourceBindings.put(field, new SourceBinding(binding.target(), new SourceRecipe(
                    binding.recipe().providerId(), binding.recipe().operationId(), parameters)));
        }
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var id = WikipediaTableReferenceFieldOperation.FAMILY;
        var specs = plan.steps().stream().filter(step -> step.prepared().familyId().equals(id))
                .map(step -> step.prepared().configuration(WikipediaTableReferenceFieldOperation.Spec.class)).toList();
        assertEquals(2, specs.size());
        assertTrue(StandardExternalSourceFamilies.create().require(id).configured(plan));
        var table = specs.getFirst().table();
        var body = """
                <h2>List</h2><table class="wikitable">
                <tr><th>%s</th><th>%s</th></tr>
                <tr><td><a href="/wiki/Austria">Austria</a></td><td><a href="/wiki/Germany">Germany</a></td></tr>
                <tr><td><a href="/wiki/Germany">Germany</a></td>
                <td><a href="/wiki/Austria">Austria</a> (L)<br><a href="/wiki/France">France</a> (L)</td></tr>
                <tr><td><a href="/wiki/France">France</a></td>
                <td><a href="/wiki/Germany">Germany</a> (L/M)<br>
                <a href="/wiki/United_Kingdom">United Kingdom</a> (M) (<a href="/wiki/Austria">note link</a>)<br>
                <a href="/wiki/Jersey">Jersey</a> (M)</td></tr>
                </table>
                """.formatted(table.ownerColumn(), table.valueColumn());
        var payload = new ObjectMapper().writeValueAsString(Map.of("parse",
                Map.of("title", table.article(), "text", body, "revid", 42)));
        var reads = new AtomicInteger();
        WikipediaArticleClient.Fetcher fetch = ignored -> {
            reads.incrementAndGet();
            return payload;
        };
        var services = SourceRuntimeServices.builder()
                .put(WikipediaDatasourceProvider.ID, WikipediaArticleClient.Fetcher.class, fetch).build();
        var titleReads = new AtomicInteger();
        var family = new WikipediaTableReferenceFieldAcquisition(titles -> new Query<>() {
            @Override public String purpose() { return "Resolve fixture links"; }
            @Override public String skeleton() { return "Fixture titles"; }
            @Override public Map<String, String> parameters() { return Map.of(); }
            @Override public int rowCount(Map<String, String> result) { return result.size(); }
            @Override public Map<String, String> execute(QueryContext context) {
                titleReads.incrementAndGet();
                return Map.of("Austria", "Q40", "Germany", "Q183", "France", "Q142",
                        "United Kingdom", "Q145", "Jersey", "Q785");
            }
        });
        var austria = country("Q40");
        var germany = country("Q183");
        var france = country("Q142");
        var uk = country("Q145");
        var wrongType = new WikidataDynamicObject("Q785", "Jersey");
        wrongType.type("Capital");
        france.captureFieldSource("waterNeighbours");
        var result = ExternalSourceAcquisition.apply(model, List.of(austria, germany, france, uk, wrongType),
                plan, services, GenerationLog.NOOP, null, ExternalSourceAcquisition.FailurePolicy.STRICT,
                new ExternalSourceFamilyRegistry(List.of(family)), Set.of(id));

        assertEquals(1, reads.get());
        assertEquals(1, titleReads.get());
        assertTrue(result.failures().isEmpty(), result.failures().toString());
        assertEquals(List.of(germany), austria.get("landNeighbours"));
        assertEquals(List.of(austria, france), germany.get("landNeighbours"));
        assertNull(germany.get("waterNeighbours"), "A conflicting reverse claim must not create a water link");
        assertNull(austria.get("waterNeighbours"), "The parenthetical link is not a neighbour");
        assertEquals(List.of(uk), france.get("waterNeighbours"));
        assertSame(france, ((List<?>) uk.get("waterNeighbours")).getFirst());
        assertEquals("42", france.capturedFieldDocument().revision());
        assertTrue(france.capturedFieldSource().recordUrl().endsWith("/42"));
        assertFalse(france.capturedFieldFailed());
    }

    @Test void bothCountriesLinkTheSameTwoCrossingCardsWithEndpointsAndSourcesAfterReopening() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/countries/countries.model.json"));
        var compiled = domain.build.CompiledPipelineRun.compile(PipelineRequest.generateDomain(model));
        assertFalse(compiled.blocked(), compiled.explain());
        var plan = compiled.domainSources();
        var settlementInput = PopulationSourceExecution.additionalPopulation(model.findClass("Settlement"), plan,
                () -> new RuleNode("Settlement", "settlement"), null, GenerationLog.NOOP);
        assertTrue(settlementInput.plans().getFirst().includedQids().containsAll(Set.of("Q7683421", "Q7850658")));
        var table = plan.steps().stream().filter(step -> step.prepared().familyId().equals(FAMILY))
                .findFirst().orElseThrow().prepared().configuration(WikipediaTableReferenceFieldOperation.Spec.class).table();
        var body = """
                <h2>List</h2><table class="wikitable">
                <tr><th>%s</th><th>%s</th></tr>
                <tr><td><a href="/wiki/Malaysia">Malaysia</a></td><td><a href="/wiki/Singapore">Singapore</a> (M)<br>
                    <a href="/wiki/Thailand">Thailand</a> (L/M)</td></tr>
                <tr><td><a href="/wiki/Singapore">Singapore</a></td><td><a href="/wiki/Malaysia">Malaysia</a> (M)</td></tr>
                <tr><td><a href="/wiki/Thailand">Thailand</a></td><td><a href="/wiki/Malaysia">Malaysia</a> (L/M)</td></tr>
                </table>
                """.formatted(table.ownerColumn(), table.valueColumn());
        var payload = new ObjectMapper().writeValueAsString(Map.of("parse",
                Map.of("title", table.article(), "text", body, "revid", 42)));
        var reads = new AtomicInteger();
        WikipediaArticleClient.Fetcher fetch = ignored -> {
            reads.incrementAndGet();
            return payload;
        };
        var storage = copyCuration(model.name());
        var services = SourceRuntimeServices.builder().put(WikipediaDatasourceProvider.ID, QueryContext.class,
                new QueryContext().with(DomainStorage.class, storage))
                .put(WikipediaDatasourceProvider.ID, WikipediaArticleClient.Fetcher.class, fetch).build();
        var family = new WikipediaTableReferenceFieldAcquisition(titles -> new Query<>() {
            @Override public String purpose() { return "Resolve fixture links"; }
            @Override public String skeleton() { return "Fixture titles"; }
            @Override public Map<String, String> parameters() { return Map.of(); }
            @Override public int rowCount(Map<String, String> result) { return result.size(); }
            @Override public Map<String, String> execute(QueryContext context) {
                return Map.of("Malaysia", "Q833", "Singapore", "Q334", "Thailand", "Q869");
            }
        });
        var malaysia = item("Q833", "Malaysia", "Country");
        var singapore = item("Q334", "Singapore", "Country");
        var thailand = item("Q869", "Thailand", "Country");
        var johor = item("Q231318", "Johor Bahru", "Settlement");
        var city = item("Q49755161", "Singapore", "Settlement");
        malaysia.put("waterNeighbours", List.of(singapore)); // The previous saved representation.
        var tanjungKupang = item("Q7683421", "Tanjung Kupang", "Settlement");
        var tuas = item("Q7850658", "Tuas", "Settlement");
        var pool = new ArrayList<>(List.of(singapore, thailand, johor, city, tanjungKupang, tuas));
        var registry = new ExternalSourceFamilyRegistry(List.of(family));
        ExternalSourceAcquisition.apply(model, pool, plan, services, GenerationLog.NOOP,
                null, ExternalSourceAcquisition.FailurePolicy.STRICT, registry, Set.of(FAMILY));
        assertTrue(byType(pool, "BorderCrossing").isEmpty(), "Both countries must be loaded");
        pool.add(malaysia);
        for (int pass = 1; pass <= 2; pass++) {
            var result = ExternalSourceAcquisition.apply(model, pool, plan, services, GenerationLog.NOOP,
                    null, ExternalSourceAcquisition.FailurePolicy.STRICT, registry, Set.of(FAMILY));
            assertEquals(pass + 1, reads.get(), "Both neighbour fields use one article read per refresh");
            assertTrue(result.failures().isEmpty(), result.failures().toString());
            assertEquals(2, byType(pool, "BorderCrossing").size(), "Refreshing reuses the crossing identities");
        }

        DomainFinalization.apply(model, compiled.model(), pool, List.of(), null, GenerationLog.NOOP);
        var file = new File(directory, "countries.snapshot.json");
        var snapshots = new WikidataDynamicObjectJsonStore();
        snapshots.saveWithFieldGraph(pool, file, model);
        var reopened = snapshots.load(file);
        var countries = byType(reopened, "Country");
        var settlements = byType(reopened, "Settlement");
        var malaysiaCard = countries.get("Q833");
        var singaporeCard = countries.get("Q334");
        var malaysiaWater = map(malaysiaCard, "waterNeighbours");
        var singaporeWater = map(singaporeCard, "waterNeighbours");
        assertEquals(Set.of(singaporeCard, countries.get("Q869")), malaysiaWater.keySet());
        assertEquals(Set.of(malaysiaCard), singaporeWater.keySet());
        assertTrue(malaysiaWater.keySet().stream().anyMatch(key -> key == singaporeCard));
        assertTrue(singaporeWater.keySet().stream().anyMatch(key -> key == malaysiaCard));
        var malaysiaLinks = objects(malaysiaWater.get(singaporeCard), "crossings");
        var singaporeLinks = objects(singaporeWater.get(malaysiaCard), "crossings");
        var crossings = byType(reopened, "BorderCrossing");
        assertEquals(Set.of("Q892615", "Q1083571"), crossings.keySet());
        assertEquals(List.of(crossings.get("Q892615"), crossings.get("Q1083571")), malaysiaLinks);
        assertEquals(malaysiaLinks, singaporeLinks);
        for (int index = 0; index < malaysiaLinks.size(); index++) {
            assertSame(malaysiaLinks.get(index), singaporeLinks.get(index));
            assertSame(crossings.get(malaysiaLinks.get(index).qid()), malaysiaLinks.get(index));
        }
        var causeway = crossings.get("Q892615");
        var secondLink = crossings.get("Q1083571");
        assertEndpoints(causeway, malaysiaCard, settlements.get("Q231318"), singaporeCard, settlements.get("Q49755161"));
        assertEndpoints(secondLink, malaysiaCard, settlements.get("Q7683421"), singaporeCard, settlements.get("Q7850658"));
        assertEquals("www.ica.gov.sg", URI.create(causeway.citedText("evidence").getFirst().url()).getHost());
        assertEquals(Set.of("biblioasia.nlb.gov.sg", "www.pmo.gov.my"), secondLink.citedText("evidence").stream()
                .map(citation -> URI.create(citation.url()).getHost()).collect(java.util.stream.Collectors.toSet()));
        assertNull(singaporeCard.get("landNeighbours"));
        var malaysiaLand = map(malaysiaCard, "landNeighbours");
        assertEquals(Set.of(countries.get("Q869")), malaysiaLand.keySet());
        assertNull(assertInstanceOf(WikidataDynamicObject.class, malaysiaLand.values().iterator().next()).get("crossings"));

        var product = domain.compile.transform.ProductCompiler.compile(model, reopened);
        var path = FieldPath.of("waterNeighbours", "crossings");
        var countryShape = TypeShape.of(malaysiaCard, product.fieldSchema("Country"), product::fieldSchema);
        assertTrue(QuizInputs.connectionFields(countryShape).stream().anyMatch(choice -> path.equals(choice.path())
                && ConnectionRule.Kind.SHARED_VALUE.supports(choice.field())));
        var graph = SixDegreesPaths.playGraph(List.copyOf(countries.values()), List.of(new ConnectionRule(
                path, ConnectionRule.Kind.SHARED_VALUE)),
                card -> product.fieldSchema(card.typeName()));
        var position = graph.position(List.of(SixDegreesPaths.nodeKey(malaysiaCard)),
                SixDegreesPaths.nodeKey(singaporeCard), SixDegreesPaths.MoveMode.LIST);
        assertEquals(1, position.stepsRemaining());
        assertEquals(List.of(SixDegreesPaths.nodeKey(singaporeCard)), position.choices().stream()
                .map(SixDegreesPaths.Choice::key).toList());

        var store = new ViewableStore();
        var domains = new java.util.LinkedHashMap<String, List<String>>();
        domains.put("Countries", DomainModelSource.register(store, "Countries", product));
        var server = new ViewableHttpServer(store).domains(domains);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            assertCrossingLinks(http, server.port(), "Q833", "Q334");
            assertCrossingLinks(http, server.port(), "Q334", "Q833");
            assertServedCrossing(http, server.port(), causeway, List.of("Q231318", "Q49755161"));
            assertServedCrossing(http, server.port(), secondLink, List.of("Q7683421", "Q7850658"));
        } finally {
            server.stop();
        }
    }

    private static void assertEndpoints(WikidataDynamicObject record, WikidataDynamicObject firstCountry,
            WikidataDynamicObject firstSettlement, WikidataDynamicObject secondCountry, WikidataDynamicObject secondSettlement) {
        var endpoints = objects(record, "endpoints");
        assertEquals(2, endpoints.size());
        assertSame(firstCountry, endpoints.getFirst().get("country"));
        assertSame(firstSettlement, endpoints.getFirst().get("settlement"));
        assertSame(secondCountry, endpoints.getLast().get("country"));
        assertSame(secondSettlement, endpoints.getLast().get("settlement"));
    }

    private DomainStorage copyCuration(String projectName) throws Exception {
        var storage = DomainStorage.in(directory);
        var file = ManualCuration.fileForSnapshot(storage.snapshotFile(projectName)).toPath();
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.copy(java.nio.file.Path.of("../data/wikidata/countries/countries.curation.json"), file);
        return storage;
    }

    @Test void restoringSavedCrossingsUsesTheConfiguredPairAndRebuildsBothEndpointLinks() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/countries/countries.model.json"));
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var malaysia = item("Q833", "Malaysia", "Country");
        var singapore = item("Q334", "Singapore", "Country");
        var iran = item("Q794", "Iran", "Country");
        var afghanistan = item("Q889", "Afghanistan", "Country");
        var johor = item("Q231318", "Johor Bahru", "Settlement");
        var woodlands = item("Q49755161", "Singapore", "Settlement");
        var tanjungKupang = item("Q7683421", "Tanjung Kupang", "Settlement");
        var tuas = item("Q7850658", "Tuas", "Settlement");
        var causeway = item("Q892615", "Johor–Singapore Causeway", "BorderCrossing");
        var secondLink = item("Q1083571", "Malaysia–Singapore Second Link", "BorderCrossing");
        var missingLinks = inline("Johor Bahru", "BorderCrossingEndpoint");
        var singaporeEnd = inline("Singapore", "BorderCrossingEndpoint");
        singaporeEnd.put("country", singapore);
        singaporeEnd.put("settlement", woodlands);
        causeway.put("endpoints", List.of(missingLinks, singaporeEnd));

        var wrongDetails = inline("Afghanistan", "NeighbourDetails");
        wrongDetails.put("crossings", List.of(secondLink, causeway));
        iran.put("landNeighbours", Map.of(afghanistan, wrongDetails));
        afghanistan.put("landNeighbours", Map.of(iran, inline("Iran", "NeighbourDetails")));
        var rightDetails = inline("Singapore", "NeighbourDetails");
        rightDetails.put("crossings", List.of(causeway, secondLink));
        malaysia.put("waterNeighbours", Map.of(singapore, rightDetails));
        singapore.put("waterNeighbours", Map.of(malaysia, inline("Malaysia", "NeighbourDetails")));

        var snapshots = new WikidataDynamicObjectJsonStore();
        var file = new File(directory, "saved-crossings.snapshot.json");
        snapshots.saveWithFieldGraph(List.of(malaysia, singapore, iran, afghanistan, johor,
                woodlands, tanjungKupang, tuas, causeway, secondLink), file, model);
        var pool = new ArrayList<>(snapshots.load(file));
        var context = new ExternalSourceFamily.Context(model, pool, plan, SourceRuntimeServices.builder().build(),
                GenerationLog.NOOP, new CancellationToken(), List.of());
        var curation = ManualCuration.forSnapshot(copyCuration(model.name()).snapshotFile(model.name())).tableRecords();
        plan.steps().stream().filter(step -> step.prepared().familyId().equals(FAMILY))
                .map(step -> WikipediaTableReferenceFieldAcquisition.declaration(context, step))
                .forEach(declaration -> WikipediaTableReferenceFieldAcquisition.populateSharedRecords(
                        declaration, WikipediaTableReferenceFieldAcquisition.withSourcedRecords(declaration, List.of(), curation),
                        context));
        snapshots.saveWithFieldGraph(pool, file, model);

        var reopened = snapshots.load(file);
        var countries = byType(reopened, "Country");
        var settlements = byType(reopened, "Settlement");
        var crossings = byType(reopened, "BorderCrossing");
        var iranLand = map(countries.get("Q794"), "landNeighbours");
        assertEquals(Set.of(countries.get("Q889")), iranLand.keySet());
        assertNull(assertInstanceOf(WikidataDynamicObject.class, iranLand.values().iterator().next()).get("crossings"));
        assertNull(assertInstanceOf(WikidataDynamicObject.class,
                map(countries.get("Q889"), "landNeighbours").get(countries.get("Q794"))).get("crossings"));
        var first = countries.get("Q833");
        var second = countries.get("Q334");
        var expected = List.of(crossings.get("Q892615"), crossings.get("Q1083571"));
        assertEquals(expected, objects(map(first, "waterNeighbours").get(second), "crossings"));
        assertEquals(expected, objects(map(second, "waterNeighbours").get(first), "crossings"));
        assertEndpoints(expected.getFirst(), first, settlements.get("Q231318"), second, settlements.get("Q49755161"));
        assertEndpoints(expected.getLast(), first, settlements.get("Q7683421"), second, settlements.get("Q7850658"));
    }

    @Test void theCountriesConfigurationReadsAllThreePinnedTables() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/countries/countries.model.json"));
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var land = plan.steps().stream().filter(step -> step.prepared().familyId().equals(FAMILY)
                && "landNeighbours".equals(step.target().fieldPath())).findFirst().orElseThrow();
        var details = land.prepared().configuration(WikipediaTableReferenceFieldOperation.Spec.class).details();
        assertEquals(3, details.recordTables().size());
        assertTrue(details.recordTables().stream().allMatch(table -> table.firstItem().equals("Q16")
                && table.secondItem().equals("Q30") && table.revision().equals("1392895142")));
        var curation = ManualCuration.forSnapshot(copyCuration(model.name()).snapshotFile(model.name())).tableRecords();
        assertEquals(5, curation.decisions().size());
        assertTrue(curation.decisions().stream().allMatch(decision -> decision.action() == TableRecordCuration.Action.REVIEW
                && decision.proof().sourceUrl().contains("/1392895142#")));
        assertEquals(Set.of("Q892615", "Q1083571"), curation.sourced().stream()
                .map(entry -> entry.record().id()).collect(java.util.stream.Collectors.toSet()));
        var inputs = PopulationSourceExecution.additionalPopulation(model.findClass("Settlement"), plan,
                () -> new RuleNode("Settlement", "settlement"), null, GenerationLog.NOOP);
        assertTrue(inputs.plans().stream().flatMap(rule -> rule.includedQids().stream())
                .collect(java.util.stream.Collectors.toSet()).containsAll(Set.of("Q463165", "Q986634", "Q274120", "Q128133")));
    }

    @Test void allRowsAreAccountedForAndReviewUpdatesBothCountriesWithoutAcquisition() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/countries/countries.model.json"));
        var field = model.findClass("Country").fields().stream()
                .filter(value -> value.name().equals("landNeighbours")).findFirst().orElseThrow();
        var binding = FieldSourceBindings.binding(field, SourceBindingSlot.PRIMARY_FIELD_VALUE);
        var parameters = new java.util.LinkedHashMap<>(binding.recipe().parameters());
        var source = new WikipediaPairRecordTable("Fixture crossings", "717", "Crossings", "", "Q16",
                "First stop", "Q30", "Second stop", "Structure");
        parameters.put(WikipediaTableReferenceFieldOperation.RECORD_TABLES, WikipediaPairRecordTable.write(List.of(source)));
        FieldSourceBindings.put(field, new SourceBinding(binding.target(), new SourceRecipe(
                binding.recipe().providerId(), binding.recipe().operationId(), parameters)));
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var table = new WikipediaTableReferenceFieldOperation().prepare(FieldSourceBindings.binding(
                field, SourceBindingSlot.PRIMARY_FIELD_VALUE)).configuration(WikipediaTableReferenceFieldOperation.Spec.class).table();
        var primary = article(table.article(), "42", """
                <h2>List</h2><table class="wikitable">
                <tr><th>%s</th><th>%s</th></tr>
                <tr><td><a href="/wiki/First">First</a></td><td><a href="/wiki/Second">Second</a> (L/M)</td></tr>
                <tr><td><a href="/wiki/Second">Second</a></td><td><a href="/wiki/First">First</a> (L/M)</td></tr>
                </table>
                """.formatted(table.ownerColumn(), table.valueColumn()));
        var pinned = article(source.article(), source.revision(), """
                <h2>Crossings</h2><table class="wikitable">
                <tr><th>First stop</th><th>Second stop</th><th>Structure</th></tr>
                <tr><td><a href="/wiki/West">Same name</a></td><td><a href="/wiki/East">Same name</a></td>
                  <td><a href="/wiki/Bridge">Bridge</a></td></tr>
                <tr><td><a href="/wiki/West">Same name</a></td><td><a href="/wiki/East">Same name</a></td><td>Tunnel</td></tr>
                <tr><td><a href="/wiki/West">Same name</a></td><td><a href="/wiki/East">Same name</a></td><td>Viaduct</td></tr>
                <tr><td></td><td><a href="/wiki/East">Same name</a></td><td>Missing endpoint</td></tr>
                <tr><td><a href="/wiki/West">Same name</a></td><td><a href="/wiki/Missing">Not loaded</a></td>
                  <td><a href="/wiki/Review">Review crossing</a></td></tr>
                <tr><td><a href="/wiki/West">Same name</a></td><td><a href="/wiki/East">Same name</a></td>
                  <td><a href="/wiki/Outside">Another crossing</a></td></tr>
                </table>
                """);
        var firstCountry = item("Q16", "First", "Country");
        var secondCountry = item("Q30", "Second", "Country");
        var firstEnd = item("Q463165", "Same name", "Settlement");
        var secondEnd = item("Q986634", "Same name", "Settlement");
        var pool = new ArrayList<>(List.of(firstCountry, secondCountry, firstEnd, secondEnd));
        var events = new StringBuilder();
        var requests = new ArrayList<String>();
        WikipediaArticleClient.Fetcher fetcher = request -> {
            requests.add(request.toString());
            return request.getQuery().contains("oldid=717") ? pinned : primary;
        };
        var storage = DomainStorage.in(directory);
        var file = storage.snapshotFile(model.name());
        java.nio.file.Files.createDirectories(file.toPath().getParent());
        var curation = ManualCuration.forSnapshot(file);
        var services = SourceRuntimeServices.builder()
                .put(WikipediaDatasourceProvider.ID, QueryContext.class, new QueryContext().with(DomainStorage.class, storage))
                .put(WikipediaDatasourceProvider.ID, WikipediaArticleClient.Fetcher.class, fetcher).build();
        var family = new WikipediaTableReferenceFieldAcquisition(titles -> new Query<>() {
            @Override public String purpose() { return "Resolve fixture links"; }
            @Override public String skeleton() { return "Fixture titles"; }
            @Override public Map<String, String> parameters() { return Map.of(); }
            @Override public int rowCount(Map<String, String> result) { return result.size(); }
            @Override public Map<String, String> execute(QueryContext context) {
                if (titles.contains("Bridge")) {
                    assertTrue(titles.containsAll(List.of("Review", "Outside", "Missing")));
                }
                return Map.of("First", "Q16", "Second", "Q30", "West", firstEnd.qid(), "East", secondEnd.qid(),
                        "Bridge", "Q65089277", "Review", "Q9005", "Outside", "Q9006", "Missing", "Q9007");
            }
        });
        var context = new ExternalSourceFamily.Context(model, pool, plan, services, GenerationLog.of(events::append),
                new CancellationToken(), List.of());
        assertTrue(family.acquire(context).warnings().isEmpty(), events::toString);
        assertTrue(events.toString().contains("6 rows read · 4 linked · 2 awaiting review (2 with unresolved endpoints)"),
                events::toString);

        var store = new WikidataDynamicObjectJsonStore();
        store.saveWithFieldGraph(pool, file, model);
        var review = ProjectBuild.tableRowReview(model, storage, curation);
        assertEquals(List.of("Missing endpoint", "Review crossing"),
                review.stream().map(row -> row.evidence().caption()).toList());
        assertTrue(review.stream().allMatch(row -> row.evidence().sourceUrl().contains("/717#Crossings")));
        assertEquals(List.of(), review.getFirst().evidence().first().linkedIds());
        var missing = review.getFirst().evidence();
        var proposed = review.getLast().evidence();
        var modelFile = storage.modelFile(model.name());
        new GeneratedProjectModelStore().save(model, modelFile);
        var originalSnapshot = java.nio.file.Files.readAllBytes(file.toPath());
        TableRowDecisions.save(model, storage, curation, new TableRecordCuration.Decision(missing.site(), missing.proof(),
                TableRecordCuration.Action.REJECT, null, null, false, ""));
        var accept = new TableRecordCuration.Decision(proposed.site(), proposed.proof(),
                TableRecordCuration.Action.ACCEPT, firstEnd.qid(), secondEnd.qid(), true, "");
        TableRowDecisions.save(model, storage, curation, accept);
        var displayed = domain.transform.app.DomainCatalog.openRun(file, modelFile, storage, ignored -> { }).domain();
        assertReviewedPair(displayed, Set.of("Bridge", "Tunnel", "Viaduct", "Review crossing", "Another crossing"));
        var acceptedRecord = displayed.memberRoots().stream().filter(card -> "Q9005".equals(card.getIdentifier()))
                .map(card -> assertInstanceOf(WikidataDynamicObject.class, card)).findFirst().orElseThrow();
        var displayedCards = displayed.instances().stream().map(card -> assertInstanceOf(WikidataDynamicObject.class, card)).toList();
        var displayedCountries = byType(displayedCards, "Country");
        var displayedPlaces = byType(displayedCards, "Settlement");
        assertEndpoints(acceptedRecord, displayedCountries.get("Q16"), displayedPlaces.get(firstEnd.qid()),
                displayedCountries.get("Q30"), displayedPlaces.get(secondEnd.qid()));
        assertEquals(proposed.sourceUrl(), acceptedRecord.citedText("evidence").getFirst().url());
        org.junit.jupiter.api.Assertions.assertArrayEquals(originalSnapshot, java.nio.file.Files.readAllBytes(file.toPath()));
        TableRowDecisions.save(model, storage, curation, new TableRecordCuration.Decision(proposed.site(), proposed.proof(),
                TableRecordCuration.Action.REJECT, null, null, false, ""));
        assertReviewedPair(domain.transform.app.DomainCatalog.open(file, modelFile, storage),
                Set.of("Bridge", "Tunnel", "Viaduct", "Another crossing"));
        TableRowDecisions.save(model, storage, curation, accept);
        assertEquals(1, requests.stream().filter(request -> request.contains("oldid=717")).count());
        curation.save();
        assertEquals(2, ManualCuration.forSnapshot(file).tableRecords().decisions().size());
        assertFalse(curation.tableRecords().decisions().getLast().matches(new domain.provenance.TableRowEvidence(
                proposed.site(), proposed.caption(), proposed.reason(), proposed.sourceUrl().replace("717", "718"),
                proposed.recordId(), proposed.first(), proposed.second())));
        assertTrue(family.acquire(context).warnings().isEmpty(), events::toString);
        assertEquals(2, requests.stream().filter(request -> request.contains("oldid=717")).count());
        assertTrue(events.toString().contains("6 rows read · 5 linked · 0 awaiting review (0 with unresolved endpoints) · 1 rejected"),
                events::toString);

        store.saveWithFieldGraph(pool, file, model);
        assertEquals(Set.of(TableRecordCuration.Action.ACCEPT, TableRecordCuration.Action.REJECT),
                ProjectBuild.tableRowReview(model, storage, curation).stream().map(row -> row.decision().action())
                        .collect(java.util.stream.Collectors.toSet()));
        var reopened = store.load(file);
        var countries = byType(reopened, "Country");
        var places = byType(reopened, "Settlement");
        var first = countries.get("Q16");
        var second = countries.get("Q30");
        var forward = objects(map(first, "landNeighbours").get(second), "crossings");
        var reverse = objects(map(second, "landNeighbours").get(first), "crossings");
        assertEquals(List.of("Bridge", "Tunnel", "Viaduct", "Review crossing", "Another crossing"),
                forward.stream().map(WikidataDynamicObject::getDisplayName).toList());
        assertEquals("Q65089277", forward.getFirst().getIdentifier());
        assertEquals(5, forward.stream().map(WikidataDynamicObject::getIdentifier).distinct().count());
        var evidence = new ArrayList<Record>();
        for (int i = 0; i < forward.size(); i++) {
            var record = forward.get(i);
            assertSame(record, reverse.get(i));
            assertEndpoints(record, first, places.get(firstEnd.qid()), second, places.get(secondEnd.qid()));
            String sourceUrl = record.citedText("evidence").getFirst().url();
            assertTrue(sourceUrl.contains("/717#Crossings"), sourceUrl);
            evidence.add(new Record(record.getIdentifier(), first.qid(), firstEnd.qid(), second.qid(),
                    secondEnd.qid(), record.getDisplayName(), record.citedText("evidence")));
        }
        var pipeline = new GenerationPipeline();
        try (var runtime = pipeline.buildRuntime(model)) {
            assertRenderedCrossings(pipeline.materialize(runtime, reopened), evidence);
        }
        var finalSnapshot = java.nio.file.Files.readAllBytes(file.toPath());
        var retained = ProjectBuild.tableRowReview(model, storage, curation).stream()
                .map(ProjectBuild.TableReviewRow::evidence).filter(row -> row.site().equals(proposed.site()))
                .findFirst().orElseThrow();
        assertEquals("Q9005", retained.appliedRecordId());
        TableRowDecisions.save(model, storage, curation, new TableRecordCuration.Decision(retained.site(), retained.proof(),
                TableRecordCuration.Action.REJECT, null, null, false, ""));
        var rejected = domain.transform.app.DomainCatalog.open(file, modelFile, storage);
        assertReviewedPair(rejected, Set.of("Bridge", "Tunnel", "Viaduct", "Another crossing"));
        assertTrue(rejected.instances().stream().noneMatch(card -> "Q9005".equals(card.getIdentifier())));
        assertTrue(rejected.memberRoots().stream().noneMatch(card -> "Q9005".equals(card.getIdentifier())));
        org.junit.jupiter.api.Assertions.assertArrayEquals(finalSnapshot, java.nio.file.Files.readAllBytes(file.toPath()));
    }

    private static void assertReviewedPair(domain.DomainModel domain, Set<String> names) {
        var countries = byType(domain.instances().stream().map(card ->
                assertInstanceOf(WikidataDynamicObject.class, card)).toList(), "Country");
        var first = countries.get("Q16");
        var second = countries.get("Q30");
        var forward = objects(map(first, "landNeighbours").get(second), "crossings");
        var reverse = objects(map(second, "landNeighbours").get(first), "crossings");
        assertEquals(names, forward.stream().map(WikidataDynamicObject::getDisplayName)
                .collect(java.util.stream.Collectors.toSet()));
        assertEquals(forward.size(), reverse.size());
        for (int i = 0; i < forward.size(); i++) assertSame(forward.get(i), reverse.get(i));
    }

    private static String article(String title, String revision, String html) throws Exception {
        return new ObjectMapper().writeValueAsString(Map.of("parse",
                Map.of("title", title, "text", html, "revid", Integer.parseInt(revision))));
    }

    private static Set<List<String>> expectedEndpoints(Record row) {
        return Set.of(List.of(row.firstItem(), row.firstValue()), List.of(row.secondItem(), row.secondValue()));
    }

    private static void assertRenderedCrossings(List<objectview.Viewable> cards, List<Record> evidence) {
        var crossings = cards.stream().filter(card -> card.directClassNames().contains("BorderCrossing"))
                .collect(java.util.stream.Collectors.toMap(objectview.Viewable::getIdentifier, card -> card));
        assertEquals(evidence.size(), crossings.size());
        for (var row : evidence) {
            var endpoints = assertInstanceOf(List.class,
                    objectview.field.FieldSet.of(crossings.get(row.id())).read("endpoints"));
            assertEquals(2, endpoints.size(), row.id());
            var identities = new java.util.HashSet<List<String>>();
            for (var value : endpoints) {
                var endpoint = objectview.field.FieldSet.of(assertInstanceOf(objectview.Viewable.class, value));
                identities.add(List.of(assertInstanceOf(objectview.Viewable.class, endpoint.read("country")).getIdentifier(),
                        assertInstanceOf(objectview.Viewable.class, endpoint.read("settlement")).getIdentifier()));
            }
            assertEquals(expectedEndpoints(row), identities, row.id());
        }
    }

    private static WikidataDynamicObject inline(String name, String type) {
        var value = item(null, name, type);
        value.valueObject(true);
        return value;
    }

    private static List<WikidataDynamicObject> objects(Object owner, String field) {
        var values = (List<?>) assertInstanceOf(WikidataDynamicObject.class, owner).get(field);
        return values.stream().map(value -> assertInstanceOf(WikidataDynamicObject.class, value)).toList();
    }

    private static void assertCrossingLinks(HttpClient http, int port, String owner, String neighbour) throws Exception {
        var card = servedCard(http, port, "Country", owner);
        var entries = namedField(card, "waterNeighbours").path("entries");
        var detail = java.util.stream.StreamSupport.stream(entries.spliterator(), false)
                .filter(row -> neighbour.equals(row.path("key").path("id").asText()))
                .findFirst().orElseThrow().path("details");
        var refs = namedField(detail, "crossings").path("refs");
        assertEquals(List.of("Q892615", "Q1083571"), java.util.stream.StreamSupport.stream(refs.spliterator(), false)
                .map(ref -> ref.path("id").asText()).toList());
    }

    private static void assertServedCrossing(HttpClient http, int port, WikidataDynamicObject record,
            List<String> settlementIds) throws Exception {
        var card = servedCard(http, port, "BorderCrossing", record.qid());
        assertEquals(record.getDisplayName(), card.path("name").asText());
        var endpoints = namedField(card, "endpoints").path("refs");
        assertEquals(2, endpoints.size());
        for (int index = 0; index < endpoints.size(); index++) {
            var endpoint = endpoints.get(index).path("inline");
            assertTrue(endpoint.isObject(), card::toPrettyString);
            String country = List.of("Q833", "Q334").get(index);
            String settlement = settlementIds.get(index);
            assertEquals(country, namedField(endpoint, "country").path("ref").path("id").asText());
            assertEquals(settlement, namedField(endpoint, "settlement").path("ref").path("id").asText());
            assertEquals(settlement, servedCard(http, port, "Settlement", settlement).path("id").asText());
        }
        var sources = namedField(card, "evidence").path("links");
        String citation = record.citedText("evidence").getFirst().url();
        assertTrue(java.util.stream.StreamSupport.stream(sources.spliterator(), false)
                .anyMatch(link -> citation.equals(link.path("url").asText())));
    }

    private static JsonNode namedField(JsonNode card, String name) {
        return java.util.stream.StreamSupport.stream(card.path("fields").spliterator(), false)
                .filter(field -> name.equals(field.path("name").asText())).findFirst()
                .orElseThrow(() -> new AssertionError("Missing field " + name + " in " + card.toPrettyString()));
    }

    private static JsonNode servedCard(HttpClient http, int port, String type, String id) throws Exception {
        var url = URI.create("http://localhost:" + port + "/api/viewable/Countries:" + type + "/" + id);
        var response = http.send(HttpRequest.newBuilder(url).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return ViewableJson.mapper().readTree(response.body());
    }

    private static Map<?, ?> map(WikidataDynamicObject owner, String field) {
        return assertInstanceOf(Map.class, owner.get(field));
    }

    private static Map<String, WikidataDynamicObject> byType(List<WikidataDynamicObject> values, String type) {
        return values.stream().filter(value -> type.equals(value.typeName()))
                .collect(java.util.stream.Collectors.toMap(WikidataDynamicObject::qid, value -> value));
    }

    private static WikidataDynamicObject item(String qid, String name, String type) {
        var object = new WikidataDynamicObject(qid, name);
        object.type(type);
        return object;
    }

    private static WikidataDynamicObject country(String id) {
        var country = new WikidataDynamicObject(id, id);
        country.type("Country");
        return country;
    }
}
