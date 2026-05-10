package com.smarttijara.webhook;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record EvolutionWebhookPayload(
        String event,
        String instance,
        @JsonProperty("apikey")
        @JsonAlias("apiKey")
        String apiKey,
        Data data
) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Data(
            List<WebhookMessage> messages,
            MessageKey key,
            MessageContent message,
            String status
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WebhookMessage(
            MessageKey key,
            String pushName,
            MessageContent message,
            String status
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

    @Override
    public String toString() {
        return "EvolutionWebhookPayload[" +
                "event='" + event + '\'' +
                ", instance='" + instance + '\'' +
                ", apiKey='[MASKED]'" +
                ", data=" + data +
                ']';
    }
}
