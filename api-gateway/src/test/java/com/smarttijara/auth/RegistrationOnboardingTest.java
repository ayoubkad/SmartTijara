package com.smarttijara.auth;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.client.WireMock;
import io.restassured.response.Response;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import lombok.extern.slf4j.Slf4j;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.JSON;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
@Slf4j
class RegistrationOnboardingTest {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15.7-alpine3.20")
            .withDatabaseName("smarttijara_test")
            .withUsername("test")
            .withPassword("test");

    @Container
    static final GenericContainer<?> redis = new GenericContainer<>("redis:7.2.5-alpine3.20")
            .withExposedPorts(6379)
            .waitingFor(Wait.forLogMessage(".*Ready to accept connections.*\\n", 1));

    @Container
    static final GenericContainer<?> wireMock = new GenericContainer<>("wiremock/wiremock:3.3.1-alpine")
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/__admin/health").forStatusCode(200));

    @LocalServerPort
    private int port;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private UUID createdSellerId;

    @DynamicPropertySource
    static void dynamicProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        registry.add("smarttijara.evolution.base-url", () -> "http://localhost:" + wireMock.getMappedPort(8080));
        registry.add("smarttijara.evolution.api-key", () -> "test-api-key");
        registry.add("smarttijara.evolution.webhook-secret", () -> "test-webhook-secret-32-bytes-minimum!!");
        registry.add("smarttijara.security.jwt.secret", () -> "test-jwt-secret-32-bytes-minimum!!!");
    }

    @BeforeEach
    void setUp() {
        WireMock.configureFor("localhost", wireMock.getMappedPort(8080));
        stubFor(post(urlEqualTo("/instance/create"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"qrcode":{"base64":"data:image/png;base64,iVBORw0KGgo="}}
                                """)));
    }

    @AfterEach
    void tearDown() {
        WireMock.reset();
        if (createdSellerId != null) {
            jdbcTemplate.update("DELETE FROM sellers WHERE id = ?", createdSellerId);
            redisTemplate.delete("smarttijara:wa:instance:" + createdSellerId);
            redisTemplate.delete("smarttijara:seller:name:" + createdSellerId);
            redisTemplate.delete("smarttijara:ratelimit:plan:" + createdSellerId);
            createdSellerId = null;
        }
    }

    @Test
    @DisplayName("POST /api/auth/register returns 201 and persists onboarding cache keys in Redis")
    void registerCreatesSellerTokenAndRedisOnboardingState() {
        String name = "QA Seller";
        String email = "register-" + UUID.randomUUID() + "@test.com";
        Response response = given()
                .baseUri("http://localhost")
                .port(port)
                .contentType(JSON)
                .body(Map.of(
                        "email", email,
                        "name", name,
                        "password", "password123"
                ))
                .when()
                .post("/api/auth/register");

        assertThat(response.getStatusCode()).isEqualTo(201);

        String token = response.jsonPath().getString("token");
        String sellerId = response.jsonPath().getString("sellerId");
        String qrCodeBase64 = response.jsonPath().getString("qrCodeBase64");

        assertThat(token).isNotBlank();
        assertThat(token).matches("^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$");
        assertThat(sellerId).isNotBlank();
        assertThat(UUID.fromString(sellerId)).isNotNull();
        assertThat(qrCodeBase64).startsWith("data:image/png;base64,");

        createdSellerId = UUID.fromString(sellerId);
        assertThat(redisTemplate.hasKey("smarttijara:wa:instance:" + sellerId)).isTrue();
        assertThat(redisTemplate.opsForValue().get("smarttijara:seller:name:" + sellerId)).isEqualTo(name);
        assertThat(redisTemplate.opsForValue().get("smarttijara:ratelimit:plan:" + sellerId)).isEqualTo("FREE");
    }

    @Test
    @DisplayName("POST /api/auth/register rolls back seller and WA instance if Evolution API fails")
    void registerRollsBackSellerAndWaIfEvolutionFails() {
        WireMock.reset();
        stubFor(post(urlEqualTo("/instance/create"))
                .willReturn(aResponse().withStatus(500)));
        // stub delete to succeed during compensation
        stubFor(WireMock.delete(WireMock.urlMatching("/instance/delete/.*"))
                .willReturn(aResponse().withStatus(200)));

        String email = "wa-fail-" + UUID.randomUUID() + "@test.com";
        Response response = given()
                .baseUri("http://localhost")
                .port(port)
                .contentType(JSON)
                .body(Map.of(
                        "email", email,
                        "name", "Fail Seller",
                        "password", "password123"
                ))
                .when()
                .post("/api/auth/register");

        assertThat(response.getStatusCode()).isEqualTo(500); // RegistrationFailedException -> 500 Internal Server Error

        // Verify seller is deleted
        Integer count = jdbcTemplate.queryForObject("SELECT count(*) FROM sellers WHERE email = ?", Integer.class, email);
        assertThat(count).isEqualTo(0);

        // Verify delete WA instance was called
        WireMock.verify(1, WireMock.deleteRequestedFor(WireMock.urlMatching("/instance/delete/.*")));
    }

    @org.springframework.boot.test.mock.mockito.SpyBean
    private com.smarttijara.security.JwtUtils jwtUtils;

    @Test
    @DisplayName("POST /api/auth/register rolls back fully if post-WA step fails")
    void registerRollsBackFullyIfPostWaFails() {
        // Setup successful WA creation
        stubFor(post(urlEqualTo("/instance/create"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"qrcode\":{\"base64\":\"data:image/png;base64,iVBORw0KGgo=\"}}")));
        
        stubFor(WireMock.delete(WireMock.urlMatching("/instance/delete/.*"))
                .willReturn(aResponse().withStatus(200)));

        // Mock JwtUtils to throw exception (simulating post-WA failure)
        org.mockito.Mockito.doThrow(new RuntimeException("Simulated post-WA failure"))
                .when(jwtUtils).generateToken(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());

        String email = "post-wa-fail-" + UUID.randomUUID() + "@test.com";
        Response response = given()
                .baseUri("http://localhost")
                .port(port)
                .contentType(JSON)
                .body(Map.of(
                        "email", email,
                        "name", "Post Fail Seller",
                        "password", "password123"
                ))
                .when()
                .post("/api/auth/register");

        assertThat(response.getStatusCode()).isEqualTo(500); // Or whatever RegistrationFailedException maps to

        // Verify seller is deleted
        Integer count = jdbcTemplate.queryForObject("SELECT count(*) FROM sellers WHERE email = ?", Integer.class, email);
        assertThat(count).isEqualTo(0);

        // Verify delete WA instance was called
        WireMock.verify(1, WireMock.deleteRequestedFor(WireMock.urlMatching("/instance/delete/.*")));
    }
}
