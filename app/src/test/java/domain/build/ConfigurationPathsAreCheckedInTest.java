package domain.build;

import dataset.DomainStorage;
import domain.config.CorroboratedMembershipInputs;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.api.BindingScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigurationPathsAreCheckedInTest {
    @Test void egyptianGodsPathsShowBothGroupProducersASharedArticleLookupAndMembershipPolicy(
            @TempDir Path directory) throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/egyptiangods/egyptiangods.model.json"));
        var paths = ConfigurationPaths.of(model, BuildSources.saved(model, DomainStorage.in(directory.toFile())));
        var groups = new ConfigurationPaths.Destination("EgyptianDeityGroup", BindingScope.CLASS_POPULATION, "");
        var symbol = new ConfigurationPaths.Destination("EgyptianDeity", BindingScope.FIELD_VALUE, "symbol");
        var members = new ConfigurationPaths.Destination("EgyptianDeityGroup", BindingScope.FIELD_VALUE, "members");
        var article = new ConfigurationPaths.Destination("EgyptianDeity", BindingScope.SOURCE_CORRESPONDENCE, "");
        assertTrue(paths.path(groups).rules().stream().anyMatch(rule -> "Wikipedia".equals(rule.datasource())));
        assertEquals(List.of("DeityGroupDiscovery"), paths.path(groups).graphs().stream()
                .map(graph -> graph.graph().name()).toList());
        assertEquals(List.of(article), paths.path(symbol).rules().getFirst().inputs());
        assertTrue(paths.path(members).membershipPolicy().contains(CorroboratedMembershipInputs.POLICY_NAME));

        var properties = ConfigurationPaths.propertyNames(new File("../data/wikidata/properties.tsv"));
        String report = paths.report("Egyptian Gods — configuration paths (clean Build)",
                List.of(groups, symbol, article, members), Function.identity(),
                pid -> properties.getOrDefault(pid, ""));
        assertTrue(report.contains("has part(s) (P527) (incoming)"), "graph properties are named");
        Path golden = Path.of("../docs/configuration-paths.txt");
        if (Boolean.getBoolean("configuration.paths.write")) Files.writeString(golden, report);
        assertEquals(Files.readString(golden), report,
                "Regenerate with -Dconfiguration.paths.write=true after checking intended changes");
    }
}
