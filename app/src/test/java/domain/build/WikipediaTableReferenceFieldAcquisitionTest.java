package domain.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;
import wikipedia.WikipediaArticleClient;
import work.Query;
import work.QueryContext;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikipediaTableReferenceFieldAcquisitionTest {
    @Test void theCountriesPlanFillsBothFieldsFromOneArticleWithoutCuration() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/countries/countries.model.json"));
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

    private static WikidataDynamicObject country(String id) {
        var country = new WikidataDynamicObject(id, id);
        country.type("Country");
        return country;
    }
}
