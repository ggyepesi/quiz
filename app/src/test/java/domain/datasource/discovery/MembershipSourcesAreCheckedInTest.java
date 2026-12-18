package domain.datasource.discovery;

import dataset.DomainStorage;
import domain.config.GeneratedProjectModelStore;
import domain.transform.app.DomainCatalog;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * What membership source discovery measures on the saved Egyptian Gods domain (directive 16).
 * The first slice only printed its numbers, so a change to the resolver or to how sections
 * are counted could shift what discovery reports with nothing noticing. The snapshot is local
 * working data, so this runs where it exists. Accept an intended change, including a
 * regenerated snapshot, with {@code -Dmembership.sources.write=true}.
 */
class MembershipSourcesAreCheckedInTest {
    private static final Path GOLDEN = Path.of("../docs/membership-sources.txt");

    @Test void membershipSourcesForEgyptianGodsAreCheckedIn() throws Exception {
        var directory = Path.of("../data/wikidata/egyptiangods");
        var snapshot = directory.resolve("egyptiangods.snapshot.json");
        var modelFile = directory.resolve("egyptiangods.model.json");
        assumeTrue(Files.isRegularFile(snapshot), "only local runs have the saved Egyptian Gods snapshot");
        var model = new GeneratedProjectModelStore().load(modelFile.toFile());
        var domain = DomainCatalog.open(snapshot.toFile(), modelFile.toFile(),
                DomainStorage.in(directory.getParent().toFile()));
        var scope = MembershipSourceDiscovery.scopes(model).stream()
                .filter(value -> value.toString().equals("EgyptianDeityGroup.members")).findFirst().orElseThrow();
        String actual = "# Egyptian Gods — retained membership evidence for EgyptianDeityGroup.members\n"
                + MembershipSourceDiscovery.describe(scope, MembershipSourceDiscovery.inspect(domain, model, scope));

        Path actualFile = GOLDEN.resolveSibling("membership-sources.actual.txt");
        if (Boolean.getBoolean("membership.sources.write")) {
            Files.writeString(GOLDEN, actual);
            Files.deleteIfExists(actualFile);
            return;
        }
        String expected = Files.exists(GOLDEN) ? Files.readString(GOLDEN) : "";
        if (!expected.equals(actual)) Files.writeString(actualFile, actual);
        else Files.deleteIfExists(actualFile);
        assertEquals(expected, actual, "membership sources no longer match " + GOLDEN
                + "; diff it against " + actualFile + ", then re-run with -Dmembership.sources.write=true");
    }
}
