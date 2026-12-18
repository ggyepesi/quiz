package domain.build;

import aux.FlexibleDate;
import dataset.DomainStorage;
import domain.config.GeneratedProjectModelStore;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.field.FieldSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.FakeWikidataSparqlClient;
import wikidata.WikidataBinding;
import wikidata.api.FakeWikidataApiClient;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class USPresidentsBuildTest {
    private static final String OFFICE = "Q11696";
    private static final String CLEVELAND = "Q35171";
    private static final String TRUMP = "Q22686";

    @TempDir Path root;

    @Test void buildsOneCardPerPresidentAndReopensBothNonconsecutiveTerms() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var modelFile = storage.modelFile("US Presidents");
        var personFile = storage.modelFile("Person");
        Files.createDirectories(modelFile.toPath().getParent());
        Files.createDirectories(personFile.toPath().getParent());
        Files.copy(Path.of("../data/wikidata/uspresidents/uspresidents.model.json"), modelFile.toPath());
        Files.copy(Path.of("../data/wikidata/person/person.model.json"), personFile.toPath());
        var model = new GeneratedProjectModelStore().load(modelFile);
        var discovered = new AtomicBoolean();
        try (var sparql = new FakeWikidataSparqlClient() {
            @Override public List<WikidataBinding> query(String query) {
                if (!query.contains("?subject wdt:P39")) return List.of();
                assertTrue(query.contains("wd:" + OFFICE), query);
                assertTrue(query.contains("?subject wdt:P31"), query);
                assertTrue(query.contains("wd:Q5"), query);
                discovered.set(true);
                return List.of(new WikidataBinding(Map.of("subject", CLEVELAND)),
                        new WikidataBinding(Map.of("subject", TRUMP)));
            }
        }) {
            var api = new FakeWikidataApiClient()
                    .entity(CLEVELAND, "Grover Cleveland", Map.of("P31", List.of("Q5")))
                    .entity(TRUMP, "Donald Trump", Map.of("P31", List.of("Q5")))
                    .entity(OFFICE, "President of the United States")
                    .statement(CLEVELAND, "P39", CLEVELAND + "$first", OFFICE, dates("22", "1885-03-04", "1889-03-04"))
                    .statement(CLEVELAND, "P39", CLEVELAND + "$second", OFFICE, dates("24", "1893-03-04", "1897-03-04"))
                    .statement(CLEVELAND, "P39", CLEVELAND + "$governor", "Q960346", Map.of())
                    .statement(TRUMP, "P39", TRUMP + "$first", OFFICE, dates("45", "2017-01-20", "2021-01-20"))
                    .statement(TRUMP, "P39", TRUMP + "$second", OFFICE, dates("47", "2025-01-20", ""));
            var context = WikidataAccess.of(sparql, api).with(Datasource.DBPEDIA, sparql).bind();
            var report = ProjectBuild.run(model, storage, context, null);
            assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report.toString());
        }
        assertTrue(discovered.get(), "Build found presidents through the configured office");

        var reopened = DomainCatalog.openRun(storage.snapshotFile(model.name()), modelFile, storage, ignored -> { });
        try {
            assertFalse(reopened.loaded().stale(), reopened.loaded()::staleWarning);
            var presidents = reopened.domain().instances().stream()
                    .filter(instance -> "President".equals(instance.typeName()))
                    .collect(Collectors.toMap(Viewable::getIdentifier, instance -> instance));
            assertEquals(2, presidents.size());
            assertEquals("Person", reopened.domain().baseType("President"));
            assertTrue(reopened.domain().fieldSchema("President").fields().stream()
                    .anyMatch(field -> "image".equals(field.name())));
            assertTerms(presidents.get(CLEVELAND), Map.of("22", List.of("1885-03-04", "1889-03-04"),
                    "24", List.of("1893-03-04", "1897-03-04")));
            assertTerms(presidents.get(TRUMP), Map.of("45", List.of("2017-01-20", "2021-01-20"),
                    "47", List.of("2025-01-20", "")));
        } finally {
            reopened.loaded().run().runtime().close();
        }
    }

    private static void assertTerms(Viewable president, Map<String, List<String>> expected) {
        var terms = assertInstanceOf(Collection.class, FieldSet.of(president).read("terms"));
        assertEquals(expected.size(), terms.size());
        var datesByNumber = new LinkedHashMap<String, List<String>>();
        for (Object value : terms) {
            var term = assertInstanceOf(Viewable.class, value);
            var fields = FieldSet.of(term);
            String number = assertInstanceOf(String.class, fields.read("number"));
            assertEquals("Presidency " + number, term.getDisplayName());
            datesByNumber.put(number, List.of(date(fields.read("startDate")), date(fields.read("endDate"))));
            assertEquals(president.getIdentifier(),
                    assertInstanceOf(Viewable.class, fields.read("president")).getIdentifier());
        }
        assertEquals(expected, datesByNumber);
    }

    private static String date(Object value) {
        return value == null ? "" : assertInstanceOf(FlexibleDate.class, value).format();
    }

    private static Map<String, List<String>> dates(String number, String start, String end) {
        return Map.of("P1545", List.of(number), "P580", List.of("+" + start + "T00:00:00Z"),
                "P582", end.isEmpty() ? List.of() : List.of("+" + end + "T00:00:00Z"));
    }
}
