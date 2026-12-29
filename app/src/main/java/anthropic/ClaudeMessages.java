package anthropic;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.NoCredentialsException;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaJsonOutputFormat;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Optional;

/**
 * An explicit, bounded Claude request for structured output through Anthropic's SDK. Credentials come from
 * {@code ant auth login} or {@code ANTHROPIC_API_KEY} in the launch environment and never enter a message.
 */
public final class ClaudeMessages {
    static final long MAX_TOKENS = 16_000;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final AnthropicClient client;

    /** The model that answered, which differs from the requested one when the refusal fallback answered. */
    public record Reply(String model, JsonNode value) {}

    public static ClaudeMessages fromEnvironment() {
        try {
            return new ClaudeMessages(AnthropicOkHttpClient.fromEnv());
        } catch (NoCredentialsException missing) {
            throw unavailable();
        }
    }

    private ClaudeMessages(AnthropicClient client) {
        this.client = client;
    }

    public Reply structured(String model, String instructions, JsonNode input, JsonNode schema) throws IOException {
        try {
            var message = client.beta().messages().create(params(model, instructions, input, schema));
            var text = new StringBuilder();
            for (BetaContentBlock block : message.content()) block.text().ifPresent(part -> text.append(part.text()));
            return new Reply(message.model().asString(), completedOutput(message.stopReason(),
                    message.stopDetails().flatMap(details -> details.category()).map(Object::toString), text.toString()));
        } catch (NoCredentialsException missing) {
            throw unavailable();
        } catch (AnthropicServiceException failure) {
            throw new IOException("Claude returned HTTP " + failure.statusCode() + "."
                    + failure.apiMessage().map(detail -> " " + detail.strip()).orElse(""), failure);
        } catch (AnthropicIoException failure) {
            throw new IOException("Claude could not be reached. " + failure.getMessage(), failure);
        }
    }

    static MessageCreateParams params(String model, String instructions, JsonNode input, JsonNode schema) {
        var properties = new LinkedHashMap<String, JsonValue>();
        schema.properties().forEach(field -> properties.put(field.getKey(), JsonValue.fromJsonNode(field.getValue())));
        return MessageCreateParams.builder()
                .model(model)
                .maxTokens(MAX_TOKENS)
                .system(instructions)
                .addUserMessage(input.toString())
                .outputConfig(BetaOutputConfig.builder()
                        .effort(BetaOutputConfig.Effort.LOW)
                        .format(BetaJsonOutputFormat.builder()
                                .schema(BetaJsonOutputFormat.Schema.builder().putAllAdditionalProperties(properties).build())
                                .build())
                        .build())
                .fallbacksDefault()
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .build();
    }

    static JsonNode completedOutput(Optional<BetaStopReason> stopReason, Optional<String> refusalCategory, String text)
            throws IOException {
        var reason = stopReason.orElse(null);
        if (BetaStopReason.REFUSAL.equals(reason)) {
            throw new IOException("Claude declined the request"
                    + refusalCategory.map(category -> " (" + category + ")").orElse("") + ".");
        }
        if (BetaStopReason.MAX_TOKENS.equals(reason)) {
            throw new IOException("Claude ran out of output tokens before completing the response.");
        }
        if (!BetaStopReason.END_TURN.equals(reason)) {
            throw new IOException("Claude did not complete the response"
                    + (reason == null ? "" : " (" + reason + ")") + ".");
        }
        if (text.isBlank()) throw new IOException("Claude returned no structured output.");
        var value = JSON.readTree(text);
        if (value == null || !value.isObject()) throw new IOException("Claude returned invalid structured output.");
        return value;
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("No Claude credentials in the launch environment. "
                + "Run ant auth login, or set ANTHROPIC_API_KEY, before starting Unified Workbench.");
    }
}
