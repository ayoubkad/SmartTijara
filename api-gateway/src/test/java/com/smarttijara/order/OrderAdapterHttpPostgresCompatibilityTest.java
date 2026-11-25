package com.smarttijara.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.EvolutionWebhookStartupSynchronizer;
import com.smarttijara.auth.WhatsAppHealthCheckJob;
import com.smarttijara.conversation.FailedAgentReplyService;
import com.smarttijara.product.ProductIngestionReconciliationJob;
import com.smarttijara.webhook.EvolutionApiService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Actual Python adapter -> authenticated HTTP -> gateway transaction -> disposable PostgreSQL. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "smarttijara.orders.seller-notifications.automatic-dispatch=false",
        "smarttijara.ratelimit.enabled=false",
        "smarttijara.instagram.enabled=false",
        "spring.cache.type=none",
        "management.health.redis.enabled=false",
        "logging.level.com.smarttijara=INFO"
})
@Testcontainers
@ActiveProfiles("test")
class OrderAdapterHttpPostgresCompatibilityTest {
    @Container
    static final PostgreSQLContainer<?> postgres = com.smarttijara.testsupport.PgVectorPostgresContainer.create()
            .withTmpFs(Map.of("/var/lib/postgresql/data", "rw"));

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired CheckoutContextService checkout;
    @LocalServerPort int port;
    @MockBean StringRedisTemplate redis;
    @MockBean EvolutionApiService provider;
    @MockBean EvolutionWebhookStartupSynchronizer startupSynchronization;
    @MockBean WhatsAppHealthCheckJob healthCheck;
    @MockBean ProductIngestionReconciliationJob reconciliation;
    @MockBean FailedAgentReplyService failedReplyDispatch;
    @MockBean WhatsAppPurchaseService whatsAppPurchases;

    UUID seller, conversation, product;
    static final String PHONE = "0612345678";
    static final String PARTICIPANT = "17841400000234567";
    static final String INTERNAL_SECRET = "smarttijara-test-internal-secret-at-least-32-bytes";

    @BeforeEach @SuppressWarnings("unchecked")
    void seed() {
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(whatsAppPurchases.authorize(any())).thenAnswer(invocation -> invocation.getArgument(0));
        seller = UUID.randomUUID(); conversation = UUID.randomUUID(); product = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO sellers(id,name,email,password,created_at,updated_at)
                VALUES (?,'Synthetic adapter seller',?,'test-hash',NOW(),NOW())
                """, seller, seller + "@example.test");
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,customer_phone,status,priority_score,last_activity,created_at,updated_at)
                VALUES (?,?,'WHATSAPP','212612345678','AI_HANDLING',0,NOW(),NOW(),NOW())
                """, conversation, seller);
        jdbc.update("""
                INSERT INTO products(id,seller_id,name,description,price,category,stock_quantity,created_at,updated_at)
                VALUES (?,?,'Synthetic item','Synthetic adapter catalogue',100.00,'test',20,NOW(),NOW())
                """, product, seller);
    }

    @Test void whatsAppReceiptsPreserveExactCartAndDuplicateStockEffects() throws Exception {
        Map<String, Object> first = arguments("source-one", 2, 90.0);
        Map<String, Object> second = arguments("source-two", 2, 90.0);
        JsonNode probe = submit(first, first, second);
        assertThat(probe.at("/wires/0/status").asInt()).isEqualTo(201);
        assertThat(probe.at("/wires/1/status").asInt()).isEqualTo(200);
        assertThat(probe.at("/wires/2/status").asInt()).isEqualTo(201);
        assertThat(probe.at("/outcomes/0/outcome").asText()).isEqualTo("SUCCESS");
        assertThat(probe.at("/outcomes/1/receipt/duplicate").asBoolean()).isTrue();
        assertThat(probe.at("/outcomes/0/receipt/id").asText()).isEqualTo(probe.at("/outcomes/1/receipt/id").asText());
        assertThat(probe.at("/wires/0/payload/items/0/quantity").asInt()).isEqualTo(2);
        assertThat(new BigDecimal(probe.at("/wires/0/payload/items/0/agreedUnitPrice").asText())).isEqualByComparingTo("90.00");
        assertThat(count("orders")).isEqualTo(2);
        assertThat(count("seller_order_notifications")).isEqualTo(2);
        assertThat(stock()).isEqualTo(16);
        assertThat(jdbc.queryForObject("SELECT sum(quantity) FROM order_items WHERE order_id IN (SELECT id FROM orders WHERE seller_id=?)", Integer.class, seller)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT sum(total_amount) FROM orders WHERE seller_id=?", BigDecimal.class, seller)).isEqualByComparingTo("360.00");
        verifyNoInteractions(provider);
    }

    @Test void realStockConflictAndPriceRejectionNeverCreateOrders() throws Exception {
        JsonNode stock = submit(arguments("stock-rejection", 21, 100.0));
        assertThat(stock.at("/wires/0/status").asInt()).isEqualTo(409);
        assertThat(stock.at("/outcomes/0/outcome").asText()).isEqualTo("BUSINESS_REJECTION");
        assertThat(stock.at("/outcomes/0/reason").asText()).isEqualTo("INSUFFICIENT_STOCK");
        JsonNode price = submit(arguments("price-rejection", 1, 50.0));
        assertThat(price.at("/wires/0/status").asInt()).isEqualTo(422);
        assertThat(price.at("/outcomes/0/reason").asText()).isEqualTo("DISCOUNT_NOT_ALLOWED");
        assertThat(count("orders")).isZero();
        assertThat(count("seller_order_notifications")).isZero();
        assertThat(stock()).isEqualTo(20);
        verifyNoInteractions(provider);
    }

    @Test void currentConversationStateIsRecheckedByTheRealGateway() throws Exception {
        jdbc.update("UPDATE conversations SET status='HUMAN_TAKEN' WHERE id=?", conversation);
        JsonNode probe = submit(arguments("takeover-rejection", 1, 100.0));
        assertThat(probe.at("/wires/0/status").asInt()).isEqualTo(409);
        assertThat(probe.at("/outcomes/0/reason").asText()).isEqualTo("CHECKOUT_STATE_CHANGED");
        assertThat(count("orders")).isZero();
        assertThat(stock()).isEqualTo(20);
    }

    @Test void instagramUsesTheGatewayReadyCommandAndConsumesExactlyOnce() throws Exception {
        UUID integration = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status,token_expires_at)
                VALUES (?,?,'INSTAGRAM','17841400000123456','CONNECTED',NOW()+INTERVAL '1 day')
                """, integration, seller);
        jdbc.update("""
                UPDATE conversations SET channel='INSTAGRAM',customer_phone=NULL,integration_id=?,provider_external_id=?,last_customer_message_at=NOW() WHERE id=?
                """, integration, PARTICIPANT, conversation);
        UUID intakeRequest = UUID.randomUUID();
        String intake = source(integration, intakeRequest, "Je veux acheter Synthetic item; téléphone " + PHONE);
        var quote = checkout.prepare(new CheckoutContextService.PrepareRequest(seller, conversation, intake, intakeRequest,
                "Synthetic buyer", PHONE, "Rabat", "Synthetic address",
                List.of(new OrderDTOs.OrderItemRequest(product, "Synthetic item", 2, new BigDecimal("90.00"))), "fr"));
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,delivery_status,source_message_id,ai_request_id,ai_updated_at)
                VALUES (?,?,?,?,'AI',?,NOW()-INTERVAL '1 second','SENT',?,?,NOW()-INTERVAL '1 second')
                """, seller, conversation, integration, "mid.summary." + UUID.randomUUID(), quote.summary(), intake, intakeRequest);
        UUID approvalRequest = UUID.randomUUID();
        String approval = source(integration, approvalRequest, "Je confirme sans modification");
        var ready = checkout.review(new CheckoutContextService.ReviewRequest(seller, conversation, approval, approvalRequest,
                quote.checkoutId(), quote.summaryRequestId(), new CheckoutContextService.Decision("CONFIRM_ORDER", true, false, false)));
        assertThat(ready.status()).isEqualTo("READY");
        Map<String, Object> args = arguments(approval, 50, 1.0);
        args.put("channel", "INSTAGRAM"); args.put("user_id", PARTICIPANT);
        args.put("checkout_id", ready.checkoutId().toString()); args.put("request_id", approvalRequest.toString());
        args.put("checkout_command", mapper.convertValue(ready.orderCommand(), Map.class));
        JsonNode probe = submit(args, args);
        assertThat(probe.at("/wires/0/status").asInt()).isEqualTo(201);
        assertThat(probe.at("/wires/1/status").asInt()).isEqualTo(200);
        assertThat(probe.at("/outcomes/0/outcome").asText()).isEqualTo("SUCCESS");
        assertThat(probe.at("/wires/0/payload/items/0/quantity").asInt()).isEqualTo(2);
        assertThat(probe.at("/wires/0/payload/items/0/agreedUnitPrice").decimalValue()).isEqualByComparingTo("90.00");
        assertThat(probe.at("/wires/0/payload/deliveryName").asText()).isEqualTo("Synthetic buyer");
        assertThat(checkout.context(new CheckoutContextService.ContextRequest(seller, conversation, approval, approvalRequest)).status()).isEqualTo("CONSUMED");
        assertThat(count("orders")).isEqualTo(1); assertThat(stock()).isEqualTo(18);
        assertThat(count("seller_order_notifications")).isEqualTo(1);
        verifyNoInteractions(provider);
    }

    @Test void arabicSequentialPurchaseUsesRealPythonPreparationAndIndependentConfirmation() throws Exception {
        UUID integration = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status,token_expires_at)
                VALUES (?,?,'INSTAGRAM','17841400000123457','CONNECTED',NOW()+INTERVAL '1 day')
                """, integration, seller);
        jdbc.update("""
                UPDATE conversations SET channel='INSTAGRAM',customer_phone=NULL,integration_id=?,provider_external_id=?,last_customer_message_at=NOW() WHERE id=?
                """, integration, PARTICIPANT, conversation);
        UUID firstRequest = UUID.randomUUID();
        String firstIntake = source(integration, firstRequest, "Je veux acheter Synthetic item; téléphone " + PHONE);
        var quoteA = checkout.prepare(new CheckoutContextService.PrepareRequest(seller, conversation, firstIntake, firstRequest,
                "Synthetic buyer A", PHONE, "Rabat", "Synthetic address A",
                List.of(new OrderDTOs.OrderItemRequest(product, "Synthetic item", 1, new BigDecimal("100.00"))), "ar"));
        sentSummary(integration, firstIntake, firstRequest, quoteA);
        UUID approvalARequest = UUID.randomUUID();
        String approvalA = source(integration, approvalARequest, "اه");
        var readyA = checkout.review(new CheckoutContextService.ReviewRequest(seller, conversation, approvalA, approvalARequest,
                quoteA.checkoutId(), quoteA.summaryRequestId(), new CheckoutContextService.Decision("CONFIRM_ORDER", true, false, false)));
        JsonNode committedA = submit(instagramArguments(approvalA, approvalARequest, readyA));
        assertThat(committedA.at("/wires/0/status").asInt()).isEqualTo(201);
        UUID orderA = UUID.fromString(committedA.at("/outcomes/0/receipt/id").asText());
        Map<String, Object> persistedA = jdbc.queryForMap("SELECT id,total_amount,delivery_name,delivery_phone,status FROM orders WHERE id=?", orderA);

        UUID productB = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO products(id,seller_id,name,description,price,category,stock_quantity,created_at,updated_at)
                VALUES (?,?,'Balance Cuisine Digitale 5kg','Synthetic second product',130.00,'test',10,NOW(),NOW())
                """, productB, seller);
        UUID productRequest = UUID.randomUUID();
        String productSource = source(integration, productRequest, "سلام بغيت ميزان 5kg");
        checkout.context(new CheckoutContextService.ContextRequest(seller, conversation, productSource, productRequest));
        UUID followupRequest = UUID.randomUUID();
        String followupSource = source(integration, followupRequest, "اه عجبني هذا صيفطو ليا");
        checkout.context(new CheckoutContextService.ContextRequest(seller, conversation, followupSource, followupRequest));
        UUID deliveryRequest = UUID.randomUUID();
        String deliverySource = source(integration, deliveryRequest,
                "الاسم Synthetic buyer B، الرباط، Synthetic address B، هاتف التوصيل " + PHONE);
        var fresh = checkout.context(new CheckoutContextService.ContextRequest(seller, conversation, deliverySource, deliveryRequest));
        Map<String, Object> candidate = Map.of("delivery_name", "Synthetic buyer B", "delivery_phone", PHONE,
                "city", "Rabat", "address", "Synthetic address B",
                "items", List.of(Map.of("product_id", productB.toString(), "quantity", 2, "agreed_unit_price", 130.0)),
                "purchase_intent", Map.of("intent", "NEW_PURCHASE_INTENT", "ambiguous", false));
        JsonNode prepared = prepare(deliverySource, deliveryRequest, fresh, candidate,
                "اه عجبني هذا صيفطو ليا", productB);
        assertThat(prepared.at("/wires/0/status").asInt())
                .as("A new contextual purchase must prepare B rather than return CHECKOUT_NEW_PURCHASE_REQUIRED")
                .isEqualTo(200);
        JsonNode evidence = prepared.at("/wires/0/payload/purchaseEvidence");
        assertThat(evidence).isEqualTo(mapper.valueToTree(fresh).path("purchaseEvidence"));
        assertThat(evidence.path("previousCheckoutId").asText()).isEqualTo(quoteA.checkoutId().toString());
        assertThat(evidence.path("sourceMessageIds")).isEqualTo(mapper.valueToTree(List.of(productSource, followupSource, deliverySource)));
        assertThat(prepared.at("/wires/0/payload/purchaseIntent/intent").asText()).isEqualTo("NEW_PURCHASE_INTENT");
        var quoteB = mapper.treeToValue(prepared.at("/wires/0/body"), CheckoutContextService.ContextResponse.class);
        assertThat(quoteB.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(quoteB.checkoutId()).isNotEqualTo(quoteA.checkoutId());
        assertThat(prepared.at("/preparations/0/agent_reply").asText()).isEqualTo(quoteB.summary());
        assertThat(count("orders")).isEqualTo(1);
        assertThat(stock()).isEqualTo(19);
        assertThat(jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id=?", Integer.class, productB)).isEqualTo(10);

        JsonNode beforeSummary = submit(instagramArguments(deliverySource, deliveryRequest, quoteB));
        assertThat(beforeSummary.at("/wires/0/status").asInt()).isEqualTo(409);
        assertThat(count("orders")).isEqualTo(1);
        sentSummary(integration, deliverySource, deliveryRequest, quoteB);
        assertThatThrownBy(() -> checkout.review(new CheckoutContextService.ReviewRequest(seller, conversation, approvalA, approvalARequest,
                quoteB.checkoutId(), quoteB.summaryRequestId(), new CheckoutContextService.Decision("CONFIRM_ORDER", true, false, false))))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("CHECKOUT_SOURCE_SUPERSEDED");
        assertThat(count("orders")).isEqualTo(1);
        UUID approvalBRequest = UUID.randomUUID();
        String approvalB = source(integration, approvalBRequest, "اه كنأكد هاد الطلب الجديد بلا تغيير");
        var readyB = checkout.review(new CheckoutContextService.ReviewRequest(seller, conversation, approvalB, approvalBRequest,
                quoteB.checkoutId(), quoteB.summaryRequestId(), new CheckoutContextService.Decision("CONFIRM_ORDER", true, false, false)));
        assertThat(readyB.status()).isEqualTo("READY");
        Map<String, Object> submitB = instagramArguments(approvalB, approvalBRequest, readyB);
        JsonNode committedB = submit(submitB, submitB);
        assertThat(committedB.at("/wires/0/status").asInt()).isEqualTo(201);
        assertThat(committedB.at("/wires/1/status").asInt()).isEqualTo(200);
        assertThat(committedB.at("/wires/0/payload/items/0/productId").asText()).isEqualTo(productB.toString());
        assertThat(committedB.at("/wires/0/payload/items/0/quantity").asInt()).isEqualTo(2);
        assertThat(committedB.at("/wires/0/payload/items/0/agreedUnitPrice").decimalValue()).isEqualByComparingTo("130.00");
        assertThat(committedB.at("/outcomes/0/receipt/id").asText()).isNotEqualTo(orderA.toString());
        assertThat(committedB.at("/outcomes/0/receipt/id").asText()).isEqualTo(committedB.at("/outcomes/1/receipt/id").asText());
        assertThat(count("orders")).isEqualTo(2);
        assertThat(count("seller_order_notifications")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id=?", Integer.class, productB)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT total_amount FROM orders WHERE seller_id=? AND id<>?", BigDecimal.class, seller, orderA))
                .isEqualByComparingTo("260.00");
        assertThat(jdbc.queryForObject("SELECT quantity FROM order_items WHERE order_id=?", Integer.class, orderA)).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT id,total_amount,delivery_name,delivery_phone,status FROM orders WHERE id=?", orderA)).isEqualTo(persistedA);
        assertThat(stock()).isEqualTo(19);
        assertThat(checkout.context(new CheckoutContextService.ContextRequest(seller, conversation, approvalB, approvalBRequest)).status()).isEqualTo("CONSUMED");
        verifyNoInteractions(provider);
    }

    private void sentSummary(UUID integration, String source, UUID request, CheckoutContextService.ContextResponse quote) {
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,delivery_status,source_message_id,ai_request_id,ai_updated_at)
                VALUES (?,?,?,?,'AI',?,NOW()-INTERVAL '1 second','SENT',?,?,NOW()-INTERVAL '1 second')
                """, seller, conversation, integration, "mid.summary." + UUID.randomUUID(), quote.summary(), source, request);
    }

    private Map<String, Object> instagramArguments(String source, UUID request, CheckoutContextService.ContextResponse context) {
        Map<String, Object> args = arguments(source, 50, 1.0);
        args.put("channel", "INSTAGRAM"); args.put("user_id", PARTICIPANT);
        args.put("checkout_id", context.checkoutId().toString()); args.put("request_id", request.toString());
        args.put("checkout_command", mapper.convertValue(context.orderCommand(), Map.class));
        return args;
    }

    private JsonNode prepare(String source, UUID request, CheckoutContextService.ContextResponse context,
                             Map<String, Object> arguments, String text, UUID candidateProduct) throws Exception {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("seller_id", seller.toString()); req.put("conversation_id", conversation.toString());
        req.put("user_id", PARTICIPANT); req.put("message_id", source); req.put("request_id", request.toString());
        req.put("channel", "INSTAGRAM"); req.put("message", text); req.put("message_fragments", List.of(text));
        req.put("history", List.of()); req.put("custom_prompt", ""); req.put("reply_language", "ar");
        req.put("checkout_context", mapper.convertValue(context, Map.class));
        return probe(Map.of("preparations", List.of(Map.of("request", req, "arguments", arguments, "text", text)),
                "products", List.of(Map.of("id", candidateProduct.toString(), "name", "Balance Cuisine Digitale 5kg"))), 1);
    }

    private String source(UUID integration, UUID request, String text) {
        String message = "mid.synthetic." + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,created_at,source_kind,source_subtype,attachment_count,ai_processing_status,ai_request_id,ai_updated_at)
                VALUES (?,?,?,?,'CUSTOMER',?,NOW(),NOW(),'SUPPORTED_TEXT','TEXT',0,'GENERATING',?,NOW())
                """, seller, conversation, integration, message, text, request);
        return message;
    }

    private Map<String, Object> arguments(String message, int quantity, double price) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("seller_id", seller.toString()); args.put("conversation_id", conversation.toString());
        args.put("user_id", "212612345678"); args.put("message_id", message);
        args.put("delivery_name", "Synthetic recipient"); args.put("delivery_phone", PHONE);
        args.put("city", "Rabat"); args.put("address", "Synthetic address"); args.put("reply_language", "fr");
        args.put("items", List.of(Map.of("product_id", product.toString(), "product_name", "Synthetic item",
                "quantity", quantity, "agreed_unit_price", price)));
        return args;
    }

    @SafeVarargs
    private final JsonNode submit(Map<String, Object>... arguments) throws Exception {
        return probe(Map.of("submissions", List.of(arguments)), arguments.length);
    }

    private JsonNode probe(Map<String, Object> operations, int expectedHttpCalls) throws Exception {
        Path root = Path.of(System.getProperty("smarttijara.adapter.root", "..")).toAbsolutePath().normalize();
        String python = System.getProperty("smarttijara.adapter.python");
        assertThat(python).as("Explicit Python interpreter for the isolated adapter probe").isNotBlank();
        Path script = Path.of("src/test/resources/order_adapter_http_probe.py").toAbsolutePath();
        Path errors = Files.createTempFile("smarttijara-adapter-probe-", ".stderr");
        try {
            ProcessBuilder builder = new ProcessBuilder(python, script.toString());
            builder.environment().clear();
            builder.environment().put("PATH", "/usr/bin:/bin");
            builder.environment().put("PYTHONDONTWRITEBYTECODE", "1");
            builder.redirectError(errors.toFile());
            Process process = builder.start();
            Map<String, Object> spec = new LinkedHashMap<>(operations);
            spec.put("root", root.toString()); spec.put("baseUrl", "http://127.0.0.1:" + port);
            spec.put("internalSecret", INTERNAL_SECRET);
            try (var input = process.getOutputStream()) { input.write(mapper.writeValueAsBytes(spec)); }
            boolean completed = process.waitFor(40, TimeUnit.SECONDS);
            if (!completed) process.destroyForcibly();
            assertThat(completed).as("Python probe completes within its HTTP budget").isTrue();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.exitValue()).withFailMessage(Files.readString(errors)).isZero();
            JsonNode result = mapper.readTree(output);
            assertThat(result.path("wires").size()).isEqualTo(expectedHttpCalls);
            return result;
        } finally { Files.deleteIfExists(errors); }
    }

    private int count(String table) { return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE seller_id=?", Integer.class, seller); }
    private int stock() { return jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id=?", Integer.class, product); }
}
