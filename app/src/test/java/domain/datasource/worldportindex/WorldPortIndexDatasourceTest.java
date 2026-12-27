package domain.datasource.worldportindex;

import dataset.DomainStorage;
import domain.build.CompiledPipelineRun;
import domain.build.PipelineRequest;
import domain.build.PopulationSourceExecution;
import domain.compile.rule.RuleTreeCompiler;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.EntityRef;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.provenance.InstanceSources;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.query.core.WikidataAccess;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The index adds port cards without mistaking reused identifiers or settlement items for ports. */
class WorldPortIndexDatasourceTest {
    private static final DomainStorage STORAGE = DomainStorage.in(new File("../data/wikidata"));

    @TempDir File directory;

    @Test void harbourKeepsThePilotAndAcquiresOnlyUnambiguousPortsFromTheDeclaredSource() throws Exception {
        var model = new GeneratedProjectModelStore().load(STORAGE.modelFile("Geography"));
        var harbour = model.findClass("Harbour");
        var plan = CompiledPipelineRun.compile(PipelineRequest.generateClassPreview(
                model.copyWithRoot(harbour), harbour.className(), 200));
        assertFalse(plan.blocked(), plan::explain);
        assertEquals(13, harbour.seedQids().size());
        var declaration = model.datasourceMethod(WorldPortIndexDatasourceProvider.ID,
                WorldPortIndexDatasourceProvider.POPULATION);
        assertNotNull(declaration);
        assertEquals("Datasources", declaration.owner().importedFrom());
        var sources = ModelSourceExecutionPlan.synchronizeAndCompile(plan.request().model(), Datasources.standard());
        var step = sources.steps(SourceBindingTarget.additionalClassPopulation("Harbour")).getFirst();
        var acquisition = step.prepared().configuration(PopulationAcquisition.class);
        assertNotNull(acquisition);
        byte[] archive = zip("""
                World Port Index Number,Main Port Name,Harbor Size,Harbor Use
                31140.0,"Rotterdam, Netherlands",Large,Unknown
                43510,Varna,Large,Unknown
                30900,Bremen,Large,Unknown
                30810,Bremerhaven,Large,Unknown
                55150,Wellington,Large,Cargo
                16080,Los Angeles,Large,Unknown
                7620,Port Chester,Very Small,Unknown
                8080,Chester,Large,Unknown
                1000,Duplicate row,Large,Unknown
                1000,Second row,Small,Unknown
                1001,Only a settlement,Large,Unknown
                1002,Military port,Large,Military
                1003,Ferry terminal,Large,Ferry
                """);
        try (var sparql = new WikidataSparqlClient("Quiz test") {
            @Override public List<WikidataBinding> query(String query) {
                assertTrue(query.contains("wdt:P7625"));
                assertTrue(query.contains("wdt:P31"));
                assertTrue(query.contains("\"16080\""));
                assertFalse(query.contains("\"7620\""));
                assertFalse(query.contains("\"1002\""));
                assertFalse(query.contains("\"1003\""));
                return List.of(
                        binding("31140", "Q1027807", "Q15310171", "31140"),
                        binding("31140", "Q1027807", "Q43229", "31140"),
                        binding("43510", "Q1567857", "Q15310171", "43510"),
                        binding("30900", "Q850424", "Q15310171", "30810"),
                        binding("30900", "Q850424", "Q15310171", "30900"),
                        binding("30810", "Q850424", "Q15310171", "30900"),
                        binding("30810", "Q850424", "Q15310171", "30810"),
                        binding("55150", "Q1502095", "Q283202", "55150"),
                        binding("55150", "Q34966974", "Q44782", "55150"),
                        binding("8080", "Q65063954", "Q44782", "8080"),
                        binding("8080", "Q65063954", "Q44782", "7620"),
                        binding("1000", "Q50", "Q15310171", "1000"),
                        binding("1001", "Q65", "Q515", "1001"),
                        new WikidataBinding(Map.of("number", "16080")));
            }
        }) {
            var context = WikidataAccess.of(sparql, null).bind()
                    .with(WorldPortIndexDatasourceProvider.Archive.class, uri -> new ByteArrayInputStream(archive));
            var output = acquisition.query().execute(context);
            var rotterdam = EntityRef.wikidata("Q1027807");
            var varna = EntityRef.wikidata("Q1567857");
            assertEquals(List.of(rotterdam, varna), output.members());
            assertEquals(7, output.unresolvedSourceRecords().size());
            assertTrue(output.unresolvedSourceRecords().stream().anyMatch(row ->
                    row.contains("Bremen") && row.contains("30810") && row.contains("Q850424")));
            assertTrue(output.unresolvedSourceRecords().stream().anyMatch(row ->
                    row.contains("Wellington") && row.contains("Q1502095") && row.contains("Q34966974")));
            assertTrue(output.unresolvedSourceRecords().stream().anyMatch(row ->
                    row.contains("Chester") && row.contains("7620")));
            assertTrue(output.unresolvedSourceRecords().stream().anyMatch(row ->
                    row.contains("Los Angeles") && row.contains("no Wikidata item")));
            var source = output.sources().get(rotterdam).getFirst();
            assertEquals("31140", source.id());
            assertEquals("Rotterdam, Netherlands (WPI 31140) · World Port Index", source.label());
            assertEquals(step.recipe().parameter("archive"), source.url());

            var additional = PopulationSourceExecution.additionalPopulation(harbour, sources,
                    () -> RuleTreeCompiler.compileClass(harbour, model), context, GenerationLog.NOOP);
            assertEquals(output.sources(), additional.sources());
            var identities = additional.plans().getFirst().includedQids();
            assertEquals(Set.of("Q1027807", "Q1567857"), Set.copyOf(identities));
            assertTrue(harbour.seedQids().contains(varna.id()));
            assertFalse(harbour.seedQids().contains(rotterdam.id()));

            var port = new WikidataDynamicObject(rotterdam.id(), "Port of Rotterdam");
            port.type("Harbour");
            PopulationSourceExecution.retainSources(List.of(port), additional.sources());
            var snapshot = new File(directory, "geography.snapshot.json");
            new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(port), snapshot, model);
            var reopened = DomainCatalog.openProject(snapshot, STORAGE.modelFile("Geography"), STORAGE);
            var fields = FieldSet.of(card(reopened.instancesOf("Harbour"), rotterdam.id()));
            List<?> entries = assertInstanceOf(List.class, fields.read(InstanceSources.FIELD));
            var entry = entries.stream().filter(InstanceSources.Entry.class::isInstance)
                    .map(InstanceSources.Entry.class::cast)
                    .filter(value -> WorldPortIndexDatasourceProvider.ID.equals(value.provenance()))
                    .findFirst().orElseThrow();
            var entryFields = FieldSet.of(entry);
            var caption = assertInstanceOf(LinkedTextSequence.class,
                    entryFields.read(entryFields.displayField().name()));
            assertEquals(List.of(source.url()), caption.urls());
        }
    }

    @Test void theSavedBlackSeaPilotStillHasItsCargoSourcesAndReciprocalLinks() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(STORAGE.snapshotFile("Geography").isFile()
                && STORAGE.snapshotFile("Countries").isFile(), "The local saved projects are not checked in");
        var geography = DomainCatalog.openProject(STORAGE.snapshotFile("Geography"), STORAGE.modelFile("Geography"), STORAGE);
        var countries = DomainCatalog.openProject(STORAGE.snapshotFile("Countries"), STORAGE.modelFile("Countries"), STORAGE);
        var harbours = geography.instancesOf("Harbour");
        assertEquals(13, harbours.size());
        var ranked = harbours.stream().filter(card -> FieldSet.of(card).read("cargoTonnes") != null).toList();
        assertEquals(11, ranked.size());
        for (var port : ranked) {
            var fields = FieldSet.of(port);
            assertNotNull(fields.read("cargoYear"));
            assertTrue(String.valueOf(fields.read("cargoSource")).startsWith("https://"));
        }
        var port = FieldSet.of(card(harbours, "Q1567857"));
        assertTrue(references(port.read("waters")).contains("Q166"));
        assertTrue(references(port.read("settlements")).contains("Q6506"));
        assertTrue(references(port.read("countries")).contains("Q219"));
        var sea = FieldSet.of(card(geography.instancesOf("BodyOfWater"), "Q166"));
        assertTrue(references(sea.read("harbours")).contains("Q1567857"));
        var varna = FieldSet.of(card(countries.instancesOf("Settlement"), "Q6506"));
        assertTrue(references(varna.read("harbours")).contains("Q1567857"));
        var bulgaria = FieldSet.of(card(countries.instancesOf("Country"), "Q219"));
        var geographyFields = FieldSet.of(assertInstanceOf(Viewable.class, bulgaria.read("geography")));
        assertTrue(references(geographyFields.read("harbours")).contains("Q1567857"));
    }

    private static Viewable card(List<Viewable> cards, String qid) {
        return cards.stream().filter(card -> qid.equals(card.getIdentifier())).findFirst().orElseThrow();
    }

    private static Set<String> references(Object value) {
        List<?> values = assertInstanceOf(List.class, value);
        return values.stream()
                .map(item -> assertInstanceOf(Viewable.class, item))
                .map(Viewable::getIdentifier).collect(Collectors.toSet());
    }

    private static WikidataBinding binding(String number, String item, String type, String otherNumber) {
        return new WikidataBinding(Map.of("number", number, "item", item, "type", type, "otherNumber", otherNumber));
    }

    private static byte[] zip(String csv) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("UpdatedPub150.csv"));
            zip.write(csv.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }
}
