package com.smarttijara.webhook;

import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.conversation.ConversationService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

class LiveChatCustomerMessageTest {
    @Test
    void rawAiResponseIsSanitizedBeforeItBecomesVisibleInLiveChatHistory() {
        UUID sellerId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        AiServiceClient ai = mock(AiServiceClient.class);
        ConversationService conversations = mock(ConversationService.class);
        SellerRepository sellers = mock(SellerRepository.class);
        when(sellers.findById(sellerId)).thenReturn(Optional.empty());
        when(ai.chat(any())).thenReturn(new AiModels.ChatResponse(
                "Votre commande CMD-000069 est confirmée.", conversationId.toString(), List.of()));
        LiveChatDebouncer debouncer = new LiveChatDebouncer(mock(StringRedisTemplate.class),
                new ObjectMapper(), ai, conversations, sellers, mock(ThreadPoolTaskExecutor.class),
                mock(ScheduledExecutorService.class));

        ReflectionTestUtils.invokeMethod(debouncer, "triggerAiInference", sellerId,
                "212600000000", "Confirmez ma commande", conversationId, "source-1");

        verify(conversations).recordAiReply(sellerId, "212600000000", "Votre commande est confirmée.");
    }
}
