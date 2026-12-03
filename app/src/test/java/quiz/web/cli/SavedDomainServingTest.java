package quiz.web.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.curation.CuratedInstance;
import domain.curation.ManualCuration;
import domain.datasource.schema.FieldType;
import domain.persistence.DatasetRegistry;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A class populated entirely by accepted curation must appear in both saved-domain catalogues. */
class SavedDomainServingTest {
    @Test void servesCuratedInstancesAndCorrectionsFromTheSameWorkspace(@TempDir Path workspace)
            throws Exception {
        String name = "Test Stories";
        var storage = DomainStorage.in(workspace.resolve("data/wikidata").toFile());
        var model = new GeneratedProjectModel();
        model.name(name);
        var work = new GeneratedClassModel("Work");
        work.addField("description", FieldType.TEXT, FieldCardinality.SINGLE);
        model.rootClass(work);
        var story = new GeneratedClassModel("Story");
        story.addField("text", FieldType.TEXT, FieldCardinality.SINGLE);
        story.addField("work", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Work");
        model.addClass(story);
        var modelFile = storage.modelFile(name);
        var snapshot = storage.snapshotFile(name);
        Files.createDirectories(snapshot.toPath().getParent());
        new GeneratedProjectModelStore().save(model, modelFile);
        var source = new WikidataDynamicObject("Q1", "An older work");
        source.type("Work");
        source.put("description", "Generated description");
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(source), snapshot, model);

        var curation = ManualCuration.forSnapshot(snapshot);
        curation.put("Q1", "description", "Corrected description");
        curation.putInstance(new CuratedInstance("Story", "story:accepted", "A reviewed story",
                List.of(CuratedInstance.FieldValue.literal("text", "Retained story text"),
                        CuratedInstance.FieldValue.references("work",
                                List.of(new CuratedInstance.Reference("Work", "Q1")))), null));
        curation.save();

        // Match the relative registry paths saved by apps started in their own workspace.
        var dataset = new DatasetRegistry.Dataset();
        dataset.name(name);
        dataset.key(DomainStorage.key(name));
        dataset.modelPath(workspace.relativize(modelFile.toPath()).toString());
        dataset.snapshotPath(workspace.relativize(snapshot.toPath()).toString());
        dataset.types(List.of("Work"));
        var registry = new DatasetRegistry();
        registry.upsert(dataset);
        registry.save(storage.registryFile());

        var entries = DomainCatalog.configured(storage);
        assertEquals(List.of(name), entries.stream().map(entry -> entry.name()).toList());
        var desktop = entries.getFirst().opener().open();
        assertEquals(List.of("Story", "Work"), desktop.servedTypes().stream().sorted().toList());
        var desktopStories = desktop.instancesOf("Story");
        assertEquals(1, desktopStories.size());

        var server = ViewableServerMain.createServer(storage);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            var domains = get(http, server.port(), "/api/domains");
            assertEquals(name, domains.get(0).path("name").asText());
            assertTrue(StreamSupport.stream(domains.get(0).path("types").spliterator(), false)
                    .anyMatch(type -> "Test Stories:Story".equals(type.asText())));

            var listed = get(http, server.port(), "/api/viewables?domain=Test%20Stories&type=Story");
            assertEquals(desktopStories.size(), listed.size());
            assertEquals(desktopStories.getFirst().getIdentifier(), listed.get(0).path("id").asText());

            var details = get(http, server.port(), "/api/viewable/Story/story:accepted?domain=Test%20Stories");
            assertEquals("Retained story text", field(details, "text").path("value").asText());
            var reference = field(details, "work");
            assertEquals("Q1", reference.path("ref").path("id").asText(), reference.toPrettyString());
            assertEquals("An older work", reference.path("ref").path("name").asText());

            var workDetails = get(http, server.port(), "/api/viewable/Work/Q1?domain=Test%20Stories");
            assertEquals("Corrected description", field(workDetails, "description").path("value").asText());
            var coverage = get(http, server.port(), "/api/coverage?domain=Test%20Stories&type=Story");
            assertTrue(StreamSupport.stream(coverage.spliterator(), false).anyMatch(row -> "work".equals(row.path("path").asText())
                    && row.path("present").asInt() == 1 && row.path("total").asInt() == 1),
                    coverage.toPrettyString());
        } finally {
            server.stop();
        }
    }

    private static JsonNode field(JsonNode details, String name) {
        for (var field : details.path("fields")) {
            if (name.equals(field.path("name").asText())) return field;
        }
        throw new AssertionError("Missing " + name + " in " + details.toPrettyString());
    }

    private static JsonNode get(HttpClient http, int port, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return new ObjectMapper().readTree(response.body());
    }
}
