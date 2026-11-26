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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
@ActiveProfiles("test")

class OrderAmendmentPostgresIntegrationTest {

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

    @Autowired private OrderAmendmentService amendments;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();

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
        valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new DataAccessResourceFailureException("Redis intentionally unavailable in DB race test"));
        when(whatsAppPurchases.authorize(any())).thenAnswer(invocation -> invocation.getArgument(0));

        sellerId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        productId = UUID.randomUUID();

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


    private OrderDTOs.OrderResponse createOrder() { return orderService.createOrder(request("create", List.of(item(productId, "Concurrency Product")))); }
    private AmendOrderRequest amendRequest(String message, String number, Object items, String address) {
        return new AmendOrderRequest(sellerId, conversationId, message, number,
            items == null ? null : mapper.valueToTree(items), null, null, null,
            address == null ? null : mapper.valueToTree(address));
    }
    private List<java.util.Map<String,Object>> cart(int quantity) { return List.of(java.util.Map.of("productId",productId.toString(),"quantity",quantity)); }
    private long logs() { return count("SELECT count(*) FROM order_amendments WHERE seller_id=?", sellerId); }
    private int quantity(UUID order) { return jdbcTemplate.queryForObject("SELECT sum(quantity) FROM order_items WHERE order_id=?", Integer.class, order); }
    private <T> List<T> concurrent(List<java.util.concurrent.Callable<T>> actions) throws Exception {
        var executor = Executors.newFixedThreadPool(actions.size());
        var barrier = new CyclicBarrier(actions.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (var action : actions) futures.add(executor.submit(() -> { barrier.await(15, SECONDS); return action.call(); }));
            List<T> results = new ArrayList<>();
            for (var future : futures) results.add(future.get(30, SECONDS));
            return results;
        } finally { executor.shutdownNow(); }
    }
    @Test void increaseDecreaseAndOldRetry() {
        var order = createOrder();
        var m2 = amendRequest("M2", order.orderNumber(), cart(2), null);
        assertThat(amendments.amend(m2).amended()).isTrue();
        assertThat(stock(productId)).isEqualTo(8);
        assertThat(amendments.amend(m2).duplicate()).isTrue();
        amendments.amend(amendRequest("M3", order.orderNumber(), cart(3), null));
        var retry = amendments.amend(m2);
        assertThat(retry.duplicate()).isTrue(); assertThat(retry.amended()).isFalse();
        assertThat(quantity(order.id())).isEqualTo(3); assertThat(stock(productId)).isEqualTo(7);
        amendments.amend(amendRequest("M4", order.orderNumber(), cart(1), null));
        assertThat(stock(productId)).isEqualTo(9); assertThat(logs()).isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject("SELECT version FROM orders WHERE id=?",Long.class,order.id())).isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM order_amendments WHERE resulting_order_version=previous_order_version+1 AND seller_id=?",Long.class,sellerId)).isEqualTo(3);
    }
    @Test void addRemoveAndPreservePrice() {
        var order = createOrder(); UUID b=UUID.randomUUID(); insertProduct(b,"B",10);
        jdbcTemplate.update("UPDATE products SET price=200 WHERE id=?", productId);
        var desired = new ArrayList<>(cart(1)); desired.add(java.util.Map.of("productId",b.toString(),"quantity",2,"agreedUnitPrice",1));
        var result = amendments.amend(amendRequest("add",null,desired,null));
        assertThat(result.order().id()).isEqualTo(order.id()); assertThat(result.order().orderNumber()).isEqualTo(order.orderNumber());
        assertThat(result.order().totalAmount()).isEqualByComparingTo("300"); assertThat(stock(b)).isEqualTo(8);
        amendments.amend(amendRequest("remove",null,cart(1),null)); assertThat(stock(b)).isEqualTo(10);
        assertThat(quantity(order.id())).isEqualTo(1);
    }
    @Test void deliveryOnlyAndEmptyAndNoChange() {
        var order=createOrder();
        var result=amendments.amend(amendRequest("address",null,null,"New address"));
        assertThat(result.order().shippingAddress()).isEqualTo("New address");
        assertThat(quantity(order.id())).isEqualTo(1); assertThat(stock(productId)).isEqualTo(9);
        assertThatThrownBy(() -> amendments.amend(amendRequest("empty",null,List.of(),null))).hasMessage("EMPTY_CART_NOT_ALLOWED");
        assertThatThrownBy(() -> amendments.amend(amendRequest("none",null,null,null))).hasMessage("NO_CHANGES_REQUESTED");
    }
    @Test void ambiguityStatusAndTenantBoundaries() {
        var order=createOrder(); orderService.createOrder(request("second",List.of(item(productId,"Concurrency Product"))));
        assertThatThrownBy(() -> amendments.amend(amendRequest("ambiguous",null,cart(2),null))).hasMessage("AMBIGUOUS_TARGET_ORDER");
        orderService.updateOrderStatus(sellerId,order.id(),OrderStatus.SHIPPED);
        assertThatThrownBy(() -> amendments.amend(amendRequest("shipped",order.orderNumber(),cart(2),null))).hasMessage("ORDER_NOT_AMENDABLE");
        var foreign = new AmendOrderRequest(UUID.randomUUID(),conversationId,"foreign",order.orderNumber(),mapper.valueToTree(cart(2)),null,null,null,null);
        assertThatThrownBy(() -> amendments.amend(foreign)).hasMessage("NO_AMENDABLE_ORDER");
        var otherConversation = new AmendOrderRequest(sellerId,UUID.randomUUID(),"foreign-conv",order.orderNumber(),mapper.valueToTree(cart(2)),null,null,null,null);
        assertThatThrownBy(() -> amendments.amend(otherConversation)).hasMessage("NO_AMENDABLE_ORDER");
    }
    @Test void rollbackIncludingEarlierRestockAndNoEvents() {
        var order=createOrder(); UUID b=UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff"); insertProduct(b,"Unavailable",0);
        org.mockito.Mockito.clearInvocations(redisTemplate);
        var desired=List.of(java.util.Map.of("productId",b.toString(),"quantity",1));
        assertThatThrownBy(() -> amendments.amend(amendRequest("fail",null,desired,"Should roll back"))).isInstanceOf(InsufficientStockException.class);
        assertThat(stock(productId)).isEqualTo(9); assertThat(stock(b)).isZero(); assertThat(quantity(order.id())).isEqualTo(1); assertThat(logs()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT shipping_address FROM orders WHERE id=?",String.class,order.id())).isEqualTo("Integration Address");
        verify(redisTemplate,never()).delete(anyString()); verify(redisTemplate,never()).convertAndSend(anyString(),anyString());
        jdbcTemplate.update("UPDATE products SET stock_quantity=1 WHERE id=?",b);
        assertThat(amendments.amend(amendRequest("fail",null,desired,"Should roll back")).amended()).isTrue();
    }
    @Test void fiveConcurrentRetriesWithRedisUnavailable() throws Exception {
        var order=createOrder(); var req=amendRequest("same",null,cart(2),null);
        List<java.util.concurrent.Callable<OrderAmendmentService.Result>> calls=new ArrayList<>();
        for(int i=0;i<5;i++) calls.add(() -> amendments.amend(req));
        var results=concurrent(calls);
        assertThat(results.stream().filter(OrderAmendmentService.Result::amended).count()).isEqualTo(1);
        assertThat(results.stream().filter(OrderAmendmentService.Result::duplicate).count()).isEqualTo(4);
        assertThat(quantity(order.id())).isEqualTo(2); assertThat(stock(productId)).isEqualTo(8); assertThat(logs()).isEqualTo(1);
    }
    @Test void distinctConcurrentAmendmentsSerializeWithRedisUnavailable() throws Exception {
        var order=createOrder();
        concurrent(List.of(() -> amendments.amend(amendRequest("two",null,cart(2),null)),() -> amendments.amend(amendRequest("three",null,cart(3),null))));
        int qty=quantity(order.id()); assertThat(qty).isIn(2,3); assertThat(stock(productId)).isEqualTo(10-qty); assertThat(logs()).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT new_total FROM order_amendments WHERE order_id=? ORDER BY resulting_order_version DESC LIMIT 1",BigDecimal.class,order.id())).isEqualByComparingTo(BigDecimal.valueOf(qty*100));
    }
    @Test void amendmentCancelAndShipRaces() throws Exception {
        for(var status:List.of(OrderStatus.CANCELLED,OrderStatus.SHIPPED)) {
            var order=orderService.createOrder(request(status.name(),List.of(item(productId,"Concurrency Product"))));
            int before=stock(productId);
            concurrent(List.<java.util.concurrent.Callable<Object>>of(() -> {
                try { return amendments.amend(amendRequest(status.name(),order.orderNumber(),cart(2),null)); }
                catch(OrderServiceException ex) { assertThat(ex.getErrorCode()).isEqualTo(OrderDTOs.OrderErrorCode.ORDER_NOT_AMENDABLE); return ex; }
            }, () -> orderService.updateOrderStatus(sellerId,order.id(),status)));
            assertThat(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id=?",String.class,order.id())).isEqualTo(status.name());
            assertThat(stock(productId)).isEqualTo(status==OrderStatus.CANCELLED ? before+1 : before-(quantity(order.id())-1));
            orderService.updateOrderStatus(sellerId,order.id(),status);
            assertThatThrownBy(() -> amendments.amend(amendRequest("after"+status,order.orderNumber(),cart(3),null))).hasMessage("ORDER_NOT_AMENDABLE");
        }
    }
    @Test void creationRetryAndIntentionalNewIdenticalOrder() {
        var first=createOrder(); assertThat(createOrder().duplicate()).isTrue(); assertThat(logs()).isZero();
        var second=orderService.createOrder(request("new-message",List.of(item(productId,"Concurrency Product"))));
        assertThat(second.id()).isNotEqualTo(first.id()); assertThat(stock(productId)).isEqualTo(8);
    }
    @Test void canonicalDuplicateAggregationAndPhoneNormalization() {
        createOrder(); var doubled=new ArrayList<>(cart(1)); doubled.addAll(cart(1));
        amendments.amend(amendRequest("canonical",null,doubled,null));
        assertThat(amendments.amend(amendRequest("canonical",null,cart(2),null)).duplicate()).isTrue();
        var req=new AmendOrderRequest(sellerId,conversationId,"phone",null,null,null,mapper.valueToTree("0612345678"),null,null);
        assertThat(amendments.amend(req).order().deliveryPhone()).isEqualTo("212612345678");
    }
    @Test void authoritativeDiscountBoundary() {
        var allowed=new OrderDTOs.OrderItemRequest(productId,"Concurrency Product",1,new BigDecimal("85.00"));
        var order=orderService.createOrder(request("allowed",List.of(allowed)));
        assertThat(amendments.amend(amendRequest("more",order.orderNumber(),cart(2),null)).order().totalAmount()).isEqualByComparingTo("170");
        var denied=new OrderDTOs.OrderItemRequest(productId,"Concurrency Product",1,new BigDecimal("84.99"));
        assertThatThrownBy(() -> orderService.createOrder(request("denied",List.of(denied)))).isInstanceOf(DiscountNotAllowedException.class);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"17841400000123456", "212600000099", "not-a-phone", "123"})
    void instagramDeliveryPatchRejectsScopedIdentityAndInvalidPhoneWithoutSideEffects(String phone) {
        var order=createOrder();
        markInstagramConversation();
        var req=new AmendOrderRequest(sellerId,conversationId,"invalid-ig-phone",order.orderNumber(),
                mapper.valueToTree(cart(2)),null,mapper.valueToTree(phone),null,null);
        assertThatThrownBy(() -> amendments.amend(req))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("INSTAGRAM_CHECKOUT_PHONE_REQUIRED");
        assertThat(logs()).isZero();
        assertThat(quantity(order.id())).isEqualTo(1);
        assertThat(stock(productId)).isEqualTo(9);
        assertThat(jdbcTemplate.queryForObject("SELECT delivery_phone FROM orders WHERE id=?",String.class,order.id()))
                .isEqualTo("212600000001");
        assertThat(jdbcTemplate.queryForObject("SELECT version FROM orders WHERE id=?",Long.class,order.id())).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT customer_phone FROM conversations WHERE id=?",String.class,conversationId)).isNull();
    }

    @Test void instagramAmendmentWithCollectedDeliveryPhonePreservesNullCustomerPhoneAndOneConfirmation() {
        var order=createOrder();
        markInstagramConversation();
        var req=new AmendOrderRequest(sellerId,conversationId,"valid-ig-phone",order.orderNumber(),null,null,
                mapper.valueToTree("0600000005"),null,null);
        assertThat(amendments.amend(req).order().deliveryPhone()).isEqualTo("212600000005");
        assertThat(amendments.amend(req).duplicate()).isTrue();
        assertThat(logs()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT customer_phone FROM conversations WHERE id=?",String.class,conversationId)).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM seller_order_notifications WHERE order_id=?",Integer.class,order.id())).isEqualTo(1);
    }

    @Test void instagramCartAmendmentDoesNotRequireAParticipantPhoneOrReconfirm() {
        var order=createOrder();
        markInstagramConversation();
        assertThat(amendments.amend(amendRequest("ig-cart",order.orderNumber(),cart(2),null)).amended()).isTrue();
        assertThat(quantity(order.id())).isEqualTo(2);
        assertThat(stock(productId)).isEqualTo(8);
        assertThat(jdbcTemplate.queryForObject("SELECT customer_phone FROM conversations WHERE id=?",String.class,conversationId)).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM seller_order_notifications WHERE order_id=?",Integer.class,order.id())).isEqualTo(1);
    }

    private void markInstagramConversation() {
        UUID integration=UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status) VALUES (?,?,'INSTAGRAM',?,'CONNECTED')",
                integration,sellerId,integration.toString());
        jdbcTemplate.update("UPDATE conversations SET channel='INSTAGRAM',integration_id=?,provider_external_id='212600000099',customer_phone=NULL WHERE id=? AND seller_id=?",
                integration,conversationId,sellerId);
    }

    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Test void afterCommitOnlyAndAuditReservationRollsBackWithOuterTransaction() {
        var order=createOrder();
        org.mockito.Mockito.clearInvocations(redisTemplate);
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            amendments.amend(amendRequest("outer",null,cart(2),null));
            verify(redisTemplate,never()).delete(anyString());
            verify(redisTemplate,never()).convertAndSend(anyString(),anyString());
            status.setRollbackOnly();
        });
        assertThat(logs()).isZero(); assertThat(quantity(order.id())).isEqualTo(1); assertThat(stock(productId)).isEqualTo(9);
        verify(redisTemplate,never()).delete(anyString());
        tx.executeWithoutResult(status -> {
            amendments.amend(amendRequest("outer",null,cart(2),null));
            verify(redisTemplate,never()).delete(anyString());
        });
        verify(redisTemplate,times(1)).delete(anyString());
        verify(redisTemplate,times(1)).convertAndSend(anyString(),anyString());
    }
    @Test void unlimitedStockAndExplicitNullPatch() throws Exception {
        // Production schema currently disallows NULL; exercise the repository's legacy unlimited-stock
        // behavior in a rolled-back transaction without changing the application migration contract.
        new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbcTemplate.execute("ALTER TABLE products ALTER COLUMN stock_quantity DROP NOT NULL");
            jdbcTemplate.update("UPDATE products SET stock_quantity=NULL WHERE id=?",productId);
            createOrder(); amendments.amend(amendRequest("up",null,cart(3),null));
            amendments.amend(amendRequest("down",null,cart(1),null));
            assertThat(jdbcTemplate.queryForObject("SELECT stock_quantity FROM products WHERE id=?",Integer.class,productId)).isNull();
            status.setRollbackOnly();
        });
        var req=mapper.readValue("{\"sellerId\":\""+sellerId+"\",\"conversationId\":\""+conversationId+"\",\"messageId\":\"null\",\"shippingAddress\":null}",AmendOrderRequest.class);
        assertThatThrownBy(() -> amendments.amend(req)).isInstanceOf(IllegalArgumentException.class);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value=OrderStatus.class, names={"SHIPPED","DELIVERED","CANCELLED"})
    void rejectsEveryNonAmendableStatus(OrderStatus status) {
        var order=createOrder(); orderService.updateOrderStatus(sellerId,order.id(),status);
        assertThatThrownBy(() -> amendments.amend(amendRequest("reject",order.orderNumber(),cart(2),null))).hasMessage("ORDER_NOT_AMENDABLE");
        assertThat(logs()).isZero();
    }
    @Test void internalEndpointDeserializesDeliveryOnlyPatch() throws Exception {
        var order=createOrder();
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new OrderAmendmentController(amendments)).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/internal/orders/amend")
            .contentType("application/json").content(mapper.writeValueAsString(java.util.Map.of(
                "sellerId",sellerId.toString(),"conversationId",conversationId.toString(),"messageId","http",
                "shippingAddress","New HTTP address"))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.amended").value(true))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.order.id").value(order.id().toString()));
        assertThat(stock(productId)).isEqualTo(9);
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
                "AI"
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

}
