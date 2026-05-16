package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

@ExtendWith(MockitoExtension.class)
class MessageProcessingServiceTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private EvolutionApiService evolutionApiService;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private StreamOperations<String, Object, Object> streamOperations;

    private MessageProcessingService messageProcessingService;
    private final UUID sellerId = UUID.randomUUID();
    private final String instanceName = "smarttijara-" + sellerId;
    private final String remoteJid = "212600000000@s.whatsapp.net";
    private final String senderPhone = "212600000000";
    private final String messageId = "msg-id-123";
    private final String messageText = "Bonjour, je cherche un produit";

    @BeforeEach
    void setUp() {
        messageProcessingService = new MessageProcessingService(redisTemplate, evolutionApiService);
    }

    private EvolutionWebhookPayload createPayload(String status, String conversationText) {
        EvolutionWebhookPayload.MessageKey key = new EvolutionWebhookPayload.MessageKey(messageId, remoteJid, false);
        EvolutionWebhookPayload.MessageContent content = new EvolutionWebhookPayload.MessageContent();
        content.setConversation(conversationText);
        EvolutionWebhookPayload.WebhookMessage message = new EvolutionWebhookPayload.WebhookMessage(key, "Test", content, status);
        EvolutionWebhookPayload.Data data = new EvolutionWebhookPayload.Data(java.util.List.of(message), null, null, null);
        return new EvolutionWebhookPayload("messages.upsert", instanceName, "apikey", data);
    }

    @Test
    void ignoresMessageFromMe() {
        EvolutionWebhookPayload.MessageKey key = new EvolutionWebhookPayload.MessageKey(messageId, remoteJid, true);
        EvolutionWebhookPayload.MessageContent contentFromMe = new EvolutionWebhookPayload.MessageContent();
        contentFromMe.setConversation(messageText);
        EvolutionWebhookPayload.WebhookMessage message = new EvolutionWebhookPayload.WebhookMessage(key, "Test", contentFromMe, null);
        EvolutionWebhookPayload.Data data = new EvolutionWebhookPayload.Data(java.util.List.of(message), null, null, null);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("messages.upsert", instanceName, "apikey", data);
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(redisTemplate, never()).opsForStream();
    }

    @Test
    void ignoresEmptyMessageText() {
        EvolutionWebhookPayload payload = createPayload(null, "");
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(redisTemplate, never()).opsForStream();
    }

    @Test
    void ignoresAlreadyProcessedMessage() {
        when(redisTemplate.hasKey(eq("smarttijara:webhook:processed:" + messageId))).thenReturn(true);
        EvolutionWebhookPayload payload = createPayload(null, messageText);
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(redisTemplate, never()).opsForStream();
    }

    @Test
    @SuppressWarnings("unchecked")
    void processesMessageSuccessfullyByPublishingToStream() {
        // Setup
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(eq("smarttijara:webhook:processed:" + messageId))).thenReturn(false);
        when(valueOperations.setIfAbsent(eq("smarttijara:webhook:processing:" + messageId), eq("1"), any(Duration.class)))
                .thenReturn(true);
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        
        // Execute
        messageProcessingService.processIncomingMessage(sellerId, payload);

        // Verify
        // Check stream publication
        ArgumentCaptor<Map<String, String>> streamDataCaptor = ArgumentCaptor.forClass((Class<Map<String, String>>) (Class<?>) Map.class);
        verify(streamOperations).add(eq("chat:events"), streamDataCaptor.capture());
        assertThat(streamDataCaptor.getValue()).containsEntry("remoteJid", remoteJid);
        assertThat(streamDataCaptor.getValue()).containsEntry("messageType", "text");
        
        // Verify idempotence key set
        verify(valueOperations).set(eq("smarttijara:webhook:processed:" + messageId), eq("1"), any(Duration.class));
        
        // Verify processing lock released
        verify(redisTemplate).delete("smarttijara:webhook:processing:" + messageId);
    }

    @Test
    void handlesStreamPublishFailure() {
        // Setup
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(any())).thenReturn(false);
        when(valueOperations.setIfAbsent(any(), any(), any())).thenReturn(true);
        when(redisTemplate.opsForStream()).thenThrow(new RuntimeException("Redis down"));

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        
        // Execute
        messageProcessingService.processIncomingMessage(sellerId, payload);

        // Lock should still be released even on failure
        verify(redisTemplate).delete("smarttijara:webhook:processing:" + messageId);
        
        // Idempotence key should NOT be set on failure
        verify(valueOperations, never()).set(eq("smarttijara:webhook:processed:" + messageId), eq("1"), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void detectsWrappedAudioAndPublishesMatchingRawMessage() throws Exception {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(eq("smarttijara:webhook:processed:" + messageId))).thenReturn(false);
        when(valueOperations.setIfAbsent(eq("smarttijara:webhook:processing:" + messageId), eq("1"), any(Duration.class)))
                .thenReturn(true);
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);

        EvolutionWebhookPayload.MessageKey key = new EvolutionWebhookPayload.MessageKey(messageId, remoteJid, false);
        EvolutionWebhookPayload.MessageContent content = new EvolutionWebhookPayload.MessageContent();
        EvolutionWebhookPayload.WebhookMessage message = new EvolutionWebhookPayload.WebhookMessage(key, "Test", content, null);
        EvolutionWebhookPayload.Data data = new EvolutionWebhookPayload.Data(java.util.List.of(message), null, null, null);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("messages.upsert", instanceName, "apikey", data);

        JsonNode rawWebhook = OBJECT_MAPPER.readTree("""
                {
                  "data": {
                    "messages": [
                      {
                        "key": {
                          "id": "msg-id-123",
                          "remoteJid": "212600000000@s.whatsapp.net",
                          "fromMe": false
                        },
                        "message": {
                          "ephemeralMessage": {
                            "message": {
                              "audioMessage": {
                                "mediaKey": {
                                  "0": 11,
                                  "1": 22
                                },
                                "mimetype": "audio/ogg; codecs=opus",
                                "seconds": 3
                              }
                            }
                          }
                        }
                      }
                    ]
                  }
                }
                """);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        ArgumentCaptor<Map<String, String>> streamDataCaptor = ArgumentCaptor.forClass((Class<Map<String, String>>) (Class<?>) Map.class);
        verify(streamOperations).add(eq("chat:events"), streamDataCaptor.capture());
        Map<String, String> streamData = streamDataCaptor.getValue();

        assertThat(streamData).containsEntry("messageType", "audio");
        assertThat(streamData).containsEntry("remoteJid", remoteJid);
        assertThat(streamData.get("mediaKey")).contains("\"0\":11");
        JsonNode publishedMessageJson = OBJECT_MAPPER.readTree(streamData.get("messageJson"));
        assertThat(publishedMessageJson.path("key").path("id").asText()).isEqualTo(messageId);
    }

    @Test
    @SuppressWarnings("unchecked")
    void matchesRawMessageByIdWhenWebhookContainsMultipleMessages() throws Exception {
        String messageIdA = "msg-id-a";
        String messageIdB = "msg-id-b";

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(eq("smarttijara:webhook:processed:" + messageIdA))).thenReturn(false);
        when(redisTemplate.hasKey(eq("smarttijara:webhook:processed:" + messageIdB))).thenReturn(false);
        when(valueOperations.setIfAbsent(any(), eq("1"), any(Duration.class))).thenReturn(true);
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);

        EvolutionWebhookPayload.MessageContent contentA = new EvolutionWebhookPayload.MessageContent();
        contentA.setAudioMessage(new EvolutionWebhookPayload.AudioMessage("media-key-a", "audio/ogg; codecs=opus", 2));
        EvolutionWebhookPayload.MessageContent contentB = new EvolutionWebhookPayload.MessageContent();
        contentB.setAudioMessage(new EvolutionWebhookPayload.AudioMessage("media-key-b", "audio/ogg; codecs=opus", 4));

        EvolutionWebhookPayload.WebhookMessage messageA = new EvolutionWebhookPayload.WebhookMessage(
                new EvolutionWebhookPayload.MessageKey(messageIdA, remoteJid, false),
                "Test",
                contentA,
                null
        );
        EvolutionWebhookPayload.WebhookMessage messageB = new EvolutionWebhookPayload.WebhookMessage(
                new EvolutionWebhookPayload.MessageKey(messageIdB, remoteJid, false),
                "Test",
                contentB,
                null
        );

        EvolutionWebhookPayload.Data data = new EvolutionWebhookPayload.Data(java.util.List.of(messageA, messageB), null, null, null);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("messages.upsert", instanceName, "apikey", data);

        JsonNode rawWebhook = OBJECT_MAPPER.readTree("""
                {
                  "data": {
                    "messages": [
                      {
                        "key": {
                          "id": "msg-id-a",
                          "remoteJid": "212600000000@s.whatsapp.net",
                          "fromMe": false
                        },
                        "message": {
                          "audioMessage": {
                            "mediaKey": "raw-a"
                          }
                        }
                      },
                      {
                        "key": {
                          "id": "msg-id-b",
                          "remoteJid": "212600000000@s.whatsapp.net",
                          "fromMe": false
                        },
                        "message": {
                          "audioMessage": {
                            "mediaKey": "raw-b"
                          }
                        }
                      }
                    ]
                  }
                }
                """);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        ArgumentCaptor<Map<String, String>> streamDataCaptor = ArgumentCaptor.forClass((Class<Map<String, String>>) (Class<?>) Map.class);
        verify(streamOperations, times(2)).add(eq("chat:events"), streamDataCaptor.capture());

        assertThat(streamDataCaptor.getAllValues()).hasSize(2);
        JsonNode firstPublished = OBJECT_MAPPER.readTree(streamDataCaptor.getAllValues().get(0).get("messageJson"));
        JsonNode secondPublished = OBJECT_MAPPER.readTree(streamDataCaptor.getAllValues().get(1).get("messageJson"));
        assertThat(firstPublished.path("key").path("id").asText()).isEqualTo(messageIdA);
        assertThat(secondPublished.path("key").path("id").asText()).isEqualTo(messageIdB);
    }
}
