package quiz.web;

import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.config.FieldCardinality;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.DatasourceModelFixture;
import domain.datasource.api.SourceRecipe;
import domain.datasource.regionmap.OpenMap;
import domain.datasource.regionmap.RegionMapCatalogue;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quiz.web.sources.DomainModelSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenMapServingTest {
    static boolean hasMap(JsonNode card) {
        for (var field : card.path("fields")) {
            if ("openMap".equals(field.path("name").asText())
                    && "map-action".equals(field.path("kind").asText())) return true;
        }
        return false;
    }

    @TempDir Path directory;

    @Test void openingTheMapCallsTheRegisteredMethodWithTheConfiguredSavedField() throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var repo = DomainStorage.in(Path.of("../data/wikidata").toFile());
        DatasourceModelFixture.copyTo(storage);
        var model = new GeneratedProjectModel();
        model.name("Constellations");
        var type = model.getOrCreateClass("Constellation");
        model.rootClass(type);
        type.addField("abbreviation", FieldType.STRING, FieldCardinality.SINGLE);
        type.addField("selectedBoundary", FieldType.STRING, FieldCardinality.SINGLE);
        new GeneratedProjectModelStore().addSystemDatasourceClasses(model, storage);
        DatasourceModelFixture.addMap(model, type, new SourceRecipe(
                OpenMap.ID, OpenMap.CONSTELLATION, Map.of(OpenMap.IAU_ABBREVIATION, "selectedBoundary")));

        // Two different valid codes show which field the map call actually reads.
        var orion = new WikidataDynamicObject("Q8860", "Orion");
        orion.type("Constellation");
        orion.put("abbreviation", "Ori");
        orion.put("selectedBoundary", "Ser");
        var missing = new WikidataDynamicObject("Q8910", "Serpens");
        missing.type("Constellation");
        missing.put("abbreviation", "Ser");
        Files.createDirectories(storage.directory(model.name()).toPath());
        var modelFile = storage.modelFile(model.name());
        var snapshot = storage.snapshotFile(model.name());
        new GeneratedProjectModelStore().save(model, modelFile);
        // The project imports nothing: OpenMap is a system datasource class every project has.
        var loaded = new GeneratedProjectModelStore().load(modelFile);
        assertTrue(loaded.imports().isEmpty());
        assertTrue(loaded.findDatasourceClass("OpenMap").isSystem());
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(orion, missing), snapshot, model, List.of());
        var store = new ViewableStore();
        DomainModelSource.register(store, model.name(), DomainCatalog.open(snapshot, modelFile, storage));
        var server = new ViewableHttpServer(store, storage);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            String cards = "/api/viewable/Constellations:Constellation/";
            String typeQuery = "?type=Constellations%3AConstellation";

            // The catalogue is absent during card inspection. Opening a card must not run the method.
            assertTrue(hasMap(get(http, server, cards + "Q8860", 200)));
            assertFalse(hasMap(get(http, server, cards + "Q8910", 200)));

            String catalogue = RegionMapCatalogue.IAU_WHOLE_SKY;
            Files.createDirectories(storage.directory(catalogue).toPath());
            Files.copy(repo.modelFile(catalogue).toPath(), storage.modelFile(catalogue).toPath());
            Files.copy(repo.snapshotFile(catalogue).toPath(), storage.snapshotFile(catalogue).toPath());

            var map = get(http, server, "/api/map/Q8860" + typeQuery, 200);
            assertEquals("SER", map.at("/sourceCard/id").asText());
            assertEquals("https://cdsarc.cds.unistra.fr/viz-bin/cat/VI/49", map.at("/source/url").asText());
            get(http, server, "/api/map/Q8910" + typeQuery, 404);
        } finally {
            server.stop();
        }
    }

    private static JsonNode get(HttpClient http, ViewableHttpServer server, String path, int status) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + server.port() + path);
        var response = http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response::body);
        return ViewableJson.mapper().readTree(response.body());
    }
}
