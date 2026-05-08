package com.smarttijara.webhook;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import java.time.Duration;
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
    private AiServiceClient aiServiceClient;
    @Mock
    private EvolutionApiService evolutionApiService;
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
        messageProcessingService = new MessageProcessingService(redisTemplate, aiServiceClient, evolutionApiService);
    }

    private EvolutionWebhookPayload createPayload(String status, String conversationText) {
        EvolutionWebhookPayload.MessageKey key = new EvolutionWebhookPayload.MessageKey(messageId, remoteJid, false);
        EvolutionWebhookPayload.MessageContent content = new EvolutionWebhookPayload.MessageContent(conversationText, null);
        EvolutionWebhookPayload.WebhookMessage message = new EvolutionWebhookPayload.WebhookMessage(key, "Test", content, status);
        EvolutionWebhookPayload.Data data = new EvolutionWebhookPayload.Data(java.util.List.of(message), null, null, null);
        return new EvolutionWebhookPayload("messages.upsert", instanceName, "apikey", data);
    }

    @Test
    void ignoresDeliveryAckStatus() {
        EvolutionWebhookPayload payload = createPayload("DELIVERY_ACK", messageText);
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(aiServiceClient, never()).chat(any());
        verify(evolutionApiService, never()).sendTextMessage(any(), any(), any());
    }

    @Test
    void ignoresReadStatus() {
        EvolutionWebhookPayload payload = createPayload("READ", messageText);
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
        verify(evolutionApiService, never()).sendTextMessage(any(), any(), any());
    }

    @Test
    void ignoresEmptyMessageText() {
        EvolutionWebhookPayload payload = createPayload(null, "");
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(aiServiceClient, never()).chat(any());
        verify(evolutionApiService, never()).sendTextMessage(any(), any(), any());
    }

    @Test
    void ignoresAlreadyProcessedMessage() {
        when(redisTemplate.hasKey(eq("smarttijara:webhook:processed:" + messageId))).thenReturn(true);
        EvolutionWebhookPayload payload = createPayload(null, messageText);
        messageProcessingService.processIncomingMessage(sellerId, payload);
        verify(aiServiceClient, never()).chat(any());
        verify(evolutionApiService, never()).sendTextMessage(any(), any(), any());
    }

    @Test
    void processesMessageSuccessfully() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        // Simulate lock acquisition
        when(redisTemplate.hasKey(eq("smarttijara:webhook:processed:" + messageId))).thenReturn(false);
        when(valueOperations.setIfAbsent(eq("smarttijara:webhook:processing:" + messageId), eq("1"), any(Duration.class)))
                .thenReturn(true);
        // Mock store name resolution
        when(valueOperations.get("smarttijara:seller:name:" + sellerId)).thenReturn("Mon Magasin");
        // Mock AI response
        AiModels.ChatResponse chatResponse = new AiModels.ChatResponse("Merci pour votre message, voici nos produits...", "conv-123", null);
        when(aiServiceClient.chat(any(AiModels.ChatRequest.class))).thenReturn(chatResponse);

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        messageProcessingService.processIncomingMessage(sellerId, payload);

        // Verify AI was called
        verify(aiServiceClient).chat(any(AiModels.ChatRequest.class));
        // Verify evolution sent reply with senderPhone (not remoteJid)
        verify(evolutionApiService).sendTextMessage(eq(sellerId), eq(senderPhone), eq("Merci pour votre message, voici nos produits..."));
        // Verify idempotence key set
        verify(valueOperations).set(eq("smarttijara:webhook:processed:" + messageId), eq("1"), any(Duration.class));
        // Verify processing lock released
        verify(redisTemplate).delete("smarttijara:webhook:processing:" + messageId);
    }

    @Test
    void handlesAiServiceFailure() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(any())).thenReturn(false);
        when(valueOperations.setIfAbsent(any(), any(), any())).thenReturn(true);
        when(valueOperations.get("smarttijara:seller:name:" + sellerId)).thenReturn("Mon Magasin");
        when(aiServiceClient.chat(any(AiModels.ChatRequest.class))).thenThrow(new RuntimeException("AI service timeout"));

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(aiServiceClient).chat(any());
        verify(evolutionApiService, never()).sendTextMessage(any(), any(), any());
        // Lock should still be released
        verify(redisTemplate).delete("smarttijara:webhook:processing:" + messageId);
        // Idempotence key should NOT be set on failure
        verify(valueOperations, never()).set(eq("smarttijara:webhook:processed:" + messageId), eq("1"), any());
    }

    @Test
    void handlesEvolutionSendFailure() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(any())).thenReturn(false);
        when(valueOperations.setIfAbsent(any(), any(), any())).thenReturn(true);
        when(valueOperations.get("smarttijara:seller:name:" + sellerId)).thenReturn("Mon Magasin");
        AiModels.ChatResponse chatResponse = new AiModels.ChatResponse("Réponse", "conv-123", null);
        when(aiServiceClient.chat(any(AiModels.ChatRequest.class))).thenReturn(chatResponse);
        doThrow(new RuntimeException("Evolution API error")).when(evolutionApiService).sendTextMessage(eq(sellerId), eq(senderPhone), any());

        EvolutionWebhookPayload payload = createPayload(null, messageText);
        messageProcessingService.processIncomingMessage(sellerId, payload);

        verify(aiServiceClient).chat(any());
        verify(evolutionApiService).sendTextMessage(eq(sellerId), eq(senderPhone), any());
        // Idempotence key should still be set even if sending fails? Non, on considère que l'échec d'envoi ne doit pas marquer comme traité
        verify(valueOperations, never()).set(eq("smarttijara:webhook:processed:" + messageId), eq("1"), any());
        verify(redisTemplate).delete("smarttijara:webhook:processing:" + messageId);
    }
}