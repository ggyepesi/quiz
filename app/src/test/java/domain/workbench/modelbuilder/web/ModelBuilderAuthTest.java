package domain.workbench.modelbuilder.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    @Test void theStartupConsoleNamesTheQuizEditorUserButNeverItsPassword() throws Exception {
        var file = directory.resolve(ModelBuilderAuth.PASSWORD_FILE);
        Files.writeString(file, "local-test-password\n");
        var auth = new ModelBuilderAuth(true, file, "environment-test-password", "editor");
        var output = new ByteArrayOutputStream();
        try (var console = new PrintStream(output)) {
            auth.printQuizEditorCredentials(console);
        }

        assertTrue(auth.checkCredentials("editor", "local-test-password"));
        assertEquals(List.of("Quiz editor username: editor"), output.toString().lines().toList());
        assertFalse(output.toString().contains("local-test-password"));
    }
}
