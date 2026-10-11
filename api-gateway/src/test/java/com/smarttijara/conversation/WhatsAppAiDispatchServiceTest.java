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

    @BeforeEach
    void setUp() {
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
        when(evolution.sendTextMessage(seller, phone + "@s.whatsapp.net", "Reply")).thenReturn(true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AI_HANDLING", "HOT_LEAD"})
    void acceptedReplyIsRecordedOnlyAfterLockedEligibilityAndProviderAcceptance(String status) {
        conversation.setStatus(status);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false)).isTrue();
        var order = inOrder(repository, evolution, redis);
        order.verify(repository).findOwnedWhatsAppIdByPhone(seller, phone);
        order.verify(repository).lockBySellerIdAndId(seller, id);
        order.verify(evolution).sendTextMessage(seller, phone + "@s.whatsapp.net", "Reply");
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
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Safe fallback", null, null, false, null, null, metadata)).isTrue();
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
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.dispatchWhatsAppAiReply(seller, phone,
                "Safe fallback", null, null, false, null, null, metadata)).isInstanceOf(org.springframework.web.client.ResourceAccessException.class);
        assertThat(metrics.get("smarttijara.ai.fallback.send.failed").tag("channel", "WHATSAPP").counter().count()).isEqualTo(1);
        assertThat(metrics.find("smarttijara.ai.fallback.sent").counter()).isNull();
        verify(evolution, times(1)).sendTextMessageOnce(seller, phone + "@s.whatsapp.net", "Safe fallback");
        verify(evolution, never()).sendTextMessage(any(), anyString(), anyString());
        verifyNoInteractions(redis);
        assertThat(conversation.getLastMessageRole()).isEqualTo("CUSTOMER");
    }

    @ParameterizedTest
    @ValueSource(strings = {"HUMAN_TAKEN", "RESOLVED", "REQUIRES_ATTENTION"})
    void degradedReplyNeverBypassesHumanOrClosedOwnership(String status) {
        conversation.setStatus(status);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Safe fallback", null, null, false, null, null,
                AiReplyMetadata.from("DEGRADED", "QUOTA_OR_RATE_LIMIT"))).isFalse();
        verifyNoInteractions(evolution, redis);
    }

    @ParameterizedTest
    @ValueSource(strings = {"HUMAN_TAKEN", "RESOLVED", "REQUIRES_ATTENTION"})
    void ordinaryReplyCannotSendInHumanOrClosedStates(String status) {
        conversation.setStatus(status);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false)).isFalse();
        verifyNoInteractions(evolution, redis);
        verify(repository, never()).save(any());
        assertThat(conversation.getLastMessageRole()).isEqualTo("CUSTOMER");
    }

    @Test
    void explicitEscalationNoticeMayAcknowledgeAttentionWithoutDowngradingIt() {
        conversation.setStatus("REQUIRES_ATTENTION");
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, true)).isTrue();
        assertThat(conversation.getStatus()).isEqualTo("REQUIRES_ATTENTION");
    }

    @ParameterizedTest
    @ValueSource(strings = {"HUMAN_TAKEN", "RESOLVED"})
    void evenEscalationNoticeCannotBypassMerchantOwnershipOrClosedState(String status) {
        conversation.setStatus(status);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, true)).isFalse();
        verifyNoInteractions(evolution, redis);
    }

    @Test
    void providerFailureCannotCreateSuccessfulAiHistoryOrPreview() {
        when(evolution.sendTextMessage(seller, phone + "@s.whatsapp.net", "Reply"))
                .thenThrow(new RuntimeException("Synthetic provider timeout"));
        assertThatThrownBy(() -> service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false))
                .isInstanceOf(RuntimeException.class);
        verifyNoInteractions(redis);
        verify(repository, never()).save(any());
        assertThat(conversation.getLastMessage()).isEqualTo("Existing customer question");
        assertThat(conversation.getLastMessageId()).isEqualTo("source-1");
    }

    @Test
    void mockOrUnacceptedDeliveryCannotCreateSuccessfulHistory() {
        when(evolution.sendTextMessage(seller, phone + "@s.whatsapp.net", "Reply")).thenReturn(false);
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false)).isFalse();
        verifyNoInteractions(redis);
        verify(repository, never()).save(any());
    }

    @Test
    void postAcceptancePersistenceFailureIsDistinguishedFromRetryableDeliveryFailure() {
        when(repository.save(conversation)).thenThrow(new RuntimeException("Synthetic save failure"));
        assertThatThrownBy(() -> service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false))
                .isInstanceOfSatisfying(ResponseStatusException.class, exception ->
                        assertThat(exception.getReason()).isEqualTo("WHATSAPP_REPLY_ACCEPTED_HISTORY_FAILED"));
        verify(evolution).sendTextMessage(seller, phone + "@s.whatsapp.net", "Reply");
    }

    @Test
    void anotherSellerCannotDispatchTheKnownPhone() {
        assertThat(service.dispatchWhatsAppAiReply(UUID.randomUUID(), phone, "Reply", null, null, false)).isFalse();
        verifyNoInteractions(evolution, redis);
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
        verifyNoInteractions(redis);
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
        verifyNoInteractions(redis);
        verify(repository, never()).save(any());
    }

    @Test
    void takeoverThenReleaseCannotSendTheOldGenerationEpoch() {
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(ConversationService.whatsAppAiEpochKey(seller, id))).thenReturn("1");
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L)).isFalse();
        verifyNoInteractions(evolution);
        verify(repository, never()).save(any());
    }

    @Test
    void recreatedConversationWithSamePhoneCannotReceiveOldConversationReply() {
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, UUID.randomUUID(), 0L)).isFalse();
        verifyNoInteractions(evolution, redis);
    }

    @Test
    void currentConversationAndEpochUseTheExistingAcceptedSendBoundary() {
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(ConversationService.whatsAppAiEpochKey(seller, id))).thenReturn("2");
        assertThat(service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 2L)).isTrue();
        verify(evolution).sendTextMessage(seller, phone + "@s.whatsapp.net", "Reply");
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
        assertThatThrownBy(() -> service.dispatchWhatsAppAiReply(seller, phone, "Reply", null, null, false, id, 0L))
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
        verify(replies).deleteById(1L);
        verifyNoInteractions(evolution);
        assertThat(conversation.getLastMessageRole()).isEqualTo("CUSTOMER");
        verify(redis, times(1)).execute(any(RedisScript.class), anyList());
    }
}
