package openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import domain.datasource.http.SharedHttpTransport;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Map;

/** An explicit, bounded request for structured output. Credentials stay in the launch environment. */
public final class OpenAiResponses {
    private static final URI ENDPOINT = URI.create("https://api.openai.com/v1/responses");
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String key;

    public static OpenAiResponses fromEnvironment() {
        String key = System.getenv("OPENAI_API_KEY");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("OPENAI_API_KEY is missing from the launch environment.");
        }
        return new OpenAiResponses(key.strip());
    }

    private OpenAiResponses(String key) {
        this.key = key;
    }

    public JsonNode structured(String model, String instructions, JsonNode input, String schemaName, JsonNode schema)
            throws IOException, InterruptedException {
        var body = request(model, instructions, input, schemaName, schema);
        var response = SharedHttpTransport.standard().post(ENDPOINT, Map.of(
                "Authorization", "Bearer " + key,
                "Content-Type", "application/json",
                "User-Agent", SharedHttpTransport.userAgent("QuizProject/1.0")),
                JSON.writeValueAsBytes(body), Duration.ofSeconds(60));
        if (response.status() < 200 || response.status() >= 300) {
            throw httpFailure(response.status(), response.body(), key);
        }
        return completedOutput(JSON.readTree(response.body()));
    }

    static ObjectNode request(String model, String instructions, JsonNode input, String schemaName, JsonNode schema) {
        var request = JSON.createObjectNode();
        request.put("model", model);
        request.put("instructions", instructions);
        request.put("input", input.toString());
        request.put("store", false);
        request.put("max_output_tokens", 2_000);
        var format = request.putObject("text").putObject("format");
        format.put("type", "json_schema");
        format.put("name", schemaName);
        format.put("strict", true);
        format.set("schema", schema);
        return request;
    }

    static JsonNode completedOutput(JsonNode response) throws IOException {
        if (response != null && "incomplete".equals(response.path("status").asText())) {
            String reason = response.path("incomplete_details").path("reason").asText("");
            throw new IOException(switch (reason) {
                case "max_output_tokens" -> "OpenAI ran out of output tokens before completing the response.";
                case "content_filter" -> "OpenAI's content filter stopped the response.";
                case "" -> "OpenAI returned an incomplete response.";
                default -> "OpenAI returned an incomplete response (" + reason + ").";
            });
        }
        if (response == null || !"completed".equals(response.path("status").asText())) {
            throw new IOException("OpenAI did not complete the response.");
        }
        var output = new StringBuilder();
        for (var item : response.path("output")) {
            if (!"message".equals(item.path("type").asText())) continue;
            for (var content : item.path("content")) {
                if ("refusal".equals(content.path("type").asText())) throw new IOException("OpenAI declined the request.");
                if ("output_text".equals(content.path("type").asText())) output.append(content.path("text").asText());
            }
        }
        if (output.isEmpty()) throw new IOException("OpenAI returned no structured output.");
        var value = JSON.readTree(output.toString());
        if (value == null || !value.isObject()) throw new IOException("OpenAI returned invalid structured output.");
        return value;
    }

    static IOException httpFailure(int status, byte[] body, String credential) {
        String message = "OpenAI returned HTTP " + status + ".";
        try {
            var response = JSON.readTree(body);
            var detail = response == null ? null : response.path("error").path("message");
            if (detail != null && detail.isTextual() && !detail.asText().isBlank()) {
                message += " " + detail.asText().replace(credential, "[redacted]").strip();
            }
        } catch (IOException ignored) {
            // A proxy can return a non-JSON body. The HTTP status still identifies the failure.
        }
        return new IOException(message);
    }
}
