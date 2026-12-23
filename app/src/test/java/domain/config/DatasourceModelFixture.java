package domain.config;

import dataset.DomainStorage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class DatasourceModelFixture {
    private DatasourceModelFixture() { }

    /** Include the model dependency when reopening a shipped map-enabled configuration in isolation. */
    public static void copyTo(DomainStorage storage) throws IOException {
        var repo = DomainStorage.in(Path.of("../data/wikidata").toFile());
        var target = storage.modelFile("Datasources").toPath();
        Files.createDirectories(target.getParent());
        Files.copy(repo.modelFile("Datasources").toPath(), target);
    }
}
