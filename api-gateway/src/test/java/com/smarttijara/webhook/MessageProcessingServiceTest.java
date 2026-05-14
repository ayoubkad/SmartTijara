package com.smarttijara.webhook;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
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
    void ignoresAcknowledgmentMessage() {
        EvolutionWebhookPayload payload = createPayload("DELIVERY_ACK", messageText);
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(aiServiceClient, never()).chat(any());
        verify(evolutionApiService, never()).sendTextMessage(any(), any(), any());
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
    void ignoresEmptyMessageText() {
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
    void processesMessageSuccessfully() {
        // Setup
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(eq("smarttijara:webhook:processed:" + messageId))).thenReturn(false);
        when(valueOperations.setIfAbsent(eq("smarttijara:webhook:processing:" + messageId), eq("1"), any(Duration.class)))
                .thenReturn(true);

        AiModels.ChatResponse aiResponse = new AiModels.ChatResponse("Hello from AI", null, java.util.List.of());
        when(aiServiceClient.chat(any())).thenReturn(aiResponse);

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        
        // Execute
        messageProcessingService.processIncomingMessage(sellerId, payload);

        // Verify AI called
        verify(aiServiceClient).chat(any(AiModels.ChatRequest.class));

        // Verify Evolution API called
        verify(evolutionApiService).sendTextMessage(eq(sellerId), eq(senderPhone), eq("Hello from AI"));
        
        // Verify idempotence key set
        verify(valueOperations).set(eq("smarttijara:webhook:processed:" + messageId), eq("1"), any(Duration.class));
        
        // Verify processing lock released
        verify(redisTemplate).delete("smarttijara:webhook:processing:" + messageId);
    }

    @Test
    void handlesAiPublishFailure() {
        // Setup
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(any())).thenReturn(false);
        when(valueOperations.setIfAbsent(any(), any(), any())).thenReturn(true);
        when(aiServiceClient.chat(any())).thenThrow(new RuntimeException("AI down"));

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        
        // Execute
        messageProcessingService.processIncomingMessage(sellerId, payload);

        // Lock should still be released even on failure
        verify(redisTemplate).delete("smarttijara:webhook:processing:" + messageId);
        
        // Idempotence key should NOT be set on failure
        verify(valueOperations, never()).set(eq("smarttijara:webhook:processed:" + messageId), eq("1"), any());
    }
}
