package com.drwork.agent.model.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OpenAiReasoningTokensTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void readsCompletionTokensDetailsReasoningTokens() throws Exception {
        JsonNode usage = MAPPER.readTree("{\"prompt_tokens\":100,\"completion_tokens\":50,"
                + "\"completion_tokens_details\":{\"reasoning_tokens\":35}}");
        assertEquals(35, OpenAiCompatibleChatProvider.parseReasoningTokens(usage, 50));
    }

    @Test
    void missingDetailFallsBackToZeroAndClampsToCompletion() throws Exception {
        assertEquals(0, OpenAiCompatibleChatProvider.parseReasoningTokens(
                MAPPER.readTree("{\"prompt_tokens\":100,\"completion_tokens\":50}"), 50));
        assertEquals(50, OpenAiCompatibleChatProvider.parseReasoningTokens(
                MAPPER.readTree("{\"completion_tokens_details\":{\"reasoning_tokens\":80}}"), 50));
    }
}
