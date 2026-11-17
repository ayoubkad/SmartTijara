package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.AuthDTOs;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.order.WhatsAppPurchaseService;
import com.smarttijara.webhook.EvolutionApiService;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.web.server.ResponseStatusException;

class WhatsAppAiDispatchServiceTest {
    private final UUID seller = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final String phone = "212600000000";
    private final ConversationRepository repository = mock(ConversationRepository.class);
    private final SellerRepository sellers = mock(SellerRepository.class);
    private final EvolutionApiService evolution = mock(EvolutionApiService.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ConversationService service = new ConversationService(repository, sellers, redis, evolution, new ObjectMapper());
    private Conversation conversation;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
    private final org.springframework.transaction.PlatformTransactionManager transactions = mock(org.springframework.transaction.PlatformTransactionManager.class);
    private final java.util.Set<String> reservedSources = new java.util.HashSet<>();


    @BeforeEach
    void setUp() {
        service.setWhatsAppOutboundPersistence(jdbc, transactions);
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new org.springframework.transaction.support.SimpleTransactionStatus());
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            Object[] args = (Object[]) invocation.getRawArguments()[1];
            return sql.contains("INSERT INTO conversation_messages") ? (reservedSources.add((String) args[4]) ? 1 : 0) : 1;
        });
        var values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenReturn("0");
        var purchases = mock(WhatsAppPurchaseService.class);
        service.setWhatsAppPurchases(purchases);
        when(purchases.replyCurrent(eq(seller), eq(id), anyString())).thenReturn(true);
        conversation = new Conversation();
        conversation.setId(id);
        conversation.setSellerId(seller);
        conversation.setCustomerPhone(phone);
        conversation.setStatus("AI_HANDLING");
        conversation.setLastMessage("Existing customer question");
        conversation.setLastMessageRole("CUSTOMER");
        conversation.setLastMessageId("source-1");
        conversation.setLastActivity(Instant.parse("2026-10-05T10:00:00Z"));
        when(repository.findOwnedWhatsAppIdByPhone(seller, phone)).thenReturn(Optional.of(id));
        when(repository.lockBySellerIdAndId(seller, id)).thenReturn(Optional.of(conversation));
        when(repository.findBySellerIdAndCustomerPhone(seller, phone)).thenReturn(Optional.of(conversation));
        when(repository.save(conversation)).thenReturn(conversation);
        var owner = new Seller();
        owner.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        when(sellers.findById(seller)).thenReturn(Optional.of(owner));
        when(evolution.sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Reply")).thenReturn(true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AI_HANDLING", "HOT_LEAD", "ORDER_CONFIRMED"})
    void acceptedReplyIsRecordedOnlyAfterLockedEligibilityAndProviderAcceptance(String status) {
        conversation.setStatus(status);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "source-1")).isTrue();
        var order = inOrder(repository, evolution, redis);
        order.verify(repository).findOwnedWhatsAppIdByPhone(seller, phone);
        order.verify(repository, times(2)).lockBySellerIdAndId(seller, id);
        order.verify(evolution).sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Reply");
        order.verify(redis).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
        order.verify(repository).save(conversation);
        assertThat(conversation.getLastMessageRole()).isEqualTo("AI");
    }

    @ParameterizedTest
    @ValueSource(strings = {"AI_HANDLING", "HOT_LEAD"})
    void degradedReplyUsesOneAttemptTransportAndPreservesStatusAndRedisClassification(String status) throws Exception {
        conversation.setStatus(status);
        var metadata = AiReplyMetadata.from("DEGRADED", "QUOTA_OR_RATE_LIMIT");
        var metrics = new SimpleMeterRegistry(); service.setReplyMetrics(new AiReplyMetrics(metrics));
        when(evolution.sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Safe fallback")).thenReturn(true);
        when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString())).thenReturn(1L);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Safe fallback", null, null, false, id, 0L, metadata, "source-1")).isTrue();
        var payload = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(redis).execute(any(RedisScript.class), anyList(), anyString(), anyString(), payload.capture());
        var stored = new ObjectMapper().readTree(payload.getValue());
        assertThat(stored.path("generationOutcome").asText()).isEqualTo("DEGRADED");
        assertThat(stored.path("failureCategory").asText()).isEqualTo("QUOTA_OR_RATE_LIMIT");
        assertThat(stored.path("role").asText()).isEqualTo("AI");
        assertThat(conversation.getStatus()).isEqualTo(status);
        assertThat(metrics.get("smarttijara.ai.fallback.sent").tag("channel", "WHATSAPP").counter().count()).isEqualTo(1);
        verify(evolution, times(1)).sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Safe fallback");
        verify(evolution, never()).sendTextMessage(any(), anyString(), anyString());
    }

    @Test void degradedTransportTimeoutCountsFailureAndCannotCreateSentHistory() {
        var metadata = AiReplyMetadata.from("DEGRADED", "TIMEOUT");
        var metrics = new SimpleMeterRegistry(); service.setReplyMetrics(new AiReplyMetrics(metrics));
        when(evolution.sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Safe fallback"))
                .thenThrow(new org.springframework.web.client.ResourceAccessException("Synthetic timeout"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.dispatchWhatsAppAiReply(seller, phone, "Safe fallback", null, null, false, id, 0L, metadata, "source-1")).isInstanceOf(org.springframework.web.client.ResourceAccessException.class);
        assertThat(metrics.get("smarttijara.ai.fallback.send.failed").tag("channel", "WHATSAPP").counter().count()).isEqualTo(1);
        assertThat(metrics.find("smarttijara.ai.fallback.sent").counter()).isNull();
        verify(evolution, times(1)).sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Safe fallback");
        verify(evolution, never()).sendTextMessage(any(), anyString(), anyString());
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
        assertThat(conversation.getLastMessageRole()).isEqualTo("CUSTOMER");
    }

    @ParameterizedTest
    @ValueSource(strings = {"HUMAN_TAKEN", "RESOLVED", "REQUIRES_ATTENTION"})
    void degradedReplyNeverBypassesHumanOrClosedOwnership(String status) {
        conversation.setStatus(status);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Safe fallback", null, null, false, id, 0L, AiReplyMetadata.from("DEGRADED", "QUOTA_OR_RATE_LIMIT"), "source-1")).isFalse();
        verifyNoInteractions(evolution);
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"HUMAN_TAKEN", "RESOLVED", "REQUIRES_ATTENTION"})
    void ordinaryReplyCannotSendInHumanOrClosedStates(String status) {
        conversation.setStatus(status);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "source-1")).isFalse();
        verifyNoInteractions(evolution);
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
        verify(repository, never()).save(any());
        assertThat(conversation.getLastMessageRole()).isEqualTo("CUSTOMER");
    }

    @Test
    void explicitEscalationNoticeMayAcknowledgeAttentionWithoutDowngradingIt() {
        conversation.setStatus("REQUIRES_ATTENTION");
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, true, id, 0L, AiReplyMetadata.LEGACY, "source-1")).isTrue();
        assertThat(conversation.getStatus()).isEqualTo("REQUIRES_ATTENTION");
    }

    @Test void sameOwnedSourceCannotDispatchTwice() {
        var values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenReturn("0");
        var purchases = mock(WhatsAppPurchaseService.class);
        service.setWhatsAppPurchases(purchases);
        when(purchases.replyCurrent(seller, id, "source-1")).thenReturn(true);
        when(evolution.sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Reply")).thenReturn(true);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "source-1")).isTrue();
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "source-1")).isFalse();
    }

    @Test void legacyUnboundDispatchCannotReachProvider() {
        assertThatThrownBy(() -> service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("INVALID_AI_SOURCE_BINDING");
        verifyNoInteractions(evolution);
    }

    @ParameterizedTest
    @ValueSource(strings = {"HUMAN_TAKEN", "RESOLVED"})
    void evenEscalationNoticeCannotBypassMerchantOwnershipOrClosedState(String status) {
        conversation.setStatus(status);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, true,
                id, 0L, AiReplyMetadata.LEGACY, "source-1")).isFalse();
        verifyNoInteractions(evolution);
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
    }

    @Test
    void providerFailureCannotCreateSuccessfulAiHistoryOrPreview() {
        when(evolution.sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Reply"))
                .thenThrow(new RuntimeException("Synthetic provider timeout"));
        assertThatThrownBy(() -> service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "source-1"))
                .isInstanceOf(RuntimeException.class);
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
        verify(repository, never()).save(any());
        assertThat(conversation.getLastMessage()).isEqualTo("Existing customer question");
        assertThat(conversation.getLastMessageId()).isEqualTo("source-1");
    }

    @Test
    void mockOrUnacceptedDeliveryCannotCreateSuccessfulHistory() {
        when(evolution.sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Reply")).thenReturn(false);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "source-1")).isFalse();
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
        verify(repository, never()).save(any());
    }

    @Test
    void anOlderCustomerSourceCannotDispatchItsStaleQuoteAfterANewerInbound() {
        var purchases = mock(WhatsAppPurchaseService.class);
        service.setWhatsAppPurchases(purchases);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "older-source")).isFalse();
        verify(purchases).replyCurrent(seller, id, "older-source");
        verify(purchases, never()).summarySent(any(), any(), anyString());
        verifyNoInteractions(evolution);
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
        verify(repository, never()).save(any());
    }

    @Test
    void onlyAProviderAcceptedCurrentReplyCanMarkTheQuotePresented() {
        var purchases = mock(WhatsAppPurchaseService.class);
        service.setWhatsAppPurchases(purchases);
        when(purchases.replyCurrent(seller, id, "current-source")).thenReturn(true);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "current-source")).isTrue();
        var ordered = inOrder(purchases, evolution);
        ordered.verify(purchases, times(2)).replyCurrent(seller, id, "current-source");
        ordered.verify(evolution).sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Reply");
        ordered.verify(purchases).summarySent(seller, id, "Reply");
    }

    @Test
    void anUnacceptedCurrentReplyCannotMarkTheQuotePresented() {
        var purchases = mock(WhatsAppPurchaseService.class);
        service.setWhatsAppPurchases(purchases);
        when(purchases.replyCurrent(seller, id, "current-source")).thenReturn(true);
        when(evolution.sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Reply")).thenReturn(false);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "current-source")).isFalse();
        verify(purchases, never()).summarySent(any(), any(), anyString());
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
        verify(repository, never()).save(any());
    }

    @Test
    void postAcceptancePersistenceFailureIsDistinguishedFromRetryableDeliveryFailure() {
        when(repository.save(conversation)).thenThrow(new RuntimeException("Synthetic save failure"));
        assertThatThrownBy(() -> service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "source-1"))
                .isInstanceOfSatisfying(ResponseStatusException.class, exception ->
                        assertThat(exception.getReason()).isEqualTo("WHATSAPP_REPLY_ACCEPTED_HISTORY_FAILED"));
        verify(evolution).sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Reply");
    }

    @Test
    void anotherSellerCannotDispatchTheKnownPhone() {
        assertThat(service.dispatchWhatsAppAiReply(UUID.randomUUID(), phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "source-1")).isFalse();
        verifyNoInteractions(evolution);
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"HUMAN_TAKEN", "RESOLVED"})
    void staleEscalationCannotOverwriteMerchantControlOrPreview(String status) {
        conversation.setStatus(status);
        assertThat(service.escalateToRequiresAttention(seller, phone, "TERMINAL_FAILURE").status()).isEqualTo(status);
        assertThat(conversation.getLastMessage()).isEqualTo("Existing customer question");
        verify(repository, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"HUMAN_TAKEN", "RESOLVED"})
    void staleTerminalUpsertWithSameSourceCannotOverwriteControlOrPreview(String status) {
        conversation.setStatus(status);
        var result = service.upsert(seller, phone, null, "Terminal marker", "CUSTOMER",
                "REQUIRES_ATTENTION", 50, false, "source-1", null);
        assertThat(result.status()).isEqualTo(status);
        assertThat(conversation.getLastMessage()).isEqualTo("Existing customer question");
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
        verify(repository, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"HUMAN_TAKEN", "RESOLVED"})
    void genuineNewInboundRemainsRecordedAndReopensOnlyResolved(String status) {
        conversation.setStatus(status);
        var result = service.upsert(seller, phone, null, "New customer question", "CUSTOMER",
                "AI_HANDLING", 0, false, "source-2", null);
        assertThat(result.status()).isEqualTo("RESOLVED".equals(status) ? "AI_HANDLING" : "HUMAN_TAKEN");
        assertThat(result.lastMessage()).isEqualTo("New customer question");
    }

    @ParameterizedTest
    @ValueSource(strings = {"HUMAN_TAKEN", "RESOLVED"})
    void oldSourceCannotLookFreshAfterAnotherReplyChangedTheLastMessageId(String status) {
        conversation.setStatus(status);
        conversation.setLastMessageId("later-human-or-ai-reply");
        var result = service.upsert(seller, phone, null, "Stale handoff sync", "CUSTOMER",
                "REQUIRES_ATTENTION", 50, false, "source-1", Instant.parse("2026-10-05T09:59:00Z"));
        assertThat(result.status()).isEqualTo(status);
        assertThat(conversation.getLastMessage()).isEqualTo("Existing customer question");
        assertThat(conversation.getLastMessageId()).isEqualTo("later-human-or-ai-reply");
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
        verify(repository, never()).save(any());
    }

    @Test
    void takeoverThenReleaseCannotSendTheOldGenerationEpoch() {
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(ConversationService.whatsAppAiEpochKey(seller, id))).thenReturn("1");
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "source-1")).isFalse();
        verifyNoInteractions(evolution);
        verify(repository, never()).save(any());
    }

    @Test
    void recreatedConversationWithSamePhoneCannotReceiveOldConversationReply() {
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, UUID.randomUUID(), 0L, AiReplyMetadata.LEGACY, "source-1")).isFalse();
        verifyNoInteractions(evolution);
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
    }

    @Test
    void currentConversationAndEpochUseTheExistingAcceptedSendBoundary() {
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(ConversationService.whatsAppAiEpochKey(seller, id))).thenReturn("2");
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 2L, AiReplyMetadata.LEGACY, "source-1")).isTrue();
        verify(evolution).sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Reply");
    }

    @Test
    void cancellationAtomicallyIncrementsScopedEpochAndRemovesOnlyItsBufferTimerGuardian() {
        when(redis.execute(any(RedisScript.class), anyList())).thenReturn(1L);
        service.takeover(seller, id);
        verify(redis).execute(any(RedisScript.class), eq(java.util.List.of(
                ConversationService.whatsAppAiEpochKey(seller, id), "buffer:" + seller + ":WHATSAPP:" + id,
                "timer:" + seller + ":WHATSAPP:" + id, "smarttijara:active_buffers")));
        assertThat(conversation.getStatus()).isEqualTo("HUMAN_TAKEN");
    }

    @Test
    void unavailableCancellationOrEpochCannotSilentlyAllowAi() {
        assertThatThrownBy(() -> service.takeover(seller, id)).isInstanceOf(IllegalStateException.class);
        verify(repository, never()).save(any());
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(ConversationService.whatsAppAiEpochKey(seller, id))).thenReturn("invalid");
        conversation.setStatus("AI_HANDLING");
        assertThatThrownBy(() -> service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "source-1"))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(evolution);
    }

    @Test
    void oldGuardedDeadLetterIsRetiredAfterTakeoverAndReleaseWithoutReplying() {
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(ConversationService.whatsAppAiEpochKey(seller, id))).thenReturn("1");
        when(redis.execute(any(RedisScript.class), anyList())).thenReturn(1L);
        service.takeover(seller, id);
        service.release(seller, id);
        assertThat(conversation.getStatus()).isEqualTo("AI_HANDLING");
        var replies = mock(FailedAgentReplyRepository.class);
        @SuppressWarnings("unchecked") org.springframework.beans.factory.ObjectProvider<FailedAgentReplyService> self =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        var dlq = new FailedAgentReplyService(replies, evolution, service, redis, self);
        when(self.getObject()).thenReturn(dlq);
        var stale = new FailedAgentReply();
        stale.setId(1L); stale.setSellerId(seller); stale.setPhone(phone); stale.setAgentReply("Old generated reply");
        stale.setAiConversationId(id); stale.setAiEpoch(0L);
        dlq.tryDeliverReply(stale);
        verify(replies).save(stale);
        assertThat(stale.isResolved()).isTrue();
        verify(replies, never()).deleteById(any());
        verifyNoInteractions(evolution);
        assertThat(conversation.getLastMessageRole()).isEqualTo("CUSTOMER");
        verify(redis, times(1)).execute(any(RedisScript.class), anyList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"CUSTOMER", "AI"})
    void explicitReleaseResumesAttentionConversationWithoutSendingOrRevivingOldGeneration(String lastRole) {
        conversation.setStatus(MessageClassifier.REQUIRES_ATTENTION);
        conversation.setLastMessageRole(lastRole);
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(ConversationService.whatsAppAiEpochKey(seller, id))).thenReturn("1");
        when(redis.execute(any(RedisScript.class), anyList())).thenReturn(1L);

        service.takeover(seller, id);
        var summary = service.release(seller, id);

        assertThat(summary.status()).isEqualTo(MessageClassifier.AI_HANDLING);
        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.AI_HANDLING);
        assertThat(conversation.getPreviousStatus()).isNull();
        assertThat(conversation.getLastMessageRole()).isEqualTo(lastRole);
        assertThat(conversation.getLastMessage()).isEqualTo("Existing customer question");
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "source-1")).isFalse();
        verify(repository, times(2)).save(conversation);
        verify(redis, times(1)).execute(any(RedisScript.class), anyList());
        verifyNoInteractions(evolution);
    }

    @Test
    void automaticReleaseStillPreservesRequiresAttentionWithoutMerchantDecision() {
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setPreviousStatus(MessageClassifier.REQUIRES_ATTENTION);
        when(repository.findStuckHumanTakenConversations(any(Instant.class))).thenReturn(java.util.List.of(conversation));

        service.autoReleaseStuckConversations();

        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.REQUIRES_ATTENTION);
        assertThat(conversation.getPreviousStatus()).isNull();
        verify(repository).save(conversation);
        verifyNoInteractions(evolution);
    }
}
