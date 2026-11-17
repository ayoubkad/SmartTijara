package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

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
                        UUID.randomUUID(), "phone", "name", "msg", "USER", "msgId", "AI_HANDLING", 0, 0, Instant.now(),
                        "WHATSAPP", null, null, null, null, null
                ));

        ResponseEntity<ConversationDTOs.ConversationSummary> response = controller.upsert(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
    }

    @Test
    void upsertReturns204WhenSellerWasDeleted() {
        ConversationService conversationService = mock(ConversationService.class);
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ConversationInternalController controller = new ConversationInternalController(conversationService, redisTemplate);

        UUID sellerId = UUID.randomUUID();
        ConversationDTOs.ConversationUpsertRequest request = new ConversationDTOs.ConversationUpsertRequest(
                sellerId, "phone", "name", "msg", "USER", "AI_HANDLING", 0, false, "msgId", Instant.now()
        );

        when(conversationService.upsert(any(), any(), any(), any(), any(), any(), anyInt(), any(Boolean.class), any(), any()))
                .thenThrow(new SellerDeletedException(sellerId));

        ResponseEntity<ConversationDTOs.ConversationSummary> response = controller.upsert(request);

        // 204 No Content — AI service will NOT retry
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        // Cache invalidation should NOT be called (nothing changed)
        verify(redisTemplate, never()).delete(anyString());
    }
}
