package domain.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.graph.GraphDiscoveryState;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import objectview.utils.UrlOpener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikipedia.WikipediaArticleClient;
import work.CancellationToken;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikipediaArticleSectionAcquisitionTest {
    @Test void mammalRangeEnrichmentUsesTheConfiguredSectionAndKeepsTheMap(@TempDir Path directory)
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
        assertEquals("77", saved.wikipediaArticle().document().revision());

        var review = SelectedFieldAcquisition.load(model, plan.fieldValues("Mammal", "range"),
                "range", List.of(saved), List.of(), services(uri -> {
                    throw new AssertionError("The saved article should be reused.");
                }), GenerationLog.NOOP, new CancellationToken());
        var read = review.reads().getFirst();
        assertEquals(dog.get("range"), read.value());
        assertNotNull(read.source());
        assertEquals("77", read.document().revision());
        assertTrue(read.answered());
    }

    @Test void aMissingSectionOrRedirectIsAnEmptyAnswerAndARefusedArticleIsAFailure() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/mammals/mammals.model.json"));
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard())
                .fieldValues("Mammal", "range");
        var noSection = mammal("Q1", "No section");
        var capeDog = mammal("Q20907543", "Cape wild dog");
        var denied = mammal("Q3", "Denied");
        var result = SelectedFieldAcquisition.load(model, plan, "range",
                List.of(noSection, capeDog, denied), List.of(), services(uri -> {
                    if (uri.toString().contains("Denied")) {
                        throw new UrlOpener.HttpStatusException(403, uri.toURL());
                    }
                    return uri.toString().contains("Cape")
                            ? page("African wild dog", "<h2>Range</h2><p>The species range.</p>")
                            : page("No section", "<h2>Appearance</h2><p>Other content.</p>");
                }), GenerationLog.NOOP, new CancellationToken());

        for (var read : result.reads().subList(0, 2)) {
            assertNull(read.value());
            assertTrue(read.answered());
            assertFalse(read.failed());
        }
        var failed = result.reads().getLast();
        assertNull(failed.value());
        assertFalse(failed.answered());
        assertTrue(failed.failed());
        assertTrue(result.failures().stream().anyMatch(problem -> problem.contains("Denied (Q3)")));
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
