package com.smarttijara.notification;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class SellerNotificationDTOs {

    private SellerNotificationDTOs() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record NotificationSummary(
            UUID id,
            SellerNotificationType type,
            String title,
            String body,
            String referenceId,
            String channel,
            Map<String, Object> metadata,
            @JsonProperty("isRead") boolean isRead,
            Instant createdAt
    ) {
    }

    public record NotificationsListResponse(
            List<NotificationSummary> notifications,
            long unreadCount
    ) {
    }

    public record NotificationReadResponse(
            NotificationSummary notification,
            long unreadCount
    ) {
    }

    public record MarkAllReadResponse(
            int updatedCount,
            long unreadCount
    ) {
    }

    public record UrgentEscalationAlert(
            UUID sellerId,
            UUID conversationId,
            String customerName,
            String customerPhone,
            String channel,
            String motif,
            String reason
    ) {
    }

    public record LowStockAlert(
            UUID sellerId,
            UUID productId,
            String productName,
            int remainingStock,
            int threshold
    ) {
    }
}
