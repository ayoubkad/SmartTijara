package com.smarttijara.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.auth.SellerRepository;
import com.smarttijara.conversation.ConversationDTOs;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.product.Product;
import com.smarttijara.product.ProductRepository;
import com.smarttijara.webhook.EvolutionApiService;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class OrderIdentityTest {

    @Mock private OrderRepository orderRepository;
    @Mock private OrderItemRepository orderItemRepository;
    @Mock private ProductRepository productRepository;
    @Mock private SellerRepository sellerRepository;
    @Mock private ConversationRepository conversationRepository;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private EvolutionApiService evolutionApiService;
    @Mock private WhatsAppPurchaseService whatsAppPurchases;

    private OrderService orderService;
    private UUID sellerId;
    private UUID conversationId;
    private UUID productId;
    private Conversation conversation;

    @BeforeEach
    void setUp() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);

        orderService = new OrderService(
                orderRepository,
                orderItemRepository,
                productRepository,
                sellerRepository,
                conversationRepository,
                redisTemplate,
                evolutionApiService
        );
        orderService.setWhatsAppPurchases(whatsAppPurchases);
        lenient().when(whatsAppPurchases.authorize(any())).thenAnswer(invocation -> invocation.getArgument(0));
        sellerId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        productId = UUID.randomUUID();

        conversation = new Conversation();
        conversation.setId(conversationId);
        conversation.setSellerId(sellerId);
        conversation.setCustomerName("WhatsApp Buyer");
        conversation.setCustomerPhone("212653219700");
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void aiOrderUsesConversationCustomerWhileKeepingDifferentDeliveryRecipient() {
        arrangeSuccessfulCreation("Ayoub Kadoui", "212656348956", "identity-1");

        OrderDTOs.OrderResponse response = orderService.createOrder(aiRequest(
                conversationId, "identity-1", "Ayoub Kadoui", "0656348956"));

        assertThat(response.conversationId()).isEqualTo(conversationId);
        assertThat(response.deliveryName()).isEqualTo("Ayoub Kadoui");
        assertThat(response.deliveryPhone()).isEqualTo("212656348956");
        assertThat(ConversationDTOs.ConversationSummary.fromEntity(conversation, 0).customerPhone())
                .isEqualTo("212653219700");
        verify(conversationRepository).findBySellerIdAndId(sellerId, conversationId);
        verify(conversationRepository, never()).findBySellerIdAndCustomerPhone(any(), any());
        verify(conversationRepository, never()).save(any());
        verify(orderItemRepository).save(any(OrderItem.class));
        verify(productRepository).decrementStockAtomically(eq(productId), eq(sellerId), eq(1), any());
    }

    @Test
    void sameNumberCanServeBothRolesWithoutChangingConversationIdentity() {
        arrangeSuccessfulCreation("Same Recipient", "212653219700", "identity-same-phone");

        OrderDTOs.OrderResponse response = orderService.createOrder(aiRequest(
                conversationId, "identity-same-phone", "Same Recipient", "0653219700"));

        assertThat(response.deliveryPhone()).isEqualTo(conversation.getCustomerPhone());
        assertThat(response.conversationId()).isEqualTo(conversationId);
        verify(conversationRepository, never()).save(any());
    }

    @Test
    void merchantOrderApiKeepsTechnicalReferenceAndExistingDeliveryPhone() throws Exception {
        Order order = savedOrder("Delivery Recipient", "212712345678");
        order.setOrderNumber(69L);
        var json = new ObjectMapper().findAndRegisterModules().valueToTree(OrderDTOs.OrderResponse.fromEntity(order, false));
        var conversationJson = new ObjectMapper().findAndRegisterModules()
                .valueToTree(ConversationDTOs.ConversationSummary.fromEntity(conversation, 0));

        assertThat(json.path("orderNumber").asText()).isEqualTo("CMD-000069");
        assertThat(json.path("deliveryPhone").asText()).isEqualTo("212712345678");
        assertThat(json.path("conversationId").asText()).isEqualTo(conversationId.toString());
        assertThat(conversationJson.path("customerPhone").asText()).isEqualTo("212653219700");
    }

    @Test
    void sellerOrderAlertDelegatesWithoutChangingItsOperationalReference() {
        arrangeSuccessfulCreation("Delivery Recipient", "212712345678", "identity-seller-alert");
        Order order = savedOrder("Delivery Recipient", "212712345678");
        order.setOrderNumber(69L);
        when(orderRepository.findById(any())).thenReturn(Optional.of(order));
        SellerOrderNotificationService notifications = mock(SellerOrderNotificationService.class);
        orderService.setSellerOrderNotifications(notifications);

        OrderDTOs.OrderResponse response = orderService.createOrder(aiRequest(
                conversationId, "identity-seller-alert", "Delivery Recipient", "0712345678"));

        verify(notifications).queueConfirmed(sellerId, order.getId());
        verifyNoInteractions(evolutionApiService);
        assertThat(response.orderNumber()).isEqualTo("CMD-000069");
    }

    @Test
    void orderEntityNoLongerHasCustomerId() {
        boolean hasCustomerIdField = Arrays.stream(Order.class.getDeclaredFields())
                .map(Field::getName)
                .anyMatch("customerId"::equals);
        assertThat(hasCustomerIdField)
                .as("Order entity must not contain redundant customerId field")
                .isFalse();
    }

    @Test
    void twoOrdersWithDifferentDeliveryPhonesKeepTheSameConversationId() {
        when(conversationRepository.findBySellerIdAndId(sellerId, conversationId))
                .thenReturn(Optional.of(conversation));
        when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        Product product = product();
        when(productRepository.findBySellerIdAndId(sellerId, productId)).thenReturn(Optional.of(product));
        when(orderRepository.insertOrderIfAbsent(any(), eq(sellerId), eq(conversationId), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(productId), eq(sellerId), eq(1), any()))
                .thenReturn(1);
        when(orderRepository.findById(any())).thenReturn(
                Optional.of(savedOrder("Recipient A", "212656348956")),
                Optional.of(savedOrder("Recipient B", "212612345678"))
        );
        when(orderItemRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        OrderDTOs.OrderResponse first = orderService.createOrder(aiRequest(
                conversationId, "identity-2a", "Recipient A", "0656348956"));
        OrderDTOs.OrderResponse second = orderService.createOrder(aiRequest(
                conversationId, "identity-2b", "Recipient B", "0612345678"));

        assertThat(first.conversationId()).isEqualTo(conversationId);
        assertThat(second.conversationId()).isEqualTo(conversationId);
        assertThat(first.deliveryPhone()).isNotEqualTo(second.deliveryPhone());
        assertThat(conversation.getCustomerPhone()).isEqualTo("212653219700");
        verify(conversationRepository, never()).save(any());
    }

    @Test
    void customerOrderHistoryUsesSellerIdAndConversationId() {
        when(conversationRepository.findBySellerIdAndId(sellerId, conversationId))
                .thenReturn(Optional.of(conversation));
        Order order = savedOrder("Ayoub Kadoui", "212656348956");
        when(orderRepository.findBySellerIdAndConversationIdOrderByCreatedAtDesc(sellerId, conversationId))
                .thenReturn(List.of(order));

        List<OrderDTOs.OrderResponse> orders = orderService.listCustomerOrders(sellerId, conversationId);

        assertThat(orders).hasSize(1);
        assertThat(orders.get(0).conversationId()).isEqualTo(conversationId);
        verify(orderRepository).findBySellerIdAndConversationIdOrderByCreatedAtDesc(sellerId, conversationId);
    }

    @Test
    void aiOrderWithoutConversationIdIsRejectedBeforePhoneOrStockResolution() {
        OrderDTOs.CreateOrderRequest request = aiRequest(
                null, "identity-missing-conversation", "Ayoub Kadoui", "0656348956");

        assertThatThrownBy(() -> orderService.createOrder(request))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));

        verify(conversationRepository, never()).findBySellerIdAndCustomerPhone(any(), any());
        verify(orderRepository, never()).insertOrderIfAbsent(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void sellerCannotCreateOrderFromAnotherSellersConversation() {
        UUID foreignConversationId = UUID.randomUUID();
        when(conversationRepository.findBySellerIdAndId(sellerId, foreignConversationId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.createOrder(aiRequest(
                foreignConversationId, "identity-cross-tenant", "Recipient", "0612345678")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode())
                        .isEqualTo(HttpStatus.NOT_FOUND));

        verify(conversationRepository).findBySellerIdAndId(sellerId, foreignConversationId);
        verify(orderRepository, never()).insertOrderIfAbsent(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void migrationBackfillsOnlyFromSellerScopedConversationAndNeverFromPhone() throws Exception {
        try (var stream = getClass().getResourceAsStream(
                "/db/migration/V28__separate_order_buyer_and_delivery_identity.sql")) {
            assertThat(stream).isNotNull();
            String sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);

            assertThat(sql).contains("RENAME COLUMN customer_name TO delivery_name");
            assertThat(sql).contains("RENAME COLUMN customer_phone TO delivery_phone");
            assertThat(sql).contains("o.conversation_id = c.id");
            assertThat(sql).contains("o.seller_id = c.seller_id");
            assertThat(sql).doesNotContain("normalize_moroccan_phone(delivery_phone)");
            assertThat(sql).doesNotContain("delivery_phone = c.customer_phone");
        }
    }

    @Test
    void v29MigrationDropsCustomerIdAndFkAndPreservesConversationId() throws Exception {
        try (var stream = getClass().getResourceAsStream(
                "/db/migration/V29__remove_redundant_order_customer_id.sql")) {
            assertThat(stream).isNotNull();
            String sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);

            assertThat(sql).contains("DROP CONSTRAINT IF EXISTS fk_orders_customer");
            assertThat(sql).contains("DROP INDEX IF EXISTS idx_orders_seller_customer_id");
            assertThat(sql).contains("DROP COLUMN IF EXISTS customer_id");
        }
    }

    private void arrangeSuccessfulCreation(String deliveryName, String deliveryPhone, String idempotencyKey) {
        when(conversationRepository.findBySellerIdAndId(sellerId, conversationId))
                .thenReturn(Optional.of(conversation));
        when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        Product product = product();
        when(productRepository.findBySellerIdAndId(sellerId, productId)).thenReturn(Optional.of(product));
        when(orderRepository.insertOrderIfAbsent(
                any(), eq(sellerId), eq(conversationId), eq(idempotencyKey), eq(deliveryName), eq(deliveryPhone),
                eq("Oued Zem"), eq("Old Mosque"), eq("MAD"), any(), any(), any(), eq("CONFIRMED"), any(), any()))
                .thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(productId), eq(sellerId), eq(1), any()))
                .thenReturn(1);
        when(orderRepository.findById(any())).thenReturn(Optional.of(savedOrder(deliveryName, deliveryPhone)));
        when(orderItemRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private Product product() {
        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);
        product.setName("Laptop");
        product.setPrice(new BigDecimal("6500.00"));
        product.setStockQuantity(5);
        return product;
    }

    private Order savedOrder(String deliveryName, String deliveryPhone) {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setSellerId(sellerId);
        order.setConversationId(conversationId);
        order.setDeliveryName(deliveryName);
        order.setDeliveryPhone(deliveryPhone);
        order.setShippingCity("Oued Zem");
        order.setShippingAddress("Old Mosque");
        order.setSubtotalAmount(new BigDecimal("6500.00"));
        order.setDiscountAmount(BigDecimal.ZERO);
        order.setTotalAmount(new BigDecimal("6500.00"));
        order.setStatus(OrderStatus.CONFIRMED);
        order.setCreatedAt(Instant.now());
        return order;
    }

    @Test
    void orderCreationEvictsDashboardOverviewCache() {
        arrangeSuccessfulCreation("Ayoub Kadoui", "212656348956", "identity-cache-1");

        orderService.createOrder(aiRequest(
                conversationId, "identity-cache-1", "Ayoub Kadoui", "0656348956"));

        verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
    }

    @Test
    void orderStatusUpdateEvictsDashboardOverviewCache() {
        UUID orderId = UUID.randomUUID();
        Order order = savedOrder("Ayoub Kadoui", "212656348956");
        order.setId(orderId);
        when(orderRepository.lockBySellerIdAndId(sellerId, orderId)).thenReturn(Optional.of(order));
        when(orderItemRepository.findByOrderId(orderId)).thenReturn(List.of());

        orderService.updateOrderStatus(sellerId, orderId, OrderStatus.CANCELLED);

        verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
    }

    @Test
    void orderCreationRollbackDoesNotEvictCacheOrPublishEvent() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            when(conversationRepository.findBySellerIdAndId(sellerId, conversationId))
                    .thenReturn(Optional.of(conversation));
            when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
            when(productRepository.findBySellerIdAndId(sellerId, productId))
                    .thenReturn(Optional.of(product()));
            when(orderRepository.insertOrderIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(1);
            when(productRepository.decrementStockAtomically(eq(productId), eq(sellerId), eq(1), any()))
                    .thenReturn(1);
            when(orderRepository.findById(any())).thenReturn(Optional.of(savedOrder("Ayoub", "212656348956")));
            when(orderItemRepository.save(any())).thenThrow(new RuntimeException("Simulated DB Failure"));

            assertThatThrownBy(() -> orderService.createOrder(aiRequest(
                    conversationId, "rollback-idemp-1", "Ayoub", "0656348956")))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("Simulated DB Failure");

            verify(redisTemplate, never()).delete(any(String.class));
            verify(redisTemplate, never()).convertAndSend(any(String.class), any(String.class));
        } finally {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.clearSynchronization();
            }
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void orderStatusUpdateRollbackDoesNotEvictCacheOrPublishEvent() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            UUID orderId = UUID.randomUUID();
            Order order = savedOrder("Ayoub", "212656348956");
            order.setId(orderId);
            when(orderRepository.lockBySellerIdAndId(sellerId, orderId)).thenReturn(Optional.of(order));
            when(orderItemRepository.findByOrderId(orderId)).thenThrow(new RuntimeException("DB Connection Reset"));

            assertThatThrownBy(() -> orderService.updateOrderStatus(sellerId, orderId, OrderStatus.CANCELLED))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("DB Connection Reset");

            verify(redisTemplate, never()).delete(any(String.class));
            verify(redisTemplate, never()).convertAndSend(any(String.class), any(String.class));
        } finally {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.clearSynchronization();
            }
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void orderCreationCommittedExecutesAfterCommitHooks() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            arrangeSuccessfulCreation("Ayoub Kadoui", "212656348956", "identity-commit-1");

            orderService.createOrder(aiRequest(
                    conversationId, "identity-commit-1", "Ayoub Kadoui", "0656348956"));

            // Before commit, afterCommit hooks must not have executed
            verify(redisTemplate, never()).delete(any(String.class));

            // Simulate Spring's successful transaction commit
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCommit();
            }

            // Strictly after commit, cache eviction and event publication occur
            verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
            verify(redisTemplate).convertAndSend(eq("inbox:pub:" + sellerId), any(String.class));
        } finally {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.clearSynchronization();
            }
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    private OrderDTOs.CreateOrderRequest aiRequest(
        UUID requestedConversationId,
        String idempotencyKey,
        String deliveryName,
        String deliveryPhone
    ) {
        return new OrderDTOs.CreateOrderRequest(
                sellerId,
                requestedConversationId,
                idempotencyKey,
                deliveryName,
                deliveryPhone,
                null,
                "Oued Zem",
                "Old Mosque",
                productId,
                "Laptop",
                1,
                new BigDecimal("6500.00"),
                null,
                "AI"
        );
    }
}
