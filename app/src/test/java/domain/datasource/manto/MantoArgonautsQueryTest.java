package domain.datasource.manto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import domain.datasource.configured.ConfiguredRestClient;
import org.junit.jupiter.api.Test;
import work.QueryContext;
import work.QueryStatus;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MantoArgonautsQueryTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CTS = "https://scaife.perseus.org/reader/urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:";

    @Test void exactPassageReferencesBoundTheResultAndPreserveRolesAndRangeCitations() throws Exception {
        List<List<String>> entityBatches = new ArrayList<>();
        List<String> searched = new ArrayList<>();
        var result = new MantoArgonautsQuery().execute(context(uri -> {
            String path = uri.getPath();
            String query = uri.getQuery();
            if (path.endsWith("/model/type/6582")) return model();
            if (path.endsWith("/6581/object/")) {
                assertTrue(query.contains("limit=35"));
                return passages();
            }
            if (path.endsWith("/6582/object/")) {
                assertTrue(query.contains("limit=80"));
                searched.add(URLDecoder.decode(query, StandardCharsets.UTF_8));
                ObjectNode rows = JSON.createObjectNode();
                rows.set("10", tie(List.of("6581_123", "6581_999"),
                        IntStream.range(1, 27).boxed().toList()));
                rows.set("11", tie(List.of("6581_126"), List.of(1)));
                // A search hit is not evidence that this record cites the specified passage.
                rows.set("12", tie(List.of("6581_127"), List.of(1)));
                return envelope(rows, rows.size());
            }
            if (path.contains("/6580/object/")) {
                var ids = Arrays.asList(path.substring(path.lastIndexOf('/') + 1).split(","));
                entityBatches.add(ids);
                assertTrue(query.contains("object_description_32773"));
                ObjectNode rows = JSON.createObjectNode();
                for (String id : ids) rows.set(id,
                        JSON.valueToTree(Map.of("object_definitions", Map.of("32773",
                                Map.of("object_definition_value", "1".equals(id) ? List.of("Q176758") : List.of())))));
                return envelope(rows, rows.size());
            }
            throw new AssertionError(uri);
        }));

        assertEquals(3, searched.size());
        assertTrue(searched.getFirst().contains("Apollodoros 1.9.23"));
        assertTrue(searched.getLast().contains("Apollodoros 1.9.25"));
        assertEquals(List.of(25, 1), entityBatches.stream().map(List::size).toList());
        assertEquals(List.of("10", "11"), result.assertions().stream().map(MantoArgonautsQuery.Assertion::id).toList());
        var exact = result.assertions().getFirst();
        assertEquals("defeats", exact.predicate());
        assertTrue(exact.roles().stream().anyMatch(role -> role.name().equals("Subject")));
        assertTrue(exact.roles().stream().anyMatch(role -> role.name().equals("with the aid of")));
        assertFalse(exact.citations().getFirst().range());
        assertEquals(List.of("6581_999"), exact.otherSourceRefs());
        var range = result.assertions().getLast().citations().getFirst();
        assertTrue(range.range());
        assertEquals(CTS + "1.9.24-1.9.26", range.url());
        assertEquals(List.of("Q176758"), result.qids().get("1"));
        assertEquals(List.of(), result.qids().get("25"));
        assertEquals(List.of(), result.warnings());
    }

    @Test void truncationAndMissingEntityRecordsAreNotReportedAsCompleteOrExaminedEmpty() throws Exception {
        var query = new MantoArgonautsQuery();
        var result = query.execute(context(uri -> {
            if (uri.getPath().endsWith("/model/type/6582")) return model();
            if (uri.getPath().endsWith("/6581/object/")) return passages();
            if (uri.getPath().endsWith("/6582/object/")) {
                ObjectNode rows = JSON.createObjectNode();
                rows.set("10", tie(List.of("6581_123"), List.of(1)));
                return envelope(rows, 100);
            }
            return envelope(JSON.createObjectNode(), 0);
        }));
        assertEquals(QueryStatus.PARTIAL, query.status(result));
        assertTrue(result.warnings().stream().anyMatch(value -> value.contains("truncated")));
        assertTrue(result.warnings().stream().anyMatch(value -> value.contains("did not return")));
        assertFalse(result.qids().containsKey("1"), "not read does not mean no published QID");
    }

    @Test void providerErrorIsNotAnEmptyResult() {
        var failure = assertThrows(java.io.IOException.class, () -> new MantoArgonautsQuery().execute(
                context(uri -> """
                        {"error":"unavailable","error_description":"not available now"}
                        """)));
        assertTrue(failure.getMessage().contains("not available now"));
    }

    private static QueryContext context(ConfiguredRestClient.Fetcher fetcher) {
        return new QueryContext().with(ConfiguredRestClient.class, new ConfiguredRestClient(fetcher));
    }

    private static String model() throws Exception {
        return JSON.writeValueAsString(Map.of("data", Map.of("types", Map.of("6582",
                Map.of("object_descriptions", Map.of(
                        "32855", Map.of("object_description_name", "Source"),
                        "17807", Map.of("object_description_name", "Predicate"),
                        "17806", Map.of("object_description_name", "Subject", "object_description_ref_type_id", 6580),
                        "18142", Map.of("object_description_name", "with the aid of", "object_description_ref_type_id", 6580)))))));
    }

    private static String passages() throws Exception {
        ObjectNode rows = JSON.createObjectNode();
        rows.set("123", passage("1.9.23", 8194400));
        rows.set("124", passage("1.9.24", 8194400));
        rows.set("125", passage("1.9.25", 8194400));
        rows.set("126", passage("1.9.24-1.9.26", 8194400));
        rows.set("127", passage("1.9.23", 55));
        return envelope(rows, rows.size());
    }


    private static ObjectNode passage(String citation, int title) {
        return JSON.valueToTree(Map.of("object", Map.of("object_name", "<b>Library</b> " + citation),
                "object_definitions", Map.of(
                        "17802", Map.of("object_definition_ref_object_id", title),
                        "27078", Map.of("object_definition_value", CTS + citation))));
    }

    private static ObjectNode tie(List<String> citations, List<Integer> participants) {
        return JSON.valueToTree(Map.of("object_definitions", Map.of(
                "32855", Map.of("object_definition_ref_object_id", citations),
                "17807", Map.of("object_definition_value", "<b>defeats</b>"),
                "17806", Map.of("object_definition_ref_object_id", participants,
                        "object_definition_value", participants.stream().map(id -> "Participant " + id).toList()),
                "18142", Map.of("object_definition_ref_object_id", List.of(1),
                        "object_definition_value", List.of("Helper")))));
    }

    private static String envelope(ObjectNode rows, int total) throws Exception {
        return JSON.writeValueAsString(Map.of("data", Map.of("objects", rows, "total_filtered", total)));
    }
}
