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
                    "messages": [
                      {
                        "key": {
                          "id": "message-id",
                          "remoteJid": "212600000000@s.whatsapp.net",
                          "fromMe": false
                        },
                        "message": {
                          "conversation": "Salam"
                        }
                      }
                    ]
                  }
                }
                """;

        EvolutionWebhookPayload payload = objectMapper.readValue(json, EvolutionWebhookPayload.class);

        assertThat(payload.apiKey()).isEqualTo("test-api-key");
        assertThat(payload.event()).isEqualTo("messages.upsert");
        assertThat(payload.data().messages()).hasSize(1);
    }

    @Test
    void deserializesEvolutionSingleMessageFormat() throws Exception {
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

        assertThat(payload.data().key().id()).isEqualTo("message-id");
        assertThat(payload.data().message().conversation()).isEqualTo("Salam");
    }
}
