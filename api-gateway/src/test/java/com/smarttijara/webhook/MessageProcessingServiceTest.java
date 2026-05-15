package com.smarttijara.webhook;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

@ExtendWith(MockitoExtension.class)
class MessageProcessingServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private EvolutionApiService evolutionApiService;
    @Mock
    private AiServiceClient aiServiceClient;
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
        messageProcessingService = new MessageProcessingService(redisTemplate, evolutionApiService, aiServiceClient);
    }

    private EvolutionWebhookPayload createPayload(String status, String conversationText) {
        EvolutionWebhookPayload.MessageKey key = new EvolutionWebhookPayload.MessageKey(messageId, remoteJid, false);
        EvolutionWebhookPayload.MessageContent content = new EvolutionWebhookPayload.MessageContent(conversationText, null);
        EvolutionWebhookPayload.WebhookMessage message = new EvolutionWebhookPayload.WebhookMessage(key, "Test", content, status);
        EvolutionWebhookPayload.Data data = new EvolutionWebhookPayload.Data(java.util.List.of(message), null, null, null);
        return new EvolutionWebhookPayload("messages.upsert", instanceName, "apikey", data);
    }

    @Test
    void ignoresMessageFromMe() {
        EvolutionWebhookPayload.MessageKey key = new EvolutionWebhookPayload.MessageKey(messageId, remoteJid, true);
        EvolutionWebhookPayload.WebhookMessage message = new EvolutionWebhookPayload.WebhookMessage(key, "Test", new EvolutionWebhookPayload.MessageContent(messageText, null), null);
        EvolutionWebhookPayload.Data data = new EvolutionWebhookPayload.Data(java.util.List.of(message), null, null, null);
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("messages.upsert", instanceName, "apikey", data);
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(aiServiceClient, never()).chat(any());
    }

    @Test
    void ignoresMessageWithStatus() {
        EvolutionWebhookPayload payload = createPayload("DELIVERY_ACK", messageText);
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(aiServiceClient, never()).chat(any());
    }

    @Test
    void ignoresEmptyMessageText() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(any())).thenReturn(false);
        when(valueOperations.setIfAbsent(any(), any(), any())).thenReturn(true);

        EvolutionWebhookPayload payload = createPayload(null, "");
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(aiServiceClient, never()).chat(any());
    }

    @Test
    void ignoresAlreadyProcessedMessage() {
        when(redisTemplate.hasKey(eq("smarttijara:webhook:processed:" + messageId))).thenReturn(true);
        EvolutionWebhookPayload payload = createPayload(null, messageText);
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(aiServiceClient, never()).chat(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void processesMessageSuccessfullyByCallingAiServiceAndSendingReply() {
        // Setup
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(eq("smarttijara:webhook:processed:" + messageId))).thenReturn(false);
        when(valueOperations.setIfAbsent(eq("smarttijara:webhook:processing:" + messageId), eq("1"), any(Duration.class)))
                .thenReturn(true);
        when(valueOperations.get(eq("smarttijara:seller:name:" + sellerId))).thenReturn("My Store");

        AiModels.ChatResponse chatResponse = new AiModels.ChatResponse("Hello from agent", "conv-id", java.util.List.of());
        when(aiServiceClient.chat(any(AiModels.ChatRequest.class))).thenReturn(chatResponse);

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        
        // Execute
        messageProcessingService.processIncomingMessage(sellerId, payload);

        // Verify
        // Check AiServiceClient call
        verify(aiServiceClient).chat(any(AiModels.ChatRequest.class));

        // Check EvolutionApiService call
        verify(evolutionApiService).sendTextMessage(sellerId, senderPhone, "Hello from agent");
        
        // Verify idempotence key set
        verify(valueOperations).set(eq("smarttijara:webhook:processed:" + messageId), eq("1"), any(Duration.class));
        
        // Verify processing lock released
        verify(redisTemplate).delete("smarttijara:webhook:processing:" + messageId);
    }

    @Test
    void handlesAiServiceFailure() {
        // Setup
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(any())).thenReturn(false);
        when(valueOperations.setIfAbsent(any(), any(), any())).thenReturn(true);
        when(valueOperations.get(any())).thenReturn(null);
        when(aiServiceClient.chat(any())).thenThrow(new RuntimeException("FastAPI down"));

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        
        // Execute
        try {
            messageProcessingService.processIncomingMessage(sellerId, payload);
        } catch (Exception e) {
            // expected
        }

        // Lock should still be released even on failure
        verify(redisTemplate).delete("smarttijara:webhook:processing:" + messageId);
        
        // Idempotence key should NOT be set on failure
        verify(valueOperations, never()).set(eq("smarttijara:webhook:processed:" + messageId), eq("1"), any());

        // Should not send text message
        verify(evolutionApiService, never()).sendTextMessage(any(), any(), any());
    }
}
