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
import com.smarttijara.conversation.ConversationAiTurnService;
import com.smarttijara.conversation.AiReplyMetadata;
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
    @Mock
    private ConversationAiTurnService providerAiTurns;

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
        internalChatController.setProviderAiTurns(providerAiTurns);
    }

    @Test
    void instagramReplyUsesOwnedProviderTurnWithoutWhatsAppAvailabilityOrSender() {
        UUID sellerId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        var response = internalChatController.sendReply(new InternalChatController.SendReplyRequest(
                sellerId, null, "Reply", null, null, "mid.source", null, "INSTAGRAM", conversationId, requestId));

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        verify(providerAiTurns).sendReply(sellerId, conversationId, "mid.source", requestId, "Reply");
        org.mockito.Mockito.verifyNoInteractions(evolutionApiService, conversationService,
                failedAgentReplyService, aiCallExecutor);
    }

    @Test void instagramDegradedReplyReportsActualSynchronousProviderAcceptance() {
        UUID seller = UUID.randomUUID(), conversation = UUID.randomUUID(), request = UUID.randomUUID();
        var metadata = AiReplyMetadata.from("DEGRADED", "QUOTA_OR_RATE_LIMIT");
        when(providerAiTurns.sendReply(seller, conversation, "synthetic-source", request, "Safe fallback", metadata)).thenReturn("SENT");
        var result = internalChatController.sendReply(new InternalChatController.SendReplyRequest(seller, null,
                "Safe fallback", null, null, "synthetic-source", null, "INSTAGRAM", conversation, request,
                false, null, "DEGRADED", "QUOTA_OR_RATE_LIMIT"));
        assertThat(result.getHeaders().getFirst("X-SmartTijara-Reply-Outcome")).isEqualTo("SENT");
        verify(providerAiTurns).sendReply(seller, conversation, "synthetic-source", request, "Safe fallback", metadata);
        org.mockito.Mockito.verifyNoInteractions(evolutionApiService, conversationService, failedAgentReplyService, aiCallExecutor);
    }

    @Test void whatsAppDegradedReplyAcknowledgesQueueAndRetainsEpochAndMetadata() {
        UUID seller = UUID.randomUUID(), conversation = UUID.randomUUID();
        var metadata = AiReplyMetadata.from("DEGRADED", "QUOTA_OR_RATE_LIMIT");
        var result = internalChatController.sendReply(new InternalChatController.SendReplyRequest(seller, "212600000000",
                "Safe fallback", null, null, "synthetic-source", null, "WHATSAPP", conversation, null,
                false, 2L, "DEGRADED", "QUOTA_OR_RATE_LIMIT"));
        assertThat(result.getHeaders().getFirst("X-SmartTijara-Reply-Outcome")).isEqualTo("QUEUED");
        verify(valueOperations).setIfAbsent("smarttijara:dedup:reply:" + seller + ":synthetic-source", "1", Duration.ofDays(30));
        verify(conversationService).dispatchWhatsAppAiReply(seller, "212600000000", "Safe fallback", null, null,
                false, conversation, 2L, metadata);
    }

    @Test void whatsAppDegradedDuplicateNeverQueuesASecondFallback() {
        UUID seller = UUID.randomUUID(), conversation = UUID.randomUUID();
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        var result = internalChatController.sendReply(new InternalChatController.SendReplyRequest(seller, "212600000000",
                "Safe fallback", null, null, "synthetic-source", null, "WHATSAPP", conversation, null,
                false, 2L, "DEGRADED", "QUOTA_OR_RATE_LIMIT"));
        assertThat(result.getHeaders().getFirst("X-SmartTijara-Reply-Outcome")).isEqualTo("SKIPPED");
        org.mockito.Mockito.verifyNoInteractions(aiCallExecutor, evolutionApiService, failedAgentReplyService);
    }

    @Test void whatsAppDegradedReservationFailureFailsClosedInsteadOfDispatching() {
        UUID seller = UUID.randomUUID(), conversation = UUID.randomUUID();
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("Synthetic unavailable Redis"));
        assertThatThrownBy(() -> internalChatController.sendReply(new InternalChatController.SendReplyRequest(seller, "212600000000",
                "Safe fallback", null, null, "synthetic-source", null, "WHATSAPP", conversation, null,
                false, 2L, "DEGRADED", "TIMEOUT"))).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("DEGRADED_REPLY_RESERVATION_UNAVAILABLE");
        org.mockito.Mockito.verifyNoInteractions(aiCallExecutor, evolutionApiService, failedAgentReplyService);
    }

    @Test void degradedWhatsAppTransportFailureRecordsMetadataWithoutASecondResponse() {
        UUID seller = UUID.randomUUID(), conversation = UUID.randomUUID();
        var metadata = AiReplyMetadata.from("DEGRADED", "TIMEOUT");
        org.mockito.Mockito.doThrow(new org.springframework.web.client.ResourceAccessException("Synthetic lost acknowledgment"))
                .when(conversationService).dispatchWhatsAppAiReply(seller, "212600000000", "Safe fallback", null, null,
                        false, conversation, 2L, metadata);
        internalChatController.sendReply(new InternalChatController.SendReplyRequest(seller, "212600000000",
                "Safe fallback", null, null, "synthetic-source", null, "WHATSAPP", conversation, null,
                false, 2L, "DEGRADED", "TIMEOUT"));
        verify(failedAgentReplyService).saveFailedReply(seller, "212600000000", "Safe fallback", "ResourceAccessException",
                false, conversation, 2L, metadata);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTH_ERROR", "INVALID_REQUEST", "DEADLINE_EXCEEDED", "TOOL_FAILURE"})
    void permanentAndUnsafeDegradedClassificationCannotDispatch(String category) {
        assertThatThrownBy(() -> internalChatController.sendReply(new InternalChatController.SendReplyRequest(UUID.randomUUID(), null,
                "Safe fallback", null, null, "synthetic-source", null, "INSTAGRAM", UUID.randomUUID(), UUID.randomUUID(),
                false, null, "DEGRADED", category))).isInstanceOf(ResponseStatusException.class);
        org.mockito.Mockito.verifyNoInteractions(providerAiTurns, conversationService, evolutionApiService, aiCallExecutor);
    }

    @Test
    void instagramReplyRejectsCallerSuppliedPhoneAndUnownedAddressing() {
        assertThatThrownBy(() -> internalChatController.sendReply(new InternalChatController.SendReplyRequest(
                UUID.randomUUID(), "212600000000", "Reply", null, null, "mid.source", null,
                "INSTAGRAM", UUID.randomUUID(), UUID.randomUUID())))
                .isInstanceOf(ResponseStatusException.class);
        org.mockito.Mockito.verifyNoInteractions(providerAiTurns, evolutionApiService, conversationService);
    }

    @Test
    void missingWhatsAppPhoneStillRejectedWithoutProviderDispatch() {
        assertThatThrownBy(() -> internalChatController.sendReply(new InternalChatController.SendReplyRequest(
                UUID.randomUUID(), null, "Reply", null, null)))
                .isInstanceOf(ResponseStatusException.class);
        org.mockito.Mockito.verifyNoInteractions(providerAiTurns, evolutionApiService, conversationService);
    }

    @Test
    void guardedWhatsAppReplyCarriesTheOriginalConversationAndEpochThroughDlq() {
        UUID seller = UUID.randomUUID(), conversation = UUID.randomUUID();
        org.mockito.Mockito.doThrow(new RuntimeException("Synthetic transport error"))
                .when(conversationService).dispatchWhatsAppAiReply(seller, "212600000000", "Reply", null, null, false, conversation, 2L);
        internalChatController.sendReply(new InternalChatController.SendReplyRequest(seller, "212600000000", "Reply", null,
                null, "synthetic-source", null, "WHATSAPP", conversation, null, false, 2L));
        verify(failedAgentReplyService).saveFailedReply(seller, "212600000000", "Reply", "RuntimeException", false, conversation, 2L);
    }

    @Test
    void partialEpochTupleAndInstagramEpochAreRejected() {
        assertThatThrownBy(() -> internalChatController.sendReply(new InternalChatController.SendReplyRequest(
                UUID.randomUUID(), "212600000000", "Reply", null, null, null, null, "WHATSAPP", null, null, false, 2L)))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> internalChatController.sendReply(new InternalChatController.SendReplyRequest(
                UUID.randomUUID(), null, "Reply", null, null, "synthetic-source", null, "INSTAGRAM", UUID.randomUUID(), UUID.randomUUID(), false, 2L)))
                .isInstanceOf(ResponseStatusException.class);
        org.mockito.Mockito.verifyNoInteractions(providerAiTurns, evolutionApiService, conversationService);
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
        verify(conversationService).dispatchWhatsAppAiReply(sellerId, phone, agentReply, null, null, false);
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
        verify(conversationService).dispatchWhatsAppAiReply(eq(sellerId), eq(phone), sent.capture(), isNull(), isNull(), eq(false));
        assertThat(sent.getValue()).doesNotContain("CMD-").doesNotContain("  ");
    }

    @Test
    void mediaCaptionAndHistoryUseTheSameSanitizedReply() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String mediaUrl = "https://example.com/product.jpg";
        internalChatController.sendReply(new InternalChatController.SendReplyRequest(
                sellerId, phone, "Votre commande CMD-000069 est confirmée.", mediaUrl, "image"));

        verify(conversationService).dispatchWhatsAppAiReply(sellerId, phone, "Votre commande est confirmée.", mediaUrl, "image", false);
    }

    @Test
    void deadLetterReplyUsesExactlyTheCustomerTextAfterDispatchFailure() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String cleanReply = "Votre commande a été modifiée.";
        org.mockito.Mockito.doThrow(new RuntimeException("Network timeout"))
                .when(conversationService).dispatchWhatsAppAiReply(sellerId, phone, cleanReply, null, null, false);

        internalChatController.sendReply(new InternalChatController.SendReplyRequest(
                sellerId, phone, "Votre commande CMD-000069 a été modifiée.", null, null));

        verify(failedAgentReplyService).saveFailedReply(sellerId, phone, cleanReply, "RuntimeException", false);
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
        verify(conversationService).dispatchWhatsAppAiReply(sellerId, phone, agentReply, mediaUrl, mediaType, false);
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
            .when(conversationService).dispatchWhatsAppAiReply(sellerId, phone, agentReply, null, null, false);

        ResponseEntity<Void> response = internalChatController.sendReply(
                new InternalChatController.SendReplyRequest(sellerId, phone, agentReply, null, null)
        );

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        verify(failedAgentReplyService).saveFailedReply(sellerId, phone, agentReply, "RuntimeException", false);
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
        verify(conversationService).dispatchWhatsAppAiReply(sellerId, phone, agentReply, null, null, false);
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
        verify(conversationService).dispatchWhatsAppAiReply(sellerId, phone, agentReply, null, null, false);
    }

    @Test
    void explicitNoticeUsesGuardAndPersistsIntentOnlyOnDispatchFailure() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        org.mockito.Mockito.doThrow(new RuntimeException("Synthetic failure"))
                .when(conversationService).dispatchWhatsAppAiReply(sellerId, phone, "Notice", null, null, true);
        internalChatController.sendReply(new InternalChatController.SendReplyRequest(sellerId, phone,
                "Notice", null, null, "source-1", null, "WHATSAPP", null, null, true));
        verify(failedAgentReplyService).saveFailedReply(sellerId, phone, "Notice", "RuntimeException", true);
        org.mockito.Mockito.verifyNoInteractions(evolutionApiService);
        verify(conversationService, org.mockito.Mockito.never()).recordAiReply(any(), any(), any());
    }

    @Test
    void acceptedProviderReplyWithHistoryFailureIsNeverQueuedForAnotherSend() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                "WHATSAPP_REPLY_ACCEPTED_HISTORY_FAILED"))
                .when(conversationService).dispatchWhatsAppAiReply(sellerId, phone, "Reply", null, null, false);
        internalChatController.sendReply(new InternalChatController.SendReplyRequest(sellerId, phone, "Reply", null, null));
        org.mockito.Mockito.verifyNoInteractions(failedAgentReplyService, evolutionApiService);
    }
}
