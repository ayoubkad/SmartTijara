package com.smarttijara.webhook;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
            /** Polymorphic: structured {@link MessageContent} object or plain-text Evolution alert. */
            JsonNode message,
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
    public static final class MessageContent {
        private String conversation;
        private ExtendedTextMessage extendedTextMessage;
        private AudioMessage audioMessage;
        private ImageMessage imageMessage;
        private final Map<String, Object> extra = new HashMap<>();

        public String conversation() { return conversation; }
        public ExtendedTextMessage extendedTextMessage() { return extendedTextMessage; }
        public AudioMessage audioMessage() { return audioMessage; }
        public ImageMessage imageMessage() { return imageMessage; }

        public void setConversation(String conversation) { this.conversation = conversation; }
        public void setExtendedTextMessage(ExtendedTextMessage extendedTextMessage) { this.extendedTextMessage = extendedTextMessage; }
        public void setAudioMessage(AudioMessage audioMessage) { this.audioMessage = audioMessage; }
        public void setImageMessage(ImageMessage imageMessage) { this.imageMessage = imageMessage; }

        @JsonAnySetter
        public void putExtra(String key, Object value) { extra.put(key, value); }

        @JsonAnyGetter
        public Map<String, Object> getExtra() { return extra; }

        public java.util.Set<String> unknownKeys() { return extra.keySet(); }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExtendedTextMessage(
            String text
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AudioMessage(
            @JsonDeserialize(using = MediaKeyDeserializer.class)
            String mediaKey,
            String mimetype,
            Integer seconds
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ImageMessage(
            @JsonDeserialize(using = MediaKeyDeserializer.class)
            String mediaKey,
            String mimetype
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
