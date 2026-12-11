package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.BuildSources;
import domain.build.ConfigurationPaths;
import domain.config.GeneratedProjectModelStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The diagram folds fields into their class and merges the arrows that then share endpoints. That
 * logic decides what a reader sees first and can change silently with a green suite, so the boxes
 * and arrows of the whole Egyptian Gods model are checked in as the diagram opens, together with
 * two class focuses (directive 16).
 */
class ConfigurationGraphIsCheckedInTest {
    @Test void egyptianGodsDiagramOpensFoldedAndEachFocusShowsAClassFieldsAndTheirConnections(@TempDir Path data)
            throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/egyptiangods/egyptiangods.model.json"));
        var paths = ConfigurationPaths.of(model, BuildSources.saved(model, DomainStorage.in(data.toFile())));
        var properties = ConfigurationPaths.propertyNames(new File("../data/wikidata/properties.tsv"));
        var overview = new ConfigurationGraphOverview(model, paths, Function.identity(),
                pid -> properties.getOrDefault(pid, ""));
        var foldedView = overview.overview();
        String folded = ConfigurationGraphOverview.describe(foldedView);
        String group = ConfigurationGraphOverview.describe(overview.focus("EgyptianDeityGroup"));
        String assessor = ConfigurationGraphOverview.describe(overview.focus("MaatAssessorRecord"));
        String cavern = ConfigurationGraphOverview.describe(overview.focus("CavernDeityEntry"));
        assertTrue(folded.contains("box Group template · Groups of Egyptian deities (EgyptianDeityGroup) [fields folded]"), folded);
        var ogdoad = foldedView.model().edges().stream().filter(edge -> edge.sourceId().equals("selection:Ogdoad only")
                && edge.targetId().equals("OgdoadMemberAdmission")).findFirst().orElseThrow();
        assertTrue(foldedView.details().get(ogdoad.id()).path() instanceof ConfigurationPaths.GraphProducer);
        assertTrue(group.contains("Group template · Groups of Egyptian deities (EgyptianDeityGroup) → Field · Members (EgyptianDeityGroup.members): uses as members (field)"), group);
        assertTrue(assessor.contains("MaatAssessorRecord.groups) → Group template · Groups of Egyptian deities"), assessor);
        assertTrue(cavern.contains("CavernDeityEntry.groups) → Group template · Groups of Egyptian deities"), cavern);

        String report = "# Egyptian Gods — configuration graph (clean Build)\n\n## Overview\n" + folded
                + "\n## EgyptianDeityGroup fields in focus\n" + group
                + "\n## MaatAssessorRecord fields in focus\n" + assessor;
        Path golden = Path.of("../docs/configuration-graph.txt");
        if (Boolean.getBoolean("configuration.graph.write")) Files.writeString(golden, report);
        assertEquals(Files.readString(golden), report,
                "Regenerate with -Dconfiguration.graph.write=true after checking intended changes");
    }

    @ParameterizedTest
    @CsvSource({"astronomy, Star, CelestialBody", "nobelprizes, LaureatesWithMotivation, NobelPrize"})
    void connectionsToClassesWithoutAConfigurationPathStillExplainTheRelationship(
            String project, String from, String to, @TempDir Path data) throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/" + project + "/" + project + ".model.json"));
        var paths = ConfigurationPaths.of(model, BuildSources.saved(model, DomainStorage.in(data.toFile())));
        var overview = new ConfigurationGraphOverview(model, paths, Function.identity(), Function.identity());
        var view = overview.overview();
        var edge = view.model().edges().stream().filter(value -> value.sourceId().equals(from) && value.targetId().equals(to))
                .findFirst().orElseThrow();
        var detail = view.details().get(edge.id());
        assertTrue(detail.explanation().contains(from), detail.explanation());
        assertNull(detail.path(), "the explanation must not send the reader to a previously selected path");
    }
}
