package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.server.ResponseStatusException;

class AiReplyMetadataTest {
    @Test void legacyAndSuccessRemainCompatibleAndDoNotInventFailureReasons() throws Exception {
        assertThat(AiReplyMetadata.from(null, null).legacy()).isTrue();
        assertThat(AiReplyMetadata.from("SUCCESS", null).degraded()).isFalse();
        var message = new ConversationDTOs.ChatMessage(
                "synthetic", "AI", "Synthetic response", Instant.EPOCH, null, null, null, null, null, null, null, null, null);
        String serialized = new ObjectMapper().findAndRegisterModules().writeValueAsString(message);
        assertThat(serialized).doesNotContain("generationOutcome", "failureCategory", "deliveryStatus");
    }

    @ParameterizedTest
    @ValueSource(strings = {"QUOTA_OR_RATE_LIMIT", "TEMPORARY_PROVIDER_ERROR", "TIMEOUT", "INVALID_RESPONSE"})
    void degradedAcceptsOnlyKnownSafeCategories(String category) {
        var metadata = AiReplyMetadata.from("DEGRADED", category);
        assertThat(metadata.degraded()).isTrue();
        assertThat(metadata.failureCategory()).isEqualTo(category);
    }

    @ParameterizedTest
    @CsvSource(value = {"DEGRADED|NULL", "DEGRADED|AUTH_ERROR", "DEGRADED|INVALID_REQUEST", "DEGRADED|TOOL_FAILURE",
            "DEGRADED|DEADLINE_EXCEEDED", "SUCCESS|TIMEOUT", "FAILED|TIMEOUT", "NULL|TIMEOUT", "invalid|NULL",
            "DEGRADED|ARBITRARY_CODE", "SUCCESS|INVALID_RESPONSE", "FAILED|INVALID_RESPONSE", "NULL|INVALID_RESPONSE"},
            delimiter = '|', nullValues = "NULL")
    void invalidOrPermanentOutboundClassificationIsRejected(String outcome, String category) {
        assertThatThrownBy(() -> AiReplyMetadata.from(outcome, category)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("INVALID_AI_GENERATION_METADATA");
    }
}
