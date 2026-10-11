package com.smarttijara.conversation;

import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.smarttijara.webhook.EvolutionApiService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class FailedAgentReplyServiceTest {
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
        verify(repository).deleteById(7L);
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
        when(conversations.dispatchWhatsAppAiReply(reply.getSellerId(), reply.getPhone(),
                "تم تعديل الطلب ديالك بنجاح.", null, null, false)).thenReturn(true);

        service.tryDeliverReply(reply);

        verify(conversations).dispatchWhatsAppAiReply(reply.getSellerId(), reply.getPhone(),
                "تم تعديل الطلب ديالك بنجاح.", null, null, false);
        verifyNoInteractions(evolution);
        verify(repository).deleteById(69L);
        assertThat(reply.getAgentReply()).contains("CMD-000069");
    }

    @Test
    void unavailableWhatsAppKeepsPendingReplyWithoutProviderDispatch() {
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
        doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "WHATSAPP_UNAVAILABLE"))
                .when(conversations).dispatchWhatsAppAiReply(reply.getSellerId(), reply.getPhone(), "Reply", null, null, false);

        service.tryDeliverReply(reply);

        verifyNoInteractions(evolution, repository, self);
    }

    @Test
    void explicitNoticeIntentIsPersistedAndReusedForGuardedRetry() {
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
        when(conversations.dispatchWhatsAppAiReply(seller, "212600000000", "Notice", null, null, true)).thenReturn(true);
        saved.getValue().setId(1L);
        service.tryDeliverReply(saved.getValue());
        verify(conversations).dispatchWhatsAppAiReply(seller, "212600000000", "Notice", null, null, true);
        verify(repository).deleteById(1L);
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
        verify(repository).deleteById(2L);
        verifyNoInteractions(evolution);
    }

    @Test
    void capturedConversationEpochIsPersistedAndRetriedWithoutLosingOwnership() {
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
        saved.getValue().setId(3L);
        service.tryDeliverReply(saved.getValue());
        verify(conversations).dispatchWhatsAppAiReply(seller, "212600000000", "Reply", null, null, false, conversation, 3L);
        verify(repository).deleteById(3L);
    }
}
