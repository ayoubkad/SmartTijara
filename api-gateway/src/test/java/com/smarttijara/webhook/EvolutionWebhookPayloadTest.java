package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.assertThat;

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

        assertThat(payload.data().message().audioMessage().mediaKey()).isEqualTo("wrapped-media-key");
        assertThat(payload.data().message().audioMessage().mimetype()).isEqualTo("audio/ogg; codecs=opus");
        assertThat(payload.data().message().audioMessage().seconds()).isEqualTo(3);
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

        assertThat(payload.data().message().imageMessage().mediaKey()).isEqualTo("wrapped-image-media-key");
        assertThat(payload.data().message().imageMessage().mimetype()).isEqualTo("image/jpeg");
    }
}
