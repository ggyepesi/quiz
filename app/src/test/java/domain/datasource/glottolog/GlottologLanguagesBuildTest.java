package domain.datasource.glottolog;

import dataset.DomainStorage;
import domain.DomainSchemas;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.build.ProjectBuild;
import domain.compile.transform.MaterializedPopulationStore;
import domain.config.GeneratedProjectModelStore;
import domain.config.PopulationSelection;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthOutlines;
import domain.datasource.naturalearth.NaturalEarthOutlines.Shapes;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.field.FieldRef;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import objectview.media.MediaValue;
import objectview.plan.TypeShape;
import objectview.plan.ViewDefaults;
import objectview.search.SearchPanel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.FakeWikidataSparqlClient;
import wikidata.WikidataBinding;
import wikidata.api.FakeWikidataApiClient;
import wikidata.api.WikidataApiClient.ApiReference;
import wikidata.api.WikidataApiClient.ApiStatement;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.LogText;
import work.LogKind;
import work.LogNode;
import work.QueryContext;
import work.WorkflowRecorder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import quiz.web.ViewableJson;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlottologLanguagesBuildTest {
    @TempDir Path directory;

    @Test void buildKeepsQidsAndSavesCatalogueOnlyLanguagesWithTheirFamilies() throws Exception {
        var store = new GeneratedProjectModelStore();
        var storage = DomainStorage.in(directory.toFile());
        var model = store.load(Path.of("../data/wikidata/languages/languages.model.json").toFile());
        for (var selection : model.selections()) {
            if (!(selection instanceof PopulationSelection population)) continue;
            population.instanceQids(population.className().equals("Language") ? List.of("Q1860") : List.of("Q55790"));
        }
        store.save(model, storage.modelFile("Languages"));
        var archive = new AtomicInteger();
        var zip = catalogueZip();
        var api = new FakeWikidataApiClient()
                .entity("Q1860", "English")
                .entity("Q150", "French")
                .entity("Q63214981", "Barikewa")
                .statement("Q150", "P218", "Q150$iso", "fr", Map.of())
                .entity("Q159", "Russia")
                .entity("Q1376671", "Ethnologue")
                .statement("Q1860", "P1098", new ApiStatement("Q1860$one", "37831", "quantity",
                        Map.of("P585", List.of("+2010-00-00T00:00:00Z"),
                                "P518", List.of("Q159"), "P3005", List.of("Q159")),
                        "normal", List.of(new ApiReference("reference-1",
                                Map.of("P854", List.of("https://example.test/census"))))))
                .statement("Q1860", "P1098", new ApiStatement("Q1860$two", "37831", "quantity",
                        Map.of(), "normal", List.of(new ApiReference("reference-2",
                                Map.of("P248", List.of("Q1376671"))))))
                .statement("Q1860", "P1098", new ApiStatement("Q1860$three", "48000", "quantity",
                        Map.of(), "normal", List.of()))
                .entity("Q55790", "Germanic");
        var log = new ArrayList<String>();
        var recorder = new WorkflowRecorder(new LogNode(LogKind.WORKFLOW, "Build Languages"));
        try (var source = new FakeWikidataSparqlClient() {
            @Override public List<WikidataBinding> query(String query) {
                if (query.contains("wdt:P1394 ?code")) {
                    return List.of(code("Q1860", "engl1234"), code("Q55790", "germ1234"),
                            code("Q72", "ambi1234"), code("Q73", "ambi1234"),
                            code("Q63214981", "bari1298"), code("Q7089905", "bari1298"));
                }
                if (query.contains("wdt:P220 ?code")) {
                    return List.of(code("Q1860", "eng"), code("Q150", "fra"),
                            code("Q72", "amb"), code("Q73", "amb"),
                            code("Q63214981", "jbk"), code("Q7089905", "mgx"));
                }
                if (query.contains("wd:Q1860")) return List.of(value("Q1860", "English"));
                if (query.contains("wd:Q55790")) return List.of(value("Q55790", "Germanic"));
                return List.of();
            }
        }) {
            var maps = new NaturalEarthData(directory.resolve("natural-earth")) {
                @Override public Shapes shapes() {
                    var land = new NaturalEarthOutlines.Ring(List.of(
                            new double[]{114, 2}, new double[]{118, 2}, new double[]{118, 6}, new double[]{114, 6}),
                            false, "Borneo");
                    return new Shapes(Map.of("my", List.of(land)), List.of());
                }
            };
            var context = WikidataAccess.of(source, api).with(Datasource.DBPEDIA, source)
                    .bindTo(new QueryContext().withRecorder(recorder))
                    .with(NaturalEarthData.class, maps)
                    .with(GlottologDatasourceProvider.Archive.class, uri -> {
                        archive.incrementAndGet();
                        return new ByteArrayInputStream(zip);
                    });
            var run = ProjectBuild.run(model, storage, context, log::add);
            assertEquals(ProjectBuild.State.CURRENT, run.outcome(),
                    () -> run + "\n" + String.join("\n", log) + "\n" + LogText.toText(recorder.root()));
        }
        assertEquals(1, archive.get(), "both classes share the same catalogue acquisition");
        assertTrue(LogText.toText(recorder.root()).contains("Ambiguous, example (ambi1234)"));
        var reopened = DomainCatalog.openProject(storage.snapshotFile("Languages"), storage.modelFile("Languages"), storage);
        var savedModel = store.load(storage.modelFile("Languages"));
        var seed = savedModel.selections().stream().filter(selection -> selection.name().equals("Existing Wikidata languages"))
                .map(PopulationSelection.class::cast).findFirst().orElseThrow();
        assertEquals(List.of("Q1860"), seed.instanceQids());
        var publication = savedModel.selections().stream().filter(selection -> selection.name().equals("All languages"))
                .map(PopulationSelection.class::cast).findFirst().orElseThrow();
        var published = MaterializedPopulationStore.loadPublished(savedModel, publication, storage);
        assertEquals(5, published.size());
        assertEquals(List.of("abai1241"),
                FieldSet.of(member(published, "glottolog:abai1241")).read("glottocodes"));
        assertEquals(List.of("bari1298"),
                FieldSet.of(member(published, "Q63214981")).read("glottocodes"));
        var languages = reopened.instancesOf("Language");
        var families = reopened.instancesOf("LanguageFamily");
        assertEquals(5, languages.size());
        var english = member(languages, "Q1860");
        var counts = ((List<?>) FieldSet.of(english).read("speakerCounts")).stream()
                .map(Viewable.class::cast).toList();
        assertEquals(3, counts.size(), "equal quantities from distinct claims stay separate");
        var firstCount = FieldSet.of(member(counts, "Q1860$one"));
        var secondCount = FieldSet.of(member(counts, "Q1860$two"));
        var thirdCount = FieldSet.of(member(counts, "Q1860$three"));
        assertEquals("37831", firstCount.read("count").toString());
        assertEquals("37831", secondCount.read("count").toString());
        assertEquals("48000", thirdCount.read("count").toString());
        assertEquals("2010", firstCount.read("date").toString());
        assertEquals("Russia", ((Viewable) ((List<?>) firstCount.read("appliesTo")).getFirst()).getDisplayName());
        assertEquals("Russia", ((Viewable) ((List<?>) firstCount.read("place")).getFirst()).getDisplayName());
        String citations = WikidataDatasourceProvider.STATEMENT_CITATIONS.name();
        var firstCitation = assertInstanceOf(LinkedTextSequence.class, firstCount.read(citations));
        var secondCitation = assertInstanceOf(LinkedTextSequence.class, secondCount.read(citations));
        assertEquals(LinkedTextSequence.link("example.test", "https://example.test/census"), firstCitation.parts().getFirst());
        assertEquals(LinkedTextSequence.link("Ethnologue", "https://www.wikidata.org/wiki/Q1376671"),
                secondCitation.parts().getFirst());
        assertNull(thirdCount.read(citations));
        var cardDefaults = ViewDefaults.newView(
                TypeShape.of(english, reopened.fieldSchema("Language"), reopened::fieldSchema));
        var countDetails = cardDefaults.getFieldConfig("speakerCounts");
        assertTrue(countDetails.getFields().keySet().containsAll(List.of("count", "date", "place", "appliesTo", citations)));
        assertFalse(countDetails.hasField("language"), "count details omit the back-link to their owner");
        assertTrue(reopened.servedTypes().stream().noneMatch(type -> type.equals("SpeakerCount")));
        var french = member(languages, "Q150");
        var abai = member(languages, "glottolog:abai1241");
        var ambiguous = member(languages, "glottolog:ambi1234");
        var barikewa = member(languages, "Q63214981");
        assertEquals("Abai Tubu-Abai Sembuak", abai.getDisplayName());
        assertEquals("Ambiguous, example", ambiguous.getDisplayName());
        assertEquals(List.of("abai1241"), FieldSet.of(abai).read("glottocodes"));
        assertEquals(List.of("ambi1234"), FieldSet.of(ambiguous).read("glottocodes"));
        assertEquals("Barikewa", barikewa.getDisplayName());
        assertEquals(List.of("jbk"), FieldSet.of(barikewa).read("iso6393"));
        assertEquals(List.of("fr"), FieldSet.of(french).read("iso6391"));
        var image = assertInstanceOf(MediaValue.class, FieldSet.of(abai).read("location"));
        assertTrue(image.mediaUrl().startsWith("data:image/png;base64,"));
        var png = ImageIO.read(new ByteArrayInputStream(
                Base64.getDecoder().decode(image.mediaUrl().split(",", 2)[1])));
        assertNotEquals(png.getRGB(png.getWidth() / 2 + 12, png.getHeight() / 2),
                png.getRGB(png.getWidth() / 2, png.getHeight() / 2),
                "the saved map has a visible marker");
        var card = ViewableJson.of(abai);
        assertTrue(card.fields().stream().noneMatch(field -> field.name().equals("glottocodes")));
        SwingUtilities.invokeAndWait(() -> {
            // Reopening a snapshot saved before the option existed still uses the
            // model's default, even when the sample carries the old field declaration.
            var oldSample = new WikidataDynamicObject(abai.getIdentifier(), abai.getDisplayName());
            oldSample.put("glottocodes", List.of("abai1241"));
            oldSample.dynamicFieldSchema(() -> reopened.fieldSchema("Language").fields().stream()
                    .map(field -> FieldRef.withHiddenByDefault(field, false)).toList());
            var fieldTypes = DomainSchemas.fieldTypes(reopened, "Language");
            var search = new SearchPanel(oldSample.getClass(), oldSample, null, List.of(), fieldTypes);
            assertTrue(fieldTypes.fieldNames().contains("glottocodes"));
            assertFalse(search.getViewConfig().hasField("glottocodes"));
        });
        assertTrue(card.fields().stream().anyMatch(field ->
                field.name().equals("location") && field.kind().equals("image")));
        assertTrue(card.fields().stream().anyMatch(field ->
                field.name().equals("glottologMap") && field.kind().equals("link")
                        && field.url().equals("https://glottolog.org/resource/languoid/id/abai1241.bigmap.html")));
        assertTrue(ViewableJson.of(french).fields().stream().noneMatch(field ->
                field.name().equals("location") || field.name().equals("glottologMap")));
        var germanic = member(families, "Q55790");
        var murutic = member(families, "glottolog:muru1275");
        var abanyom = member(families, "glottolog:aban1245");
        var northernBakor = member(families, "glottolog:nort3374");
        assertSame(germanic, ((List<?>) FieldSet.of(english).read("families")).getFirst());
        assertEquals(List.of(murutic), FieldSet.of(abai).read("families"));
        assertEquals(List.of(abanyom), FieldSet.of(ambiguous).read("families"));
        assertEquals(List.of("aban1245"), FieldSet.of(abanyom).read("glottocodes"));
        assertTrue(ViewableJson.of(abanyom).fields().stream()
                .noneMatch(field -> field.name().equals("glottocodes")));
        assertEquals(List.of(northernBakor), FieldSet.of(abanyom).read("parentFamilies"));
        assertEquals(List.of(abai), FieldSet.of(murutic).read("members"));
        assertEquals(List.of(ambiguous), FieldSet.of(abanyom).read("members"));
    }

    private static Viewable member(List<? extends Viewable> members, String id) {
        return members.stream().filter(value -> id.equals(value.getIdentifier())).findFirst().orElseThrow();
    }

    private static WikidataBinding code(String qid, String code) {
        return new WikidataBinding(Map.of("item", "http://www.wikidata.org/entity/" + qid, "code", code));
    }

    private static WikidataBinding value(String qid, String label) {
        return new WikidataBinding(Map.of("value", "http://www.wikidata.org/entity/" + qid, "valueLabel", label));
    }

    private static byte[] catalogueZip() throws Exception {
        String csv = """
                id,parent_id,name,level,iso639P3code,bookkeeping,latitude,longitude
                germ1234,,Germanic,family,,False,,
                grea1294,,Greater Murutic,family,,False,,
                muru1275,grea1294,Murutic,family,,False,,
                nort3374,,Northern Bakor,family,,False,,
                aban1245,nort3374,Abanyom-Nkem-Nkum,family,,False,,
                engl1234,germ1234,English,language,eng,False,,
                fran1234,germ1234,French,language,fra,False,,
                abai1241,muru1275,Abai Tubu-Abai Sembuak,language,,False,3.524226,116.162455
                ambi1234,aban1245,"Ambiguous, example",language,amb,False,,
                bari1298,,Barikewa,language,jbk,False,,
                dial1234,engl1234,Dialect,dialect,,False,,
                book1234,,Placeholder,language,,True,,
                """;
        var bytes = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(bytes)) {
            out.putNextEntry(new ZipEntry("languoid.csv"));
            out.write(csv.getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }
}
