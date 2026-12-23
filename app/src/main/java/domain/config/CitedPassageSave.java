package domain.config;

import domain.persistence.ProjectSaveGuard;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Saves just the reviewed passage declaration through the project's shared save guard. */
public final class CitedPassageSave {
    private CitedPassageSave() { }

    public static void save(TextSource source, File modelFile, ProjectSaveGuard guard) throws Exception {
        if (source.retainedPassage() == null || !source.isConfigured()) {
            throw new IllegalArgumentException("A saved passage needs a name, exact text and citation.");
        }
        guard.write(() -> {
            var store = new GeneratedProjectModelStore();
            var model = store.load(modelFile);
            if (model.findTextSource(source.name()) != null) {
                throw new IOException("A Text source named “" + source.name() + "” already exists.");
            }
            model.addTextSource(source.copy());
            var target = modelFile.toPath().toAbsolutePath();
            var staged = Files.createTempFile(target.getParent(), "text-source-", ".json");
            try {
                store.save(model, staged.toFile());
                Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(staged);
            }
            return null;
        });
    }
}
