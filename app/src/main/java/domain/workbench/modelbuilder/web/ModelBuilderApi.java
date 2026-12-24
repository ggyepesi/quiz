package domain.workbench.modelbuilder.web;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import dataset.DomainStorage;
import domain.runtime.RuleTreeExtractor;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.compile.rule.RuleNode;
import domain.compile.rule.RuleTreeCompiler;
import domain.compile.rule.RuleTreeConfig;
import domain.compile.rule.RuleTreeSerializer;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Read-only HTTP surface for the Wikidata model workbench — the first slice of
 * webifying the desktop ModelBuilder. Serves the current project model, its
 * compiled rule tree, and the SPARQL it would run.
 *
 * <p>These endpoints only read/derive from the in-memory model (no mutation, no
 * network, no code-gen), so they are safe to expose — behind the authenticator
 * wired by the HTTP host. Editing and generation come in later slices.
 */
public class ModelBuilderApi {

    private final GeneratedProjectModel model;
    private final DomainStorage storage;
    private final GeneratedProjectModelStore modelStore = new GeneratedProjectModelStore();
    private final RuleTreeSerializer ruleTreeStore = new RuleTreeSerializer();

    public ModelBuilderApi() {
        this(DomainStorage.inDefaultLocation());
    }

    public ModelBuilderApi(DomainStorage storage) {
        this.model = GeneratedProjectModel.constellationDemo();
        this.model.ensureDeclarationIdentities();
        this.storage = storage;
    }

    public ModelBuilderApi(GeneratedProjectModel model) {
        this.model = model == null ? GeneratedProjectModel.constellationDemo() : model;
        this.storage = model == null ? DomainStorage.inDefaultLocation() : null;
    }

    private GeneratedProjectModel currentModel() throws IOException {
        if (storage == null) return model;
        var current = model.copy();
        modelStore.addSystemDatasourceClasses(current, storage);
        return current;
    }

    /** GET /api/builder/model -> the editable project config as JSON. */
    public void handleModel(HttpExchange ex) throws IOException {
        try {
            sendString(ex, 200, "application/json; charset=utf-8", modelStore.toJson(currentModel()));
        } catch (Exception e) {
            sendError(ex, e);
        }
    }

    /** GET /api/builder/ruletree -> the compiled rule-tree plan as JSON. */
    public void handleRuleTree(HttpExchange ex) throws IOException {
        try {
            RuleNode root = RuleTreeCompiler.compileProject(currentModel());
            String json = ruleTreeStore.mapper()
                    .writeValueAsString(RuleTreeConfig.of(root));
            sendString(ex, 200, "application/json; charset=utf-8", json);
        } catch (Exception e) {
            sendError(ex, e);
        }
    }

    /** GET /api/builder/sparql?depth=N -> the SPARQL the generator would run. */
    public void handleSparqlPreview(HttpExchange ex) throws IOException {
        try {
            int depth = intParam(ex, "depth", 0);
            RuleNode root = RuleTreeCompiler.compileProject(currentModel());
            // previewQueries only builds query strings (no client calls).
            List<String> queries = new RuleTreeExtractor(null).previewQueries(root, depth);
            sendString(ex, 200, "text/plain; charset=utf-8",
                    String.join("\n\n", queries));
        } catch (Exception e) {
            sendError(ex, e);
        }
    }

    private static int intParam(HttpExchange ex, String key, int dflt) {
        String query = ex.getRequestURI().getQuery();
        if (query == null) return dflt;
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(key)) {
                try {
                    return Integer.parseInt(part.substring(eq + 1));
                } catch (NumberFormatException ignored) {
                    return dflt;
                }
            }
        }
        return dflt;
    }

    private static void sendString(HttpExchange ex, int code, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        h.add("Content-Type", contentType);
        h.add("Access-Control-Allow-Origin", "*");
        h.add("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void sendError(HttpExchange ex, Exception e) throws IOException {
        sendString(ex, 500, "text/plain; charset=utf-8",
                "error: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
    }
}
