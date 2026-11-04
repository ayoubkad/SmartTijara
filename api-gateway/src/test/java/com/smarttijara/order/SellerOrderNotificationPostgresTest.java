package com.smarttijara.order;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.smarttijara.webhook.EvolutionApiService;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;
import org.slf4j.LoggerFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "smarttijara.orders.seller-notifications.automatic-dispatch=false"
})
@Testcontainers
@ActiveProfiles("test")
class SellerOrderNotificationPostgresTest {
    @Container static final PostgreSQLContainer<?> postgres = com.smarttijara.testsupport.PgVectorPostgresContainer.create();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }
    @Autowired OrderService orders;
    @Autowired WhatsAppPurchaseService purchases;
    @Autowired SellerOrderNotificationService notifications;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @MockBean EvolutionApiService transport;
    @MockBean StringRedisTemplate redis;
    UUID seller, conversation, product;
    final String sellerPhone = "212600000001";
    final String businessPhone = "212600000002";
    final String participant = "17841400000123456";

    @BeforeEach @SuppressWarnings("unchecked") void seed() {
        seller = UUID.randomUUID(); conversation = UUID.randomUUID(); product = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO sellers(id,name,email,password,personal_phone,whatsapp_status,whatsapp_instance_name,created_at,updated_at)
                VALUES (?,'Notification test seller',?,'synthetic-hash',?,'READY','synthetic-instance',now(),now())
                """, seller, seller + "@example.test", sellerPhone);
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,customer_phone,customer_name,status,priority_score,last_activity,created_at,updated_at)
                VALUES (?,?,'212600000003','Synthetic customer','AI_HANDLING',0,now(),now(),now())
                """, conversation, seller);
        jdbc.update("""
                INSERT INTO products(id,seller_id,name,description,price,category,stock_quantity,created_at,updated_at)
                VALUES (?,?,'Synthetic catalog item','Test product',100.00,'test',20,now(),now())
                """, product, seller);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(transport.getConnectedSenderNumber(any(), anyString())).thenReturn(Optional.of(businessPhone));
        when(transport.sendTextMessageOnce(any(), anyString(), anyString(), anyString())).thenReturn(true);
    }

    @AfterEach void cleanup() {
        jdbc.update("DELETE FROM orders WHERE seller_id=?", seller);
        jdbc.update("DELETE FROM conversations WHERE seller_id=?", seller);
        jdbc.update("DELETE FROM seller_integrations WHERE seller_id=?", seller);
        jdbc.update("DELETE FROM products WHERE seller_id=?", seller);
        jdbc.update("DELETE FROM sellers WHERE id=?", seller);
    }

    @Test void legacyCheckoutAdapterDelegatesToCommittedReservationAndDuplicateNeverResends() {
        var controller = new com.smarttijara.webhook.NotificationController(orders);
        var request = new com.smarttijara.webhook.NotificationController.NotifySellerRequest(seller, "Synthetic buyer",
                "0600000004", "Rabat", "Synthetic address", "Synthetic catalog item", "legacy-committed", 2);
        assertThat(controller.notifySeller(request).getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.OK);
        UUID orderId = jdbc.queryForObject("SELECT id FROM orders WHERE seller_id=? AND idempotency_key=?", UUID.class,
                seller, "legacy-committed");
        assertThat(status(orderId)).isEqualTo("QUEUED");
        verifyNoInteractions(transport);
        notifications.dispatch(seller, orderId);
        controller.notifySeller(request);
        notifications.dispatch(seller, orderId);
        assertThat(status(orderId)).isEqualTo("SENT");
        verify(transport, times(1)).sendTextMessageOnce(any(), anyString(), eq(sellerPhone), anyString());
    }

    @Test void legacyCheckoutStockFailureCannotCommitReservationOrSendNotification() {
        jdbc.update("UPDATE products SET stock_quantity=0 WHERE id=?", product);
        var controller = new com.smarttijara.webhook.NotificationController(orders);
        var request = new com.smarttijara.webhook.NotificationController.NotifySellerRequest(seller, "Synthetic buyer",
                "0600000004", "Rabat", "Synthetic address", "Synthetic catalog item", "legacy-rejected", 1);
        assertThatThrownBy(() -> controller.notifySeller(request)).isInstanceOf(InsufficientStockException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders WHERE seller_id=?", Integer.class, seller)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seller_order_notifications WHERE seller_id=?", Integer.class, seller)).isZero();
        notifications.drainPending();
        verifyNoInteractions(transport);
    }

    @Test void confirmedCreationQueuesAndSendsExactlyOnceToExistingPersonalPhone() {
        OrderDTOs.OrderResponse order = createOrder("one-confirmation");
        assertThat(order.status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(status(order.id())).isEqualTo("QUEUED");
        verifyNoInteractions(transport);
        notifications.dispatch(seller, order.id());
        assertThat(status(order.id())).isEqualTo("SENT");
        assertThat(reason(order.id())).isEqualTo("PROVIDER_ACCEPTED");
        verify(transport).sendTextMessageOnce(eq(seller), eq("synthetic-instance"), eq(sellerPhone),
                argThat(text -> text.contains("Nouvelle commande confirmée") && text.contains("#" + order.orderNumber()) && text.contains("Articles : 2")
                        && text.contains("Total : 200 MAD") && !text.contains(participant)
                        && !text.contains("212600000003") && !text.contains("null")));
        assertConfirmed(order.id());
    }

    @Test void duplicateCreationConfirmationEventAndRestartNeverResend() {
        String key = "deduplicate-confirmation";
        var first = createOrder(key);
        var duplicate = createOrder(key);
        orders.updateOrderStatus(seller, first.id(), OrderStatus.CONFIRMED);
        assertThat(duplicate.id()).isEqualTo(first.id());
        assertThat(duplicate.duplicate()).isTrue();
        notifications.dispatch(seller, first.id());
        notifications.onOrderConfirmed(new OrderConfirmedEvent(seller, first.id()));
        notifications.onOrderConfirmed(new OrderConfirmedEvent(seller, first.id()));
        notifications.dispatch(seller, first.id());
        // A new service instance represents restart with no process-local deduplication state.
        new SellerOrderNotificationService(jdbc, transport, mock(org.springframework.context.ApplicationEventPublisher.class),
                transactionManager, false).drainPending();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seller_order_notifications WHERE order_id=?", Integer.class, first.id())).isEqualTo(1);
        verify(transport, times(1)).sendTextMessageOnce(any(), anyString(), anyString(), anyString());
    }

    @Test void missingPersonalPhoneIsSkippedWithoutUsingCustomerContact() {
        jdbc.update("UPDATE sellers SET personal_phone=NULL WHERE id=?", seller);
        var order = createOrder("missing-personal-phone");
        notifications.dispatch(seller, order.id());
        assertThat(status(order.id())).isEqualTo("SKIPPED");
        assertThat(reason(order.id())).isEqualTo("SELLER_PHONE_MISSING");
        assertConfirmed(order.id());
        verifyNoInteractions(transport);
    }

    @Test void providerTimeoutIsTerminalAndOrderRemainsConfirmed() {
        var order = createOrder("provider-timeout");
        when(transport.sendTextMessageOnce(any(), anyString(), anyString(), anyString()))
                .thenThrow(new ResourceAccessException("Synthetic ambiguous timeout"));
        notifications.dispatch(seller, order.id());
        notifications.dispatch(seller, order.id());
        notifications.drainPending();
        assertThat(status(order.id())).isEqualTo("FAILED");
        assertThat(reason(order.id())).isEqualTo("PROVIDER_DELIVERY_UNKNOWN");
        assertConfirmed(order.id());
        verify(transport, times(1)).sendTextMessageOnce(any(), anyString(), anyString(), anyString());
    }

    @ParameterizedTest @ValueSource(strings = {"INSTAGRAM", "WHATSAPP"})
    void bothCustomerChannelsUseSameSellerNotification(String channel) {
        if ("INSTAGRAM".equals(channel)) {
            makeInstagramConversation();
        }
        var order = createOrder("channel-" + channel);
        notifications.dispatch(seller, order.id());
        assertThat(status(order.id())).isEqualTo("SENT");
        verify(transport, times(1)).sendTextMessageOnce(eq(seller), anyString(), eq(sellerPhone), anyString());
        assertThat(jdbc.queryForObject("SELECT delivery_phone FROM orders WHERE id=?", String.class, order.id())).isEqualTo("212600000004");
        if ("INSTAGRAM".equals(channel)) {
            assertThat(jdbc.queryForObject("SELECT customer_phone FROM conversations WHERE id=?", String.class, conversation)).isNull();
            assertThat(jdbc.queryForObject("SELECT provider_external_id FROM conversations WHERE id=?", String.class, conversation)).isEqualTo(participant);
        }
    }

    @Test void rollbackRemovesReservationAndCannotSend() {
        UUID[] orderId = new UUID[1];
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            var order = createOrder("rolled-back");
            orderId[0] = order.id();
            assertThat(status(order.id())).isEqualTo("QUEUED");
            notifications.dispatch(seller, order.id());
            verifyNoInteractions(transport);
            tx.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders WHERE id=?", Integer.class, orderId[0])).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seller_order_notifications WHERE order_id=?", Integer.class, orderId[0])).isZero();
        notifications.drainPending();
        verifyNoInteractions(transport);
    }

    @Test void committedReservationCanRunButUncommittedReservationCannot() {
        UUID[] orderId = new UUID[1];
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            var order = createOrder("committed");
            orderId[0] = order.id();
            notifications.dispatch(seller, order.id());
            verifyNoInteractions(transport);
        });
        notifications.dispatch(seller, orderId[0]);
        assertThat(status(orderId[0])).isEqualTo("SENT");
        verify(transport, times(1)).sendTextMessageOnce(any(), anyString(), anyString(), anyString());
    }

    @Test void concurrentDuplicateDispatchClaimsOnceBeforeAnyProviderCall() throws Exception {
        var order = createOrder("concurrent-dispatch");
        when(transport.sendTextMessageOnce(any(), anyString(), anyString(), anyString())).thenAnswer(call -> {
            assertThat(status(order.id())).isEqualTo("SENDING");
            return true;
        });
        try (var executor = Executors.newFixedThreadPool(4)) {
            var calls = java.util.stream.IntStream.range(0, 4)
                    .mapToObj(index -> (java.util.concurrent.Callable<Void>) () -> {
                        notifications.dispatch(seller, order.id()); return null;
                    }).toList();
            for (var result : executor.invokeAll(calls)) result.get();
        }
        assertThat(status(order.id())).isEqualTo("SENT");
        verify(transport, times(1)).sendTextMessageOnce(any(), anyString(), anyString(), anyString());
    }

    @Test void sameConnectedBusinessNumberIsSkippedOnce() {
        jdbc.update("UPDATE sellers SET personal_phone=? WHERE id=?", businessPhone, seller);
        var order = createOrder("self-number");
        notifications.dispatch(seller, order.id()); notifications.dispatch(seller, order.id());
        assertThat(status(order.id())).isEqualTo("SKIPPED");
        assertThat(reason(order.id())).isEqualTo("SELF_NUMBER");
        verify(transport, never()).sendTextMessageOnce(any(), anyString(), anyString(), anyString());
        assertConfirmed(order.id());
    }

    @Test void unknownConnectedOwnerIsExplicitlySkipped() {
        when(transport.getConnectedSenderNumber(any(), anyString())).thenReturn(Optional.empty());
        var order = createOrder("unknown-owner"); notifications.dispatch(seller, order.id());
        assertThat(status(order.id())).isEqualTo("SKIPPED");
        assertThat(reason(order.id())).isEqualTo("WHATSAPP_OWNER_UNKNOWN");
        verify(transport, never()).sendTextMessageOnce(any(), anyString(), anyString(), anyString());
    }

    @Test void disconnectedWhatsAppIsSkippedWithoutCallingProvider() {
        jdbc.update("UPDATE sellers SET whatsapp_status='DISCONNECTED' WHERE id=?", seller);
        var order = createOrder("disconnected"); notifications.dispatch(seller, order.id());
        assertThat(reason(order.id())).isEqualTo("WHATSAPP_NOT_CONNECTED");
        assertThat(status(order.id())).isEqualTo("SKIPPED");
        verifyNoInteractions(transport);
        assertConfirmed(order.id());
    }

    @Test void mockTransportNeverPersistsSent() {
        when(transport.isMockDeliveryMode()).thenReturn(true);
        var order = createOrder("mock-mode"); notifications.dispatch(seller, order.id());
        assertThat(status(order.id())).isEqualTo("SKIPPED");
        assertThat(reason(order.id())).isEqualTo("MOCK_PROVIDER");
        verify(transport, never()).sendTextMessageOnce(any(), anyString(), anyString(), anyString());
    }

    @ParameterizedTest @ValueSource(strings = {"SHIPPED", "DELIVERED"})
    void committedConfirmationStillDispatchesOnceAfterShippingOrDeliveryBeforePoll(String laterStatus) {
        var order = createOrder("confirmed-before-" + laterStatus);
        orders.updateOrderStatus(seller, order.id(), OrderStatus.valueOf(laterStatus));
        notifications.drainPending();
        notifications.onOrderConfirmed(new OrderConfirmedEvent(seller, order.id()));
        notifications.dispatch(seller, order.id());
        notifications.drainPending();
        assertThat(status(order.id())).isEqualTo("SENT");
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, order.id())).isEqualTo(laterStatus);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seller_order_notifications WHERE order_id=?", Integer.class, order.id())).isEqualTo(1);
        verify(transport, times(1)).sendTextMessageOnce(any(), anyString(), eq(sellerPhone), anyString());
    }

    @Test void laterCancellationAndDuplicateEventNeverQueueSecondConfirmationAndAmbiguousAttemptNeverResends() {
        var order = createOrder("cancel-before-send");
        orders.updateOrderStatus(seller, order.id(), OrderStatus.CANCELLED);
        notifications.dispatch(seller, order.id());
        notifications.onOrderConfirmed(new OrderConfirmedEvent(seller, order.id()));
        notifications.dispatch(seller, order.id());
        assertThat(status(order.id())).isEqualTo("SENT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seller_order_notifications WHERE order_id=?", Integer.class, order.id())).isEqualTo(1);
        verify(transport, times(1)).sendTextMessageOnce(any(), anyString(), anyString(), anyString());
        clearInvocations(transport);
        var ambiguous = createOrder("ambiguous-restart");
        jdbc.update("UPDATE seller_order_notifications SET status='SENDING',updated_at=now()-interval '6 minutes' WHERE order_id=?", ambiguous.id());
        notifications.drainPending(); notifications.dispatch(seller, ambiguous.id());
        assertThat(status(ambiguous.id())).isEqualTo("FAILED");
        assertThat(reason(ambiguous.id())).isEqualTo("DELIVERY_RESULT_UNKNOWN");
        verifyNoInteractions(transport);
        assertConfirmed(ambiguous.id());
    }

    @Test void wrongSellerCannotClaimOrReserveAnotherSellersOrder() {
        var order = createOrder("owned-confirmation");
        UUID foreign = UUID.randomUUID();
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> notifications.queueConfirmed(foreign, order.id()));
        notifications.dispatch(foreign, order.id());
        assertThat(status(order.id())).isEqualTo("QUEUED");
        assertThat(jdbc.queryForObject("SELECT seller_id FROM seller_order_notifications WHERE order_id=?", UUID.class, order.id())).isEqualTo(seller);
        verifyNoInteractions(transport);
    }

    @ParameterizedTest @ValueSource(strings = {"INSTAGRAM", "WHATSAPP"})
    void providerAcceptanceThenSentWriteFailureNeverResends(String channel) {
        if ("INSTAGRAM".equals(channel)) makeInstagramConversation();
        var order = createOrder("sent-write-failed-" + channel);
        String trigger = installResultFailure(order.id(), false);
        try {
            // A real database exception rolls back the SENT result transaction, after provider acceptance.
            notifications.dispatch(seller, order.id());
            assertThat(status(order.id())).isEqualTo("FAILED");
            assertThat(reason(order.id())).isEqualTo("ACCEPTANCE_NOT_RECORDED");
            assertConfirmed(order.id());
            notifications.dispatch(seller, order.id());
            new SellerOrderNotificationService(jdbc, transport,
                    mock(org.springframework.context.ApplicationEventPublisher.class), transactionManager, false).drainPending();
            verify(transport, times(1)).sendTextMessageOnce(eq(seller), anyString(), eq(sellerPhone), anyString());
        } finally {
            removeResultFailure(trigger);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"INSTAGRAM", "WHATSAPP"})
    void providerAcceptanceThenAllResultWritesFailLeavesDurableAmbiguityAcrossRestart(String channel) {
        if ("INSTAGRAM".equals(channel)) makeInstagramConversation();
        var order = createOrder("all-result-writes-failed-" + channel);
        String trigger = installResultFailure(order.id(), true);
        try {
            notifications.dispatch(seller, order.id());
            assertThat(status(order.id())).isEqualTo("SENDING");
            assertThat(reason(order.id())).isNull();
            assertConfirmed(order.id());
            notifications.dispatch(seller, order.id());
            new SellerOrderNotificationService(jdbc, transport,
                    mock(org.springframework.context.ApplicationEventPublisher.class), transactionManager, false).drainPending();
            assertThat(status(order.id())).isEqualTo("SENDING");
            verify(transport, times(1)).sendTextMessageOnce(eq(seller), anyString(), eq(sellerPhone), anyString());
        } finally {
            removeResultFailure(trigger);
        }
        // Storage recovers; an old claim expires terminally instead of authorizing another provider attempt.
        jdbc.update("UPDATE seller_order_notifications SET updated_at=now()-interval '6 minutes' WHERE order_id=?", order.id());
        new SellerOrderNotificationService(jdbc, transport,
                mock(org.springframework.context.ApplicationEventPublisher.class), transactionManager, false).drainPending();
        notifications.dispatch(seller, order.id());
        assertThat(status(order.id())).isEqualTo("FAILED");
        assertThat(reason(order.id())).isEqualTo("DELIVERY_RESULT_UNKNOWN");
        assertConfirmed(order.id());
        verify(transport, times(1)).sendTextMessageOnce(eq(seller), anyString(), eq(sellerPhone), anyString());
    }

    @Test void reservationRequiresTheOrderTransaction() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThatThrownBy(() -> notifications.queueConfirmed(seller, UUID.randomUUID()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Order notification reservation requires the order transaction");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seller_order_notifications WHERE seller_id=?", Integer.class, seller)).isZero();
        verifyNoInteractions(transport);
    }

    @ParameterizedTest @ValueSource(strings = {"SHIPPED", "DELIVERED", "CANCELLED"})
    void aNonConfirmedOrderCannotCreateAConfirmationReservation(String status) {
        var order = createOrder("non-confirmed-" + status);
        orders.updateOrderStatus(seller, order.id(), OrderStatus.valueOf(status));
        // Synthetic fixture omits the historical confirmation reservation to inspect the insert predicate itself.
        jdbc.update("DELETE FROM seller_order_notifications WHERE order_id=?", order.id());
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> notifications.queueConfirmed(seller, order.id()));
        notifications.drainPending();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seller_order_notifications WHERE order_id=?", Integer.class, order.id())).isZero();
        verifyNoInteractions(transport);
    }

    @Test void schemaAndStateMachineHaveNoPendingToConfirmedTransition() {
        assertThat(OrderStatus.values()).containsExactly(OrderStatus.CONFIRMED, OrderStatus.SHIPPED,
                OrderStatus.DELIVERED, OrderStatus.CANCELLED);
        String allowed = jdbc.queryForObject("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname='ck_orders_status'", String.class);
        assertThat(allowed).contains("CONFIRMED", "SHIPPED", "DELIVERED", "CANCELLED").doesNotContain("PENDING");
        var order = createOrder("no-pending-state");
        orders.updateOrderStatus(seller, order.id(), OrderStatus.CANCELLED);
        assertThatThrownBy(() -> orders.updateOrderStatus(seller, order.id(), OrderStatus.CONFIRMED))
                .isInstanceOf(OrderServiceException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seller_order_notifications WHERE order_id=?", Integer.class, order.id())).isEqualTo(1);
        verifyNoInteractions(transport);
    }

    @Test void instagramAiCheckoutRejectionCannotPretendToConfirmOrReserveAnOrder() {
        makeInstagramConversation();
        assertThatThrownBy(() -> orders.createOrder(orderRequest("rejected-instagram-ai", "AI", "0600000004")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> {
                    var rejection = (ResponseStatusException) error;
                    assertThat(rejection.getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
                    assertThat(rejection.getReason()).isEqualTo("CHECKOUT_NOT_READY");
                });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders WHERE seller_id=?", Integer.class, seller)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seller_order_notifications WHERE seller_id=?", Integer.class, seller)).isZero();
        notifications.drainPending();
        verifyNoInteractions(transport);
    }

    @Test void instagramScopedParticipantCannotBeUsedAsDeliveryPhoneOrSellerTarget() {
        makeInstagramConversation();
        assertThatThrownBy(() -> orders.createOrder(orderRequest("reject-scoped-checkout-id", "MANUAL", participant)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getReason()).isEqualTo("INSTAGRAM_CHECKOUT_PHONE_REQUIRED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders WHERE seller_id=?", Integer.class, seller)).isZero();
        assertThat(jdbc.queryForObject("SELECT customer_phone FROM conversations WHERE id=?", String.class, conversation)).isNull();
        notifications.drainPending();
        verifyNoInteractions(transport);
    }

    @Test void whatsappAiCheckoutStillUsesTheSharedConfirmedOrderReservation() {
        String selection = "synthetic-selection-" + UUID.randomUUID();
        purchases.recordCustomerSource(seller, conversation, 0, selection,
                "Je sélectionne deux articles", Instant.now().minusSeconds(2));
        var quote = purchases.quote(new WhatsAppPurchaseService.QuoteRequest(seller, conversation, selection, 0L, null,
                List.of(new OrderDTOs.OrderItemRequest(product, "Synthetic catalog item", 2)),
                "Synthetic buyer", "0600000004", "Rabat", "Synthetic address"));
        purchases.summarySent(seller, conversation, quote.summary());
        String approval = "synthetic-approval-" + UUID.randomUUID();
        purchases.recordCustomerSource(seller, conversation, 0, approval,
                "Je confirme ce panier", Instant.now().plusSeconds(1));
        purchases.review(new WhatsAppPurchaseService.ReviewRequest(seller, conversation, approval, 0L,
                quote.purchaseId(), quote.fingerprint(), "APPROVE", approval));
        var request = new OrderDTOs.CreateOrderRequest(seller, conversation, "whatsapp-ai-confirmation",
                "Synthetic buyer", "0600000004", null, "Rabat", "Synthetic address", null, null, null, null,
                List.of(new OrderDTOs.OrderItemRequest(product, "Synthetic catalog item", 2)), "AI", null,
                approval, UUID.randomUUID(), 0L, quote.purchaseId(), quote.fingerprint());
        var order = orders.createOrder(request);
        assertConfirmed(order.id());
        assertThat(status(order.id())).isEqualTo("QUEUED");
        verifyNoInteractions(transport);
        notifications.dispatch(seller, order.id());
        notifications.dispatch(seller, order.id());
        assertThat(status(order.id())).isEqualTo("SENT");
        verify(transport, times(1)).sendTextMessageOnce(eq(seller), anyString(), eq(sellerPhone), anyString());
    }

    @ParameterizedTest @ValueSource(strings = {"INSTAGRAM", "WHATSAPP"})
    void safeStagesExposeOriginAndDurableCorrelationWithoutPrivateData(String channel) {
        if ("INSTAGRAM".equals(channel)) makeInstagramConversation();
        Logger logger = (Logger) LoggerFactory.getLogger(SellerOrderNotificationService.class);
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        logger.addAppender(captured);
        try {
            var order = createOrder("safe-notification-stages-" + channel);
            new TransactionTemplate(transactionManager).executeWithoutResult(tx -> notifications.queueConfirmed(seller, order.id()));
            notifications.dispatch(seller, order.id());
            notifications.dispatch(seller, order.id());
            List<String> traces = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(traces).anyMatch(line -> line.startsWith("ORDER_CONFIRMED_EVENT_CREATED "))
                    .anyMatch(line -> line.startsWith("SELLER_ORDER_NOTIFICATION_QUEUED "))
                    .anyMatch(line -> line.startsWith("SELLER_NOTIFICATION_TARGET_RESOLVED "))
                    .anyMatch(line -> line.startsWith("SELLER_NOTIFICATION_ELIGIBILITY ") && line.contains("result=ELIGIBLE"))
                    .anyMatch(line -> line.startsWith("SELLER_NOTIFICATION_SEND_STARTED "))
                    .anyMatch(line -> line.startsWith("SELLER_ORDER_NOTIFICATION_SENT "))
                    .anyMatch(line -> line.startsWith("SELLER_NOTIFICATION_DUPLICATE_SKIPPED "));
            assertThat(traces).allSatisfy(line -> assertThat(line)
                    .contains("seller_id=" + seller, "order_id=" + order.id(), "origin_channel=" + channel,
                            "notification_channel=WHATSAPP", "correlation_id=" + order.id(), "latency_ms=")
                    .doesNotContain(sellerPhone, businessPhone, participant, "Synthetic buyer", "Synthetic catalog item",
                            "0600000004", "212600000004", "Nouvelle commande confirmée", "synthetic-instance"));
        } finally {
            logger.detachAppender(captured);
            captured.stop();
        }
    }

    private OrderDTOs.OrderResponse createOrder(String key) {
        return orders.createOrder(orderRequest(key, "MANUAL", "0600000004"));
    }
    private OrderDTOs.CreateOrderRequest orderRequest(String key, String source, String phone) {
        return new OrderDTOs.CreateOrderRequest(seller, conversation, key, "Synthetic buyer", phone,
                null, "Rabat", "Synthetic address", null, null, null, null,
                List.of(new OrderDTOs.OrderItemRequest(product, "Synthetic catalog item", 2, new BigDecimal("100.00"))), source);
    }
    private void makeInstagramConversation() {
        UUID integration = UUID.randomUUID();
        jdbc.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status) VALUES (?,?,'INSTAGRAM',?,'CONNECTED')",
                integration, seller, integration.toString());
        jdbc.update("UPDATE conversations SET channel='INSTAGRAM', integration_id=?, provider_external_id=?, customer_phone=NULL WHERE id=?",
                integration, participant, conversation);
    }
    private String installResultFailure(UUID orderId, boolean allResults) {
        String name = "synthetic_notification_failure_" + orderId.toString().replace("-", "");
        String predicate = allResults ? "NEW.status IN ('SENT','FAILED','SKIPPED')" : "NEW.status = 'SENT'";
        jdbc.execute("CREATE FUNCTION " + name + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.order_id = '"
                + orderId + "'::uuid AND " + predicate + " THEN RAISE EXCEPTION 'SYNTHETIC_RESULT_WRITE_FAILED'; END IF; RETURN NEW; END; $$");
        jdbc.execute("CREATE TRIGGER " + name + " BEFORE UPDATE OF status ON seller_order_notifications FOR EACH ROW EXECUTE FUNCTION " + name + "()");
        return name;
    }
    private void removeResultFailure(String name) {
        jdbc.execute("DROP TRIGGER IF EXISTS " + name + " ON seller_order_notifications");
        jdbc.execute("DROP FUNCTION IF EXISTS " + name + "()");
    }
    private String status(UUID order) {
        return jdbc.queryForObject("SELECT status FROM seller_order_notifications WHERE order_id=?", String.class, order);
    }
    private String reason(UUID order) {
        return jdbc.queryForObject("SELECT reason FROM seller_order_notifications WHERE order_id=?", String.class, order);
    }
    private void assertConfirmed(UUID order) {
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, order)).isEqualTo("CONFIRMED");
    }
}
