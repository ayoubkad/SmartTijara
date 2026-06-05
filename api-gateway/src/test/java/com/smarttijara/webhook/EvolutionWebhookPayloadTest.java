package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class EvolutionWebhookPayloadTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void deserializesEvolutionLowercaseApikey() throws Exception {
        String json = """
                {
                  "event": "messages.upsert",
                  "instance": "smarttijara-test",
                  "apikey": "test-api-key",
                  "data": {
                    "key": {
                      "id": "message-id",
                      "remoteJid": "212600000000@s.whatsapp.net",
                      "fromMe": false
                    },
                    "message": {
                      "conversation": "Salam"
                    }
                  }
                }
                """;

        EvolutionWebhookPayload payload = objectMapper.readValue(json, EvolutionWebhookPayload.class);

        assertThat(payload.apiKey()).isEqualTo("test-api-key");
        assertThat(payload.event()).isEqualTo("messages.upsert");
        assertThat(payload.data().key().id()).isEqualTo("message-id");
    }

    @Test
    void keepsCompatibilityWithCamelCaseApiKey() throws Exception {
        String json = """
                {
                  "event": "messages.upsert",
                  "instance": "smarttijara-test",
                  "apiKey": "test-api-key",
                  "data": {
                    "key": {
                      "id": "message-id-2",
                      "remoteJid": "212600000000@s.whatsapp.net",
                      "fromMe": false
                    }
                  }
                }
                """;

        EvolutionWebhookPayload payload = objectMapper.readValue(json, EvolutionWebhookPayload.class);

        assertThat(payload.apiKey()).isEqualTo("test-api-key");
    }

    @Test
    void deserializesAudioMediaKeyWhenWrappedAsObject() throws Exception {
        String json = """
                {
                  "event": "messages.upsert",
                  "instance": "smarttijara-test",
                  "apikey": "test-api-key",
                  "data": {
                    "key": {
                      "id": "message-id-audio",
                      "remoteJid": "212600000000@s.whatsapp.net",
                      "fromMe": false
                    },
                    "message": {
                      "audioMessage": {
                        "mediaKey": {
                          "mediaKey": "wrapped-media-key"
                        },
                        "mimetype": "audio/ogg; codecs=opus",
                        "seconds": 3
                      }
                    }
                  }
                }
                """;

        EvolutionWebhookPayload payload = objectMapper.readValue(json, EvolutionWebhookPayload.class);

        EvolutionWebhookPayload.MessageContent message = toMessageContent(payload.data().message());
        assertThat(message.audioMessage().mediaKey()).isEqualTo("wrapped-media-key");
        assertThat(message.audioMessage().mimetype()).isEqualTo("audio/ogg; codecs=opus");
        assertThat(message.audioMessage().seconds()).isEqualTo(3);
    }

    @Test
    void deserializesImageMediaKeyWhenWrappedAsObject() throws Exception {
        String json = """
                {
                  "event": "messages.upsert",
                  "instance": "smarttijara-test",
                  "apikey": "test-api-key",
                  "data": {
                    "key": {
                      "id": "message-id-image",
                      "remoteJid": "212600000000@s.whatsapp.net",
                      "fromMe": false
                    },
                    "message": {
                      "imageMessage": {
                        "mediaKey": {
                          "mediaKey": "wrapped-image-media-key"
                        },
                        "mimetype": "image/jpeg"
                      }
                    }
                  }
                }
                """;

        EvolutionWebhookPayload payload = objectMapper.readValue(json, EvolutionWebhookPayload.class);

        EvolutionWebhookPayload.MessageContent message = toMessageContent(payload.data().message());
        assertThat(message.imageMessage().mediaKey()).isEqualTo("wrapped-image-media-key");
        assertThat(message.imageMessage().mimetype()).isEqualTo("image/jpeg");
    }

    @Test
    void deserializesStringMessageAlertOnDataNode() throws Exception {
        String json = """
                {
                  "event": "qrcode.updated",
                  "instance": "smarttijara-test",
                  "apikey": "test-api-key",
                  "data": {
                    "message": "QR code limit reached, please login again",
                    "statusCode": 500
                  }
                }
                """;

        EvolutionWebhookPayload payload = objectMapper.readValue(json, EvolutionWebhookPayload.class);

        assertThat(payload.data().message()).isNotNull();
        assertThat(payload.data().message().isTextual()).isTrue();
        assertThat(payload.data().message().asText()).contains("limit reached");
    }

    private static EvolutionWebhookPayload.MessageContent toMessageContent(JsonNode messageNode) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        return mapper.treeToValue(messageNode, EvolutionWebhookPayload.MessageContent.class);
    }
}
