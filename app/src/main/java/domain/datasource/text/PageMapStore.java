package domain.datasource.text;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.persistence.ProjectSaveGuard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Reusable page map rules saved with a Discovery project. */
public final class PageMapStore {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<SavedMap>> MAPS = new TypeReference<>() {};

    public record SavedMap(String name, PageLinkMap.Rules rules) {
        public SavedMap {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("Enter a page map name.");
            name = name.strip();
            Objects.requireNonNull(rules);
        }

        @Override public String toString() { return name; }
    }

    private final DomainStorage storage;
    private final Path file;

    public PageMapStore(DomainStorage storage, String project) {
        this.storage = storage;
        file = storage.directory(project).toPath().resolve("page-maps.json");
    }

    public Path file() { return file; }

    public List<SavedMap> read() throws IOException {
        return Files.exists(file) ? List.copyOf(JSON.readValue(file.toFile(), MAPS)) : List.of();
    }

    public List<SavedMap> save(SavedMap map) throws Exception {
        return ProjectSaveGuard.exclusive(storage, () -> {
            var maps = new ArrayList<>(read());
            if (maps.stream().anyMatch(existing -> existing.name().equalsIgnoreCase(map.name()))) {
                throw new IllegalArgumentException("A page map named “" + map.name() + "” already exists.");
            }
            maps.add(map);
            Files.createDirectories(file.getParent());
            Path temporary = Files.createTempFile(file.getParent(), "page-maps-", ".tmp");
            try {
                JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), maps);
                DomainStorage.replaceAtomically(temporary.toFile(), file.toFile());
            } finally {
                Files.deleteIfExists(temporary);
            }
            return List.copyOf(maps);
        });
    }
}
