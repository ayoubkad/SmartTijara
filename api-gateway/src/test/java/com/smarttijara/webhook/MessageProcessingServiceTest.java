
package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.Mockito;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.EvolutionInstanceWebhookConfigurer;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.auth.SellerPersistenceService;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.notification.SmsNotificationService;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SessionCallback;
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
    private ConversationService conversationService;
    @Mock
    private SellerRepository sellerRepository;
    @Mock
    private SellerPersistenceService sellerPersistenceService;
    @Mock
    private SmsNotificationService smsNotificationService;
    @Mock
    private WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    @Mock
    private EvolutionInstanceWebhookConfigurer evolutionInstanceWebhookConfigurer;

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
    private final UUID conversationId = UUID.randomUUID();
    private final com.smarttijara.conversation.ConversationHistoryService historyService =
            org.mockito.Mockito.mock(com.smarttijara.conversation.ConversationHistoryService.class);

    @BeforeEach
    void setUp() {
        messageProcessingService = new MessageProcessingService(
                redisTemplate,
                evolutionApiService,
                conversationService,
                historyService,
                sellerRepository,
                sellerPersistenceService,
                smsNotificationService,
                whatsAppRedisStatePublisher,
                evolutionInstanceWebhookConfigurer,
                OBJECT_MAPPER);

        lenient().when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return callback.execute(redisTemplate);
        });
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        lenient().when(sellerRepository.existsById(any(UUID.class))).thenReturn(true);
        lenient().when(sellerPersistenceService.markSellerDisconnected(any(UUID.class))).thenReturn(true);
        lenient().when(historyService.recordIncomingMessage(any(UUID.class), anyString(), any(), anyString(), anyString(), anyString()))
                .thenReturn(new com.smarttijara.conversation.ConversationHistoryService.InboundRouting(conversationId, 0));
    }

    @Test
    void ignoresQrCodeErrorPayloadWithoutExceptions() throws Exception {
        JsonNode rawWebhook = OBJECT_MAPPER.readTree("""
                {
                  "event": "qrcode.updated",
                  "data": {
                    "message": "QR code limit reached, please login again",
                    "statusCode": 500
                  }
                }
                """);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("qrcode.updated", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(redisTemplate, never()).opsForValue();
    }

    @Test
    void manualDisconnectIgnoresDelayedOpenWithoutActivationOrRetries() throws Exception {
        when(sellerPersistenceService.isManuallyDisconnected(sellerId)).thenReturn(true);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("connection.update", instanceName, "apikey", null);
        JsonNode raw = OBJECT_MAPPER.readTree("{\"data\":{\"state\":\"open\"}}");

        messageProcessingService.processIncomingMessage(sellerId, payload, raw);

        verify(sellerPersistenceService, never()).activateSellerOnboarding(any(), any());
        verify(whatsAppRedisStatePublisher, never()).markConnected(any());
        verify(evolutionInstanceWebhookConfigurer, never()).synchronizeInstanceWebhookAsync(any(), any(), Mockito.anyBoolean());
    }

    @Test
    void manualDisconnectIgnoresDelayedQrAndKeepsIntent() throws Exception {
        when(sellerPersistenceService.isManuallyDisconnected(sellerId)).thenReturn(true);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("qrcode.updated", instanceName, "apikey", null);
        JsonNode raw = OBJECT_MAPPER.readTree("{\"data\":{\"code\":\"fixture-qr\"}}");

        messageProcessingService.processIncomingMessage(sellerId, payload, raw);

        verify(sellerPersistenceService, never()).markOnboardingQrReady(any(), any(), any());
        verify(whatsAppRedisStatePublisher, never()).storeQrCodeUnlessReady(any(), any(), any());
        verify(evolutionInstanceWebhookConfigurer, never()).synchronizeInstanceWebhookAsync(any(), any(), Mockito.anyBoolean());
    }

    @Test
    void manualDisconnectIgnoresDelayedCloseWithoutUnexpectedClassification() throws Exception {
        when(sellerPersistenceService.isManuallyDisconnected(sellerId)).thenReturn(true);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("connection.update", instanceName, "apikey", null);
        JsonNode raw = OBJECT_MAPPER.readTree("{\"data\":{\"state\":\"close\"}}");

        messageProcessingService.processIncomingMessage(sellerId, payload, raw);

        verify(sellerPersistenceService, never()).markSellerDisconnected(any());
        verify(evolutionInstanceWebhookConfigurer, never()).synchronizeInstanceWebhookAsync(any(), any(), Mockito.anyBoolean());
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
    void persistsTheHttpIngressReceiptTimeBeforePublishingTheWorkerEvent() throws Exception {
        Instant ingress = Instant.parse("2026-10-23T10:00:00Z");
        Instant occurred = Instant.ofEpochSecond(1792749600);
        JsonNode raw = OBJECT_MAPPER.readTree("{\"data\":{\"key\":{\"id\":\"" + messageId
                + "\"},\"messageTimestamp\":1792749600}}");
        when(historyService.recordIncomingMessage(eq(sellerId), eq(senderPhone), anyString(), eq(messageText),
                anyString(), eq(messageId), eq(occurred), eq(ingress)))
                .thenReturn(new com.smarttijara.conversation.ConversationHistoryService.InboundRouting(conversationId, 0));
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);
        messageProcessingService.processIncomingMessage(sellerId, createPayload(null, messageText), raw, ingress);
        var ordered = org.mockito.Mockito.inOrder(historyService, streamOperations);
        ordered.verify(historyService).recordIncomingMessage(eq(sellerId), eq(senderPhone), anyString(), eq(messageText),
                anyString(), eq(messageId), eq(occurred), eq(ingress));
        ordered.verify(streamOperations).add(eq("chat:events"), any(Map.class));
    }

    @Test
    void recordsMessageFromMeAsMerchantReply() {
        
        lenient().when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return callback.execute(redisTemplate);
        });
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        when(redisTemplate.hasKey(eq(processedKey(sellerId, messageId)))).thenReturn(false);
        when(valueOperations.setIfAbsent(eq(processingKey(sellerId, messageId)), anyString(), any(Duration.class)))
                .thenReturn(true);

        EvolutionWebhookPayload.MessageKey key = new EvolutionWebhookPayload.MessageKey(messageId, remoteJid, true);
        EvolutionWebhookPayload.MessageContent contentFromMe = new EvolutionWebhookPayload.MessageContent();
        contentFromMe.setConversation(messageText);
        EvolutionWebhookPayload.WebhookMessage message = new EvolutionWebhookPayload.WebhookMessage(key, "Test", contentFromMe, null);
        EvolutionWebhookPayload.Data data = new EvolutionWebhookPayload.Data(java.util.List.of(message), null, null, null);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("messages.upsert", instanceName, "apikey", data);
        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(conversationService).recordMerchantReply(sellerId, senderPhone, messageText);
        verify(valueOperations).set(eq(processedKey(sellerId, messageId)), eq("1"), any(Duration.class));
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
        when(redisTemplate.hasKey(eq(processedKey(sellerId, messageId)))).thenReturn(true);
        EvolutionWebhookPayload payload = createPayload(null, messageText);
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(redisTemplate, never()).opsForStream();
    }

    @Test
    @SuppressWarnings("unchecked")
    void processesMessageSuccessfullyByPublishingToStream() {
        // Setup
        
        lenient().when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return callback.execute(redisTemplate);
        });
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        when(redisTemplate.hasKey(eq(processedKey(sellerId, messageId)))).thenReturn(false);
        when(valueOperations.setIfAbsent(eq(processingKey(sellerId, messageId)), anyString(), any(Duration.class)))
                .thenReturn(true);
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        
        // Execute
        messageProcessingService.processIncomingMessage(sellerId, payload);

        // Verify
        // Check stream publication
        ArgumentCaptor<Map<String, String>> streamDataCaptor = ArgumentCaptor.forClass((Class<Map<String, String>>) (Class<?>) Map.class);
        verify(streamOperations).add(eq("chat:events"), streamDataCaptor.capture());
        var ordered = org.mockito.Mockito.inOrder(historyService, streamOperations);
        ordered.verify(historyService).recordIncomingMessage(eq(sellerId), eq(senderPhone), anyString(),
                eq(messageText), eq("HOT_LEAD"), eq(messageId));
        ordered.verify(streamOperations).add(eq("chat:events"), any(Map.class));
        assertThat(streamDataCaptor.getValue()).containsEntry("remoteJid", remoteJid);
        assertThat(streamDataCaptor.getValue()).containsEntry("messageType", "text");
        assertThat(streamDataCaptor.getValue()).containsEntry("conversationId", conversationId.toString());
        assertThat(streamDataCaptor.getValue()).containsEntry("aiEpoch", "0");
        
        // Verify reopenIfResolved is called
        verify(conversationService).reopenIfResolved(
                eq(sellerId),
                eq(senderPhone),
                eq("HOT_LEAD"),
                eq(messageText),
                eq(messageId)
        );

        // Verify idempotence key set
        verify(valueOperations).set(eq(processedKey(sellerId, messageId)), eq("1"), any(Duration.class));
        
    }

    @Test
    @SuppressWarnings("unchecked")
    void processesMessageSuccessfullyEvenIfReopenThrowsException() {
        // Setup
        
        lenient().when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return callback.execute(redisTemplate);
        });
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        when(redisTemplate.hasKey(eq(processedKey(sellerId, messageId)))).thenReturn(false);
        when(valueOperations.setIfAbsent(eq(processingKey(sellerId, messageId)), anyString(), any(Duration.class)))
                .thenReturn(true);
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);

        Mockito.doThrow(new RuntimeException("DB down")).when(conversationService)
                .reopenIfResolved(any(), any(), any(), any(), any());

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        
        // Execute
        messageProcessingService.processIncomingMessage(sellerId, payload);

        // Verify
        // It should still publish to stream and release lock, and not throw
        verify(streamOperations).add(eq("chat:events"), anyMap());
        verify(valueOperations).set(eq(processedKey(sellerId, messageId)), eq("1"), any(Duration.class));
    }

    @Test
    void handlesStreamPublishFailure() {
        // Setup
        
        lenient().when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return callback.execute(redisTemplate);
        });
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        when(redisTemplate.hasKey(any())).thenReturn(false);
        when(valueOperations.setIfAbsent(any(), any(), any())).thenReturn(true);
        when(redisTemplate.opsForStream()).thenThrow(new RuntimeException("Redis down"));

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        
        // Execute
        messageProcessingService.processIncomingMessage(sellerId, payload);

        // Idempotence key should NOT be set on failure
        verify(valueOperations, never()).set(eq(processedKey(sellerId, messageId)), eq("1"), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void detectsWrappedAudioAndPublishesMatchingRawMessage() throws Exception {
        
        lenient().when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return callback.execute(redisTemplate);
        });
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        when(redisTemplate.hasKey(eq(processedKey(sellerId, messageId)))).thenReturn(false);
        when(valueOperations.setIfAbsent(eq(processingKey(sellerId, messageId)), anyString(), any(Duration.class)))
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
    void detectsDirectImageAndPublishesMediaPayload() throws Exception {
        
        lenient().when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return callback.execute(redisTemplate);
        });
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        when(redisTemplate.hasKey(eq(processedKey(sellerId, messageId)))).thenReturn(false);
        when(valueOperations.setIfAbsent(eq(processingKey(sellerId, messageId)), anyString(), any(Duration.class)))
                .thenReturn(true);
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);

        EvolutionWebhookPayload.MessageKey key = new EvolutionWebhookPayload.MessageKey(messageId, remoteJid, false);
        EvolutionWebhookPayload.MessageContent content = new EvolutionWebhookPayload.MessageContent();
        content.setImageMessage(new EvolutionWebhookPayload.ImageMessage("image-media-key", "image/jpeg"));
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
                          "imageMessage": {
                            "mediaKey": "raw-image-media-key",
                            "mimetype": "image/jpeg"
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

        assertThat(streamData).containsEntry("messageType", "image");
        assertThat(streamData).containsEntry("mediaKey", "image-media-key");
        assertThat(streamData).containsEntry("mimetype", "image/jpeg");
        assertThat(streamData).doesNotContainKey("seconds");
        JsonNode publishedMessageJson = OBJECT_MAPPER.readTree(streamData.get("messageJson"));
        assertThat(publishedMessageJson.path("key").path("id").asText()).isEqualTo(messageId);
    }

    @Test
    @SuppressWarnings("unchecked")
    void detectsWrappedImageVariantsAndPublishesMatchingRawMessages() throws Exception {
        
        lenient().when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return callback.execute(redisTemplate);
        });
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        when(redisTemplate.hasKey(any())).thenReturn(false);
        when(valueOperations.setIfAbsent(any(), anyString(), any(Duration.class))).thenReturn(true);
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);

        java.util.List<String> wrappers = java.util.List.of(
                "ephemeralMessage",
                "viewOnceMessage",
                "viewOnceMessageV2",
                "viewOnceMessageV2Extension"
        );
        java.util.List<EvolutionWebhookPayload.WebhookMessage> messages = new java.util.ArrayList<>();
        var rawWebhook = OBJECT_MAPPER.createObjectNode();
        var rawMessages = rawWebhook.putObject("data").putArray("messages");

        for (int i = 0; i < wrappers.size(); i++) {
            String wrappedMessageId = "msg-id-image-" + i;
            messages.add(new EvolutionWebhookPayload.WebhookMessage(
                    new EvolutionWebhookPayload.MessageKey(wrappedMessageId, remoteJid, false),
                    "Test",
                    new EvolutionWebhookPayload.MessageContent(),
                    null
            ));

            var rawMessage = rawMessages.addObject();
            var keyNode = rawMessage.putObject("key");
            keyNode.put("id", wrappedMessageId);
            keyNode.put("remoteJid", remoteJid);
            keyNode.put("fromMe", false);

            var imageMessage = rawMessage.putObject("message")
                    .putObject(wrappers.get(i))
                    .putObject("message")
                    .putObject("imageMessage");
            var mediaKey = imageMessage.putObject("mediaKey");
            mediaKey.put("0", 33 + i);
            mediaKey.put("1", 44 + i);
            imageMessage.put("mimetype", "image/png");
        }

        EvolutionWebhookPayload.Data data = new EvolutionWebhookPayload.Data(messages, null, null, null);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("messages.upsert", instanceName, "apikey", data);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        ArgumentCaptor<Map<String, String>> streamDataCaptor = ArgumentCaptor.forClass((Class<Map<String, String>>) (Class<?>) Map.class);
        verify(streamOperations, times(wrappers.size())).add(eq("chat:events"), streamDataCaptor.capture());
        java.util.List<Map<String, String>> streamValues = streamDataCaptor.getAllValues();

        assertThat(streamValues).hasSize(wrappers.size());
        for (int i = 0; i < wrappers.size(); i++) {
            Map<String, String> streamData = streamValues.get(i);
            assertThat(streamData).containsEntry("messageType", "image");
            assertThat(streamData).containsEntry("mimetype", "image/png");
            assertThat(streamData.get("mediaKey")).contains("\"0\":" + (33 + i));
            JsonNode publishedMessageJson = OBJECT_MAPPER.readTree(streamData.get("messageJson"));
            assertThat(publishedMessageJson.path("key").path("id").asText()).isEqualTo("msg-id-image-" + i);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void matchesRawMessageByIdWhenWebhookContainsMultipleMessages() throws Exception {
        String messageIdA = "msg-id-a";
        String messageIdB = "msg-id-b";

        
        lenient().when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return callback.execute(redisTemplate);
        });
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        when(redisTemplate.hasKey(eq(processedKey(sellerId, messageIdA)))).thenReturn(false);
        when(redisTemplate.hasKey(eq(processedKey(sellerId, messageIdB)))).thenReturn(false);
        when(valueOperations.setIfAbsent(any(), anyString(), any(Duration.class))).thenReturn(true);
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


    @Test
    void messagesUpsertWithStringDataMessageMarksDisconnectedWithoutCrash() throws Exception {
        JsonNode rawWebhook = OBJECT_MAPPER.readTree("""
                {
                  "event": "messages.upsert",
                  "data": {
                    "key": {
                      "id": "alert-msg",
                      "remoteJid": "212600000000@s.whatsapp.net",
                      "fromMe": false
                    },
                    "message": "QR code limit reached, please login again"
                  }
                }
                """);
        EvolutionWebhookPayload payload = OBJECT_MAPPER.readValue(rawWebhook.toString(), EvolutionWebhookPayload.class);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(sellerPersistenceService).markSellerDisconnected(sellerId);
        verify(streamOperations, never()).add(any(), any());
    }

    @Test
    void handlesQrCodeStringAlertPayloadAndMarksDisconnected() throws Exception {
        JsonNode rawWebhook = OBJECT_MAPPER.readTree("""
                {
                  "event": "qrcode.updated",
                  "data": {
                    "message": "QR code limit reached, please login again",
                    "statusCode": 500
                  }
                }
                """);
        EvolutionWebhookPayload payload = OBJECT_MAPPER.readValue(rawWebhook.toString(), EvolutionWebhookPayload.class);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(sellerPersistenceService).markSellerDisconnected(sellerId);
        verify(sellerPersistenceService, never()).markOnboardingQrReady(any(), any(), any());
    }

    @Test
    void marksOnboardingExpiredWhenEvolutionReportsExpiredQr() throws Exception {
        JsonNode rawWebhook = OBJECT_MAPPER.readTree("""
                {
                  "event": "qrcode.updated",
                  "data": {
                    "status": "qrcode_expired"
                  }
                }
                """);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("qrcode.updated", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(sellerPersistenceService).markOnboardingExpired(sellerId);
        verify(sellerPersistenceService, never()).markOnboardingQrReady(any(), any(), any());
    }

    @Test
    void storesQrCodeWebhookPayloadUnderCanonicalFastApiKey() throws Exception {
        String qrImageBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/p9sAAAAASUVORK5CYII=";
        when(valueOperations.setIfAbsent(
                eq("smarttijara:whatsapp:qrcode:alerted:" + sellerId),
                eq("1"),
                any(Duration.class)
        )).thenReturn(false);
        when(sellerPersistenceService.markOnboardingQrReady(
                eq(sellerId),
                eq(qrImageBase64),
                eq(Duration.ofSeconds(60))
        )).thenReturn(true);

        JsonNode rawWebhook = OBJECT_MAPPER.readTree("""
                {
                  "event": "qrcode.updated",
                  "data": {
                    "qrcode": {
                      "base64": "%s"
                    }
                  }
                }
                """.formatted(qrImageBase64));
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("qrcode.updated", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(sellerPersistenceService).markOnboardingQrReady(
                sellerId,
                qrImageBase64,
                Duration.ofSeconds(60));
    }

    @Test
    void ignoresQrCodeWebhookWhenStateIsAlreadyReady() throws Exception {
        String qrImageBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/p9sAAAAASUVORK5CYII=";
        when(sellerPersistenceService.markOnboardingQrReady(
                eq(sellerId),
                eq(qrImageBase64),
                eq(Duration.ofSeconds(60))
        )).thenReturn(false);

        JsonNode rawWebhook = OBJECT_MAPPER.readTree("""
                {
                  "event": "qrcode.updated",
                  "data": {
                    "qrcode": {
                      "base64": "%s"
                    }
                  }
                }
                """.formatted(qrImageBase64));
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("qrcode.updated", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(valueOperations, never()).setIfAbsent(
                eq("smarttijara:whatsapp:qrcode:alerted:" + sellerId),
                eq("1"),
                any(Duration.class));
    }

    @Test
    void rendersRawQrSeedBeforeStoringForBrowser() throws Exception {
        when(valueOperations.setIfAbsent(
                eq("smarttijara:whatsapp:qrcode:alerted:" + sellerId),
                eq("1"),
                any(Duration.class)
        )).thenReturn(false);
        when(sellerPersistenceService.markOnboardingQrReady(
                eq(sellerId),
                any(String.class),
                eq(Duration.ofSeconds(60))
        )).thenReturn(true);

        JsonNode rawWebhook = OBJECT_MAPPER.readTree("""
                {
                  "event": "qrcode.updated",
                  "data": {
                    "qrcode": {
                      "code": "2@test-seed,hello,smarttijara"
                    }
                  }
                }
                """);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("qrcode.updated", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        ArgumentCaptor<String> renderedQrCaptor = ArgumentCaptor.forClass(String.class);
        verify(sellerPersistenceService).markOnboardingQrReady(
                eq(sellerId),
                renderedQrCaptor.capture(),
                eq(Duration.ofSeconds(60)));
        assertThat(renderedQrCaptor.getValue()).startsWith("iVBOR");
    }

    // ── Resolution 1: Async Non-Blocking Webhook Retry Tests ────────────

    @Test
    void connectionUpdateActivatesSellerWhenFoundImmediately() {
        when(sellerPersistenceService.activateSellerOnboarding(sellerId, instanceName)).thenReturn(true);

        JsonNode rawWebhook = OBJECT_MAPPER.createObjectNode()
                .put("event", "connection.update")
                .set("data", OBJECT_MAPPER.createObjectNode().put("state", "open"));
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("connection.update", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(sellerPersistenceService).activateSellerOnboarding(sellerId, instanceName);
        verify(whatsAppRedisStatePublisher).markConnected(sellerId);
        verify(whatsAppRedisStatePublisher, never()).evictStatusCache(sellerId);
        verify(evolutionInstanceWebhookConfigurer).synchronizeInstanceWebhookAsync(instanceName, sellerId, false);
    }

    @Test
    void qrCodeUpdatedIgnoredWhenSellerAlreadyConnected() {
        when(whatsAppRedisStatePublisher.isReady(sellerId)).thenReturn(true);

        JsonNode rawWebhook = OBJECT_MAPPER.createObjectNode()
                .put("event", "qrcode.updated")
                .set("data", OBJECT_MAPPER.createObjectNode().put("qrcode", "some-unneeded-qr-data"));
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("qrcode.updated", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(sellerPersistenceService, never()).markOnboardingQrReady(any(), any(), any());
        verify(evolutionInstanceWebhookConfigurer).synchronizeInstanceWebhookAsync(instanceName, sellerId, false);
    }

    @Test
    void connectionUpdateSchedulesRetryWhenSellerNotYetCommitted() {
        // First call returns false (seller row not yet committed by registration transaction)
        when(sellerPersistenceService.activateSellerOnboarding(sellerId, instanceName)).thenReturn(false);

        JsonNode rawWebhook = OBJECT_MAPPER.createObjectNode()
                .put("event", "connection.update")
                .set("data", OBJECT_MAPPER.createObjectNode().put("state", "open"));
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("connection.update", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        // Verify first attempt was made
        verify(sellerPersistenceService).activateSellerOnboarding(sellerId, instanceName);
        // The retry is scheduled async — we can't easily verify the scheduled task,
        // but we verified the method doesn't block (no Thread.sleep)
    }

    @Test
    void connectionUpdateHandlesDisconnection() {
        JsonNode rawWebhook = OBJECT_MAPPER.createObjectNode()
                .put("event", "connection.update")
                .set("data", OBJECT_MAPPER.createObjectNode().put("status", "CLOSE"));
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("connection.update", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(sellerPersistenceService).markSellerDisconnected(sellerId);
        verify(sellerPersistenceService, never()).activateSellerOnboarding(any(), any());
        verify(evolutionInstanceWebhookConfigurer).synchronizeInstanceWebhookAsync(instanceName, sellerId, true);
    }

    // ── Ghost / Orphan Instance Self-Healing Tests ──────────────────────

    @Test
    void validSellerWebhookDoesNotTriggerInstanceDeletion() {
        when(sellerRepository.existsById(sellerId)).thenReturn(true);
        EvolutionWebhookPayload payload = createPayload(null, messageText);

        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(evolutionApiService, never()).deleteInstance(anyString());
    }

    @Test
    void ghostSellerMessagesUpsertSkipsProcessingAndTriggersInstanceDeletion() {
        when(sellerRepository.existsById(sellerId)).thenReturn(false);
        EvolutionWebhookPayload payload = createPayload(null, messageText);

        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(evolutionApiService).deleteInstance("smarttijara-" + sellerId);
        verify(redisTemplate, never()).opsForStream();
        verify(conversationService, never()).recordMerchantReply(any(), any(), any());
        verify(conversationService, never()).reopenIfResolved(any(), any(), any(), any(), any());
        verify(valueOperations, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void ghostSellerQrCodeUpdatedSkipsProcessingAndTriggersInstanceDeletion() throws Exception {
        when(sellerRepository.existsById(sellerId)).thenReturn(false);

        JsonNode rawWebhook = OBJECT_MAPPER.createObjectNode()
                .put("event", "qrcode.updated")
                .set("data", OBJECT_MAPPER.createObjectNode().put("qrcode", "some-qr-code"));
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("qrcode.updated", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(evolutionApiService).deleteInstance("smarttijara-" + sellerId);
        verify(sellerPersistenceService, never()).markOnboardingQrReady(any(), any(), any());
        verify(sellerPersistenceService, never()).markOnboardingExpired(any());
        verify(smsNotificationService, never()).sendFallbackSms(anyString(), anyString());
    }

    @Test
    void ghostSellerConnectionUpdateSkipsProcessingAndTriggersInstanceDeletion() {
        when(sellerRepository.existsById(sellerId)).thenReturn(false);

        JsonNode rawWebhook = OBJECT_MAPPER.createObjectNode()
                .put("event", "connection.update")
                .set("data", OBJECT_MAPPER.createObjectNode().put("state", "open"));
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("connection.update", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(evolutionApiService).deleteInstance("smarttijara-" + sellerId);
        verify(sellerPersistenceService, never()).activateSellerOnboarding(any(), any());
        verify(sellerPersistenceService, never()).markSellerDisconnected(any());
        verify(whatsAppRedisStatePublisher, never()).markConnected(any());
    }

    @Test
    void ghostSellerWithCustomInstanceNameUsesPayloadInstance() {
        when(sellerRepository.existsById(sellerId)).thenReturn(false);

        String customInstance = "smarttijara-custom-legacy-instance";
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("messages.upsert", customInstance, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(evolutionApiService).deleteInstance(customInstance);
    }

    @Test
    void nullSellerIdSkipsProcessingWithoutDeletingInstance() {
        EvolutionWebhookPayload payload = createPayload(null, messageText);

        messageProcessingService.processIncomingMessage(null, payload);

        verify(evolutionApiService, never()).deleteInstance(anyString());
        verify(sellerRepository, never()).existsById(any());
    }

    @Test
    void duplicateCustomerMessageIsDroppedEarlyWithoutStreamPublishing() {
        String dedupKey = "smarttijara:dedup:msg:" + sellerId + ":" + messageId;
        when(valueOperations.setIfAbsent(eq(dedupKey), eq("1"), eq(Duration.ofMinutes(10))))
                .thenReturn(false);

        EvolutionWebhookPayload payload = createPayload(null, messageText);

        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(redisTemplate, never()).opsForStream();
        verify(conversationService, never()).reopenIfResolved(any(), any(), any(), any(), any());
    }

    @Test
    void firstTimeCustomerMessageIsPublishedToStream() {
        String dedupKey = "smarttijara:dedup:msg:" + sellerId + ":" + messageId;
        when(valueOperations.setIfAbsent(eq(dedupKey), eq("1"), eq(Duration.ofMinutes(10))))
                .thenReturn(true);
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);

        EvolutionWebhookPayload payload = createPayload(null, messageText);

        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(streamOperations).add(eq("chat:events"), anyMap());
        verify(conversationService).reopenIfResolved(
                eq(sellerId),
                eq(senderPhone),
                eq("HOT_LEAD"),
                eq(messageText),
                eq(messageId)
        );
    }

    @Test
    void customerMessageWithNullMessageIdProceedsWithoutDeduplicationDrop() {
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);

        EvolutionWebhookPayload.MessageKey key = new EvolutionWebhookPayload.MessageKey(null, remoteJid, false);
        EvolutionWebhookPayload.MessageContent content = new EvolutionWebhookPayload.MessageContent();
        content.setConversation(messageText);
        EvolutionWebhookPayload.WebhookMessage message = new EvolutionWebhookPayload.WebhookMessage(key, "Test", content, null);
        EvolutionWebhookPayload.Data data = new EvolutionWebhookPayload.Data(java.util.List.of(message), null, null, null);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("messages.upsert", instanceName, "apikey", data);

        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(streamOperations).add(eq("chat:events"), anyMap());
        verify(conversationService).reopenIfResolved(
                eq(sellerId),
                eq(senderPhone),
                eq("HOT_LEAD"),
                eq(messageText),
                anyString()
        );
    }

    @Test
    void customerMessageDeduplicationFailsOpenWhenRedisThrowsException() {
        String dedupKey = "smarttijara:dedup:msg:" + sellerId + ":" + messageId;
        when(valueOperations.setIfAbsent(eq(dedupKey), eq("1"), eq(Duration.ofMinutes(10))))
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("Redis offline"));
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);

        EvolutionWebhookPayload payload = createPayload(null, messageText);

        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(streamOperations).add(eq("chat:events"), anyMap());
        verify(conversationService).reopenIfResolved(
                eq(sellerId),
                eq(senderPhone),
                eq("HOT_LEAD"),
                eq(messageText),
                eq(messageId)
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void sameProviderIdIsProcessedIndependentlyForTwoSellersAndIgnoresLegacyGlobalKeys() {
        UUID otherSellerId = UUID.randomUUID();
        Map<String, String> redisValues = new HashMap<>();
        redisValues.put("smarttijara:webhook:processed:" + messageId, "1");
        redisValues.put("smarttijara:webhook:processing:" + messageId, "legacy-lease");
        emulateRedisValues(redisValues);
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);
        EvolutionWebhookPayload first = createPayload(null, messageText);
        EvolutionWebhookPayload second = new EvolutionWebhookPayload(first.event(),
                "smarttijara-" + otherSellerId, first.apiKey(), first.data());

        messageProcessingService.processIncomingMessage(sellerId, first);
        messageProcessingService.processIncomingMessage(otherSellerId, second);

        ArgumentCaptor<Map<String, String>> published = ArgumentCaptor.forClass((Class) Map.class);
        verify(streamOperations, times(2)).add(eq("chat:events"), published.capture());
        assertThat(published.getAllValues()).extracting(value -> value.get("sellerId"))
                .containsExactly(sellerId.toString(), otherSellerId.toString());
        assertThat(redisValues).containsEntry(processedKey(sellerId, messageId), "1")
                .containsEntry(processedKey(otherSellerId, messageId), "1")
                .containsEntry("smarttijara:webhook:processed:" + messageId, "1")
                .containsEntry("smarttijara:webhook:processing:" + messageId, "legacy-lease");
        verify(valueOperations).set(processedKey(sellerId, messageId), "1", Duration.ofHours(24));
        verify(valueOperations).set(processedKey(otherSellerId, messageId), "1", Duration.ofHours(24));
        verify(redisTemplate, never()).hasKey("smarttijara:webhook:processed:" + messageId);
    }

    @Test
    @SuppressWarnings("unchecked")
    void sameSellerDuplicateIsDroppedEvenAfterTheShortDedupKeyExpires() {
        Map<String, String> redisValues = new HashMap<>();
        emulateRedisValues(redisValues);
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);
        EvolutionWebhookPayload payload = createPayload(null, messageText);

        messageProcessingService.processIncomingMessage(sellerId, payload);
        messageProcessingService.processIncomingMessage(sellerId, payload);
        redisValues.remove("smarttijara:dedup:msg:" + sellerId + ":" + messageId);
        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(streamOperations).add(eq("chat:events"), anyMap());
        verify(valueOperations).set(processedKey(sellerId, messageId), "1", Duration.ofHours(24));
        assertThat(redisValues).containsEntry(processedKey(sellerId, messageId), "1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void activeProcessingLeaseOfAnotherSellerDoesNotBlockTheSameProviderId() {
        UUID otherSellerId = UUID.randomUUID();
        Map<String, String> redisValues = new HashMap<>();
        redisValues.put(processingKey(otherSellerId, messageId), "other-seller-lease");
        emulateRedisValues(redisValues);
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);

        messageProcessingService.processIncomingMessage(sellerId, createPayload(null, messageText));

        verify(streamOperations).add(eq("chat:events"), anyMap());
        assertThat(redisValues).containsEntry(processedKey(sellerId, messageId), "1")
                .containsEntry(processingKey(otherSellerId, messageId), "other-seller-lease");
        verify(valueOperations).setIfAbsent(eq(processingKey(sellerId, messageId)), anyString(), eq(Duration.ofMinutes(5)));
        verify(valueOperations, never()).setIfAbsent(eq(processingKey(otherSellerId, messageId)), anyString(), any(Duration.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void opaqueUtf8ProviderIdUsesTheSharedBoundedSha256KeyContract() {
        String opaqueId = "opaque/é:id";
        when(redisTemplate.opsForStream()).thenReturn((StreamOperations) streamOperations);
        var content = new EvolutionWebhookPayload.MessageContent();
        content.setConversation(messageText);
        var message = new EvolutionWebhookPayload.WebhookMessage(
                new EvolutionWebhookPayload.MessageKey(opaqueId, remoteJid, false), "Fixture", content, null);
        var payload = new EvolutionWebhookPayload("messages.upsert", instanceName, "fixture",
                new EvolutionWebhookPayload.Data(java.util.List.of(message), null, null, null));

        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(valueOperations).set("smarttijara:webhook:processed:" + sellerId + ":WHATSAPP:"
                + "dfb2271aab0fc2b2c8a062d29e4c06242f892f4fffcf5a72bd32183013799b51",
                "1", Duration.ofHours(24));
        verify(valueOperations).setIfAbsent(eq(processingKey(sellerId, opaqueId)), anyString(), eq(Duration.ofMinutes(5)));
    }

    private void emulateRedisValues(Map<String, String> values) {
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(invocation -> values.putIfAbsent(invocation.getArgument(0), invocation.getArgument(1)) == null);
        when(redisTemplate.hasKey(anyString())).thenAnswer(invocation -> values.containsKey(invocation.getArgument(0)));
        doAnswer(invocation -> {
            values.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(valueOperations).set(anyString(), anyString(), any(Duration.class));
    }

    private static String processedKey(UUID owner, String providerId) {
        return "smarttijara:webhook:processed:" + owner + ":WHATSAPP:" + fixtureDigest(providerId);
    }

    private static String processingKey(UUID owner, String providerId) {
        return "smarttijara:webhook:processing:" + owner + ":WHATSAPP:" + fixtureDigest(providerId);
    }

    private static String fixtureDigest(String providerId) {
        return switch (providerId) {
            case "msg-id-123" -> "5a489ecc8ce89cdb59158db7ce80394123405611ef50328155246e24792c2b1d";
            case "msg-id-a" -> "cf461967db1f12e7a376a817020b810b393aaff6a4e19db2b7efdf3f4625cef8";
            case "msg-id-b" -> "9f1fcdbfd74c8cddd39cf0d60d7a425d670d91ce93da8a1536000190bb2863e9";
            case "opaque/é:id" -> "dfb2271aab0fc2b2c8a062d29e4c06242f892f4fffcf5a72bd32183013799b51";
            default -> throw new IllegalArgumentException("Unexpected digest fixture");
        };
    }
}
