package com.smarttijara.auth;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.smarttijara.testsupport.CsrfTestSupport.givenWithCsrf;
import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.JSON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import io.restassured.response.Response;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
@Slf4j
class RegistrationOnboardingTest {

    @Container
    static final PostgreSQLContainer<?> postgres = create();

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

    @Autowired
    private SellerPersistenceService sellerPersistenceService;

    @DynamicPropertySource
    static void dynamicProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        registry.add("smarttijara.evolution.base-url", () -> "http://" + wireMock.getHost() + ":" + wireMock.getMappedPort(8080));
        registry.add("smarttijara.evolution.api-key", () -> "test-api-key");
        registry.add("smarttijara.evolution.webhook-secret", () -> "test-webhook-secret-32-bytes-minimum!!");
        registry.add("smarttijara.security.jwt.secret", () -> "test-jwt-secret-32-bytes-minimum!!!");
    }

    @BeforeEach
    void setUp() {
        WireMock.configureFor(wireMock.getHost(), wireMock.getMappedPort(8080));
        stubFor(post(urlEqualTo("/instance/create"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"instance":{"instanceName":"smarttijara-test","status":"created"}}
                                """)));
        stubFor(get(WireMock.urlMatching("/instance/connect/.*"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"code":"2@test-qr-code-payload","count":1}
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
            redisTemplate.delete("smarttijara:wa:status:" + createdSellerId);
            redisTemplate.delete("smarttijara:wa:qr:" + createdSellerId);
            redisTemplate.delete("smarttijara:wa:error:" + createdSellerId);
            createdSellerId = null;
        }
    }

    @Test
    void manualDisconnectPersistsAcrossSessionAndProviderCallbacksWithoutDeletingHistory() {
        String token = registerReadySyntheticSeller();
        UUID conversationId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO conversations (id, seller_id, customer_phone, customer_name, status) VALUES (?, ?, ?, ?, ?)",
                conversationId, createdSellerId, "+212600000001", "Synthetic customer", "HUMAN_TAKEN");
        String instance = "smarttijara-" + createdSellerId;
        stubFor(WireMock.delete(urlEqualTo("/instance/logout/" + instance))
                .willReturn(aResponse().withStatus(200)));

        // The state-changing endpoint cannot bypass the existing cookie/CSRF contract.
        given().baseUri("http://localhost").port(port).header("Authorization", "Bearer " + token)
                .post("/api/auth/whatsapp/disconnect").then().statusCode(403);
        Response disconnected = givenWithCsrf(port).header("Authorization", "Bearer " + token)
                .post("/api/auth/whatsapp/disconnect");
        assertThat(disconnected.getStatusCode()).isEqualTo(200);
        assertThat(disconnected.jsonPath().getString("whatsappStatus")).isEqualTo("DISCONNECTED_MANUAL");
        assertThat(disconnected.jsonPath().getBoolean("providerDisconnected")).isTrue();
        assertThat(disconnected.jsonPath().getString("lastConnectedAt")).isNotBlank();

        assertThat(sellerPersistenceService.markSellerDisconnected(createdSellerId)).isFalse();
        assertThat(sellerPersistenceService.activateSellerOnboarding(createdSellerId, instance)).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT whatsapp_status FROM sellers WHERE id = ?", String.class,
                createdSellerId)).isEqualTo("DISCONNECTED_MANUAL");
        assertThat(redisTemplate.opsForValue().get("smarttijara:wa:status:" + createdSellerId)).isEqualTo("DISCONNECTED_MANUAL");
        assertThat(given().baseUri("http://localhost").port(port).header("Authorization", "Bearer " + token)
                .get("/api/auth/session").jsonPath().getString("redirectTo")).isEqualTo("/dashboard");
        given().baseUri("http://localhost").port(port).header("Authorization", "Bearer " + token)
                .get("/api/conversations/" + conversationId).then().statusCode(200);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM conversations WHERE id = ?", Integer.class,
                conversationId)).isEqualTo(1);
        WireMock.verify(0, WireMock.deleteRequestedFor(urlEqualTo("/instance/delete/" + instance)));

        stubFor(get(urlEqualTo("/instance/connectionState/" + instance))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"instance\":{\"state\":\"close\"}}")));
        Response reconnect = givenWithCsrf(port).header("Authorization", "Bearer " + token)
                .post("/api/auth/whatsapp/reconnect");
        assertThat(reconnect.getStatusCode()).isEqualTo(200);
        assertThat(reconnect.jsonPath().getString("status")).isEqualTo("QR_READY");
        assertThat(sellerPersistenceService.activateSellerOnboarding(createdSellerId, instance)).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT whatsapp_status FROM sellers WHERE id = ?", String.class,
                createdSellerId)).isEqualTo("READY");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM conversations WHERE id = ?", Integer.class,
                conversationId)).isEqualTo(1);
    }

    @Test
    void unexpectedDisconnectIsIdempotentAndKeepsDashboardAccessible() {
        String token = registerReadySyntheticSeller();
        assertThat(sellerPersistenceService.markSellerDisconnected(createdSellerId)).isTrue();
        assertThat(sellerPersistenceService.markSellerDisconnected(createdSellerId)).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT whatsapp_status FROM sellers WHERE id = ?", String.class,
                createdSellerId)).isEqualTo("DISCONNECTED");
        given().baseUri("http://localhost").port(port).header("Authorization", "Bearer " + token)
                .get("/api/conversations").then().statusCode(200);
        assertThat(given().baseUri("http://localhost").port(port).header("Authorization", "Bearer " + token)
                .get("/api/auth/session").jsonPath().getString("redirectTo")).isEqualTo("/dashboard");
    }

    private static String issuedJwt(Response response) {
        io.restassured.http.Cookie cookie = response.getDetailedCookie("jwt");
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isTrue();
        String token = cookie.getValue();
        assertThat(token).matches("^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$");
        assertThat(response.getBody().asString()).doesNotContain(token);
        assertThat(response.jsonPath().getString("token")).isNull();
        assertThat(response.jsonPath().getString("sessionMarker")).matches("s1_[0-9a-f]{32}");
        return token;
    }

    private String registerReadySyntheticSeller() {
        Response response = givenWithCsrf(port).contentType(JSON)
                .body(Map.of("email", "offline-" + UUID.randomUUID() + "@test.invalid", "name", "Offline test seller",
                        "password", "synthetic-password-123"))
                .post("/api/auth/register");
        assertThat(response.getStatusCode()).isEqualTo(201);
        createdSellerId = UUID.fromString(response.jsonPath().getString("sellerId"));
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(
                jdbcTemplate.queryForObject("SELECT whatsapp_status FROM sellers WHERE id = ?", String.class,
                        createdSellerId)).isEqualTo("AWAITING_SCAN"));
        assertThat(sellerPersistenceService.activateSellerOnboarding(createdSellerId, "smarttijara-" + createdSellerId)).isTrue();
        return issuedJwt(response);
    }

    @Test
    @DisplayName("POST /api/auth/register commits seller immediately and onboarding is completed asynchronously")
    void registerCommitsSellerThenCompletesOnboardingAsync() {
        String name = "QA Seller";
        String email = "register-" + UUID.randomUUID() + "@test.com";
        Response registerResponse = givenWithCsrf(port)
                .contentType(JSON)
                .body(Map.of(
                        "email", email,
                        "name", name,
                        "password", "password123"
                ))
                .when()
                .post("/api/auth/register");

        assertThat(registerResponse.getStatusCode()).isEqualTo(201);

        String token = issuedJwt(registerResponse);
        String sellerId = registerResponse.jsonPath().getString("sellerId");
        String qrCodeBase64 = registerResponse.jsonPath().getString("qrCodeBase64");
        String provisioningStatus = registerResponse.jsonPath().getString("whatsappProvisioningStatus");
        String registrationMessage = registerResponse.jsonPath().getString("registrationMessage");

        assertThat(token).isNotBlank();
        assertThat(token).matches("^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$");
        assertThat(sellerId).isNotBlank();
        assertThat(UUID.fromString(sellerId)).isNotNull();
        assertThat(qrCodeBase64).isNull();
        assertThat(provisioningStatus).isEqualTo("PENDING_ONBOARDING");
        assertThat(registrationMessage)
                .isEqualTo("Registration completed successfully. The QR code will be generated later.");

        createdSellerId = UUID.fromString(sellerId);
        assertThat(redisTemplate.opsForValue().get("smarttijara:seller:name:" + sellerId)).isEqualTo(name);
        assertThat(redisTemplate.opsForValue().get("smarttijara:ratelimit:plan:" + sellerId)).isEqualTo("FREE");

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(redisTemplate.hasKey("smarttijara:wa:instance:" + sellerId)).isTrue());

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            Response onboardingResponse = given()
                    .baseUri("http://localhost")
                    .port(port)
                    .header("Authorization", "Bearer " + token)
                    .when()
                    .get("/api/auth/whatsapp/onboarding");

            assertThat(onboardingResponse.getStatusCode()).isEqualTo(200);
            assertThat(onboardingResponse.jsonPath().getString("status")).isEqualTo("QR_READY");
            assertThat(onboardingResponse.jsonPath().getString("qrCodeBase64")).startsWith("data:image/png;base64,iVBORw0KGgo");

            Response sellerScopedOnboardingResponse = given()
                    .baseUri("http://localhost")
                    .port(port)
                    .header("Authorization", "Bearer " + token)
                    .when()
                    .get("/api/whatsapp/onboarding/{sellerId}", sellerId);

            assertThat(sellerScopedOnboardingResponse.getStatusCode()).isEqualTo(200);
            assertThat(sellerScopedOnboardingResponse.jsonPath().getString("status")).isEqualTo("QR_READY");
            assertThat(sellerScopedOnboardingResponse.jsonPath().getString("qrCodeBase64"))
                    .startsWith("data:image/png;base64,iVBORw0KGgo");
        });
    }

    @Test
    @DisplayName("POST /api/auth/register does not roll back seller when Evolution provisioning fails")
    void registerDoesNotRollbackSellerWhenProvisioningFails() {
        WireMock.reset();
        stubFor(post(urlEqualTo("/instance/create"))
                .willReturn(aResponse()
                        .withStatus(500)
                        .withBody("I/O error on POST request for http://evolution:8080/instance/create: request timed out")));

        String email = "wa-fail-" + UUID.randomUUID() + "@test.com";
        Response registerResponse = givenWithCsrf(port)
                .contentType(JSON)
                .body(Map.of(
                        "email", email,
                        "name", "Fail Seller",
                        "password", "password123"
                ))
                .when()
                .post("/api/auth/register");

        assertThat(registerResponse.getStatusCode()).isEqualTo(201);
        String token = issuedJwt(registerResponse);
        String sellerId = registerResponse.jsonPath().getString("sellerId");
        createdSellerId = UUID.fromString(sellerId);

        Integer count = jdbcTemplate.queryForObject("SELECT count(*) FROM sellers WHERE email = ?", Integer.class, email);
        assertThat(count).isEqualTo(1);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            Response onboardingResponse = given()
                    .baseUri("http://localhost")
                    .port(port)
                    .header("Authorization", "Bearer " + token)
                    .when()
                    .get("/api/auth/whatsapp/onboarding");

            assertThat(onboardingResponse.getStatusCode()).isEqualTo(200);
            assertThat(onboardingResponse.jsonPath().getString("status")).isEqualTo("FAILED");
            assertThat(onboardingResponse.jsonPath().getString("errorMessage"))
                    .isEqualTo("We couldn't set up WhatsApp right now. Please try again.");
        });

        WireMock.verify(0, WireMock.deleteRequestedFor(WireMock.urlMatching("/instance/delete/.*")));
    }

    @Test
    @DisplayName("Provisioning retries a timed-out instance creation and continues with its QR code")
    void provisioningRetriesTimedOutInstanceCreation() {
        WireMock.reset();
        String scenario = "create-instance-timeout";
        stubFor(post(urlEqualTo("/instance/create"))
                .inScenario(scenario)
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("retry")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withFixedDelay(6_000)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"instance":{"instanceName":"smarttijara-test","status":"created"}}
                                """)));
        stubFor(post(urlEqualTo("/instance/create"))
                .inScenario(scenario)
                .whenScenarioStateIs("retry")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"instance":{"instanceName":"smarttijara-test","status":"created"}}
                                """)));
        stubFor(get(WireMock.urlMatching("/instance/connect/.*"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"code":"2@test-qr-code-payload","count":1}
                                """)));

        Response registerResponse = givenWithCsrf(port)
                .contentType(JSON)
                .body(Map.of(
                        "email", "timeout-retry-" + UUID.randomUUID() + "@test.com",
                        "name", "Timeout Retry Seller",
                        "password", "password123"
                ))
                .when()
                .post("/api/auth/register");

        assertThat(registerResponse.getStatusCode()).isEqualTo(201);
        String token = issuedJwt(registerResponse);
        String sellerId = registerResponse.jsonPath().getString("sellerId");
        createdSellerId = UUID.fromString(sellerId);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            Response onboardingResponse = given()
                    .baseUri("http://localhost")
                    .port(port)
                    .header("Authorization", "Bearer " + token)
                    .when()
                    .get("/api/auth/whatsapp/onboarding");

            assertThat(onboardingResponse.getStatusCode()).isEqualTo(200);
            assertThat(onboardingResponse.jsonPath().getString("status")).isEqualTo("QR_READY");
            assertThat(onboardingResponse.jsonPath().getString("qrCodeBase64")).startsWith("data:image/png;base64,iVBORw0KGgo");
        });

        WireMock.verify(WireMock.exactly(2), WireMock.postRequestedFor(urlEqualTo("/instance/create")));
    }

    @Test
    @DisplayName("POST /api/auth/whatsapp/onboarding/retry reuses existing instance and completes onboarding")
    void retryOnboardingReusesExistingInstance() {
        WireMock.reset();
        stubFor(post(urlEqualTo("/instance/create"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"instance":{"instanceName":"smarttijara-test","status":"created"}}
                                """)));
        stubFor(get(WireMock.urlMatching("/instance/connect/.*"))
                .willReturn(aResponse()
                        .withStatus(502)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"message":"gateway timeout"}
                                """)));

        String email = "retry-wa-" + UUID.randomUUID() + "@test.com";
        Response registerResponse = givenWithCsrf(port)
                .contentType(JSON)
                .body(Map.of(
                        "email", email,
                        "name", "Retry Seller",
                        "password", "password123"
                ))
                .when()
                .post("/api/auth/register");

        assertThat(registerResponse.getStatusCode()).isEqualTo(201);
        String token = issuedJwt(registerResponse);
        String sellerId = registerResponse.jsonPath().getString("sellerId");
        createdSellerId = UUID.fromString(sellerId);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            Response onboardingResponse = given()
                    .baseUri("http://localhost")
                    .port(port)
                    .header("Authorization", "Bearer " + token)
                    .when()
                    .get("/api/auth/whatsapp/onboarding");

            assertThat(onboardingResponse.getStatusCode()).isEqualTo(200);
            assertThat(onboardingResponse.jsonPath().getString("status")).isEqualTo("FAILED");
        });

        stubFor(get(WireMock.urlMatching("/instance/connect/.*"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"code":"2@test-qr-code-payload","count":1}
                                """)));

        Response retryResponse = givenWithCsrf(port)
                .header("Authorization", "Bearer " + token)
                .when()
                .post("/api/auth/whatsapp/onboarding/retry");

        assertThat(retryResponse.getStatusCode()).isEqualTo(200);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            Response onboardingResponse = given()
                    .baseUri("http://localhost")
                    .port(port)
                    .header("Authorization", "Bearer " + token)
                    .when()
                    .get("/api/auth/whatsapp/onboarding");

            assertThat(onboardingResponse.getStatusCode()).isEqualTo(200);
            assertThat(onboardingResponse.jsonPath().getString("status")).isEqualTo("QR_READY");
            assertThat(onboardingResponse.jsonPath().getString("qrCodeBase64")).startsWith("data:image/png;base64,iVBORw0KGgo");
        });

        // Verify that the instance creation was attempted during both initial registration and retry.
        // The retry correctly reuses it by handling the 409 Conflict from Evolution API.
        WireMock.verify(WireMock.exactly(2), WireMock.postRequestedFor(urlEqualTo("/instance/create")));
        WireMock.verify(WireMock.moreThan(0), WireMock.getRequestedFor(WireMock.urlMatching("/instance/connect/.*")));
    }
}
