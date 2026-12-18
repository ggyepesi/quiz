package domain.datasource.commons;

import batch.BatchCheckpointStore;
import batch.BatchExecutor;
import batch.BatchPolicy;
import batch.FailureClassifier;
import batch.WorkDescriptor;
import batch.WorkUnit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.runtime.GenerationLog;
import objectview.utils.UrlOpener;
import wikidata.api.WikidataApiClient;
import wikidata.api.WikidataApiClient.ApiStatement;
import work.CancellationToken;

import java.io.EOFException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;

/** Gets the structured statements for the exact Commons files already held by a project. */
public final class CommonsFileStatements {
    private static final String API = "https://commons.wikimedia.org/w/api.php";
    private static final String FILE_PREFIX = "File:";
    private static final int FILES_PER_BATCH = 25;
    private static final ObjectMapper JSON = new ObjectMapper();

    @FunctionalInterface
    public interface Fetcher {
        JsonNode get(URI uri) throws Exception;
    }

    private final Fetcher fetcher;

    public CommonsFileStatements() { this(CommonsFileStatements::read); }

    public CommonsFileStatements(Fetcher fetcher) { this.fetcher = Objects.requireNonNull(fetcher); }

    /** A present key with no statements is an answered lookup. A missing key was unread. */
    public Map<String, Map<String, List<ApiStatement>>> load(Collection<String> files,
            Collection<String> properties, GenerationLog log, CancellationToken cancellation) throws Exception {
        var names = List.copyOf(files);
        var units = new ArrayList<WorkUnit<Map<String, Map<String, List<ApiStatement>>>>>();
        for (int i = 0; i < names.size(); i += FILES_PER_BATCH) {
            units.add(unit(names.subList(i, Math.min(i + FILES_PER_BATCH, names.size())),
                    properties, log, cancellation));
        }
        var result = new LinkedHashMap<String, Map<String, List<ApiStatement>>>();
        new BatchExecutor<Map<String, Map<String, List<ApiStatement>>>>(
                BatchPolicy.defaults().withResume(false), log.batchProgress(),
                FailureClassifier.standard(), cancellation, BatchCheckpointStore.NONE, 2)
                .runBestEffort(units, (descriptor, batch) -> result.putAll(batch));
        return result;
    }

    private WorkUnit<Map<String, Map<String, List<ApiStatement>>>> unit(
            List<String> files, Collection<String> properties, GenerationLog log,
            CancellationToken cancellation) {
        String titles = String.join("|", files.stream().map(file -> FILE_PREFIX + file).toList());
        String url = API + "?action=query&redirects=1&format=json&formatversion=2&titles="
                + encode(titles);
        return new WorkUnit<>() {
            @Override public WorkDescriptor descriptor() {
                return new WorkDescriptor("commons-file-statements", titles,
                        "Read structured data for " + files.size() + " Commons image(s)", Map.of());
            }

            @Override public String request() { return url; }

            @Override public Map<String, Map<String, List<ApiStatement>>> execute() throws Exception {
                var idsByFile = resolveFiles(fetch(URI.create(url)), files);
                cancellation.throwIfCancelled();
                var statements = readStatements(new LinkedHashSet<>(idsByFile.values()), properties, log);
                var result = new LinkedHashMap<String, Map<String, List<ApiStatement>>>();
                idsByFile.forEach((file, id) -> result.put(file, statements.get(id)));
                return result;
            }

            @Override public List<? extends WorkUnit<Map<String, Map<String, List<ApiStatement>>>>> split() {
                if (files.size() < 2) return List.of();
                int half = files.size() / 2;
                return List.of(unit(files.subList(0, half), properties, log, cancellation),
                        unit(files.subList(half, files.size()), properties, log, cancellation));
            }
        };
    }

    private static Map<String, String> resolveFiles(JsonNode root, List<String> files) throws IOException {
        JsonNode query = root.path("query");
        JsonNode pages = query.path("pages");
        if (!pages.isArray() || root.has("continue")) {
            throw new EOFException("Commons did not return a complete file lookup.");
        }
        var aliases = new LinkedHashMap<String, String>();
        for (String kind : List.of("normalized", "redirects")) {
            for (JsonNode alias : query.path(kind)) {
                aliases.put(alias.path("from").asText(), alias.path("to").asText());
            }
        }
        var idsByTitle = new LinkedHashMap<String, String>();
        for (JsonNode page : pages) {
            String title = page.path("title").asText();
            long id = page.path("pageid").asLong();
            if (id > 0 && title.startsWith(FILE_PREFIX) && !page.path("missing").asBoolean()) {
                idsByTitle.put(title, "M" + id);
            }
        }
        var idsByFile = new LinkedHashMap<String, String>();
        for (String file : files) {
            String title = FILE_PREFIX + file;
            var seen = new HashSet<String>();
            while (aliases.containsKey(title) && seen.add(title)) title = aliases.get(title);
            String id = idsByTitle.get(title);
            if (id == null || aliases.containsKey(title)) {
                throw new EOFException("Commons did not resolve the file " + file + ".");
            }
            idsByFile.put(file, id);
        }
        return idsByFile;
    }

    private Map<String, Map<String, List<ApiStatement>>> readStatements(
            Collection<String> ids, Collection<String> properties, GenerationLog log) throws Exception {
        String url = API + "?action=wbgetentities&props=claims%7Cinfo&format=json&ids="
                + encode(String.join("|", ids));
        var running = log.requestStarted("Read Commons statements for " + ids.size() + " file(s)", url);
        try {
            JsonNode entities = fetch(URI.create(url)).path("entities");
            var result = new LinkedHashMap<String, Map<String, List<ApiStatement>>>();
            for (String id : ids) {
                JsonNode entity = entities.path(id);
                if (!entity.isObject() || !id.equals(entity.path("id").asText())) {
                    throw new EOFException("Commons did not return a statement record for " + id + ".");
                }
                result.put(id, decodeStatements(entity, properties));
            }
            running.done(result.size() + " file record(s) read");
            return result;
        } catch (CancellationException | InterruptedException stopped) {
            running.cancelled("Cancelled");
            throw stopped;
        } catch (Exception failure) {
            running.failed(failure.getMessage());
            throw failure;
        }
    }

    private static Map<String, List<ApiStatement>> decodeStatements(
            JsonNode entity, Collection<String> properties) throws IOException {
        // The file page was resolved already. An explicit missing MediaInfo ID means
        // the file has no structured data; the API may omit the title in this reply.
        if (entity.has("missing")) return Map.of();
        JsonNode claims = entity.path("statements");
        if (claims.isMissingNode()) claims = entity.path("claims");
        if (claims.isMissingNode() || claims.isNull() || claims.isArray() && claims.isEmpty()) return Map.of();
        if (!claims.isObject()) throw new IOException("Unexpected Commons statements for " + entity.path("id").asText());
        var result = new LinkedHashMap<String, List<ApiStatement>>();
        for (String property : properties) {
            JsonNode values = claims.path(property);
            if (!values.isMissingNode() && !values.isArray()) {
                throw new IOException("Unexpected Commons " + property + " statements for " + entity.path("id").asText());
            }
            result.put(property, WikidataApiClient.decodeStatements(values, WikidataApiClient.StatementDetail.RANKED));
        }
        return result;
    }

    private JsonNode fetch(URI uri) throws Exception {
        JsonNode root = fetcher.get(uri);
        if (root == null || !root.isObject()) throw new EOFException("Empty Commons response");
        if (root.has("error")) {
            throw new IOException("Commons API: " + root.path("error").path("info").asText());
        }
        return root;
    }

    /** The Commons API can open the exact MediaInfo claim by its statement ID. */
    public static String statementUrl(String id) { return API + "?action=wbgetclaims&format=json&claim=" + encode(id); }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static JsonNode read(URI uri) throws Exception {
        try (var stream = UrlOpener.open(uri.toURL())) {
            return JSON.readTree(stream);
        }
    }
}
