package com.smarttijara.conversation;

import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.smarttijara.webhook.EvolutionApiService;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;

class FailedAgentReplyServiceTest {
    @Test void scheduledHousekeepingRetainsHistoricalEvidenceWithoutAnyProviderDispatch() {
        var repository = mock(FailedAgentReplyRepository.class);
        var evolution = mock(EvolutionApiService.class);
        var conversations = mock(ConversationService.class);
        var redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") var values = mock(org.springframework.data.redis.core.ValueOperations.class);
        @SuppressWarnings("unchecked") ObjectProvider<FailedAgentReplyService> self = mock(ObjectProvider.class);
        var service = new FailedAgentReplyService(repository, evolution, conversations, redis, self);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(self.getObject()).thenReturn(service);
        var ordinary = new FailedAgentReply();
        ordinary.setId(1L); ordinary.setAgentReply("Historical reply"); ordinary.setErrorReason("ResourceAccessException");
        var degraded = new FailedAgentReply();
        degraded.setId(2L); degraded.setGenerationOutcome("DEGRADED"); degraded.setFailureCategory("TIMEOUT");
        when(repository.findByResolvedFalseOrderByCreatedAtAsc(any())).thenReturn(List.of(ordinary, degraded));

        service.retryFailedReplies();

        assertThat(ordinary.isResolved()).isTrue();
        assertThat(degraded.isResolved()).isTrue();
        assertThat(ordinary.getAgentReply()).isEqualTo("Historical reply");
        assertThat(ordinary.getErrorReason()).isEqualTo("ResourceAccessException");
        assertThat(degraded.getFailureCategory()).isEqualTo("TIMEOUT");
        verify(repository).save(ordinary);
        verify(repository).save(degraded);
        verify(repository, never()).deleteById(any());
        verifyNoInteractions(evolution, conversations);
    }

    @Test void failedDegradedReplyRetainsClassificationAndIsTerminalInsteadOfAutomaticallyResent() {
        FailedAgentReplyRepository repository = mock(FailedAgentReplyRepository.class);
        ConversationService conversations = mock(ConversationService.class);
        EvolutionApiService evolution = mock(EvolutionApiService.class);
        @SuppressWarnings("unchecked") ObjectProvider<FailedAgentReplyService> self = mock(ObjectProvider.class);
        var service = new FailedAgentReplyService(repository, evolution, conversations, mock(StringRedisTemplate.class), self);
        when(self.getObject()).thenReturn(service);
        UUID seller = UUID.randomUUID(), conversation = UUID.randomUUID();
        service.saveFailedReply(seller, "212600000000", "Safe fallback", "ResourceAccessException", false,
                conversation, 3L, AiReplyMetadata.from("DEGRADED", "QUOTA_OR_RATE_LIMIT"));
        var saved = org.mockito.ArgumentCaptor.forClass(FailedAgentReply.class);
        verify(repository).save(saved.capture());
        var record = saved.getValue();
        assertThat(record.isResolved()).isTrue();
        assertThat(record.getGenerationOutcome()).isEqualTo("DEGRADED");
        assertThat(record.getFailureCategory()).isEqualTo("QUOTA_OR_RATE_LIMIT");
        assertThat(record.getAiConversationId()).isEqualTo(conversation);
        assertThat(record.getAiEpoch()).isEqualTo(3L);
        record.setId(7L);
        service.tryDeliverReply(record);
        verify(repository, times(2)).save(record);
        verify(repository, never()).deleteById(any());
        verifyNoInteractions(conversations, evolution);
    }

    @Test
    void historicalDeadLettersCannotSendTechnicalOrderReferences() {
        FailedAgentReplyRepository repository = mock(FailedAgentReplyRepository.class);
        EvolutionApiService evolution = mock(EvolutionApiService.class);
        ConversationService conversations = mock(ConversationService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<FailedAgentReplyService> self = mock(ObjectProvider.class);
        FailedAgentReplyService service = new FailedAgentReplyService(
                repository, evolution, conversations, mock(StringRedisTemplate.class), self);
        when(self.getObject()).thenReturn(service);
        FailedAgentReply reply = new FailedAgentReply();
        reply.setId(69L);
        reply.setSellerId(UUID.randomUUID());
        reply.setPhone("212600000000");
        reply.setAgentReply("تم تعديل الطلب ديالك CMD-000069 بنجاح.");
        service.tryDeliverReply(reply);

        verifyNoInteractions(conversations, evolution);
        verify(repository).save(reply);
        verify(repository, never()).deleteById(any());
        assertThat(reply.isResolved()).isTrue();
        assertThat(reply.getAgentReply()).contains("CMD-000069");
    }

    @Test
    void unavailableWhatsAppCannotReviveAHistoricalAmbiguousReply() {
        FailedAgentReplyRepository repository = mock(FailedAgentReplyRepository.class);
        EvolutionApiService evolution = mock(EvolutionApiService.class);
        ConversationService conversations = mock(ConversationService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<FailedAgentReplyService> self = mock(ObjectProvider.class);
        FailedAgentReplyService service = new FailedAgentReplyService(
                repository, evolution, conversations, mock(StringRedisTemplate.class), self);
        FailedAgentReply reply = new FailedAgentReply();
        reply.setSellerId(UUID.randomUUID());
        reply.setPhone("212600000000");
        reply.setAgentReply("Reply");
        service.tryDeliverReply(reply);

        verifyNoInteractions(evolution, conversations, self);
        verify(repository).save(reply);
        assertThat(reply.isResolved()).isTrue();
    }

    @Test
    void explicitNoticeIntentIsPreservedAsTerminalEvidenceWithoutRetry() {
        FailedAgentReplyRepository repository = mock(FailedAgentReplyRepository.class);
        EvolutionApiService evolution = mock(EvolutionApiService.class);
        ConversationService conversations = mock(ConversationService.class);
        @SuppressWarnings("unchecked") ObjectProvider<FailedAgentReplyService> self = mock(ObjectProvider.class);
        FailedAgentReplyService service = new FailedAgentReplyService(repository, evolution, conversations,
                mock(StringRedisTemplate.class), self);
        when(self.getObject()).thenReturn(service);
        UUID seller = UUID.randomUUID();
        service.saveFailedReply(seller, "212600000000", "Notice", "PROVIDER_FAILURE", true);
        var saved = org.mockito.ArgumentCaptor.forClass(FailedAgentReply.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().isEscalationNotice()).isTrue();
        assertThat(saved.getValue().isResolved()).isTrue();
        saved.getValue().setId(1L);
        service.tryDeliverReply(saved.getValue());
        verifyNoInteractions(conversations, evolution);
        verify(repository, times(2)).save(saved.getValue());
        verify(repository, never()).deleteById(any());
    }

    @Test
    void ordinaryIneligibleDeadLetterIsRetiredWithoutProviderSend() {
        FailedAgentReplyRepository repository = mock(FailedAgentReplyRepository.class);
        EvolutionApiService evolution = mock(EvolutionApiService.class);
        ConversationService conversations = mock(ConversationService.class);
        @SuppressWarnings("unchecked") ObjectProvider<FailedAgentReplyService> self = mock(ObjectProvider.class);
        FailedAgentReplyService service = new FailedAgentReplyService(repository, evolution, conversations,
                mock(StringRedisTemplate.class), self);
        when(self.getObject()).thenReturn(service);
        var reply = new FailedAgentReply();
        reply.setId(2L); reply.setSellerId(UUID.randomUUID()); reply.setPhone("212600000000"); reply.setAgentReply("Reply");
        service.tryDeliverReply(reply);
        verify(repository).save(reply);
        assertThat(reply.isResolved()).isTrue();
        verifyNoInteractions(evolution, conversations);
    }

    @Test
    void capturedConversationEpochIsPreservedWithoutInventingASourceForReplay() {
        FailedAgentReplyRepository repository = mock(FailedAgentReplyRepository.class);
        ConversationService conversations = mock(ConversationService.class);
        @SuppressWarnings("unchecked") ObjectProvider<FailedAgentReplyService> self = mock(ObjectProvider.class);
        var service = new FailedAgentReplyService(repository, mock(EvolutionApiService.class), conversations,
                mock(StringRedisTemplate.class), self);
        when(self.getObject()).thenReturn(service);
        UUID seller = UUID.randomUUID(), conversation = UUID.randomUUID();
        service.saveFailedReply(seller, "212600000000", "Reply", "PROVIDER_FAILURE", false, conversation, 3L);
        var saved = org.mockito.ArgumentCaptor.forClass(FailedAgentReply.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getAiConversationId()).isEqualTo(conversation);
        assertThat(saved.getValue().getAiEpoch()).isEqualTo(3L);
        assertThat(saved.getValue().isResolved()).isTrue();
        saved.getValue().setId(3L);
        service.tryDeliverReply(saved.getValue());
        verifyNoInteractions(conversations);
        verify(repository, times(2)).save(saved.getValue());
        verify(repository, never()).deleteById(any());
    }
}
