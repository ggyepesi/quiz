package domain.testing;

import dataset.DomainStorage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Prepare test data through the same launcher a reader uses. */
public final class DemoWorkspace {
    private DemoWorkspace() {}

    public static DomainStorage prepare(Path launcher, Path workspace)
            throws IOException, InterruptedException {
        var command = new ProcessBuilder("bash", launcher.toString(), "prepare")
                .redirectErrorStream(true);
        command.environment().put("QUIZ_DEMO_DIR", workspace.toString());
        var setup = command.start();
        assertTrue(setup.waitFor(10, TimeUnit.SECONDS), "Preparing the local demo should finish quickly");
        assertEquals(0, setup.exitValue(), new String(setup.getInputStream().readAllBytes()));
        return DomainStorage.in(workspace.resolve("data/wikidata").toFile());
    }
}
