package domain.build;

import dataset.DomainStorage;
import domain.config.GeneratedProjectModelStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
        var plan = ProjectBuild.plan(model, DomainStorage.in(directory.toFile()));
        String actual = "# Egyptian Gods — which clean build step runs which source binding\n"
                + BuildSources.describe(BuildSources.of(model, plan));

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
