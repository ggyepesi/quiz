package domain.datasource.wikipedia;

import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.build.GenerationPipeline;
import domain.build.PopulationSourceExecution;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.EntityRef;
import domain.datasource.api.SourceRecipe;
import domain.enrichment.WikimediaEntityLookup;
import domain.provenance.InstanceSources;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.WikidataLanguageDefaults;
import wikipedia.WikipediaArticleClient;
import work.QueryContext;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikipediaListPopulationOperationTest {
    private static final String TITLE = "Okopo (artista grupo)";
    private static final String CITATION = "https://eo.wikipedia.org/wiki/Special:PermanentLink/9275398#Anoj_la%C5%AD_alfabeto";
    private static final Map<String, String> ROSTER = Map.of(
            "Róbert Berény", "Q718722", "Dezső Czigány", "Q683135", "Béla Czóbel", "Q900177",
            "Károly Kernstok", "Q556067", "Ödön Márffy", "Q111827", "Dezső Orbán", "Q1225201",
            "Bertalan Pór", "Q933502", "Lajos Tihanyi", "Q856707");
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Painting no longer configures this list (its museum roster members are reviewed
     * admissions), so the test adds the Esperanto list to Painter itself and checks that the
     * operation still joins the ranked population by identity and keeps its citation.
     */
    @Test void theEightJoinTheAdditionalPainterPopulationByIdAndKeepTheirCitation(@TempDir File directory)
            throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var model = new GeneratedProjectModelStore().load(storage.modelFile("Painting"));
        var painter = model.findClass("Painter");
        domain.config.ClassSourceBindings.additionalPopulationSources(painter, List.of(
                new domain.datasource.api.SourceRecipe("wikipedia", "article-list-population", Map.of(
                        "article", TITLE, "edition", "eo", "section", "Anoj laŭ alfabeto"))));
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var resolver = new WikimediaEntityLookup(uri -> {
            assertEquals("eo.wikipedia.org", uri.getHost());
            String titles = uri.getQuery().split("&titles=", 2)[1];
            assertEquals(ROSTER.keySet(), Set.of(titles.split("\\|")));
            return pageProperties(ROSTER);
        });
        var html = "<h2 id='Anoj_laŭ_alfabeto'>Anoj laŭ alfabeto</h2><ul>"
                + ROSTER.keySet().stream().map(name -> "<li><a href='/wiki/" + name.replace(' ', '_')
                        + "'>" + name + "</a></li>").reduce("", String::concat)
                + "</ul><p><a href='/wiki/Visitor'>Visitor</a></p>"
                + "<h2>History</h2><ul><li><a href='/wiki/Influence'>Influence</a></li></ul>";
        var context = new QueryContext()
                .with(WikimediaEntityLookup.class, resolver)
                .with(WikipediaArticleClient.class, new WikipediaArticleClient(uri -> {
                    assertEquals("eo.wikipedia.org", uri.getHost());
                    assertTrue(uri.getQuery().endsWith("&page=" + TITLE));
                    return article(TITLE, html);
                }));

        assertEquals(8000, painter.instanceMapping().limit());
        assertEquals("__sitelinks", painter.instanceMapping().rankBy());
        var extra = PopulationSourceExecution.additionalPopulation(painter, plan,
                () -> new GenerationPipeline().plan(model), context, null);
        var root = extra.plans().getFirst();
        assertEquals(Set.copyOf(ROSTER.values()), root.includedQids());
        assertEquals(Integer.MAX_VALUE, root.limit());
        assertEquals(Set.copyOf(ROSTER.values()).stream().map(EntityRef::wikidata)
                .collect(java.util.stream.Collectors.toSet()), extra.sources().keySet());

        var painters = ROSTER.entrySet().stream().map(entry -> {
            var card = new WikidataDynamicObject(entry.getValue(), entry.getKey());
            card.type("Painter");
            return card;
        }).toList();
        PopulationSourceExecution.retainSources(painters, extra.sources());
        var copy = DomainStorage.in(directory);
        assertTrue(copy.directory("Painting").mkdirs());
        var snapshot = copy.snapshotFile("Painting");
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(painters, snapshot, model);
        for (String dependency : List.of("Person", "Countries")) {
            var target = copy.modelFile(dependency).toPath();
            java.nio.file.Files.createDirectories(target.getParent());
            java.nio.file.Files.copy(storage.modelFile(dependency).toPath(), target);
        }
        new GeneratedProjectModelStore().save(model, copy.modelFile("Painting"));
        var reopened = DomainCatalog.open(snapshot, copy.modelFile("Painting"), copy);
        assertEquals(8, reopened.instancesOf("Painter").size());
        for (var card : reopened.instancesOf("Painter")) {
            var sources = assertInstanceOf(List.class, FieldSet.of(card).read(InstanceSources.FIELD));
            assertTrue(sources.stream().anyMatch(value -> {
                var fields = FieldSet.of(assertInstanceOf(InstanceSources.Entry.class, value));
                return fields.read(fields.displayField().name()) instanceof LinkedTextSequence caption
                        && caption.urls().contains(CITATION);
            }), card.getDisplayName());
        }
    }

    @Test void unresolvedAndAmbiguousRowsAreReportedWithoutAdmittingTheirLinks() throws Exception {
        var html = """
                <h2>Members</h2>
                <ul>
                  <li><a href="/wiki/Known">Known</a></li>
                  <li><a href="/wiki/Missing">Missing</a></li>
                  <li><a href="/wiki/First">First</a> and <a href="/wiki/Second">Second</a></li>
                  <li>Unlinked</li>
                </ul>
                """;
        var context = new QueryContext()
                .with(WikipediaArticleClient.class, new WikipediaArticleClient(uri -> {
                    assertEquals(WikidataLanguageDefaults.CODE + ".wikipedia.org", uri.getHost());
                    return article("Roster", html);
                }))
                .with(WikimediaEntityLookup.class, new WikimediaEntityLookup(uri -> {
                    assertEquals(WikidataLanguageDefaults.CODE + ".wikipedia.org", uri.getHost());
                    assertTrue(uri.getQuery().endsWith("&titles=Known|Missing"));
                    return pageProperties(Map.of("Known", "Q1"));
                }));
        var operation = new WikipediaListPopulationOperation();
        var recipe = new SourceRecipe("wikipedia", operation.id(), Map.of("article", "Roster", "section", "Members"));
        var result = operation.acquisition(recipe).query().execute(context);
        assertEquals(List.of(EntityRef.wikidata("Q1")), result.members());
        assertEquals(Set.of("Missing", "First and Second", "Unlinked"), Set.copyOf(result.unresolvedSourceRecords()));

        var changed = new SourceRecipe("wikipedia", operation.id(), Map.of("article", "Roster", "section", "Guests"));
        assertThrows(IOException.class, () -> operation.acquisition(changed).query().execute(context));
    }

    private static String article(String title, String html) throws IOException {
        return JSON.writeValueAsString(Map.of("parse", Map.of("title", title, "text", html, "revid", 9275398)));
    }

    private static String pageProperties(Map<String, String> matches) throws IOException {
        var pages = new LinkedHashMap<String, Map<String, Object>>();
        matches.forEach((title, qid) -> pages.put(title, Map.of("title", title, "pageprops", Map.of("wikibase_item", qid))));
        return JSON.writeValueAsString(Map.of("query", Map.of("pages", List.copyOf(pages.values()))));
    }
}
