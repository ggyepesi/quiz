package domain.curation.cli;

import dataset.DomainStorage;
import domain.config.GeneratedProjectModelStore;
import domain.curation.Correction;
import domain.curation.CorrectionsSidecar;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.runtime.WikidataMediaValue;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.field.FieldSet;
import objectview.media.MediaValue;
import objectview.utils.swing.CachedImage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Local SVGs fill missing media when a saved project opens, using stable Wikidata identities. */
class LocalMediaFallbackTest {
    private static final String DEVILS = "Q192081";
    private static final String CHARGERS = "Q272220";
    private static final String LOGO = "logo";
    private static final String SPORT_TEAM = "SportTeam";
    private static final Path SPORTS = Path.of("../data/wikidata/sportsteams");
    private static final Path SVG_DIRECTORY = Path.of("src/main/resources/flag/logos/svg");

    @Test void theDevilsGetTheirLegacySvgByQidAndExistingLogosWin(@TempDir Path directory) throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var store = new GeneratedProjectModelStore();
        var model = store.load(SPORTS.resolve("sportsteams.model.json").toFile());
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        Files.createDirectories(snapshot.toPath().getParent());
        store.save(model, modelFile);

        var devils = team(DEVILS, "NJ Devils");
        var sameName = team("Q125520712", "New Jersey Devils");
        var chargers = team(CHARGERS, "Los Angeles Chargers");
        var primary = new WikidataMediaValue("Chargers", "https://example.test/chargers.svg", true);
        chargers.put(LOGO, primary);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(
                List.of(devils, sameName, chargers), snapshot, model);
        byte[] original = Files.readAllBytes(snapshot.toPath());

        assertNull(logo(load(storage, model.name()), DEVILS));
        var sidecar = CorrectionsSidecar.beside(snapshot, ".autofix.json");
        var other = new Correction(SPORT_TEAM, CHARGERS, LOGO, "https://example.test/other.svg",
                "other-source", Correction.MEDIA);
        CorrectionsSidecar.save(sidecar, List.of(other));
        String[] args = command(snapshot.toPath(), SPORTS.resolve("legacy-logos.tsv"));
        LocalMediaFallbackMain.main(args);
        LocalMediaFallbackMain.main(args);

        var loaded = load(storage, model.name());
        var media = assertInstanceOf(MediaValue.class, logo(loaded, DEVILS));
        assertEquals(SVG_DIRECTORY.resolve("New Jersey Devils.svg").toRealPath(),
                Path.of(URI.create(media.mediaUrl())).toRealPath());
        assertTrue(media.mediaSvg());
        assertTrue(new CachedImage(media.mediaLabel(), media.mediaUrl(), media.mediaSvg())
                .getThumbImage().getWidth(null) > 0);
        assertEquals(primary.mediaUrl(), assertInstanceOf(MediaValue.class, logo(loaded, CHARGERS)).mediaUrl());
        assertNull(logo(loaded, sameName.getIdentifier()));
        var corrections = CorrectionsSidecar.read(sidecar);
        assertTrue(corrections.contains(other));
        assertEquals(1, corrections.stream().filter(entry -> DEVILS.equals(entry.qid())).count());
        assertArrayEquals(original, Files.readAllBytes(snapshot.toPath()));

        Files.delete(sidecar.toPath());
        assertNull(logo(load(storage, model.name()), DEVILS));
    }

    @Test void aMissingSvgOrUnreadableOverlayLeavesThePreviousFileAlone(@TempDir Path directory)
            throws Exception {
        Path snapshot = Files.createFile(directory.resolve("test.snapshot.json"));
        Path sidecar = CorrectionsSidecar.beside(snapshot.toFile(), ".autofix.json").toPath();
        Files.writeString(sidecar, "broken JSON");
        var manifest = Files.writeString(directory.resolve("logos.tsv"), DEVILS + "\tMissing.svg\n");

        var missing = assertThrows(IOException.class, () -> LocalMediaFallbackMain.main(command(snapshot, manifest)));
        assertTrue(missing.getMessage().contains("No local SVG"));
        assertEquals("broken JSON", Files.readString(sidecar));
        assertThrows(IOException.class, () -> LocalMediaFallbackMain.main(command(snapshot, SPORTS.resolve("legacy-logos.tsv"))));
        assertEquals("broken JSON", Files.readString(sidecar));
    }

    private static String[] command(Path snapshot, Path manifest) {
        return new String[]{ snapshot.toString(), SPORT_TEAM, LOGO, manifest.toString(), SVG_DIRECTORY.toString() };
    }

    private static WikidataDynamicObject team(String qid, String label) {
        var team = new WikidataDynamicObject(qid, label);
        team.type(SPORT_TEAM);
        return team;
    }

    private static Map<String, Viewable> load(DomainStorage storage, String name) throws Exception {
        return DomainCatalog.openProject(storage.snapshotFile(name), storage.modelFile(name), storage)
                .instancesOf(SPORT_TEAM).stream().collect(Collectors.toMap(
                        member -> member.getIdentifier(), Function.identity()));
    }

    private static Object logo(Map<String, Viewable> byId, String qid) {
        return FieldSet.of(byId.get(qid)).read(LOGO);
    }
}
