package quiz.web;

import com.fasterxml.jackson.databind.JsonNode;
import domain.config.FieldCardinality;
import domain.config.GeneratedProjectModel;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dataset.DomainStorage;
import domain.transform.app.DomainCatalog;
import quiz.web.sources.DomainModelSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A logical type name can be shared without sharing its schema, even for unserved nested types. */
class DomainAddressedSchemaTest {
    @TempDir Path dir;

    @Test void eachDomainsCharacterCardAndNestedFieldPickerUseOnlyItsOwnSchema() throws Exception {
        var store = new ViewableStore();
        register(store, "Greece", "epithet", "sacredAnimal");
        register(store, "Norse", "byname", "hall");
        var server = new ViewableHttpServer(store);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            assertField(get(http, server, "/api/viewable/Greece:Character/Q1").path("fields"), "epithet", "byname");
            assertField(get(http, server, "/api/viewable/Norse:Character/Q1").path("fields"), "byname", "epithet");
            assertField(get(http, server, "/api/fields?type=Greece:Character&path=detail"), "sacredAnimal", "hall");
            assertField(get(http, server, "/api/fields?type=Norse:Character&path=detail"), "hall", "sacredAnimal");
            assertField(get(http, server, "/api/viewable/Greece:Character/Q1").path("fields"), "epithet", "byname");
        } finally {
            server.stop();
        }
    }

    private void register(ViewableStore store, String domain, String own, String nested) throws Exception {
        var model = new GeneratedProjectModel();
        model.name(domain);
        var type = model.getOrCreateClass("Character");
        model.rootClass(type);
        type.addField(own, FieldType.TEXT, FieldCardinality.SINGLE);
        var detail = type.addField("detail", FieldType.ENTITY, FieldCardinality.SINGLE);
        detail.entityClassName("CharacterDetail");
        model.getOrCreateClass("CharacterDetail").addField(nested, FieldType.TEXT, FieldCardinality.SINGLE);
        var person = new WikidataDynamicObject("Q1", "Character in " + domain);
        person.type("Character");
        person.put(own, "A value for " + own);
        // No instance of CharacterDetail is present; it must come from the declared snapshot schema.
        var file = dir.resolve(domain + ".json").toFile();
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(person), file, model, List.of());
        DomainModelSource.register(store, domain, DomainCatalog.open(file, null, DomainStorage.in(dir.toFile())));
    }

    private static JsonNode get(HttpClient http, ViewableHttpServer server, String path) throws Exception {
        var url = URI.create("http://127.0.0.1:" + server.port() + path);
        var response = http.send(HttpRequest.newBuilder(url).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response::body);
        return ViewableJson.mapper().readTree(response.body());
    }

    private static void assertField(JsonNode fields, String present, String absent) {
        var names = StreamSupport.stream(fields.spliterator(), false)
                .map(field -> field.path("name").asText()).toList();
        assertTrue(names.contains(present), names::toString);
        assertFalse(names.contains(absent), names::toString);
    }
}
