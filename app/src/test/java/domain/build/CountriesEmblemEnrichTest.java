package domain.build;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.compile.transform.OwnedComponents;
import domain.compile.transform.PoolCopy;
import domain.compile.transform.ProductCompiler;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.commons.CommonsFileStatements;
import domain.datasource.commons.ImageStatementSources;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.provenance.CitedText;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import objectview.media.MediaValueData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quiz.web.ViewableJson;
import quiz.web.ViewableView;
import wikidata.MonolingualTextCodec;
import wikidata.api.WikidataApiClient;
import wikidata.api.WikidataApiClient.ApiEntity;
import wikidata.api.WikidataApiClient.ApiStatement;
import wikidata.explore.CommonsMedia;
import work.CancellationToken;

import java.io.File;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercise the selected-field acquisition used by Enrich with bounded, offline source responses. */
class CountriesEmblemEnrichTest {
    @TempDir File directory;

    @Test void selectedFieldsReadBothSourcesAndKeepEachSideSeparateOnReopen() throws Exception {
        var source = DomainStorage.in(new File("../data/wikidata"));
        var model = new GeneratedProjectModelStore().load(source.modelFile("Countries"));
        var brazil = country("Q155", "Brazil", "Flag of Brazil.svg", "Coat of arms of Brazil.svg");
        var canada = country("Q16", "Canada", "Flag of Canada (Pantone).svg", "Royal Coat of arms of Canada.svg");
        var mexico = country("Q96", "Mexico", "Flag of Mexico.svg", "Coat of arms of Mexico.svg");
        var paraguay = country("Q733", "Paraguay", "Flag of Paraguay.svg", "Coat of arms of Paraguay.svg");
        paraguay.put("reverseFlag", media("Flag of Paraguay (reverse).svg"));
        var other = country("Q1", "Other", "Flag of a new place.svg", "Other arms.svg");
        var variants = country("Q2", "Variants", "First flag.svg", "Other arms.svg");
        variants.put("currentFlag", List.of(media("First flag.svg"), media("Second flag.svg")));
        var pool = new ArrayList<>(PoolCopy.deepCopy(List.of(brazil, canada, mexico, paraguay, other, variants)));
        OwnedComponents.apply(model, pool, pool, GenerationLog.NOOP).addTo(pool);

        var objects = new SourceExecutionPlan.Field("EmblemDetails", "depictedObjects");
        var text = new SourceExecutionPlan.Field("EmblemDetails", "inscriptions");
        var selected = ModelSourceExecutionPlan.compileStored(model, Datasources.standard())
                .fieldValues(List.of(objects, text));
        assertEquals(6, selected.steps().size(), "Each selected field runs at all three ownership sites.");

        var wikidata = new WikidataFixture();
        var commons = new CommonsFixture();
        var services = services(wikidata, commons);
        var registry = new ExternalSourceFamilyRegistry(List.of(new ImageStatementAcquisition()));
        var result = ExternalSourceAcquisition.apply(model, pool, selected, services, GenerationLog.NOOP,
                new CancellationToken(), ExternalSourceAcquisition.FailurePolicy.STRICT, registry,
                Set.of(ImageStatementSources.FAMILY));
        assertTrue(result.complete(), result.failures().toString());
        assertEquals(1, commons.titleReads, "Both selected fields share the file resolution batch.");
        assertEquals(1, commons.statementReads, "Both selected fields share the statement batch.");
        assertTrue(commons.files.containsValue("First flag.svg"));
        assertTrue(commons.files.containsValue("Second flag.svg"));
        assertTrue(commons.files.containsValue("Flag of a new place.svg"), "The pilot has no country allowlist.");
        assertEquals(2, wikidata.claimBatches, "Read owner links and item statements once each.");
        assertEquals(1, wikidata.labelBatches);
        assertNull(paraguay.get("reverseFlagDetails"), "Enrich stages a copy before Apply.");

        var store = new WikidataDynamicObjectJsonStore();
        var saved = new File(directory, "countries.snapshot.json");
        store.saveWithFieldGraph(pool, saved, model);
        var reopened = store.loadAllWithFieldGraph(saved).objects();
        var front = details(reopened, "Q733", "flagDetails");
        var reverse = details(reopened, "Q733", "reverseFlagDetails");
        var arms = details(reopened, "Q733", "coatOfArmsDetails");
        assertEquals(List.of("REPUBLICA DEL PARAGUAY"), front.get("inscriptions"));
        assertEquals(List.of("PAZ Y JUSTICIA"), reverse.get("inscriptions"));
        assertEquals(List.of("REPUBLICA DEL PARAGUAY"), arms.get("inscriptions"));
        assertNull(front.get("depictedObjects"), "A shared flag item does not assign its motifs to either side.");
        assertEquals(List.of("Lion"), reverse.get("depictedObjects"));
        assertTrue(front.citedText("inscriptions").getFirst().url().contains("Q170465%24front"));
        assertTrue(reverse.citedText("inscriptions").getFirst().url().contains("M57%24lion"));
        assertTrue(arms.citedText("inscriptions").getFirst().url().contains("Q211759%24inscription"));

        var brazilFlag = details(reopened, "Q155", "flagDetails");
        assertEquals(List.of("ORDEM E PROGRESSO"), brazilFlag.get("inscriptions"));
        assertEquals(List.of("Southern Cross"), brazilFlag.get("depictedObjects"));
        assertEquals(2, brazilFlag.citedText("depictedObjects").size(), "Both statements support the same value.");
        assertEquals(List.of("Maple leaf"), details(reopened, "Q16", "flagDetails").get("depictedObjects"));
        assertEquals(List.of("Eagle"), details(reopened, "Q96", "coatOfArmsDetails").get("depictedObjects"));
        assertEquals(List.of("New place motif"), details(reopened, "Q1", "flagDetails").get("depictedObjects"));
        var variantCitings = details(reopened, "Q2", "flagDetails").citedText("inscriptions");
        assertEquals(List.of("FIRST", "SECOND"), variantCitings.stream().map(CitedText::value).toList());
        assertEquals(List.of("Commons statement · First flag.svg", "Commons statement · Second flag.svg"),
                variantCitings.stream().map(CitedText::source).toList());

        var schema = ProductCompiler.classSchemas(model).fieldSchema("EmblemDetails");
        reverse.dynamicFieldSchema(schema);
        var webFields = ViewableJson.of(reverse).fields();
        var webInscription = webFields.stream().filter(field -> field.name().equals("inscriptions"))
                .findFirst().orElseThrow();
        assertTrue(webInscription.links().stream().anyMatch(link ->
                reverse.citedText("inscriptions").getFirst().url().equals(link.url())));
        brazilFlag.dynamicFieldSchema(schema);
        var webDepictions = ViewableJson.of(brazilFlag).fields().stream()
                .filter(field -> field.name().equals("depictedObjects")).findFirst().orElseThrow();
        assertEquals(2, webDepictions.links().stream().map(ViewableView.LinkPart::url)
                .filter(java.util.Objects::nonNull).count());
    }

    @Test void unavailableWikidataEvidenceLeavesPreviouslySavedValuesInPlace() throws Exception {
        var model = new GeneratedProjectModelStore().load(DomainStorage.in(new File("../data/wikidata")).modelFile("Countries"));
        var owner = country("Q733", "Paraguay", "Flag of Paraguay.svg", "Coat of arms of Paraguay.svg");
        owner.put("reverseFlag", media("Flag of Paraguay (reverse).svg"));
        var pool = new ArrayList<>(List.of(owner));
        OwnedComponents.apply(model, pool, pool, GenerationLog.NOOP).addTo(pool);
        var reverse = details(pool, "Q733", "reverseFlagDetails");
        reverse.put("inscriptions", List.of("Earlier evidence"));
        var previous = new CitedText("Earlier evidence", "Earlier source", "https://example.test/earlier", "");
        reverse.citedText("inscriptions", List.of(previous));
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard())
                .fieldValues("EmblemDetails", "inscriptions");
        var wikidata = new WikidataFixture();
        wikidata.unavailable = Set.of("Q733");
        var sources = new ImageStatementAcquisition().acquire(new ExternalSourceFamily.Context(model, pool, plan,
                services(wikidata, new CommonsFixture()), GenerationLog.NOOP, new CancellationToken(), List.of()));

        assertEquals(List.of("Earlier evidence"), reverse.get("inscriptions"));
        assertEquals(List.of(previous), reverse.citedText("inscriptions"));
        assertTrue(sources.warnings().getFirst().contains("Flag of Paraguay (reverse).svg"));
    }

    private static SourceRuntimeServices services(WikidataFixture wikidata, CommonsFixture commons) {
        return SourceRuntimeServices.builder()
                .put(ImageStatementSources.ID, CommonsFileStatements.class, new CommonsFileStatements(commons::get))
                .put(WikidataDatasourceProvider.ID, WikidataApiClient.class, wikidata).build();
    }

    private static final class CommonsFixture {
        int titleReads;
        int statementReads;
        final Map<String, String> files = new LinkedHashMap<>();

        JsonNode get(URI request) throws Exception {
            var json = new ObjectMapper();
            var root = json.createObjectNode();
            String query = request.getRawQuery();
            if (query.startsWith("action=query&")) {
                titleReads++;
                var pages = root.putObject("query").putArray("pages");
                for (String title : parameter(query, "titles").split("\\|")) {
                    int pageId = files.size() + 1;
                    files.put("M" + pageId, title.substring("File:".length()));
                    pages.addObject().put("title", title).put("pageid", pageId);
                }
                return root;
            }
            statementReads++;
            var entities = root.putObject("entities");
            for (String id : parameter(query, "ids").split("\\|")) {
                String filename = files.get(id);
                var entity = entities.putObject(id).put("id", id);
                if ("Flag of Canada (Pantone).svg".equals(filename)) {
                    entity.put("missing", "");
                    continue;
                }
                var statements = entity.putObject("statements");
                switch (filename) {
                    case "Flag of Brazil.svg" -> statements.putArray("P180").add(depiction("M4$crux", "Q123", ""));
                    case "Flag of Paraguay (reverse).svg" ->
                            statements.putArray("P180").add(depiction("M57$lion", "Q140", "PAZ Y JUSTICIA"));
                    case "Flag of a new place.svg" -> statements.putArray("P180").add(depiction("M3$motif", "Q158", ""));
                    case "First flag.svg" -> statements.putArray("P1684").add(inscription("M71$text", "FIRST"));
                    case "Second flag.svg" -> statements.putArray("P1684").add(inscription("M72$text", "SECOND"));
                    default -> { }
                }
            }
            return root;
        }

        private static String parameter(String query, String name) {
            return URLDecoder.decode(query.split("&" + name + "=")[1], StandardCharsets.UTF_8);
        }

        private static JsonNode depiction(String id, String qid, String inscription)
                throws Exception {
            String qualifiers = inscription.isBlank() ? "{}" : """
                    {"P1684":[{"datavalue":{"type":"monolingualtext","value":{"text":"%s","language":"es"}}}]}
                    """.formatted(inscription);
            return new ObjectMapper().readTree("""
                    {"id":"%s","rank":"normal","mainsnak":{"datavalue":{"type":"wikibase-entityid","value":{"id":"%s"}}},"qualifiers":%s}
                    """.formatted(id, qid, qualifiers));
        }

        private static JsonNode inscription(String id, String text) throws Exception {
            return new ObjectMapper().readTree("""
                    {"id":"%s","rank":"normal","mainsnak":{"datavalue":{"type":"monolingualtext","value":{"text":"%s","language":"en"}}}}
                    """.formatted(id, text));
        }
    }

    private static final class WikidataFixture extends WikidataApiClient {
        int claimBatches;
        int labelBatches;
        Set<String> unavailable = Set.of();
        private final Map<String, Map<String, List<ApiStatement>>> claims = new LinkedHashMap<>();

        WikidataFixture() {
            super("Emblem fixture");
            claim("Q155", "P163", "", "Q82194");
            claim("Q16", "P163", "", "Q80110");
            claim("Q96", "P237", "", "Q170867");
            claim("Q733", "P163", "", "Q170465");
            claim("Q733", "P237", "", "Q211759");
            claim("Q82194", "P18", "", "Flag of Brazil.svg");
            claim("Q82194", "P180", "Q82194$crux", "Q123");
            claim("Q82194", "P1684", "Q82194$inscription", MonolingualTextCodec.encode("ORDEM E PROGRESSO", "pt"));
            claim("Q80110", "P18", "", "Flag of Canada (Pantone).svg");
            claim("Q80110", "P180", "Q80110$leaf", "Q125");
            claim("Q170867", "P18", "", "Coat of arms of Mexico.svg");
            claim("Q170867", "P180", "Q170867$eagle", "Q127");
            put("Q170465", "P18", new ApiStatement("Q170465$front", "Flag of Paraguay.svg",
                    Map.of("P1684", List.of(MonolingualTextCodec.encode("REPUBLICA DEL PARAGUAY", "es"))), "preferred", List.of()));
            claim("Q170465", "P18", "Q170465$reverse", "Flag of Paraguay (reverse).svg");
            claim("Q170465", "P180", "Q170465$shared", "Q127");
            claim("Q170465", "P1684", "Q170465$shared-inscription", "This wording has no side");
            claim("Q211759", "P18", "", "Coat of arms of Paraguay.svg");
            claim("Q211759", "P1684", "Q211759$inscription", "REPUBLICA DEL PARAGUAY");
        }

        private void claim(String owner, String property, String id, String value) {
            put(owner, property, new ApiStatement(id, value, Map.of()));
        }

        private void put(String owner, String property, ApiStatement statement) {
            claims.computeIfAbsent(property, ignored -> new LinkedHashMap<>())
                    .computeIfAbsent(owner, ignored -> new ArrayList<>()).add(statement);
        }

        @Override public PartialStatements getStatementsByPropertyPartial(List<String> qids, List<String> pids,
                BatchLog log, StatementBatchCommitter committer, StatementDetail detail) {
            claimBatches++;
            assertEquals(StatementDetail.RANKED, detail, "Competing ordinary-rank images must remain visible.");
            var result = new LinkedHashMap<String, Map<String, List<ApiStatement>>>();
            for (String pid : pids) {
                for (String qid : qids) {
                    var found = claims.getOrDefault(pid, Map.of()).get(qid);
                    if (found != null && !unavailable.contains(qid)) {
                        result.computeIfAbsent(pid, ignored -> new LinkedHashMap<>()).put(qid, found);
                    }
                }
            }
            var missing = qids.stream().filter(unavailable::contains).toList();
            return new PartialStatements(result, missing.isEmpty() ? 0 : 1, missing);
        }

        @Override public PartialEntities getEntityLabelsPartial(List<String> qids, Set<String> languages, BatchLog log) {
            labelBatches++;
            var names = Map.of("Q123", "Southern Cross", "Q125", "Maple leaf", "Q127", "Eagle",
                    "Q140", "Lion", "Q158", "New place motif");
            var result = new LinkedHashMap<String, ApiEntity>();
            qids.forEach(qid -> result.put(qid, new ApiEntity(qid, names.get(qid), Map.of(), false)));
            return new PartialEntities(result, 0);
        }
    }

    private static WikidataDynamicObject details(List<WikidataDynamicObject> pool, String id, String field) {
        return (WikidataDynamicObject) pool.stream()
                .filter(object -> id.equals(object.qid()) && object.directClassNames().contains("Country"))
                .findFirst().orElseThrow().get(field);
    }

    private static WikidataDynamicObject country(String id, String name, String flag, String arms) {
        var country = new WikidataDynamicObject(id, name);
        country.type("Country");
        country.put("currentFlag", List.of(media(flag)));
        country.put("coatOfArms", media(arms));
        return country;
    }

    private static MediaValueData media(String file) {
        return new MediaValueData(file, CommonsMedia.filePathUrl(file), true);
    }
}
