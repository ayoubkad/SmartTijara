package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WhatsAppSourceTimestampTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @ParameterizedTest @ValueSource(strings = {"1792749600", "\"1792749600\""})
    void acceptsOnlyExplicitIntegralEpochSeconds(String value) throws Exception {
        assertThat(MessageProcessingService.sourceOccurredAt(mapper.readTree("{\"messageTimestamp\":" + value + "}")))
                .isEqualTo(Instant.ofEpochSecond(1792749600));
    }

    @ParameterizedTest @ValueSource(strings = {
            "null", "true", "1792749600.0", "\"1792749600.0\"", "-1", "\"-1\"",
            "\" 1792749600\"", "1792749600000", "\"1792749600000\"",
            "{\"low\":1792749600,\"high\":0,\"unsigned\":true}", "[]", "\"invalid\""
    })
    void doesNotConvertMalformedOrAmbiguousTimestampsIntoFreshCustomerEvidence(String value) throws Exception {
        assertThat(MessageProcessingService.sourceOccurredAt(mapper.readTree("{\"messageTimestamp\":" + value + "}"))).isNull();
    }

    @Test void absentTimestampIsNotReplacedWithTheReceiptTime() throws Exception {
        assertThat(MessageProcessingService.sourceOccurredAt(null)).isNull();
        assertThat(MessageProcessingService.sourceOccurredAt(mapper.readTree("{}"))).isNull();
    }
}
