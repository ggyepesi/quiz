package domain.build;

import dataset.DomainStorage;
import domain.config.GeneratedProjectModelStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Build plan's account of which step runs which source binding, and what each reads
 * and may change, for the shipped Egyptian Gods model (directive 16). The plan used to
 * show no sources at all, and Build-time links ran hidden inside Save; this artifact makes
 * the account visible and diffable. Accept an intended change with
 * {@code -Dbuild.sources.write=true}.
 */
class BuildSourcesAreCheckedInTest {
    private static final Path GOLDEN = Path.of("../docs/build-sources.txt");

    @Test void theBuildPlanSourcesForEgyptianGodsAreCheckedIn(@TempDir Path directory)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/egyptiangods/egyptiangods.model.json"));
        var storage = DomainStorage.in(directory.toFile());
        // A clean Build has its accepted curation, but no snapshot or previous outputs.
        var curation = domain.curation.ManualCuration.fileForSnapshot(storage.snapshotFile(model.name())).toPath();
        Files.createDirectories(curation.getParent());
        Files.copy(Path.of("../data/wikidata/egyptiangods/egyptiangods.curation.json"), curation);
        var sources = BuildSources.saved(model, storage);
        var wikipedia = sources.stream().filter(source -> source.name().equals("Wikipedia")).findFirst().orElseThrow();
        assertTrue(wikipedia.contributions().stream().anyMatch(contribution ->
                contribution.provides().contains("Theban Triad (group-side list) → evidence for Members")));
        var savedCuration = sources.stream().filter(source -> source.name().equals(BuildSources.SAVED_CURATION))
                .findFirst().orElseThrow();
        assertTrue(savedCuration.contributions().stream().allMatch(c -> c.role() == BuildSources.Role.ADMISSION),
                "saved review choices are not scheduled datasource inputs");
        String actual = "# Egyptian Gods — Build inputs and sources, grouped by contribution (clean Build)\n"
                + BuildSources.describe(sources);
        assertFalse(actual.contains("Decides members"));
        assertFalse(actual.contains("saved choice of"));

        Path actualFile = GOLDEN.resolveSibling("build-sources.actual.txt");
        if (Boolean.getBoolean("build.sources.write")) {
            Files.writeString(GOLDEN, actual);
            Files.deleteIfExists(actualFile);
            return;
        }
        String expected = Files.exists(GOLDEN) ? Files.readString(GOLDEN) : "";
        if (!expected.equals(actual)) Files.writeString(actualFile, actual);
        else Files.deleteIfExists(actualFile);
        assertEquals(expected, actual, "the build sources no longer match " + GOLDEN
                + "; diff it against " + actualFile + ", then re-run with -Dbuild.sources.write=true");
    }
}
