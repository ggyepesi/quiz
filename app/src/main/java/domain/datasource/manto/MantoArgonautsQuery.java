package domain.datasource.manto;

import com.fasterxml.jackson.databind.JsonNode;
import domain.datasource.configured.ConfiguredRestClient;
import org.jsoup.Jsoup;
import wikidata.WikidataIds;
import work.Query;
import work.QueryContext;
import work.QueryStatus;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** An intentionally bounded, read-only comparison with MANTO's published tie records. */
public final class MantoArgonautsQuery implements Query<MantoArgonautsQuery.Result> {
    public static final String SCOPE = "Apollodorus, Library 1.9.23–25";
    private static final String API = "https://api.manto.unh.edu/project/2616";
    private static final String VIEWER = "https://manto.unh.edu/viewer.p/60/2616/object/";
    private static final String ENTITY = "6580";
    private static final String PASSAGE = "6581";
    private static final String TIE = "6582";
    private static final String SOURCE = "32855";
    private static final String PREDICATE = "17807";
    private static final String WORK = "8194400";
    private static final int ENTITY_BATCH = 25;
    private static final int ENTITY_LIMIT = 100;
    private static final int PASSAGE_LIMIT = 35;
    private static final int TIE_LIMIT = 80;
    private static final List<Integer> SECTIONS = List.of(23, 24, 25);
    private static final String PREFIX = "https://scaife.perseus.org/reader/urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:";
    private static final Pattern LOCATOR = Pattern.compile(Pattern.quote(PREFIX)
            + "1\\.9\\.([0-9]+)(?:-1\\.9\\.([0-9]+))?/?");
    private static final String ENTITY_SCOPE =
            """
            {"types":{"0":{"6580":{"selection":{"object_description_32773":{}}}}}}
            """.strip();

    public record Citation(String id, String label, String url, boolean range) { }
    public record Participant(String id, String label) {
        public String url() { return VIEWER + ENTITY + "-" + id; }
    }
    public record Role(String name, List<Participant> participants) { }
    public record Assertion(String id, String predicate, List<Citation> citations,
                            List<String> otherSourceRefs, List<Role> roles, List<String> notes) {
        public String url() { return VIEWER + TIE + "-" + id; }
    }
    /** An absent entity key means unread; a present key with an empty list means no published QID. */
    public record Result(List<Assertion> assertions, Map<String, List<String>> qids, List<String> warnings) { }

    @Override public String purpose() { return "Read MANTO assertions for " + SCOPE; }
    @Override public String queryType() { return "MANTO"; }
    @Override public String skeleton() {
        return "Search for passage and tie records, verify their source references, and read published entity QIDs.";
    }
    @Override public String description() {
        return "Up to " + PASSAGE_LIMIT + " passage records, " + TIE_LIMIT + " ties per section, and "
                + ENTITY_LIMIT + " referenced entities in batches of " + ENTITY_BATCH + ".";
    }
    @Override public Map<String, String> parameters() {
        return Map.of("Scope", SCOPE, "Tie search limit", TIE_LIMIT + " per section",
                "Passage index limit", String.valueOf(PASSAGE_LIMIT),
                "Entity limit", ENTITY_LIMIT + " in batches of " + ENTITY_BATCH);
    }
    @Override public int rowCount(Result result) { return result.assertions().size(); }
    @Override public String summary(Result result) {
        return rowCount(result) + " MANTO assertions, " + result.qids().size() + " entity records"
                + (result.warnings().isEmpty() ? "" : "; " + String.join("; ", result.warnings()));
    }
    @Override public QueryStatus status(Result result) {
        return result.warnings().isEmpty() ? QueryStatus.OK : QueryStatus.PARTIAL;
    }

    @Override public Result execute(QueryContext context) throws Exception {
        var installed = context.optional(ConfiguredRestClient.class);
        var client = installed == null ? new ConfiguredRestClient() : installed;
        List<String> warnings = new ArrayList<>();
        JsonNode schema = get(client, context, "Read MANTO tie field definitions", "/model/type/" + TIE)
                .path("data").path("types").path(TIE).path("object_descriptions");
        if (!schema.isObject() || !schema.has(SOURCE) || !schema.has(PREDICATE)) {
            throw new IOException("MANTO did not return the tie field definitions");
        }
        Map<String, Citation> citations = new LinkedHashMap<>();
        var passageRows = search(client, context, PASSAGE, "Apollodoros Library 1.9", PASSAGE_LIMIT, warnings);
        passageRows.fields().forEachRemaining(entry -> {
            Citation value = citation(entry.getKey(), entry.getValue());
            if (value != null) citations.put(PASSAGE + "_" + value.id(), value);
        });
        for (int section : SECTIONS) {
            if (citations.values().stream().noneMatch(c -> c.url().matches(
                    Pattern.quote(PREFIX + "1.9." + section) + "/?"))) {
                warnings.add("No verified MANTO passage record for 1.9." + section);
            }
        }

        Map<String, Assertion> assertions = new LinkedHashMap<>();
        for (int section : SECTIONS) {
            var ties = search(client, context, TIE, "Apollodoros 1.9." + section, TIE_LIMIT, warnings);
            ties.fields().forEachRemaining(entry -> {
                if (assertions.containsKey(entry.getKey())) return;
                Assertion tie = assertion(entry.getKey(), entry.getValue(), schema, citations);
                if (tie != null) assertions.put(tie.id(), tie);
            });
        }

        var ids = new LinkedHashSet<String>();
        assertions.values().forEach(tie -> tie.roles().forEach(role ->
                role.participants().forEach(value -> ids.add(value.id()))));
        List<String> requested = ids.stream().limit(ENTITY_LIMIT).toList();
        if (requested.size() < ids.size()) warnings.add("Entity cap reached: "
                + (ids.size() - requested.size()) + " referenced entities not read");
        Map<String, List<String>> qids = new LinkedHashMap<>();
        for (int start = 0; start < requested.size(); start += ENTITY_BATCH) {
            List<String> batch = requested.subList(start, Math.min(start + ENTITY_BATCH, requested.size()));
            var objects = objects(get(client, context, "Read " + batch.size() + " MANTO entity mappings",
                    objectPath(ENTITY) + String.join(",", batch) + "?limit=" + batch.size()
                            + "&scope=" + enc(ENTITY_SCOPE)).path("data"), "MANTO entities");
            for (String id : batch) {
                var entity = objects.path(id);
                if (!entity.isMissingNode()) {
                    qids.put(id, strings(definition(entity, "32773").path("object_definition_value"))
                            .stream().map(String::strip).filter(WikidataIds::isQid).distinct().toList());
                }
            }
        }
        if (requested.size() != qids.size()) warnings.add("MANTO did not return "
                + (requested.size() - qids.size()) + " requested entity records");
        return new Result(List.copyOf(assertions.values()), Collections.unmodifiableMap(qids), List.copyOf(warnings));
    }

    private static JsonNode search(ConfiguredRestClient client, QueryContext context,
            String type, String term, int limit, List<String> warnings) throws Exception {
        var data = get(client, context, "Search MANTO for " + term, objectPath(type)
                + "?search=" + enc(term) + "&limit=" + limit + "&total=1").path("data");
        var objects = objects(data, term);
        if (objects.size() >= limit || data.path("total_filtered").asInt() > objects.size()) {
            warnings.add("Search for " + term + " may be truncated: " + objects.size()
                    + " records read (limit " + limit + ")");
        }
        if (objects.size() > limit) throw new IOException("MANTO exceeded the requested limit for " + term);
        return objects;
    }

    private static JsonNode get(ConfiguredRestClient client, QueryContext context, String step, String path)
            throws Exception {
        context.cancellation().throwIfCancelled();
        String url = API + path;
        return context.step(step, "MANTO", url, Map.of(), ignored -> {
            var response = client.get(url);
            context.cancellation().throwIfCancelled();
            if (response.hasNonNull("error")) {
                throw new IOException("MANTO: " + response.path("error_description").asText(response.path("error").asText()));
            }
            return response;
        });
    }

    private static JsonNode objects(JsonNode data, String description) throws IOException {
        var objects = data.path("objects");
        if (!objects.isObject() && !(objects.isArray() && objects.isEmpty())) {
            throw new IOException("MANTO did not return objects for " + description);
        }
        return objects;
    }

    private static Citation citation(String id, JsonNode row) {
        if (!WORK.equals(definition(row, "17802").path("object_definition_ref_object_id").asText())) return null;
        String url = definition(row, "27078").path("object_definition_value").asText();
        var match = LOCATOR.matcher(url);
        if (!match.matches()) return null;
        int first = Integer.parseInt(match.group(1));
        boolean range = match.group(2) != null;
        int last = range ? Integer.parseInt(match.group(2)) : first;
        if (SECTIONS.stream().noneMatch(section -> first <= section && section <= last)) return null;
        return new Citation(id, plain(row.path("object").path("object_name").asText()), url, range);
    }

    private static Assertion assertion(String id, JsonNode row, JsonNode schema, Map<String, Citation> citations) {
        var sourceRefs = strings(definition(row, SOURCE).path("object_definition_ref_object_id"));
        var supported = sourceRefs.stream().map(citations::get).filter(java.util.Objects::nonNull).distinct().toList();
        if (supported.isEmpty()) return null;
        List<Role> roles = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        schema.fields().forEachRemaining(field -> {
            var definition = definition(row, field.getKey());
            var model = field.getValue();
            String label = model.path("object_description_name").asText();
            if (label.isBlank()) return;
            if (ENTITY.equals(model.path("object_description_ref_type_id").asText())) {
                List<String> ids = strings(definition.path("object_definition_ref_object_id"));
                List<String> values = strings(definition.path("object_definition_value"));
                List<Participant> participants = new ArrayList<>();
                for (int i = 0; i < ids.size(); i++) {
                    String entity = ids.get(i);
                    if (entity.matches("[0-9]+")) participants.add(new Participant(entity,
                            i < values.size() ? plain(values.get(i)) : "MANTO " + entity));
                }
                if (!participants.isEmpty()) roles.add(new Role(label, List.copyOf(participants)));
            } else if (definition.path("object_definition_value").isBoolean()
                    && definition.path("object_definition_value").asBoolean()) {
                notes.add(label);
            }
        });
        String commentary = plain(definition(row, "18092").path("object_definition_value").asText());
        if (!commentary.isBlank()) notes.add(commentary);
        return new Assertion(id, plain(definition(row, PREDICATE).path("object_definition_value").asText()),
                supported, sourceRefs.stream().filter(ref -> !citations.containsKey(ref)).toList(),
                List.copyOf(roles), List.copyOf(notes));
    }

    private static JsonNode definition(JsonNode row, String id) { return row.path("object_definitions").path(id); }
    private static String objectPath(String type) { return "/data/type/" + type + "/object/"; }
    private static String enc(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static String plain(String value) { return Jsoup.parseBodyFragment(value).text().strip(); }

    private static List<String> strings(JsonNode node) {
        if (node.isTextual() || node.isIntegralNumber()) return List.of(node.asText());
        List<String> values = new ArrayList<>();
        if (node.isArray()) for (var value : node) values.add(value.asText(""));
        return values;
    }
}
