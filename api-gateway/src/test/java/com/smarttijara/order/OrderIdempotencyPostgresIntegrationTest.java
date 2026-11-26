package com.smarttijara.order;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.conversation.ConversationStreamConstants;
import com.smarttijara.webhook.EvolutionApiService;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.context.annotation.Import;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "smarttijara.orders.seller-notifications.automatic-dispatch=false"
})
@Testcontainers
@ActiveProfiles("test")
@Import(OrderIdempotencyPostgresIntegrationTest.BarrierConfiguration.class)
class OrderIdempotencyPostgresIntegrationTest {

    private static final int CONCURRENT_REQUESTS = 5;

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
    private InsertBarrierAspect insertBarrierAspect;

    @MockBean
    private StringRedisTemplate redisTemplate;

    @MockBean
    private EvolutionApiService evolutionApiService;

    @MockBean
    private WhatsAppPurchaseService whatsAppPurchases;

    private ValueOperations<String, String> valueOperations;
    private UUID sellerId;
    private UUID conversationId;
    private UUID productId;

    @BeforeEach
    void setUp() {
        insertBarrierAspect.reset();
        valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new DataAccessResourceFailureException("Redis intentionally unavailable in DB race test"));
        when(whatsAppPurchases.authorize(any())).thenAnswer(invocation -> invocation.getArgument(0));

        sellerId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        productId = UUID.fromString("00000000-0000-4000-8000-000000000001");

        jdbcTemplate.update(
                """
                INSERT INTO sellers(id, name, email, password, plan, created_at, updated_at)
                VALUES (?, ?, ?, 'hashed-password', 'FREE', now(), now())
                """,
                sellerId,
                "Order Integration Seller",
                "orders-" + sellerId + "@test.local"
        );
        jdbcTemplate.update(
                """
                INSERT INTO conversations(
                    id, seller_id, customer_phone, customer_name, status, priority_score,
                    last_activity, created_at, updated_at
                ) VALUES (?, ?, '212600000001', 'Integration Buyer', 'AI_HANDLING', 0, now(), now(), now())
                """,
                conversationId,
                sellerId
        );
        insertProduct(productId, "Concurrency Product", 10);
    }

    @AfterEach
    void tearDown() {
        // A failed/interrupting test must never leave a broken barrier for another case.
        insertBarrierAspect.reset();
        if (sellerId == null) {
            return;
        }
        jdbcTemplate.update("DELETE FROM orders WHERE seller_id = ?", sellerId);
        jdbcTemplate.update("DELETE FROM products WHERE seller_id = ?", sellerId);
        jdbcTemplate.update("DELETE FROM conversations WHERE seller_id = ?", sellerId);
        jdbcTemplate.update("DELETE FROM sellers WHERE id = ?", sellerId);
    }

    @Test
    @DisplayName("two concurrent AI WhatsApp requests serialize on the conversation and commit one order")
    void concurrentAiWhatsAppRequestsSerializeOnTheConversationRow() throws Exception {
        OrderDTOs.CreateOrderRequest request = request(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                List.of(item(productId, "Concurrency Product"))
        );
        List<OrderDTOs.OrderResponse> responses = concurrentOrders(request,2);
        assertThat(responses).filteredOn(response -> !response.duplicate()).hasSize(1);
        assertThat(responses).filteredOn(OrderDTOs.OrderResponse::duplicate).hasSize(1);
        assertThat(responses).extracting(OrderDTOs.OrderResponse::id).containsOnly(responses.get(0).id());
        assertSingleConfirmedOrderEffects();
        assertThat(insertBarrierAspect.invocationCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("five concurrent manual requests exercise PostgreSQL uniqueness as the final barrier")
    void concurrentManualRequestsUsePostgresUniqueConstraintAsFinalBarrier() throws Exception {
        insertBarrierAspect.arm(CONCURRENT_REQUESTS);

        OrderDTOs.CreateOrderRequest request = request(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                List.of(item(productId, "Concurrency Product")), "MANUAL"
        );

        List<OrderDTOs.OrderResponse> responses = concurrentOrders(request,CONCURRENT_REQUESTS);
        assertThat(responses).filteredOn(response -> !response.duplicate()).hasSize(1);
        assertThat(responses).filteredOn(OrderDTOs.OrderResponse::duplicate).hasSize(4);
        assertThat(responses).extracting(OrderDTOs.OrderResponse::id).containsOnly(
                responses.stream().filter(response -> !response.duplicate()).findFirst().orElseThrow().id());
        assertSingleConfirmedOrderEffects();
        assertThat(insertBarrierAspect.invocationCount()).isEqualTo(CONCURRENT_REQUESTS);
    }

    private List<OrderDTOs.OrderResponse> concurrentOrders(OrderDTOs.CreateOrderRequest request,int concurrentRequests) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(concurrentRequests);
        CountDownLatch ready = new CountDownLatch(concurrentRequests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<OrderDTOs.OrderResponse>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < concurrentRequests; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(10, SECONDS)).isTrue();
                    return orderService.createOrder(request);
                }));
            }

            assertThat(ready.await(10, SECONDS)).isTrue();
            start.countDown();

            List<OrderDTOs.OrderResponse> responses = new ArrayList<>();
            for (Future<OrderDTOs.OrderResponse> future : futures) {
                responses.add(future.get(30, SECONDS));
            }

            return responses;
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, SECONDS)).isTrue();
        }

    }

    private void assertSingleConfirmedOrderEffects() {
        assertThat(count("SELECT COUNT(*) FROM orders WHERE seller_id = ?", sellerId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM orders WHERE seller_id = ? AND status = 'CONFIRMED'",sellerId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM seller_order_notifications WHERE seller_id = ?",sellerId)).isEqualTo(1);
        assertThat(count(
                """
                SELECT COUNT(*) FROM order_items oi
                JOIN orders o ON o.id = oi.order_id
                WHERE o.seller_id = ?
                """,
                sellerId
        )).isEqualTo(1);
        assertThat(stock(productId)).isEqualTo(9);
        assertThat(minimumStock()).isGreaterThanOrEqualTo(0);

        verify(redisTemplate, times(2)).delete(OrderService.DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        verify(redisTemplate, times(1)).convertAndSend(
                eq(ConversationStreamConstants.PUB_CHANNEL_PREFIX + sellerId),
                contains("\"order.created\""));
        verify(redisTemplate, times(1)).convertAndSend(
                eq(ConversationStreamConstants.PUB_CHANNEL_PREFIX + sellerId),
                contains("\"notification.created\""));
        verify(evolutionApiService, never()).sendTextMessage(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("new message can intentionally reorder same cart; retry remains duplicate")
    void newMessageSameCartCreatesSecondOrderAndRetryDoesNotDecrementAgain() {
        OrderDTOs.CreateOrderRequest firstRequest = request(
                "1111111111111111111111111111111111111111111111111111111111111111",
                List.of(item(productId, "Concurrency Product"))
        );
        OrderDTOs.CreateOrderRequest secondRequest = request(
                "2222222222222222222222222222222222222222222222222222222222222222",
                List.of(item(productId, "Concurrency Product"))
        );

        OrderDTOs.OrderResponse first = orderService.createOrder(firstRequest);
        OrderDTOs.OrderResponse second = orderService.createOrder(secondRequest);
        OrderDTOs.OrderResponse retry = orderService.createOrder(secondRequest);

        assertThat(first.duplicate()).isFalse();
        assertThat(second.duplicate()).isFalse();
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(retry.duplicate()).isTrue();
        assertThat(retry.id()).isEqualTo(second.id());
        assertThat(count("SELECT COUNT(*) FROM orders WHERE seller_id = ?", sellerId)).isEqualTo(2);
        assertThat(count(
                """
                SELECT COUNT(*) FROM order_items oi
                JOIN orders o ON o.id = oi.order_id
                WHERE o.seller_id = ?
                """,
                sellerId
        )).isEqualTo(2);
        assertThat(stock(productId)).isEqualTo(8);
    }

    @Test
    @DisplayName("out-of-stock second item rolls back first stock decrement and all order rows")
    void multiItemStockFailureRollsBackEntireOrder() {
        UUID outOfStockProductId = UUID.fromString("00000000-0000-4000-8000-000000000002");
        insertProduct(outOfStockProductId, "Out Of Stock Product", 0);

        OrderDTOs.CreateOrderRequest request = request(
                "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                List.of(
                        item(productId, "Concurrency Product"),
                        item(outOfStockProductId, "Out Of Stock Product")
                )
        );

        assertThatThrownBy(() -> orderService.createOrder(request))
                .isInstanceOf(InsufficientStockException.class)
                .hasMessageContaining("Out Of Stock Product");

        assertThat(count("SELECT COUNT(*) FROM orders WHERE seller_id = ?", sellerId)).isZero();
        assertThat(count(
                """
                SELECT COUNT(*) FROM order_items oi
                JOIN orders o ON o.id = oi.order_id
                WHERE o.seller_id = ?
                """,
                sellerId
        )).isZero();
        assertThat(stock(productId)).isEqualTo(10);
        assertThat(stock(outOfStockProductId)).isZero();
        verify(redisTemplate, never()).delete(anyString());
        verify(redisTemplate, never()).convertAndSend(anyString(), anyString());
    }

    private void insertProduct(UUID id, String name, int stock) {
        jdbcTemplate.update(
                """
                INSERT INTO products(
                    id, seller_id, name, description, price, category, stock_quantity, created_at, updated_at
                ) VALUES (?, ?, ?, 'Integration product', 100.00, 'test', ?, now(), now())
                """,
                id,
                sellerId,
                name,
                stock
        );
    }

    private OrderDTOs.OrderItemRequest item(UUID id, String name) {
        return new OrderDTOs.OrderItemRequest(id, name, 1, new BigDecimal("100.00"));
    }

    private OrderDTOs.CreateOrderRequest request(
            String idempotencyKey,
            List<OrderDTOs.OrderItemRequest> items
    ) {
        return request(idempotencyKey,items,"AI");
    }

    private OrderDTOs.CreateOrderRequest request(String idempotencyKey,List<OrderDTOs.OrderItemRequest> items,String source) {
        return new OrderDTOs.CreateOrderRequest(
                sellerId,
                conversationId,
                idempotencyKey,
                "Integration Recipient",
                "0600000001",
                null,
                "Casablanca",
                "Integration Address",
                null,
                null,
                null,
                null,
                items,
                source
        );
    }

    private long count(String sql, UUID parameter) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, parameter);
        return value == null ? 0 : value;
    }

    private int stock(UUID id) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT stock_quantity FROM products WHERE id = ?",
                Integer.class,
                id
        );
        return value == null ? Integer.MIN_VALUE : value;
    }

    private int minimumStock() {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT MIN(stock_quantity) FROM products WHERE seller_id = ?",
                Integer.class,
                sellerId
        );
        return value == null ? Integer.MIN_VALUE : value;
    }

    @TestConfiguration
    static class BarrierConfiguration {

        @Bean
        InsertBarrierAspect insertBarrierAspect() {
            return new InsertBarrierAspect();
        }
    }

    @Aspect
    static class InsertBarrierAspect {
        private final AtomicReference<CyclicBarrier> barrier = new AtomicReference<>();
        private final AtomicInteger invocationCount = new AtomicInteger();

        void arm(int parties) {
            invocationCount.set(0);
            barrier.set(new CyclicBarrier(parties));
        }

        void reset() {
            CyclicBarrier previous = barrier.getAndSet(null);
            if (previous != null) previous.reset();
            invocationCount.set(0);
        }

        int invocationCount() {
            return invocationCount.get();
        }

        @Around("execution(* com.smarttijara.order.OrderRepository.insertOrderIfAbsent(..))")
        Object synchronizeInsert(ProceedingJoinPoint joinPoint) throws Throwable {
            invocationCount.incrementAndGet();
            CyclicBarrier current = barrier.get();
            if (current != null) {
                current.await(15, SECONDS);
                barrier.compareAndSet(current, null);
            }
            return joinPoint.proceed();
        }
    }
}
