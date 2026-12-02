package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.BuildSources;
import domain.build.ConfigurationPaths;
import domain.config.GeneratedProjectModelStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The diagram folds fields into their class and merges the arrows that then share endpoints. That
 * logic decides what a reader sees first and can change silently with a green suite, so the boxes
 * and arrows of the whole Egyptian Gods model are checked in, folded and shown (directive 16).
 */
class ConfigurationGraphIsCheckedInTest {
    @Test void egyptianGodsDiagramShowsClassesFoldedAndEveryFieldConnectionWhenShown(@TempDir Path data)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/egyptiangods/egyptiangods.model.json"));
        var paths = ConfigurationPaths.of(model, BuildSources.saved(model, DomainStorage.in(data.toFile())));
        var properties = ConfigurationPaths.propertyNames(new File("../data/wikidata/properties.tsv"));
        var overview = new ConfigurationGraphOverview(model, paths, Function.identity(),
                pid -> properties.getOrDefault(pid, ""));
        String folded = ConfigurationGraphOverview.describe(overview.view(overview.foldableClasses()));
        String shown = ConfigurationGraphOverview.describe(overview.view(Set.of()));
        assertTrue(folded.contains("box DeityGroup [fields folded]"), folded);
        assertTrue(shown.contains("DeityGroup → Field · Members: uses as members (field)"), shown);

        String report = "# Egyptian Gods — configuration graph (clean Build)\n\n## Fields folded\n" + folded
                + "\n## Fields shown\n" + shown;
        Path golden = Path.of("../docs/configuration-graph.txt");
        if (Boolean.getBoolean("configuration.graph.write")) Files.writeString(golden, report);
        assertEquals(Files.readString(golden), report,
                "Regenerate with -Dconfiguration.graph.write=true after checking intended changes");
    }
}
