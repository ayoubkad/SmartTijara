package com.smarttijara.conversation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class ConversationInternalControllerTest {

    @Test
    void upsertInvalidatesDashboardCache() {
        ConversationService conversationService = mock(ConversationService.class);
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ConversationInternalController controller = new ConversationInternalController(conversationService, redisTemplate);

        UUID sellerId = UUID.randomUUID();
        ConversationDTOs.ConversationUpsertRequest request = new ConversationDTOs.ConversationUpsertRequest(
                sellerId, "phone", "name", "msg", "USER", "AI_HANDLING", 0, false, "msgId", Instant.now()
        );

        when(conversationService.upsert(any(), any(), any(), any(), any(), any(), anyInt(), any(Boolean.class), any(), any()))
                .thenReturn(new ConversationDTOs.ConversationSummary(
                        UUID.randomUUID(), "phone", "name", "msg", "USER", "msgId", "AI_HANDLING", 0, 0, Instant.now()
                ));

        controller.upsert(request);

        verify(redisTemplate).delete("smarttijara:dashboard:overview:" + sellerId);
    }
}
