package com.smarttijara.webhook;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record EvolutionWebhookPayload(
        String event,
        String instance,
        Data data
) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Data(
            List<WebhookMessage> messages
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WebhookMessage(
            MessageKey key,
            String pushName,
            MessageContent message
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MessageKey(
            String id,
            String remoteJid,
            Boolean fromMe
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MessageContent(
            String conversation,
            ExtendedTextMessage extendedTextMessage
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExtendedTextMessage(
            String text
    ) {
    }
}
