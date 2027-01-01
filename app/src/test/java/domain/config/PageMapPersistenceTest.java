package domain.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dataset.DomainStorage;
import domain.datasource.text.PageLinkMap;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PageMapPersistenceTest {
    @ParameterizedTest
    @ValueSource(strings = {"name", "rules"})
    void duplicateMapsCanBeRepairedAfterOpeningTheOwnerAndAnImporter(String duplicate, @TempDir Path directory)
            throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var file = storage.modelFile("Discovery");
        var store = new GeneratedProjectModelStore();
        var model = new GeneratedProjectModel();
        model.name("Discovery");
        model.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        model.rootClass(new GeneratedClassModel("Artist"));
        model.addPageMap(new PageMap("Artists", new PageLinkMap.Rules(".entry a[href]", ".profile a[href]")));
        model.addPageMap(new PageMap("Writers", new PageLinkMap.Rules(".author a[href]", ".source a[href]")));
        store.save(model, file);
        assertEquals(model.pageMaps(), store.load(file).pageMaps());

        var consumer = new GeneratedProjectModel();
        consumer.name("Collection");
        consumer.addImport(new ModelImport(model.name(), List.of("Artist")));
        var consumerFile = storage.modelFile(consumer.name());
        store.save(consumer, consumerFile);

        var json = new ObjectMapper();
        var tree = json.readTree(file);
        var maps = tree.path("pageMaps").path(1);
        var second = (ObjectNode) maps.path(1);
        if (duplicate.equals("name")) second.put("name", "artists");
        else second.set("rules", maps.path(0).path("rules"));
        json.writeValue(file, tree);

        var opened = store.load(file);
        assertEquals(2, opened.pageMaps().size());
        var failure = assertThrows(IOException.class, () -> store.save(opened, file));
        assertTrue(failure.getMessage().contains("Page maps"), failure.getMessage());
        assertTrue(failure.getMessage().contains(duplicate.equals("name")
                ? "A page map named “artists” already exists"
                : "Page map “Artists” already has these link rules"), failure.getMessage());

        var importer = store.load(consumerFile);
        assertTrue(importer.findClass("Artist").isImported());
        assertTrue(importer.pageMaps().isEmpty());
        store.save(importer, consumerFile);

        opened.replacePageMap(opened.pageMaps().getLast(), model.pageMaps().getLast());
        store.save(opened, file);
        assertEquals(model.pageMaps(), store.load(file).pageMaps());
        assertTrue(store.load(consumerFile).findClass("Artist").isImported());
    }
}
