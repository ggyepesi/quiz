package domain.workbench.modelbuilder.web;

import com.sun.net.httpserver.BasicAuthenticator;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/**
 * Password gate for Builder and quiz editing. The local password file takes
 * precedence over the environment. Only read-only Builder has a development default.
 *
 * <p>Basic Auth only protects content over a trusted channel: bind the server
 * to localhost or put it behind a reverse proxy with TLS before exposing it.
 */
public class ModelBuilderAuth extends BasicAuthenticator {

    public static final String PASSWORD_FILE = "quiz-editor-password.txt";

    private final String user;
    private final String password;

    public ModelBuilderAuth() {
        this(false);
    }

    /** Authoring requires a configured password even when read-only builder access has a development default. */
    public ModelBuilderAuth(boolean requireConfiguredPassword) {
        this(requireConfiguredPassword, Path.of(PASSWORD_FILE), System.getenv("MODELBUILDER_PASSWORD"),
                System.getenv("MODELBUILDER_USER"));
    }

    ModelBuilderAuth(boolean requireConfiguredPassword, Path file, String environmentPassword, String username) {
        super("modelbuilder");
        this.user = valueOr(username, "builder");
        this.password = valueOr(readPassword(file),
                valueOr(environmentPassword, requireConfiguredPassword ? null : "builder"));
    }

    public boolean hasPassword() {
        return password != null;
    }

    /** Reports the effective quiz editor username to the server's startup console, never the password. */
    public void printQuizEditorCredentials(PrintStream output) {
        output.println("Quiz editor username: " + user);
        if (!hasPassword()) {
            output.println("Quiz editor password is not configured. Set it in " + PASSWORD_FILE + ".");
        }
    }

    @Override
    public boolean checkCredentials(String u, String p) {
        return hasPassword() && user.equals(u) && password.equals(p);
    }

    private static String readPassword(Path file) {
        try {
            return Files.readString(file).strip();
        } catch (NoSuchFileException missing) {
            return null;
        } catch (IOException unreadable) {
            System.err.println("Could not read the quiz editor password file " + file);
            return null;
        }
    }

    private static String valueOr(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
