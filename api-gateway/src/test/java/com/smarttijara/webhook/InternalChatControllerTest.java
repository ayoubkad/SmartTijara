package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.SellerService;
import com.smarttijara.conversation.ConversationHistoryService;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.FailedAgentReplyService;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@ExtendWith(MockitoExtension.class)
class InternalChatControllerTest {

    @Mock
    private EvolutionApiService evolutionApiService;
    @Mock
    private SellerService sellerService;
    @Mock
    private ConversationService conversationService;
    @Mock
    private ConversationHistoryService conversationHistoryService;
    @Mock
    private FailedAgentReplyService failedAgentReplyService;
    @Mock
    private LiveChatDebouncer liveChatDebouncer;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private ThreadPoolTaskExecutor aiCallExecutor;

    private InternalChatController internalChatController;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        org.mockito.Mockito.lenient().when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        // We mock execute/submit on the executor to run immediately so tests stay synchronous
        org.mockito.Mockito.lenient().doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(aiCallExecutor).execute(any(Runnable.class));

        internalChatController = new InternalChatController(
                evolutionApiService,
                new ObjectMapper(),
                sellerService,
                conversationService,
                conversationHistoryService,
                failedAgentReplyService,
                liveChatDebouncer,
                redisTemplate,
                aiCallExecutor
        );
    }

    @Test
    void sendReplyAlsoRecordsAiReplyInConversation() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String agentReply = "Salam! Kayn stock daba.";

        ResponseEntity<Void> response = internalChatController.sendReply(
                new InternalChatController.SendReplyRequest(sellerId, phone, agentReply, null, null)
        );

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        verify(evolutionApiService).sendTextMessage(sellerId, "212600000000@s.whatsapp.net", agentReply);
        verify(conversationService).recordAiReply(sellerId, phone, agentReply);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Votre commande CMD-000069 a été créée.",
            "تم تعديل الطلب ديالك CMD-000069 بنجاح.",
            "Votre commande #CMD-000069 contient un produit de plus.",
            "Un produit a été retiré de votre commande CMD-000069.",
            "La quantité de votre commande CMD-000069 a été mise à jour : 2x SSD, 700 MAD.",
            "Votre commande CMD-000069 est annulée.",
            "Votre commande CMD-000069 est confirmée.",
            "La livraison de votre commande CMD-000069 est confirmée."
    })
    void everyOrderFlowSendsAndRecordsOnlyTheCustomerWording(String reply) {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        internalChatController.sendReply(new InternalChatController.SendReplyRequest(
                sellerId, phone, reply, null, null));

        ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
        verify(evolutionApiService).sendTextMessage(eq(sellerId), eq(phone + "@s.whatsapp.net"), sent.capture());
        assertThat(sent.getValue()).doesNotContain("CMD-").doesNotContain("  ");
        verify(conversationService).recordAiReply(sellerId, phone, sent.getValue());
    }

    @Test
    void mediaCaptionAndHistoryUseTheSameSanitizedReply() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String mediaUrl = "https://example.com/product.jpg";
        internalChatController.sendReply(new InternalChatController.SendReplyRequest(
                sellerId, phone, "Votre commande CMD-000069 est confirmée.", mediaUrl, "image"));

        verify(evolutionApiService).sendMediaMessage(sellerId, phone + "@s.whatsapp.net",
                mediaUrl, "image", "Votre commande est confirmée.");
        verify(conversationService).recordAiReply(sellerId, phone, "Votre commande est confirmée.");
    }

    @Test
    void deadLetterReplyUsesExactlyTheCustomerTextAfterDispatchFailure() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String cleanReply = "Votre commande a été modifiée.";
        org.mockito.Mockito.doThrow(new RuntimeException("Network timeout"))
                .when(evolutionApiService).sendTextMessage(sellerId, phone + "@s.whatsapp.net", cleanReply);

        internalChatController.sendReply(new InternalChatController.SendReplyRequest(
                sellerId, phone, "Votre commande CMD-000069 a été modifiée.", null, null));

        verify(conversationService).recordAiReply(sellerId, phone, cleanReply);
        verify(failedAgentReplyService).saveFailedReply(sellerId, phone, cleanReply, "Network timeout");
    }

    @Test
    void logMessageSanitizesOutgoingAiTextButKeepsCustomerReferences() {
        UUID sellerId = UUID.randomUUID();
        internalChatController.logMessage(new InternalChatController.LogMessageRequest(
                sellerId, "212600000000", "AI", "Votre commande CMD-000069 est confirmée.",
                "ai-1", null, null, "LIVE_CHAT"));
        internalChatController.logMessage(new InternalChatController.LogMessageRequest(
                sellerId, "212600000000", "CUSTOMER", "Modifiez CMD-000069", "customer-1", null, null, "whatsapp"));

        verify(conversationHistoryService).recordMessage(
                sellerId, "212600000000", "AI", "Votre commande est confirmée.", "ai-1", null, null);
        verify(conversationHistoryService).recordMessage(
                sellerId, "212600000000", "CUSTOMER", "Modifiez CMD-000069", "customer-1", null, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {" AI ", " HUMAN ", " CUSTOMER "})
    void logMessageClassifiesAndPersistsTheSameNormalizedRole(String role) {
        UUID sellerId = UUID.randomUUID();
        String content = "Votre commande CMD-000069 est confirmée.";
        internalChatController.logMessage(new InternalChatController.LogMessageRequest(
                sellerId, "212600000000", role, content, "role-trim-1", null, null, "whatsapp"));

        String expectedContent = "CUSTOMER".equals(role.trim()) ? content : "Votre commande est confirmée.";
        verify(conversationHistoryService).recordMessage(
                sellerId, "212600000000", role.trim(), expectedContent, "role-trim-1", null, null);
    }

    @Test
    void rejectsBufferedAutomationAfterWhatsAppWasDisconnected() {
        UUID sellerId = UUID.randomUUID();
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "WHATSAPP_UNAVAILABLE"))
                .when(conversationService).requireWhatsAppAvailable(sellerId);
        assertThatThrownBy(() -> internalChatController.sendReply(
                new InternalChatController.SendReplyRequest(sellerId, "212600000000", "Buffered reply", null, null)))
                .isInstanceOf(ResponseStatusException.class);
        org.mockito.Mockito.verifyNoInteractions(evolutionApiService, redisTemplate, failedAgentReplyService);
        verify(conversationService, org.mockito.Mockito.never()).recordAiReply(any(), anyString(), anyString());
    }

    @Test
    void sendReplyWithMediaUrlDispatchesMediaMessage() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String agentReply = "Salam! Hahiya tswira.";
        String mediaUrl = "https://images.unsplash.com/photo-123.jpg";
        String mediaType = "image";

        ResponseEntity<Void> response = internalChatController.sendReply(
                new InternalChatController.SendReplyRequest(sellerId, phone, agentReply, mediaUrl, mediaType)
        );

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        verify(evolutionApiService).sendMediaMessage(sellerId, "212600000000@s.whatsapp.net", mediaUrl, mediaType, agentReply);
        verify(conversationService).recordAiReply(sellerId, phone, agentReply);
    }

    @Test
    void logMessageDelegatesToConversationHistoryService() {
        UUID sellerId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-05-28T10:00:00Z");

        internalChatController.logMessage(new InternalChatController.LogMessageRequest(
                sellerId,
                "06 00 00 00 00",
                "CUSTOMER",
                "ok",
                "wa-1",
                createdAt,
                null,
                "whatsapp"
        ));
        
        verify(conversationHistoryService).recordMessage(
                eq(sellerId),
                eq("212600000000"), // Normalized
                eq("CUSTOMER"),
                eq("ok"),
                eq("wa-1"),
                eq(createdAt),
                isNull()
        );
    }

    @Test
    void logMessageRequiresMessageIdForIdempotency() {
        UUID sellerId = UUID.randomUUID();

        assertThatThrownBy(() -> internalChatController.logMessage(new InternalChatController.LogMessageRequest(
                sellerId,
                "212600000000",
                "CUSTOMER",
                "ok",
                " ",
                Instant.parse("2026-05-28T10:00:00Z"),
                null,
                "whatsapp"
        )))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private static String timestampToken(Instant instant) {
        return String.format(Locale.ROOT, "%020d%09d", instant.getEpochSecond(), instant.getNano());
    }

    @Test
    void sendReplySavesFailedReplyWhenEvolutionApiFails() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String agentReply = "Salam! Kayn stock daba.";

        // Simulate DB success, but network failure
        org.mockito.Mockito.doThrow(new RuntimeException("Network timeout"))
            .when(evolutionApiService).sendTextMessage(sellerId, "212600000000@s.whatsapp.net", agentReply);

        ResponseEntity<Void> response = internalChatController.sendReply(
                new InternalChatController.SendReplyRequest(sellerId, phone, agentReply, null, null)
        );

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        verify(conversationService).recordAiReply(sellerId, phone, agentReply);
        verify(failedAgentReplyService).saveFailedReply(sellerId, phone, agentReply, "Network timeout");
    }

    @Test
    void sendReplyDeduplicatesWhenSourceMessageIdAlreadyProcessed() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String agentReply = "Salam! Kayn stock daba.";
        String sourceMessageId = "msg-wa-duplicate-123";

        when(valueOperations.setIfAbsent(
                eq("smarttijara:dedup:reply:" + sellerId + ":" + sourceMessageId),
                eq("1"),
                eq(Duration.ofSeconds(60))
        )).thenReturn(false);

        ResponseEntity<Void> response = internalChatController.sendReply(
                new InternalChatController.SendReplyRequest(sellerId, phone, agentReply, null, null, sourceMessageId)
        );

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        verify(evolutionApiService, org.mockito.Mockito.never()).sendTextMessage(any(), any(), any());
        verify(conversationService, org.mockito.Mockito.never()).recordAiReply(any(), any(), any());
    }

    @Test
    void sendReplyDispatchesWhenSourceMessageIdIsNew() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String agentReply = "Salam! Kayn stock daba.";
        String sourceMessageId = "msg-wa-new-123";

        when(valueOperations.setIfAbsent(
                eq("smarttijara:dedup:reply:" + sellerId + ":" + sourceMessageId),
                eq("1"),
                eq(Duration.ofSeconds(60))
        )).thenReturn(true);

        ResponseEntity<Void> response = internalChatController.sendReply(
                new InternalChatController.SendReplyRequest(sellerId, phone, agentReply, null, null, sourceMessageId)
        );

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        verify(evolutionApiService).sendTextMessage(sellerId, "212600000000@s.whatsapp.net", agentReply);
        verify(conversationService).recordAiReply(sellerId, phone, agentReply);
    }

    @Test
    void sendReplyFailsOpenWhenRedisThrowsException() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String agentReply = "Salam! Kayn stock daba.";
        String sourceMessageId = "msg-wa-failopen-123";

        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("Redis connection refused"));

        ResponseEntity<Void> response = internalChatController.sendReply(
                new InternalChatController.SendReplyRequest(sellerId, phone, agentReply, null, null, sourceMessageId)
        );

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        verify(evolutionApiService).sendTextMessage(sellerId, "212600000000@s.whatsapp.net", agentReply);
        verify(conversationService).recordAiReply(sellerId, phone, agentReply);
    }
}
