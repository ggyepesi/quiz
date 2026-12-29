package openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class OpenAiResponsesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void theRequestUsesBoundedStructuredOutputAndDisablesResponseStorage() throws Exception {
        var request = OpenAiResponses.request("some-model", "Give a proposal",
                JSON.readTree("{\"sample\":1}"), "proposal", JSON.readTree("{\"type\":\"object\"}"));
        assertEquals("some-model", request.path("model").asText());
        assertEquals("Give a proposal", request.path("instructions").asText());
        assertEquals(1, JSON.readTree(request.path("input").asText()).path("sample").asInt());
        assertFalse(request.path("store").asBoolean(true));
        assertEquals(2_000, request.path("max_output_tokens").asInt());
        assertTrue(request.at("/text/format/strict").asBoolean());
        assertEquals("json_schema", request.at("/text/format/type").asText());
    }

    @Test void onlyCompletedStructuredSuggestionsAreRead() throws Exception {
        assertEquals("sample", OpenAiResponses.completedOutput(JSON.readTree("""
                {"status":"completed","output":[{"type":"reasoning"},
                  {"type":"message","content":[{"type":"output_text","text":"{\\"example\\":\\"sample\\"}"}]}]}
                """)).path("example").asText());
        assertThrows(IOException.class, () -> OpenAiResponses.completedOutput(
                JSON.readTree("{\"status\":\"incomplete\"}")));
        assertThrows(IOException.class, () -> OpenAiResponses.completedOutput(JSON.readTree("""
                {"status":"completed","output":[{"type":"message","content":[{"type":"refusal","refusal":"No"}]}]}
                """)));
    }

    @Test void tokenExhaustionIsReportedEvenWhenThePartialOutputCouldBeParsed() throws Exception {
        var response = JSON.readTree("""
                {"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},
                  "output":[{"type":"message","content":[{"type":"output_text","text":"{}"}]}]}
                """);
        var failure = assertThrows(IOException.class, () -> OpenAiResponses.completedOutput(response));
        assertEquals("OpenAI ran out of output tokens before completing the response.", failure.getMessage());
    }

    @Test void httpErrorsPreserveTheProviderMessageAndRedactTheCredential() {
        var response = """
                {"error":{"message":"Invalid API key test-secret"}}
                """.getBytes(StandardCharsets.UTF_8);
        assertEquals("OpenAI returned HTTP 401. Invalid API key [redacted]",
                OpenAiResponses.httpFailure(401, response, "test-secret").getMessage());
        assertEquals("OpenAI returned HTTP 502.", OpenAiResponses.httpFailure(502,
                "<html>Bad gateway</html>".getBytes(StandardCharsets.UTF_8), "test-secret").getMessage());
    }
}
