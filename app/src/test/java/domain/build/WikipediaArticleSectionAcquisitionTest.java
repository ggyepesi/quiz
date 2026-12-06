package domain.build;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.graph.GraphDiscoveryState;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import objectview.utils.UrlOpener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.api.WikidataApiClient;
import wikipedia.WikipediaArticleClient;
import work.CancellationToken;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikipediaArticleSectionAcquisitionTest {
    @Test void mammalRangeEnrichmentSavesTheProjectedTextWithoutTheFullArticle(@TempDir Path directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/mammals/mammals.model.json"));
        var dog = mammal("Q173651", "African_wild_dog");
        dog.put("rangeMaps", List.of("existing map"));
        var unrelatedTaxon = new WikidataDynamicObject("Q149892", "Canis");
        unrelatedTaxon.type("Taxon");
        var pool = List.of(dog, unrelatedTaxon);
        var checkpoint = GraphCheckpoint.finalGraph(pool, List.of(), GraphDiscoveryState.EMPTY,
                GenerationRun.Quality.completeQuality(), "");
        var enrich = CompiledPipelineRun.compile(PipelineRequest.enrich(model, checkpoint));
        var workflow = GenerateDomainPipeline.configuredEnrich(enrich, List.of());
        var phase = workflow.snapshot().stream()
                .filter(state -> state.phase().id().equals(GenerateDomainPipeline.EXTERNAL_EVIDENCE))
                .findFirst().orElseThrow().phase();
        assertTrue(phase.details().stream().anyMatch(line -> line.contains("Mammal.range")
                && line.contains("Distribution and habitat")), phase.details().toString());
        var plan = enrich.domainSources().fieldValues("Mammal", "range");
        var requests = new AtomicInteger();
        var fixtures = services(uri -> {
            requests.incrementAndGet();
            assertTrue(uri.getQuery().contains("page=African wild dog"), uri.toString());
            return page("African wild dog", """
                    <p>Unrelated introduction.</p>
                    <h2>Distribution</h2><p>Lower-priority heading.</p>
                    <h2>Distribution and habitat</h2><p>Occurs in southern and eastern Africa.</p>
                    <p>Rare in parts of its former range.</p>
                    <h3>Historical range</h3><p>Subsection content.</p>
                    <h2>Conservation</h2><p>Other content.</p>
                    """);
        });
        var result = ExternalSourceAcquisition.apply(model, pool, plan,
                fixtures, GenerationLog.NOOP, new CancellationToken(),
                ExternalSourceAcquisition.FailurePolicy.CONTINUE_OPTIONAL);
        assertTrue(result.complete(), () -> String.join("\n", result.failures()));
        assertEquals(1, requests.get());
        assertEquals("Occurs in southern and eastern Africa.\n\nRare in parts of its former range.",
                dog.get("range"));
        assertEquals(List.of("existing map"), dog.get("rangeMaps"));
        assertNull(unrelatedTaxon.get("range"));

        var file = directory.resolve("mammals.snapshot.json").toFile();
        var store = new WikidataDynamicObjectJsonStore();
        store.saveWithFieldGraph(List.of(dog), file, model);
        var saved = store.loadAll(file).getFirst();
        assertEquals(dog.get("range"), saved.get("range"));
        assertFalse(dog.wikipediaArticleAnswered());
        assertNull(dog.wikipediaArticle());
        assertFalse(saved.wikipediaArticleAnswered());
        assertNull(saved.wikipediaArticle());

        assertFalse(SelectedFieldAcquisition.hasWork(model, plan));
        assertThrows(IllegalArgumentException.class, () -> SelectedFieldAcquisition.load(
                model, plan, "range", List.of(saved), List.of(), services(uri -> {
                    throw new AssertionError("Interactive field loading must not request the article.");
                }), GenerationLog.NOOP, new CancellationToken()));
    }

    @Test void freshArticleReadsDistinguishMissingSectionsAndRedirectsFromFailures() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/mammals/mammals.model.json"));
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard())
                .fieldValues("Mammal", "range");
        var noSection = mammal("Q1", "No section");
        var capeDog = mammal("Q20907543", "Cape wild dog");
        var denied = mammal("Q3", "Denied");
        var owners = List.of(noSection, capeDog, denied);
        owners.forEach(owner -> owner.captureFieldSource("range"));
        var result = ExternalSourceAcquisition.apply(model, owners, plan, services(uri -> {
                    if (uri.toString().contains("Denied")) {
                        throw new UrlOpener.HttpStatusException(403, uri.toURL());
                    }
                    return uri.toString().contains("Cape")
                            ? page("African wild dog", "<h2>Range</h2><p>The species range.</p>")
                            : page("No section", "<h2>Appearance</h2><p>Other content.</p>");
                }), GenerationLog.NOOP, new CancellationToken(),
                ExternalSourceAcquisition.FailurePolicy.CONTINUE_OPTIONAL);

        for (var owner : List.of(noSection, capeDog)) {
            assertNull(owner.get("range"));
            assertTrue(owner.capturedFieldAnswered());
            assertFalse(owner.capturedFieldFailed());
            assertFalse(owner.wikipediaArticleAnswered());
        }
        assertNull(denied.get("range"));
        assertFalse(denied.capturedFieldAnswered());
        assertTrue(denied.capturedFieldFailed());
        assertTrue(result.failures().stream().anyMatch(problem -> problem.contains("Denied (Q3)")));
    }

    @Test void sectionFieldsUseRetainedOwnerAndDependencyRevisionsWithoutFetching() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/mammals/mammals.model.json"));
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard())
                .fieldValues("Mammal", "range");
        var owner = mammal("Q173651", "African wild dog");
        var ownArticle = rangeArticle("African wild dog", "42", "Range from the owner's revision.");
        owner.wikipediaArticleEvidence(ownArticle, false);
        var shared = mammal("Q2", "Shared_article");
        var dependency = new WikidataDynamicObject("Q3", "Shared article");
        dependency.enwikiTitle("Shared article");
        var sharedArticle = rangeArticle("Shared article", "43", "Range from the dependency's revision.");
        dependency.wikipediaArticleEvidence(sharedArticle, true);
        var answeredEmpty = mammal("Q4", "Missing article");
        answeredEmpty.wikipediaArticleEvidence(null, true);
        var owners = List.of(owner, shared, answeredEmpty);
        owners.forEach(object -> object.captureFieldSource("range"));

        var result = ExternalSourceAcquisition.applySelected(model, owners, List.of(dependency),
                plan, services(uri -> {
                    throw new AssertionError("Unexpected article request " + uri);
                }), GenerationLog.NOOP, new CancellationToken());

        assertEquals(2, result.values());
        assertTrue(result.complete(), () -> String.join("\n", result.failures()));
        assertEquals("Range from the owner's revision.", owner.get("range"));
        assertEquals(ownArticle.document(), owner.capturedFieldDocument());
        assertSame(ownArticle, owner.wikipediaArticle());
        assertEquals("Range from the dependency's revision.", shared.get("range"));
        assertEquals(sharedArticle.document(), shared.capturedFieldDocument());
        assertNull(shared.wikipediaArticle());
        assertFalse(shared.wikipediaArticleAnswered());
        assertNull(answeredEmpty.get("range"));
        assertTrue(answeredEmpty.capturedFieldAnswered());
        assertFalse(answeredEmpty.capturedFieldFailed());
    }

    @Test void resolvedWikipediaTitleSurvivesSavingWithoutTheFullArticle(@TempDir Path directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/mammals/mammals.model.json"));
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard())
                .fieldValues("Mammal", "range");
        var owner = mammal("Q173651", "African wild dog");
        owner.enwikiTitle("");
        var lookups = new AtomicInteger();
        var api = new WikidataApiClient("test") {
            @Override
            protected JsonNode getEntitiesBatchWithRetry(
                    List<String> qids, boolean withClaims, List<String> pids) throws Exception {
                assertEquals(List.of("Q173651"), qids);
                assertFalse(withClaims);
                lookups.incrementAndGet();
                return new ObjectMapper().readTree("""
                        {"entities":{"Q173651":{"sitelinks":{"enwiki":{"title":"African wild dog"}}}}}
                        """);
            }
        };
        WikipediaArticleClient.Fetcher fetcher = uri -> {
            assertTrue(uri.getQuery().contains("page=African wild dog"), uri.toString());
            return page("African wild dog", "<h2>Range</h2><p>Southern and eastern Africa.</p>");
        };
        var fixtures = SourceRuntimeServices.builder()
                .put(WikidataDatasourceProvider.ID, WikidataApiClient.class, api)
                .put(WikipediaDatasourceProvider.ID, WikipediaArticleClient.Fetcher.class, fetcher)
                .build();
        var result = ExternalSourceAcquisition.apply(model, List.of(owner), plan, fixtures,
                GenerationLog.NOOP, new CancellationToken(),
                ExternalSourceAcquisition.FailurePolicy.CONTINUE_OPTIONAL);

        assertTrue(result.complete(), () -> String.join("\n", result.failures()));
        assertEquals(1, lookups.get());
        assertEquals("African wild dog", owner.enwikiTitle());
        var file = directory.resolve("mammals.snapshot.json").toFile();
        var store = new WikidataDynamicObjectJsonStore();
        store.saveWithFieldGraph(List.of(owner), file, model);
        var saved = store.loadAll(file).getFirst();
        assertEquals("African wild dog", saved.enwikiTitle());
        assertEquals("Southern and eastern Africa.", saved.get("range"));
        assertNull(saved.wikipediaArticle());
        assertFalse(saved.wikipediaArticleAnswered());
    }

    private static WikipediaArticle rangeArticle(String title, String revision, String range) {
        var block = new WikipediaArticle.Block("Paragraph 1", WikipediaArticle.Block.Kind.PARAGRAPH,
                range, List.of(), 0, range.length());
        var section = new WikipediaArticle.Section("Range", 2, List.of(block), List.of(), 0, range.length());
        return new WikipediaArticle(WikipediaArticleClient.sourceDocument(
                title, revision, range, List.of(), List.of()), range, List.of(), List.of(section));
    }

    private static SourceRuntimeServices services(WikipediaArticleClient.Fetcher fetcher) {
        return SourceRuntimeServices.builder()
                .put(WikipediaDatasourceProvider.ID, WikipediaArticleClient.Fetcher.class, fetcher)
                .build();
    }

    private static WikidataDynamicObject mammal(String qid, String title) {
        var object = new WikidataDynamicObject(qid, title);
        object.type("Mammal");
        object.enwikiTitle(title);
        return object;
    }

    private static String page(String title, String html) throws Exception {
        return new ObjectMapper().writeValueAsString(Map.of("parse",
                Map.of("title", title, "revid", 77, "text", html)));
    }
}
