package com.smarttijara.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.notification.SellerNotificationDTOs.LowStockAlert;
import com.smarttijara.notification.SellerNotificationDTOs.MarkAllReadResponse;
import com.smarttijara.notification.SellerNotificationDTOs.NotificationReadResponse;
import com.smarttijara.notification.SellerNotificationDTOs.NotificationSummary;
import com.smarttijara.notification.SellerNotificationDTOs.NotificationsListResponse;
import com.smarttijara.notification.SellerNotificationDTOs.UrgentEscalationAlert;
import com.smarttijara.order.Order;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
@RequiredArgsConstructor
public class SellerNotificationService {

    private static final int DEFAULT_LIMIT = 30;
    private static final int MAX_LIMIT = 50;

    private final SellerNotificationRepository repository;
    private final SellerNotificationPublisher publisher;
    private final ObjectMapper objectMapper;

    @Transactional
    public NotificationSummary recordOrderConfirmed(Order order, @Nullable String conversationChannel) {
        if (!isValidOrder(order)) {
            return null;
        }
        SellerNotification entity = SellerNotificationFactory.forOrderConfirmed(
                order, conversationChannel, objectMapper);
        return saveAndPublish(entity);
    }

    @Transactional
    public NotificationSummary recordLowStockAlert(LowStockAlert alert) {
        if (!isValidLowStock(alert)) {
            return null;
        }
        SellerNotification entity = SellerNotificationFactory.forLowStock(alert, objectMapper);
        return saveAndPublish(entity);
    }

    private static boolean isValidOrder(Order order) {
        return order != null && order.getSellerId() != null && order.getId() != null;
    }

    private static boolean isValidLowStock(LowStockAlert alert) {
        return alert != null && alert.sellerId() != null && alert.productId() != null;
    }

    @Transactional
    public NotificationSummary recordUrgentEscalation(UrgentEscalationAlert alert) {
        if (alert == null || alert.sellerId() == null) {
            return null;
        }
        if (isDuplicateUnreadEscalation(alert)) {
            return null;
        }
        SellerNotification entity = SellerNotificationFactory.forUrgentEscalation(alert, objectMapper);
        return saveAndPublish(entity);
    }

    @Transactional(readOnly = true)
    public NotificationsListResponse listRecent(UUID sellerId, int limit) {
        int safeLimit = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        List<NotificationSummary> summaries = repository
                .findBySellerIdOrderByCreatedAtDescIdDesc(sellerId, PageRequest.of(0, safeLimit))
                .stream()
                .map(entity -> SellerNotificationFactory.toSummary(entity, objectMapper))
                .toList();
        long unreadCount = repository.countBySellerIdAndReadFalse(sellerId);
        return new NotificationsListResponse(summaries, unreadCount);
    }

    @Transactional
    public NotificationReadResponse markAsRead(UUID sellerId, UUID notificationId) {
        SellerNotification existing = repository.findBySellerIdAndId(sellerId, notificationId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Notification not found for current seller."));
        if (!existing.isRead()) {
            repository.markReadBySellerIdAndId(sellerId, notificationId);
            existing.setRead(true);
        }
        long unreadCount = repository.countBySellerIdAndReadFalse(sellerId);
        NotificationSummary summary = SellerNotificationFactory.toSummary(existing, objectMapper);
        publisher.publishStateSyncAfterCommit(sellerId, "notification.updated", Map.of(
                "id", notificationId.toString(),
                "isRead", true,
                "unreadCount", unreadCount));
        return new NotificationReadResponse(summary, unreadCount);
    }

    @Transactional
    public MarkAllReadResponse markAllAsRead(UUID sellerId) {
        int updated = repository.markAllReadBySellerId(sellerId);
        publisher.publishStateSyncAfterCommit(sellerId, "notifications.read-all", Map.of(
                "updatedCount", updated,
                "unreadCount", 0));
        return new MarkAllReadResponse(updated, 0L);
    }

    private boolean isDuplicateUnreadEscalation(UrgentEscalationAlert alert) {
        if (alert.conversationId() == null) {
            return false;
        }
        return repository.existsBySellerIdAndTypeAndReferenceIdAndReadFalse(
                alert.sellerId(),
                SellerNotificationType.URGENT_ESCALATION,
                alert.conversationId().toString());
    }

    private NotificationSummary saveAndPublish(SellerNotification entity) {
        SellerNotification saved = repository.save(entity);
        NotificationSummary summary = SellerNotificationFactory.toSummary(saved, objectMapper);
        publisher.publishCreatedAfterCommit(saved.getSellerId(), summary);
        return summary;
    }
}
