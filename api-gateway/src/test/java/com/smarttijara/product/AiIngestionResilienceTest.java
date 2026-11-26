package com.smarttijara.product;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static com.smarttijara.testsupport.CsrfTestSupport.givenWithCsrf;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import com.smarttijara.ai.AiServiceRecoveryHandler;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import com.smarttijara.security.JwtUtils;
import io.restassured.builder.MultiPartSpecBuilder;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.ResourceAccessException;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import lombok.extern.slf4j.Slf4j;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
@Slf4j
class AiIngestionResilienceTest {

    @Container
    static final PostgreSQLContainer<?> postgres = create();

    @Container
    static final GenericContainer<?> redis = new GenericContainer<>("redis:7.2.5-alpine3.20")
            .withExposedPorts(6379)
            .waitingFor(Wait.forLogMessage(".*Ready to accept connections.*\\n", 1));

    @DynamicPropertySource
    static void dynamicProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        registry.add("smarttijara.ai-service.base-url", () -> "http://localhost:19999");
        registry.add("smarttijara.ai-service.connect-timeout", () -> "1s");
        registry.add("smarttijara.ai-service.read-timeout", () -> "1s");
        registry.add("smarttijara.evolution.base-url", () -> "http://localhost:19998");
        registry.add("smarttijara.evolution.api-key", () -> "test-api-key");
        registry.add("smarttijara.evolution.webhook-secret", () -> "test-webhook-secret-32-bytes-minimum!!");
        registry.add("smarttijara.security.jwt.secret", () -> "test-jwt-secret-32-bytes-minimum!!!");
    }

    @SpyBean(proxyTargetAware = true)
    private AiServiceRecoveryHandler recoveryHandlerSpy;

    @Autowired private AiServiceClient client;
    @Autowired private CircuitBreakerRegistry circuitBreakers;

    @Autowired
    private JwtUtils jwtUtils;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DataSource dataSource;

    @LocalServerPort
    private int port;

    private JdbcTemplate jdbcTemplate;
    private UUID sellerId;
    private String token;

    @BeforeEach
    void setUp() {
        jdbcTemplate = new JdbcTemplate(dataSource);
        Mockito.reset(recoveryHandlerSpy);
        circuitBreakers.circuitBreaker("aiIngest").reset();

        sellerId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO sellers(id, name, email, password, plan, whatsapp_status, created_at, updated_at)
                VALUES (?, ?, ?, 'hashedpw', 'FREE', 'READY', now(), now())
                """,
                sellerId,
                "Test Seller",
                "seller-" + sellerId + "@test.com"
        );
        token = jwtUtils.generateToken(sellerId, "Test Seller", Set.of("SELLER"));
    }

    @AfterEach
    void tearDown() {
        if (sellerId != null) {
            jdbcTemplate.update("DELETE FROM products WHERE seller_id = ?", sellerId);
            jdbcTemplate.update("DELETE FROM sellers WHERE id = ?", sellerId);
            sellerId = null;
        }
    }

    @Test
    @DisplayName("POST /api/products persists product and triggers one ingest recovery when AI is down")
    void productIsPersistedEvenWhenAiServiceIsCompletelyDown() throws JsonProcessingException {
        Map<String, Object> productJson = Map.of(
                "name", "AI Product " + UUID.randomUUID(),
                "description", "AI resilience test product",
                "price", new BigDecimal("99.99"),
                "category", "Electronics",
                "stockQuantity", 10);

        Response response = givenWithCsrf(port)
                .header("Authorization", "Bearer " + token)
                .contentType(ContentType.MULTIPART)
                .multiPart(new MultiPartSpecBuilder(objectMapper.writeValueAsBytes(productJson))
                        .controlName("product")
                        .mimeType(ContentType.JSON.toString())
                        .charset(StandardCharsets.UTF_8)
                        .build())
                .when()
                .post("/api/products");

        assertThat(response.getStatusCode()).isEqualTo(201);
        String productId = response.jsonPath().getString("id");
        assertThat(productId).isNotBlank();

        Integer persisted = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM products WHERE id = ? AND seller_id = ?",
                Integer.class,
                UUID.fromString(productId),
                sellerId
        );
        assertThat(persisted).isEqualTo(1);

        await().atMost(8, SECONDS).pollInterval(300, MILLISECONDS)
                .untilAsserted(() -> verify(recoveryHandlerSpy, times(1))
                        .recoverIngest(
                                any(ResourceAccessException.class),
                                any(AiModels.IngestRequest.class))
                );
    }

    @Test
    void unavailableBatchServiceOpensCircuitInsteadOfMaskingEachFailureAsRetryExhaustion() {
        CircuitBreaker circuit = circuitBreakers.circuitBreaker("aiIngest");
        var request = new AiModels.BatchIngestRequest(List.of(new AiModels.IngestRequest(
                sellerId, UUID.randomUUID().toString(), "Synthetic unreachable AI fixture", Map.of("stock", 1))));
        for (int index = 0; index < 10; index++) {
            var response = client.ingestProductBatch(request);
            assertThat(response.ingested()).isZero();
            assertThat(response.failedProductIds()).containsExactly(request.items().get(0).productId());
        }
        assertThat(circuit.getMetrics().getNumberOfFailedCalls()).isEqualTo(10);
        assertThat(circuit.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        client.ingestProductBatch(request);
        assertThat(circuit.getMetrics().getNumberOfNotPermittedCalls()).isEqualTo(1);
    }
}
