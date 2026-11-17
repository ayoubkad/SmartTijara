package com.smarttijara.conversation;

import com.smarttijara.notification.SellerNotificationDTOs.UrgentEscalationAlert;
import com.smarttijara.notification.SellerNotificationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequiredArgsConstructor
public class ConversationInternalController {

    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v6:";

    private final ConversationService conversationService;
    private final org.springframework.data.redis.core.StringRedisTemplate redisTemplate;
    private SellerNotificationService sellerNotificationService;

    @Autowired(required = false)
    public void setSellerNotificationService(SellerNotificationService sellerNotificationService) {
        this.sellerNotificationService = sellerNotificationService;
    }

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
        maybeNotifyEscalation(request, summary);
        return ResponseEntity.ok(summary);
    }

    private void maybeNotifyEscalation(
            ConversationDTOs.ConversationUpsertRequest request,
            ConversationDTOs.ConversationSummary summary) {
        if (sellerNotificationService == null || summary == null) {
            return;
        }
        if (!MessageClassifier.REQUIRES_ATTENTION.equalsIgnoreCase(request.status())) {
            return;
        }
        if (!MessageClassifier.REQUIRES_ATTENTION.equals(summary.status())) {
            return;
        }
        sellerNotificationService.recordUrgentEscalation(new UrgentEscalationAlert(
                request.sellerId(),
                summary.id(),
                summary.customerName(),
                request.customerPhone(),
                summary.channel(),
                "GENERAL",
                request.lastMessage()
        ));
    }

    private void invalidateDashboardOverviewCache(java.util.UUID sellerId) {
        try {
            redisTemplate.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        } catch (Exception exception) {
            log.warn("Failed to invalidate dashboard overview cache after upsert sellerId={} error={}",
                    sellerId, exception.getMessage());
        }
    }
}
