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

        verify(evolution).sendTextMessage(reply.getSellerId(), "212600000000@s.whatsapp.net",
                "تم تعديل الطلب ديالك بنجاح.");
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
        doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "WHATSAPP_UNAVAILABLE"))
                .when(conversations).requireWhatsAppAvailable(reply.getSellerId());

        service.tryDeliverReply(reply);

        verifyNoInteractions(evolution, repository, self);
    }
}
