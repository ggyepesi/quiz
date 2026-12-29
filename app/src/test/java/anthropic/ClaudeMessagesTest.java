package anthropic;

import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A Claude suggestion is one bounded structured-output request. Claude can stop without a complete answer
 * (out of tokens, or a refusal that the server-side fallback could not answer), so only a finished turn
 * is read as a suggestion; every other stop reason is reported in words the reader can act on.
 */
class ClaudeMessagesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void theRequestIsBoundedStructuredAtLowEffortWithTheRefusalFallbackOn() throws Exception {
        var params = ClaudeMessages.params("some-model", "Give a proposal", JSON.readTree("{\"sample\":1}"),
                JSON.readTree("{\"type\":\"object\",\"additionalProperties\":false}"));
        assertEquals("some-model", params.model().asString());
        assertEquals(ClaudeMessages.MAX_TOKENS, params.maxTokens());
        assertEquals(Optional.of("Give a proposal"), params.system().flatMap(system -> system.string()));
        var output = params.outputConfig().orElseThrow();
        assertEquals(Optional.of(BetaOutputConfig.Effort.LOW), output.effort());
        var schema = output.format().orElseThrow().schema()._additionalProperties();
        assertEquals(Optional.of("object"), schema.get("type").asString());
        assertTrue(schema.containsKey("additionalProperties"));
        assertTrue(params.fallbacks().orElseThrow().isDefault());
        assertEquals(Optional.of(List.of(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)), params.betas());
    }

    @Test void onlyAFinishedTurnIsReadAsStructuredOutput() throws Exception {
        assertEquals("sample", ClaudeMessages.completedOutput(Optional.of(BetaStopReason.END_TURN), Optional.empty(),
                "{\"example\":\"sample\"}").path("example").asText());
        assertThrows(IOException.class, () -> ClaudeMessages.completedOutput(
                Optional.of(BetaStopReason.END_TURN), Optional.empty(), "[]"));
        assertThrows(IOException.class, () -> ClaudeMessages.completedOutput(
                Optional.of(BetaStopReason.PAUSE_TURN), Optional.empty(), "{}"));
    }

    @Test void tokenExhaustionIsReportedEvenWhenThePartialOutputCouldBeParsed() {
        var failure = assertThrows(IOException.class, () -> ClaudeMessages.completedOutput(
                Optional.of(BetaStopReason.MAX_TOKENS), Optional.empty(), "{}"));
        assertEquals("Claude ran out of output tokens before completing the response.", failure.getMessage());
    }

    @Test void aRefusalNamesItsCategory() {
        var failure = assertThrows(IOException.class, () -> ClaudeMessages.completedOutput(
                Optional.of(BetaStopReason.REFUSAL), Optional.of("general_harms"), ""));
        assertEquals("Claude declined the request (general_harms).", failure.getMessage());
    }
}
