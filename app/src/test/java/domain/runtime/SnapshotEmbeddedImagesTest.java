package domain.runtime;

import objectview.media.MediaValueData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotEmbeddedImagesTest {
    private static final String EMBEDDED = "data:image/svg+xml;base64,PHN2Zy8+";
    private static final String UNIQUE = "data:image/svg+xml;base64,PHN2ZyAvPg==";
    private static final String EXTERNAL = "https://example.test/image.svg";

    @Test void repeatedPayloadsAreStoredOnceWhileEachFieldKeepsItsOwnMediaValue(@TempDir Path temp) throws Exception {
        var first = item("Q1");
        var second = item("Q2");
        var original = new MediaValueData("Whole map", EMBEDDED, true);
        var detail = new MediaValueData("Map reference", EMBEDDED, true);
        var other = new MediaValueData("Independent map", UNIQUE, true);
        var online = new MediaValueData("Online map", EXTERNAL, true);
        first.put("image", original);
        first.put("online", online);
        second.put("variants", List.of(other, detail, online));
        var owned = new WikidataDynamicObject(null, "Embedded entry");
        owned.type("Entry");
        owned.valueObject(true);
        owned.put("image", detail);
        second.put("entry", Map.of("name", owned));

        var snapshot = temp.resolve("deduplicated.snapshot.json");
        var store = new WikidataDynamicObjectJsonStore();
        store.save(List.of(first, second), snapshot.toFile());
        var contents = Files.readString(snapshot);
        assertEquals(1, count(contents, EMBEDDED));
        assertEquals(1, count(contents, UNIQUE));
        assertEquals(2, count(contents, EXTERNAL));
        assertEquals(3, count(contents, "\"embeddedImage\""));

        var loaded = store.load(snapshot.toFile());
        var image = (MediaValueData) loaded.get(0).get("image");
        var variants = (List<?>) loaded.get(1).get("variants");
        var entry = (WikidataDynamicObject) ((Map<?, ?>) loaded.get(1).get("entry")).get("name");
        assertEquals(original, image);
        assertEquals(List.of(other, detail, online), variants);
        assertEquals(detail, entry.get("image"));
        assertSame(image.mediaUrl(), ((MediaValueData) variants.get(1)).mediaUrl());
        assertSame(image.mediaUrl(), ((MediaValueData) entry.get("image")).mediaUrl());

        var savedAgain = temp.resolve("saved-again.snapshot.json");
        store.save(loaded, savedAgain.toFile());
        var savedJson = store.mapper().readTree(snapshot.toFile());
        var resavedJson = store.mapper().readTree(savedAgain.toFile());
        assertEquals(savedJson.path("embeddedImages"), resavedJson.path("embeddedImages"));
        assertEquals(savedJson.path("entities"), resavedJson.path("entities"));
        assertTrue(store.loadTemplateGroups(snapshot.toFile()).isEmpty());
        store.loadGraphDiscovery(snapshot.toFile());

        Files.writeString(snapshot, contents.replaceAll("\"embeddedImage\"\\s*:\\s*0", "\"embeddedImage\" : 99"));
        assertThrows(IOException.class, () -> store.load(snapshot.toFile()));
    }

    @Test void inlineSnapshotsOpenAndKeepTheirFormatWhenThereAreNoSharedPayloads(@TempDir Path temp) throws Exception {
        var image = new MediaValueData("Original map", EMBEDDED, true);
        var item = item("Q1");
        item.put("image", image);
        var snapshot = temp.resolve("inline.snapshot.json");
        var store = new WikidataDynamicObjectJsonStore();
        store.save(List.of(item), snapshot.toFile());
        var contents = Files.readString(snapshot);
        assertFalse(contents.contains("\"embeddedImages\""));
        assertEquals(1, count(contents, EMBEDDED));
        assertEquals(image, store.load(snapshot.toFile()).getFirst().get("image"));
    }

    private static int count(String text, String value) {
        return (text.length() - text.replace(value, "").length()) / value.length();
    }

    private static WikidataDynamicObject item(String id) {
        var item = new WikidataDynamicObject(id, id);
        item.type("Place");
        return item;
    }
}
