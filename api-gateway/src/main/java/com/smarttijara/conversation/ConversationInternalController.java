package com.smarttijara.conversation;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class ConversationInternalController {

    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:";

    private final ConversationService conversationService;
    private final org.springframework.data.redis.core.StringRedisTemplate redisTemplate;

    @PutMapping("/api/internal/conversations/upsert")
    public ConversationDTOs.ConversationSummary upsert(
            @Valid @RequestBody ConversationDTOs.ConversationUpsertRequest request
    ) {
        ConversationDTOs.ConversationSummary summary = conversationService.upsert(
                request.sellerId(),
                request.customerPhone(),
                request.customerName(),
                request.lastMessage(),
                request.lastMessageRole(),
                request.status(),
                request.priorityDelta(),
                request.recordHistory(),
                request.messageId(),
                request.createdAt()
        );
        invalidateDashboardOverviewCache(request.sellerId());
        return summary;
    }

    private void invalidateDashboardOverviewCache(java.util.UUID sellerId) {
        try {
            redisTemplate.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        } catch (Exception exception) {
            // Non-blocking log
        }
    }
}
