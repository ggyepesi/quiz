package domain.datasource;

import domain.datasource.api.DatasourceProvider;
import domain.datasource.configured.ConfiguredDatasourceCatalog;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The checked-in guide must notice any change to the shipped datasource inventory. */
class DatasourceGuideMatchesRegistryTest {
    private static final Path GUIDE = Path.of("../docs/datasource-guide.html");

    private record Operation(String id, String name, String scope) { }
    private record Provider(String name, List<Operation> operations) { }

    @Test void theGuideListsEveryRegisteredProviderAndOperationWithItsNameAndScope()
            throws IOException {
        var expected = new TreeMap<String, Provider>();
        for (var provider : checkedInProviders()) {
            var operations = provider.operations().stream()
                    .map(operation -> new Operation(operation.id(), operation.displayName(),
                            operation.scope().name())).toList();
            expected.put(provider.id(), new Provider(provider.displayName(), sorted(operations)));
        }

        var guide = Jsoup.parse(GUIDE.toFile(), "UTF-8");
        var documented = new TreeMap<String, Provider>();
        for (var section : guide.select("main section.source")) {
            String id = section.id();
            assertEquals(id, section.select(".source-top > code").text(),
                    "The visible provider ID must match its section ID: " + id);
            var operations = section.select("table tbody tr").stream()
                    .map(DatasourceGuideMatchesRegistryTest::operation).toList();
            assertEquals("Registered operations (" + operations.size() + ")",
                    section.select("details > summary").text(), "Operation count for " + id);
            assertNull(documented.put(id, new Provider(section.select("h2").text(), sorted(operations))),
                    "Duplicate provider section: " + id);
        }

        assertEquals(expected.keySet(), documented.keySet(), "Provider sections in " + GUIDE);
        for (var entry : expected.entrySet()) {
            assertEquals(entry.getValue(), documented.get(entry.getKey()),
                    "Update " + GUIDE + " to match the registry for " + entry.getKey());
        }
    }

    private static List<DatasourceProvider> checkedInProviders() {
        // Surefire works from app/, not the repository root used by the desktop app.
        // Use the standard registry's built-ins and load the repository's configured providers.
        var localIds = Datasources.configured().providers().stream()
                .map(DatasourceProvider::id).collect(Collectors.toSet());
        var builtIn = Datasources.standard().providers().stream()
                .filter(provider -> !localIds.contains(provider.id())).toList();
        var taken = builtIn.stream().map(DatasourceProvider::id).collect(Collectors.toSet());
        var configured = ConfiguredDatasourceCatalog.read(Path.of("../data/datasources"), taken);
        assertEquals(List.of(), configured.problems(), "Checked-in configured providers must load");
        return Stream.concat(builtIn.stream(), configured.providers().stream()).toList();
    }

    private static Operation operation(Element row) {
        var cells = row.children();
        assertEquals(3, cells.size(), "Expected name, ID and scope in row: " + row.text());
        return new Operation(cells.get(1).text(), cells.get(0).text(), cells.get(2).text());
    }

    private static List<Operation> sorted(List<Operation> operations) {
        return operations.stream().sorted(Comparator.comparing(Operation::id)).toList();
    }
}
