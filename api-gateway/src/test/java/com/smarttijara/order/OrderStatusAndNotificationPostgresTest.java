package com.smarttijara.order;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.MessageClassifier;
import com.smarttijara.notification.SellerNotificationRepository;
import com.smarttijara.notification.SellerNotificationService;
import com.smarttijara.notification.SellerNotificationType;
import com.smarttijara.webhook.EvolutionApiService;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "smarttijara.orders.seller-notifications.automatic-dispatch=false"
})
@Testcontainers
@ActiveProfiles("test")
class OrderStatusAndNotificationPostgresTest {

    @Container
    static final PostgreSQLContainer<?> postgres = create();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired private OrderService orderService;
    @Autowired private ConversationService conversationService;
    @Autowired private SellerNotificationService notificationService;
    @Autowired private SellerNotificationRepository notificationRepository;
    @Autowired private JdbcTemplate jdbc;

    @MockBean private EvolutionApiService evolutionApiService;
    @MockBean private StringRedisTemplate redis;

    private UUID sellerId;
    private UUID otherSellerId;
    private UUID conversationId;
    private UUID productId;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void seed() {
        sellerId = UUID.randomUUID();
        otherSellerId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        productId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO sellers(id, name, email, password, personal_phone, created_at, updated_at)
                VALUES (?, 'Test Merchant', ?, 'hash', '212600000001', now(), now()),
                       (?, 'Foreign Merchant', ?, 'hash', '212600000099', now(), now())
                """, sellerId, sellerId + "@test.local", otherSellerId, otherSellerId + "@test.local");

        jdbc.update("""
                INSERT INTO conversations(id, seller_id, customer_phone, customer_name, status, priority_score, last_activity, created_at, updated_at)
                VALUES (?, ?, '212658957078', 'Salma', 'HOT_LEAD', 20, now(), now(), now())
                """, conversationId, sellerId);

        jdbc.update("""
                INSERT INTO products(id, seller_id, name, description, price, category, stock_quantity, created_at, updated_at)
                VALUES (?, ?, 'Coffret Cadeau', 'Test', 250.00, 'Gifts', 6, now(), now())
                """, productId, sellerId);

        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
    }

    @AfterEach
    void cleanup() {
        jdbc.update("DELETE FROM orders WHERE seller_id IN (?, ?)", sellerId, otherSellerId);
        jdbc.update("DELETE FROM conversations WHERE seller_id IN (?, ?)", sellerId, otherSellerId);
        jdbc.update("DELETE FROM products WHERE seller_id IN (?, ?)", sellerId, otherSellerId);
        jdbc.update("DELETE FROM sellers WHERE id IN (?, ?)", sellerId, otherSellerId);
    }

    @Test
    void confirmedOrderTransitionsHotLeadToOrderConfirmedAndPersistsOrderAndLowStockNotifications() {
        var req = new OrderDTOs.CreateOrderRequest(
                sellerId, conversationId, "order-status-notif-1", "Salma", "0658957078",
                "Casablanca", "Maarif", productId, "Coffret Cadeau", 2, new BigDecimal("250.00"));

        var created = orderService.createOrder(req);

        // 1. Conversation transitioned from HOT_LEAD -> ORDER_CONFIRMED
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id = ?", String.class, conversationId))
                .isEqualTo(MessageClassifier.ORDER_CONFIRMED);
        assertThat(jdbc.queryForObject("SELECT priority_score FROM conversations WHERE id = ?", Integer.class, conversationId))
                .isZero();
        assertThat(conversationService.counts(sellerId).orderConfirmed()).isEqualTo(1L);
        assertThat(conversationService.counts(sellerId).hotLead()).isZero();

        // 2. Subsequent routine message (even with HOT_LEAD keywords) does NOT regress ORDER_CONFIRMED
        var followUp = conversationService.upsert(
                sellerId, "212658957078", "Salma", "شحال وقت التوصيل؟", "CUSTOMER",
                MessageClassifier.HOT_LEAD, 20, false, "msg-followup-1", Instant.now());
        assertThat(followUp.status()).isEqualTo(MessageClassifier.ORDER_CONFIRMED);
        assertThat(followUp.priorityScore()).isZero();

        // 3. Persistent seller notifications created for both ORDER_CONFIRMED and LOW_STOCK (6 - 2 = 4 <= 5)
        var list = notificationService.listRecent(sellerId, 30);
        assertThat(list.unreadCount()).isEqualTo(2L);
        assertThat(list.notifications()).extracting(n -> n.type())
                .containsExactlyInAnyOrder(SellerNotificationType.ORDER_CONFIRMED, SellerNotificationType.LOW_STOCK);

        var orderNotif = list.notifications().stream()
                .filter(n -> n.type() == SellerNotificationType.ORDER_CONFIRMED)
                .findFirst().orElseThrow();
        assertThat(orderNotif.title()).contains("#" + created.orderNumber());
        assertThat(orderNotif.body()).contains("Salma", "Coffret Cadeau", "500 MAD");
        assertThat(orderNotif.referenceId()).isEqualTo(created.id().toString());

        // 4. Duplicate idempotency retry does NOT create duplicate notifications
        var retry = orderService.createOrder(req);
        assertThat(retry.duplicate()).isTrue();
        assertThat(notificationRepository.countBySellerIdAndReadFalse(sellerId)).isEqualTo(2L);

        // 5. Cross-tenant markAsRead fails with 404
        assertThatThrownBy(() -> notificationService.markAsRead(otherSellerId, orderNotif.id()))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.NOT_FOUND));
        assertThat(notificationService.markAsRead(sellerId, orderNotif.id()).unreadCount()).isEqualTo(1L);
        assertThat(notificationService.markAllAsRead(sellerId).unreadCount()).isZero();
    }

    @Test
    void stockFailureRollsBackOrderStatusAndNotificationsAtomically() {
        var req = new OrderDTOs.CreateOrderRequest(
                sellerId, conversationId, "order-rollback-1", "Salma", "0658957078",
                "Casablanca", "Maarif", productId, "Coffret Cadeau", 99, new BigDecimal("250.00"));

        assertThatThrownBy(() -> orderService.createOrder(req)).isInstanceOf(InsufficientStockException.class);

        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id = ?", String.class, conversationId))
                .isEqualTo(MessageClassifier.HOT_LEAD);
        assertThat(notificationRepository.countBySellerIdAndReadFalse(sellerId)).isZero();
    }
}
