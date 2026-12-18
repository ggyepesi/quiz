package domain.workbench.modelbuilder.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelBuilderAuthTest {
    @TempDir Path directory;

    @Test void theLocalFileSuppliesTheQuizEditorPassword() throws Exception {
        var file = directory.resolve(ModelBuilderAuth.PASSWORD_FILE);
        Files.writeString(file, "local-test-password\n");
        var auth = new ModelBuilderAuth(true, file, "environment-test-password", null);

        assertTrue(auth.checkCredentials("builder", "local-test-password"));
        assertFalse(auth.checkCredentials("builder", "environment-test-password"));
    }

    @Test void aMissingOrBlankFileKeepsTheConfiguredFallbacks() throws Exception {
        var file = directory.resolve(ModelBuilderAuth.PASSWORD_FILE);
        assertFalse(new ModelBuilderAuth(true, file, null, null).hasPassword());
        assertTrue(new ModelBuilderAuth(false, file, null, null).checkCredentials("builder", "builder"));

        Files.writeString(file, "  \n");
        assertTrue(new ModelBuilderAuth(true, file, "environment-test-password", "editor")
                .checkCredentials("editor", "environment-test-password"));
        assertFalse(new ModelBuilderAuth(true, file, null, null).hasPassword());
    }
}
