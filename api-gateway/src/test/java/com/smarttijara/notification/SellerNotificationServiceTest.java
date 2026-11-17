package com.smarttijara.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smarttijara.notification.SellerNotificationDTOs.LowStockAlert;
import com.smarttijara.notification.SellerNotificationDTOs.UrgentEscalationAlert;
import com.smarttijara.order.Order;
import com.smarttijara.order.OrderItem;
import com.smarttijara.order.OrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class SellerNotificationServiceTest {

    private final SellerNotificationRepository repository = mock(SellerNotificationRepository.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("rawtypes")
    private final StreamOperations streamOperations = mock(StreamOperations.class);
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    private SellerNotificationService service;
    private UUID sellerId;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        sellerId = UUID.randomUUID();
        when(redis.opsForStream()).thenReturn(streamOperations);
        when(streamOperations.add(anyString(), anyMap())).thenReturn(RecordId.of("1-0"));
        when(repository.save(any(SellerNotification.class))).thenAnswer(inv -> {
            SellerNotification n = inv.getArgument(0);
            if (n.getId() == null) {
                n.setId(UUID.randomUUID());
            }
            return n;
        });
        service = new SellerNotificationService(
                repository, new SellerNotificationPublisher(redis, mapper), mapper);
    }

    @Test
    void recordOrderConfirmedFormatsRichSummaryAndPublishesSse() {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber(42L);
        order.setSellerId(sellerId);
        order.setDeliveryName("Salma Benali");
        order.setTotalAmount(new BigDecimal("450.00"));
        order.setCurrency("MAD");
        order.setStatus(OrderStatus.CONFIRMED);
        OrderItem item = new OrderItem();
        item.setProductName("Montre Connectée");
        item.setQuantity(2);
        order.setItems(List.of(item));

        var summary = service.recordOrderConfirmed(order, "WHATSAPP");

        assertThat(summary.type()).isEqualTo(SellerNotificationType.ORDER_CONFIRMED);
        assertThat(summary.title()).contains("#CMD-000042");
        assertThat(summary.body()).contains("Salma Benali", "Montre Connectée ×2", "450 MAD");
        assertThat(summary.channel()).isEqualTo("WHATSAPP");
        assertThat(summary.isRead()).isFalse();
        assertThat(summary.metadata()).containsEntry("orderNumber", "#CMD-000042");
        verify(streamOperations).add(anyString(), anyMap());
        verify(redis).convertAndSend(anyString(), anyString());
    }

    @Test
    void recordLowStockDistinguishesOutOfStockFromLowStock() {
        UUID productId = UUID.randomUUID();
        var low = service.recordLowStockAlert(new LowStockAlert(sellerId, productId, "Sérum Argan", 3, 5));
        var empty = service.recordLowStockAlert(new LowStockAlert(sellerId, productId, "Sérum Argan", 0, 5));

        assertThat(low.type()).isEqualTo(SellerNotificationType.LOW_STOCK);
        assertThat(low.title()).contains("مخزون منخفض", "Sérum Argan");
        assertThat(low.body()).contains("3");
        assertThat(empty.title()).contains("نفاد المخزون");
        assertThat(empty.body()).contains("0");
    }

    @Test
    void recordUrgentEscalationDeduplicatesUnreadAlertsForSameConversation() {
        UUID conversationId = UUID.randomUUID();
        var alert = new UrgentEscalationAlert(
                sellerId, conversationId, "Karim", "212600000001", "WHATSAPP", "COMPLAINT", "مشكل في التوصيل");
        when(repository.existsBySellerIdAndTypeAndReferenceIdAndReadFalse(
                sellerId, SellerNotificationType.URGENT_ESCALATION, conversationId.toString()))
                .thenReturn(false, true);

        assertThat(service.recordUrgentEscalation(alert)).isNotNull();
        assertThat(service.recordUrgentEscalation(alert)).isNull();
        verify(repository).save(any(SellerNotification.class));
    }

    @Test
    void listAndReadOperationsEnforceSellerIsolation() {
        UUID notificationId = UUID.randomUUID();
        SellerNotification row = new SellerNotification();
        row.setId(notificationId);
        row.setSellerId(sellerId);
        row.setType(SellerNotificationType.ORDER_CONFIRMED);
        row.setTitle("طلبية مؤكدة #CMD-000001");
        row.setBody("Ayoub · 100 MAD");
        row.setCreatedAt(Instant.now());

        when(repository.findBySellerIdOrderByCreatedAtDescIdDesc(sellerId, PageRequest.of(0, 30)))
                .thenReturn(List.of(row));
        when(repository.countBySellerIdAndReadFalse(sellerId)).thenReturn(1L, 0L);

        var list = service.listRecent(sellerId, 30);
        assertThat(list.unreadCount()).isEqualTo(1L);
        assertThat(list.notifications()).hasSize(1);

        when(repository.findBySellerIdAndId(sellerId, notificationId)).thenReturn(Optional.of(row));
        var readRes = service.markAsRead(sellerId, notificationId);
        assertThat(readRes.notification().isRead()).isTrue();
        assertThat(readRes.unreadCount()).isZero();
        verify(repository).markReadBySellerIdAndId(sellerId, notificationId);

        UUID foreignSeller = UUID.randomUUID();
        when(repository.findBySellerIdAndId(foreignSeller, notificationId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.markAsRead(foreignSeller, notificationId))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.NOT_FOUND));
        verify(repository, never()).markReadBySellerIdAndId(foreignSeller, notificationId);
    }

    @Test
    void markAllAsReadUpdatesAllAndReturnsZeroUnread() {
        when(repository.markAllReadBySellerId(sellerId)).thenReturn(4);
        var res = service.markAllAsRead(sellerId);

        assertThat(res.updatedCount()).isEqualTo(4);
        assertThat(res.unreadCount()).isZero();
        verify(redis).convertAndSend(anyString(), anyString());
    }
}
