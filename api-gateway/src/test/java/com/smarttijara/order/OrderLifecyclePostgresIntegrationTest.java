package com.smarttijara.order;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.webhook.EvolutionApiService;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
@ActiveProfiles("test")
class OrderLifecyclePostgresIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> postgres = create();

    @DynamicPropertySource
    static void dynamicProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private OrderService orderService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockBean
    private StringRedisTemplate redisTemplate;

    @MockBean
    private EvolutionApiService evolutionApiService;

    private ValueOperations<String, String> valueOperations;
    private UUID sellerId;
    private UUID conversationId;
    private UUID productId;

    @BeforeEach
    void setUp() {
        valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new DataAccessResourceFailureException("Redis intentionally unavailable in DB race test"));

        sellerId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        productId = UUID.randomUUID();

        jdbcTemplate.update(
                """
                INSERT INTO sellers(id, name, email, password, plan, created_at, updated_at)
                VALUES (?, ?, ?, 'hashed-password', 'FREE', now(), now())
                """,
                sellerId,
                "Lifecycle Integration Seller",
                "lifecycle-" + sellerId + "@test.local"
        );
        jdbcTemplate.update(
                """
                INSERT INTO conversations(
                    id, seller_id, customer_phone, customer_name, status, priority_score,
                    last_activity, created_at, updated_at
                ) VALUES (?, ?, '212600000002', 'Lifecycle Buyer', 'AI_HANDLING', 0, now(), now(), now())
                """,
                conversationId,
                sellerId
        );
        insertProduct(productId, "Lifecycle Product", 10);
    }

    // --- T1: CONFIRMED -> SHIPPED ---
    @Test
    @DisplayName("T1: CONFIRMED -> SHIPPED transitions successfully and preserves decremented stock")
    void transition_confirmedToShipped_succeedsAndPreservesStock() {
        OrderDTOs.OrderResponse order = createOrder(2);
        assertThat(stock(productId)).isEqualTo(8);

        org.mockito.Mockito.clearInvocations(redisTemplate);
        OrderDTOs.OrderResponse updated = orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.SHIPPED);

        assertThat(updated.status()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(orderStatus(order.id())).isEqualTo(OrderStatus.SHIPPED.name());
        assertThat(stock(productId)).isEqualTo(8); // no change in stock
        verify(redisTemplate, times(1)).delete(anyString());
        verify(redisTemplate, times(1)).convertAndSend(anyString(), anyString());
    }

    // --- T2: CONFIRMED -> DELIVERED ---
    @Test
    @DisplayName("T2: CONFIRMED -> DELIVERED direct delivery transitions successfully without intermediate shipping")
    void transition_confirmedToDelivered_directDelivery_succeeds() {
        OrderDTOs.OrderResponse order = createOrder(1);
        assertThat(stock(productId)).isEqualTo(9);

        org.mockito.Mockito.clearInvocations(redisTemplate);
        OrderDTOs.OrderResponse updated = orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.DELIVERED);

        assertThat(updated.status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(orderStatus(order.id())).isEqualTo(OrderStatus.DELIVERED.name());
        assertThat(stock(productId)).isEqualTo(9);
        verify(redisTemplate, times(1)).delete(anyString());
        verify(redisTemplate, times(1)).convertAndSend(anyString(), anyString());
    }

    // --- T3: CONFIRMED -> CANCELLED ---
    @Test
    @DisplayName("T3: CONFIRMED -> CANCELLED restores reserved inventory and persists cancellationReason in database")
    void transition_confirmedToCancelled_restocksAndPersistsReason() {
        OrderDTOs.OrderResponse order = createOrder(3);
        assertThat(stock(productId)).isEqualTo(7);

        org.mockito.Mockito.clearInvocations(redisTemplate);
        OrderDTOs.OrderResponse updated = orderService.updateOrderStatus(
                sellerId, order.id(), OrderStatus.CANCELLED, "Customer cancelled before shipment"
        );

        assertThat(updated.status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(orderStatus(order.id())).isEqualTo(OrderStatus.CANCELLED.name());
        assertThat(stock(productId)).isEqualTo(10); // restored exactly +3
        assertThat(cancelReason(order.id())).isEqualTo("Customer cancelled before shipment");
        verify(redisTemplate, times(1)).delete(anyString());
        verify(redisTemplate, times(1)).convertAndSend(anyString(), anyString());
    }

    // --- T4: SHIPPED -> DELIVERED ---
    @Test
    @DisplayName("T4: SHIPPED -> DELIVERED transitions successfully and maintains decremented stock")
    void transition_shippedToDelivered_succeeds() {
        OrderDTOs.OrderResponse order = createOrder(2);
        orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.SHIPPED);
        assertThat(stock(productId)).isEqualTo(8);

        org.mockito.Mockito.clearInvocations(redisTemplate);
        OrderDTOs.OrderResponse updated = orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.DELIVERED);

        assertThat(updated.status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(orderStatus(order.id())).isEqualTo(OrderStatus.DELIVERED.name());
        assertThat(stock(productId)).isEqualTo(8);
        verify(redisTemplate, times(1)).delete(anyString());
        verify(redisTemplate, times(1)).convertAndSend(anyString(), anyString());
    }

    // --- T5: Same-state idempotency ---
    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    @DisplayName("T5: Same-state transitions are idempotent no-ops producing zero side effects across all statuses")
    void sameStateNoOps_areIdempotentWithZeroSideEffects(OrderStatus status) {
        OrderDTOs.OrderResponse order = createOrder(2);
        if (status == OrderStatus.SHIPPED) {
            orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.SHIPPED);
        } else if (status == OrderStatus.DELIVERED) {
            orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.DELIVERED);
        } else if (status == OrderStatus.CANCELLED) {
            orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.CANCELLED, "Original Cancel Reason");
        }

        int stockBefore = stock(productId);
        String reasonBefore = cancelReason(order.id());

        org.mockito.Mockito.clearInvocations(redisTemplate);
        OrderDTOs.OrderResponse retry = orderService.updateOrderStatus(
                sellerId, order.id(), status, "Attempted Overwrite Reason"
        );

        assertThat(retry.status()).isEqualTo(status);
        assertThat(orderStatus(order.id())).isEqualTo(status.name());
        assertThat(stock(productId)).isEqualTo(stockBefore);
        assertThat(cancelReason(order.id())).isEqualTo(reasonBefore);

        // Verify zero events and zero cache eviction on same-state retry
        verify(redisTemplate, never()).delete(anyString());
        verify(redisTemplate, never()).convertAndSend(anyString(), anyString());
    }

    // --- T6-T12: Invalid transitions rejected with zero side effects ---
    @ParameterizedTest(name = "Disallowed {0} -> {1}")
    @CsvSource({
            "DELIVERED, SHIPPED",
            "CANCELLED, CONFIRMED",
            "CANCELLED, SHIPPED",
            "CANCELLED, DELIVERED"
    })
    @DisplayName("T6-T12: Disallowed transitions are strictly rejected with INVALID_ORDER_STATUS_TRANSITION and zero side effects")
    void invalidTransitions_rejectedWithZeroSideEffects(OrderStatus from, OrderStatus to) {
        OrderDTOs.OrderResponse order = createOrder(2);

        // Transition to 'from' state
        if (from == OrderStatus.SHIPPED) {
            orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.SHIPPED);
        } else if (from == OrderStatus.DELIVERED) {
            orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.DELIVERED);
        } else if (from == OrderStatus.CANCELLED) {
            orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.CANCELLED, "Cancelled initially");
        }

        int stockBefore = stock(productId);
        String reasonBefore = cancelReason(order.id());

        org.mockito.Mockito.clearInvocations(redisTemplate);

        assertThatThrownBy(() -> orderService.updateOrderStatus(sellerId, order.id(), to, "New Reason"))
                .isInstanceOf(OrderServiceException.class)
                .satisfies(ex -> {
                    OrderServiceException ose = (OrderServiceException) ex;
                    assertThat(ose.getErrorCode()).isEqualTo(OrderDTOs.OrderErrorCode.INVALID_ORDER_STATUS_TRANSITION);
                });

        // Verify state unchanged in PostgreSQL
        assertThat(orderStatus(order.id())).isEqualTo(from.name());
        assertThat(stock(productId)).isEqualTo(stockBefore);
        assertThat(cancelReason(order.id())).isEqualTo(reasonBefore);

        // Verify zero events and zero cache eviction on rejection
        verify(redisTemplate, never()).delete(anyString());
        verify(redisTemplate, never()).convertAndSend(anyString(), anyString());
    }

    // --- T13: Ghost stock exploit prevention ---
    @Test
    @DisplayName("T13: Attempted ghost stock exploit via cyclic reactivation is completely blocked")
    void ghostStockExploit_cyclicReactivationBlocked() {
        OrderDTOs.OrderResponse order = createOrder(2);
        assertThat(stock(productId)).isEqualTo(8);

        // Step 1: CONFIRMED -> CANCELLED (stock restored 8 -> 10)
        orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.CANCELLED, "First cancel");
        assertThat(stock(productId)).isEqualTo(10);

        // Step 2: Attempt CANCELLED -> CONFIRMED (must be rejected!)
        assertThatThrownBy(() -> orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.CONFIRMED))
                .isInstanceOf(OrderServiceException.class)
                .satisfies(ex -> assertThat(((OrderServiceException) ex).getErrorCode())
                        .isEqualTo(OrderDTOs.OrderErrorCode.INVALID_ORDER_STATUS_TRANSITION));

        // Verify stock was not manipulated
        assertThat(stock(productId)).isEqualTo(10);
        assertThat(orderStatus(order.id())).isEqualTo(OrderStatus.CANCELLED.name());

        // Step 3: Attempting another CANCEL on this order is a no-op, never restocks again
        orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.CANCELLED, "Second cancel attempt");
        assertThat(stock(productId)).isEqualTo(10); // Still 10, not 12!
    }

    // --- T14: Real PostgreSQL Race: CANCEL vs SHIP from CONFIRMED ---
    @Test
    @DisplayName("T14: Concurrent CANCEL vs SHIP on CONFIRMED order serializes via row lock without lost update")
    void concurrentRace_cancelVsShip_serializedByRowLock() throws Exception {
        OrderDTOs.OrderResponse order = createOrder(2);
        assertThat(stock(productId)).isEqualTo(8);

        List<Callable<Object>> tasks = List.of(
                () -> {
                    try {
                        return orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.CANCELLED, "Race cancel");
                    } catch (Exception ex) {
                        return ex;
                    }
                },
                () -> {
                    try {
                        return orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.SHIPPED);
                    } catch (Exception ex) {
                        return ex;
                    }
                }
        );

        List<Object> results = concurrent(tasks);
        Object cancelResult = results.get(0);
        Object shipResult = results.get(1);

        // Under ALLOWED_TRANSITIONS, both CONFIRMED -> CANCELLED and SHIPPED -> CANCELLED are valid,
        // while CANCELLED -> SHIPPED is strictly rejected. Row locking must therefore serialize the
        // race into one of two legal outcomes and never lose the cancellation or double-restock:
        // 1) CANCEL acquires the lock first: CANCEL succeeds, SHIP fails with INVALID_ORDER_STATUS_TRANSITION.
        // 2) SHIP acquires the lock first: SHIP succeeds, then CANCEL transitions SHIPPED -> CANCELLED.
        assertThat(cancelResult)
                .isInstanceOfSatisfying(OrderDTOs.OrderResponse.class,
                        resp -> assertThat(resp.status()).isEqualTo(OrderStatus.CANCELLED));

        if (shipResult instanceof OrderServiceException ose) {
            assertThat(ose.getErrorCode()).isEqualTo(OrderDTOs.OrderErrorCode.INVALID_ORDER_STATUS_TRANSITION);
        } else {
            assertThat(shipResult)
                    .isInstanceOfSatisfying(OrderDTOs.OrderResponse.class,
                            resp -> assertThat(resp.status()).isEqualTo(OrderStatus.SHIPPED));
        }

        // Regardless of lock acquisition order, final PostgreSQL state must be CANCELLED with single restock
        assertThat(orderStatus(order.id())).isEqualTo(OrderStatus.CANCELLED.name());
        assertThat(stock(productId)).isEqualTo(10);
        assertThat(cancelReason(order.id())).isEqualTo("Race cancel");
    }

    @Test
    @DisplayName("T14b: When CANCEL holds the PostgreSQL row lock first, concurrent SHIP blocks until commit and is rejected")
    void concurrentRace_cancelHoldingRowLock_blocksAndRejectsShip() throws Exception {
        OrderDTOs.OrderResponse order = createOrder(2);
        assertThat(stock(productId)).isEqualTo(8);

        var cancelLocked = new CountDownLatch(1);
        var releaseCancelCommit = new CountDownLatch(1);
        var shipFinishedEarly = new AtomicBoolean(false);
        var executor = Executors.newFixedThreadPool(2);
        try {
            Future<OrderDTOs.OrderResponse> cancelFuture = executor.submit(() -> {
                TransactionTemplate tx = new TransactionTemplate(transactionManager);
                return tx.execute(status -> {
                    OrderDTOs.OrderResponse cancelled = orderService.updateOrderStatus(
                            sellerId, order.id(), OrderStatus.CANCELLED, "Locked cancel");
                    cancelLocked.countDown();
                    try {
                        assertThat(releaseCancelCommit.await(15, SECONDS)).isTrue();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                    return cancelled;
                });
            });

            assertThat(cancelLocked.await(15, SECONDS)).isTrue();

            Future<Object> shipFuture = executor.submit(() -> {
                try {
                    return orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.SHIPPED);
                } catch (Exception ex) {
                    return ex;
                } finally {
                    if (releaseCancelCommit.getCount() > 0) {
                        shipFinishedEarly.set(true);
                    }
                }
            });

            // Give SHIP time to reach PostgreSQL SELECT ... FOR UPDATE and verify it remains blocked
            Thread.sleep(200);
            assertThat(shipFuture.isDone()).isFalse();

            releaseCancelCommit.countDown();

            OrderDTOs.OrderResponse cancelResponse = cancelFuture.get(30, SECONDS);
            Object shipOutcome = shipFuture.get(30, SECONDS);

            assertThat(shipFinishedEarly.get()).isFalse();
            assertThat(cancelResponse.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(shipOutcome)
                    .isInstanceOfSatisfying(OrderServiceException.class, ose ->
                            assertThat(ose.getErrorCode())
                                    .isEqualTo(OrderDTOs.OrderErrorCode.INVALID_ORDER_STATUS_TRANSITION));
            assertThat(orderStatus(order.id())).isEqualTo(OrderStatus.CANCELLED.name());
            assertThat(stock(productId)).isEqualTo(10);
            assertThat(cancelReason(order.id())).isEqualTo("Locked cancel");
        } finally {
            releaseCancelCommit.countDown();
            executor.shutdownNow();
        }
    }

    // --- T15: Concurrent duplicate cancellations ---
    @Test
    @DisplayName("T15: Concurrent duplicate cancellations restock exactly once and preserve original reason")
    void concurrentDuplicateCancellations_restocksExactlyOnce() throws Exception {
        OrderDTOs.OrderResponse order = createOrder(2);
        assertThat(stock(productId)).isEqualTo(8);

        List<Callable<OrderDTOs.OrderResponse>> tasks = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            final int index = i;
            tasks.add(() -> orderService.updateOrderStatus(
                    sellerId, order.id(), OrderStatus.CANCELLED, "Cancel attempt " + index
            ));
        }

        List<OrderDTOs.OrderResponse> responses = concurrent(tasks);

        // All 5 invocations must return CANCELLED (1 active transition + 4 idempotent same-state returns)
        assertThat(responses).hasSize(5);
        for (OrderDTOs.OrderResponse r : responses) {
            assertThat(r.status()).isEqualTo(OrderStatus.CANCELLED);
        }

        // Database stock must be restocked exactly once: 8 + 2 = 10 (never 18)
        assertThat(stock(productId)).isEqualTo(10);
        assertThat(orderStatus(order.id())).isEqualTo(OrderStatus.CANCELLED.name());
        assertThat(cancelReason(order.id())).isNotNull();
    }

    // --- T16: Cancellation reason validation and persistence ---
    @Test
    @DisplayName("T16: Cancellation reason validation trims whitespace, normalizes blank to null, rejects > 100")
    void cancellationReason_validationAndNormalization() {
        // Sub-test A: Leading/trailing whitespace trimmed
        OrderDTOs.OrderResponse orderA = createOrder(1);
        orderService.updateOrderStatus(sellerId, orderA.id(), OrderStatus.CANCELLED, "  Delivery address unreachable  ");
        assertThat(cancelReason(orderA.id())).isEqualTo("Delivery address unreachable");

        // Sub-test B: Whitespace-only string normalized to null
        OrderDTOs.OrderResponse orderB = createOrder(1);
        orderService.updateOrderStatus(sellerId, orderB.id(), OrderStatus.CANCELLED, "     ");
        assertThat(cancelReason(orderB.id())).isNull();

        // Sub-test C: Reason exceeding 100 chars throws IllegalArgumentException without DB mutation
        OrderDTOs.OrderResponse orderC = createOrder(1);
        int stockBefore = stock(productId);
        String longReason = "r".repeat(101);

        assertThatThrownBy(() -> orderService.updateOrderStatus(sellerId, orderC.id(), OrderStatus.CANCELLED, longReason))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cancellationReason must not exceed 100 characters");

        assertThat(orderStatus(orderC.id())).isEqualTo(OrderStatus.CONFIRMED.name());
        assertThat(cancelReason(orderC.id())).isNull();
        assertThat(stock(productId)).isEqualTo(stockBefore); // no restock
    }

    // --- T17: Cancellation rollback on failure ---
    @Test
    @DisplayName("T17: Cancellation rolls back entirely if transaction aborts, leaving order CONFIRMED and stock unchanged")
    void cancellationRollback_onFailure_leavesOrderConfirmed() {
        OrderDTOs.OrderResponse order = createOrder(2);
        int stockBefore = stock(productId);
        org.mockito.Mockito.clearInvocations(redisTemplate);

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            orderService.updateOrderStatus(sellerId, order.id(), OrderStatus.CANCELLED, "Aborted Cancel");
            // Mark transaction for rollback
            status.setRollbackOnly();
        });

        // After rollback: order remains CONFIRMED, reason remains null, stock remains un-restocked
        assertThat(orderStatus(order.id())).isEqualTo(OrderStatus.CONFIRMED.name());
        assertThat(cancelReason(order.id())).isNull();
        assertThat(stock(productId)).isEqualTo(stockBefore);

        // Zero Redis calls committed
        verify(redisTemplate, never()).delete(anyString());
        verify(redisTemplate, never()).convertAndSend(anyString(), anyString());
    }

    // --- T18: Cross-tenant isolation ---
    @Test
    @DisplayName("T18: Cross-tenant access is rejected with 404 NOT_FOUND and zero database side effects")
    void crossTenantIsolation_cannotUpdateOtherSellerOrder() {
        OrderDTOs.OrderResponse order = createOrder(1);
        UUID foreignSellerId = UUID.randomUUID();

        org.mockito.Mockito.clearInvocations(redisTemplate);

        assertThatThrownBy(() -> orderService.updateOrderStatus(foreignSellerId, order.id(), OrderStatus.SHIPPED))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode().value()).isEqualTo(404));

        // State remains CONFIRMED in DB
        assertThat(orderStatus(order.id())).isEqualTo(OrderStatus.CONFIRMED.name());
        verify(redisTemplate, never()).delete(anyString());
        verify(redisTemplate, never()).convertAndSend(anyString(), anyString());
    }

    // === Helpers ===

    private OrderDTOs.OrderResponse createOrder(int quantity) {
        OrderDTOs.CreateOrderRequest req = new OrderDTOs.CreateOrderRequest(
                sellerId,
                null,
                "lifecycle-" + UUID.randomUUID(),
                "Lifecycle Customer",
                "0600000002",
                null,
                "Rabat",
                "Hay Riad",
                null,
                null,
                null,
                null,
                List.of(new OrderDTOs.OrderItemRequest(productId, "Lifecycle Product", quantity, new BigDecimal("100.00"))),
                "MANUAL"
        );
        return orderService.createOrder(req);
    }

    private void insertProduct(UUID id, String name, int stock) {
        jdbcTemplate.update(
                """
                INSERT INTO products(
                    id, seller_id, name, description, price, category, stock_quantity, created_at, updated_at
                ) VALUES (?, ?, ?, 'Lifecycle test product', 100.00, 'test', ?, now(), now())
                """,
                id,
                sellerId,
                name,
                stock
        );
    }

    private int stock(UUID id) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT stock_quantity FROM products WHERE id = ?",
                Integer.class,
                id
        );
        return value == null ? Integer.MIN_VALUE : value;
    }

    private String orderStatus(UUID orderId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?",
                String.class,
                orderId
        );
    }

    private String cancelReason(UUID orderId) {
        return jdbcTemplate.queryForObject(
                "SELECT cancel_reason FROM orders WHERE id = ?",
                String.class,
                orderId
        );
    }

    private <T> List<T> concurrent(List<Callable<T>> actions) throws Exception {
        var executor = Executors.newFixedThreadPool(actions.size());
        var barrier = new CyclicBarrier(actions.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (var action : actions) {
                futures.add(executor.submit(() -> {
                    barrier.await(15, SECONDS);
                    return action.call();
                }));
            }
            List<T> results = new ArrayList<>();
            for (var future : futures) {
                results.add(future.get(30, SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }
}
