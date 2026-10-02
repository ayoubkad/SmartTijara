package com.smarttijara.conversation;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequiredArgsConstructor
public class ConversationInternalController {

    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v5:";

    private final ConversationService conversationService;
    private final org.springframework.data.redis.core.StringRedisTemplate redisTemplate;

    @PutMapping("/api/internal/conversations/upsert")
    public ResponseEntity<ConversationDTOs.ConversationSummary> upsert(
            @Valid @RequestBody ConversationDTOs.ConversationUpsertRequest request
    ) {
        ConversationDTOs.ConversationSummary summary;
        try {
            summary = conversationService.upsert(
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
        } catch (SellerDeletedException ex) {
            // Return 204 so the AI service does NOT retry — the seller is gone.
            log.info("Upsert skipped: seller was deleted sellerId={}", ex.getSellerId());
            return ResponseEntity.noContent().build();
        }
        invalidateDashboardOverviewCache(request.sellerId());
        return ResponseEntity.ok(summary);
    }

    private void invalidateDashboardOverviewCache(java.util.UUID sellerId) {
        try {
            redisTemplate.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        } catch (Exception exception) {
            log.warn("Failed to invalidate dashboard overview cache after upsert sellerId={} errorType={}",
                    sellerId, exception.getClass().getSimpleName());
        }
    }
}
