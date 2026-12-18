package domain.testing;

import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** Use the bundled examples on every checkout and include larger local snapshots when available. */
public record SavedDomainSnapshot(String key, File directory) {
    private static final File DEMO = new File("../demo");

    public static Stream<SavedDomainSnapshot> examples() {
        return Stream.concat(
                Stream.of("periodictable", "cats", "egyptiangods")
                        .map(key -> new SavedDomainSnapshot(key, DEMO)),
                Stream.of("history", "nobelprizes", "oscarnominations")
                        .map(SavedDomainSnapshot::local)
                        .filter(SavedDomainSnapshot::exists));
    }

    public static SavedDomainSnapshot local(String key) {
        return new SavedDomainSnapshot(key, new File("../data/wikidata", key));
    }

    public boolean exists() {
        return file().isFile();
    }

    public GeneratedProjectModel loadModel(Path workspace) throws IOException, InterruptedException {
        if (!DEMO.equals(directory)) return loadModel();
        File model = DemoWorkspace.prepare(Path.of("../scripts/demo.sh"), workspace).modelFile(key);
        return new GeneratedProjectModelStore().load(model);
    }

    public GeneratedProjectModel loadModel() throws IOException {
        return new GeneratedProjectModelStore().load(new File(directory, key + ".model.json"));
    }

    public List<WikidataDynamicObject> loadObjects() throws IOException {
        return new WikidataDynamicObjectJsonStore().loadAll(file());
    }

    public File file() {
        return new File(directory, key + ".snapshot.json");
    }

    @Override public String toString() {
        return key;
    }
}
