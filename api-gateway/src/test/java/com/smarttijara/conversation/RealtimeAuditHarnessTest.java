package com.smarttijara.conversation;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.smarttijara.auth.AuthDTOs;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.security.JwtUtils;
import com.smarttijara.webhook.EvolutionApiService;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Explicit development harness: isolated data, real HTTP/SSE, DB and Redis, fake Evolution. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
@EnabledIfSystemProperty(named = "smarttijara.realtime.harness", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class RealtimeAuditHarnessTest {

    @Container static final PostgreSQLContainer<?> postgres = create();
    @Container static final GenericContainer<?> redis = new GenericContainer<>("redis:7.2.5-alpine3.20")
            .withExposedPorts(6379);
    private static final WireMockServer evolution = new WireMockServer(
            Integer.getInteger("smarttijara.realtime.evolution-port", 0));
    static {
        evolution.start();
        evolution.stubFor(any(urlMatching(".*")).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"instance\":{\"state\":\"open\"},\"code\":\"audit-qr-fixture\",\"base64\":\"data:image/png;base64,audit\"}")));
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("server.port", () -> Integer.getInteger("smarttijara.realtime.api-port", 0));
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        registry.add("smarttijara.evolution.base-url", evolution::baseUrl);
        String auditAiUrl = System.getProperty("smarttijara.realtime.ai-url");
        if (auditAiUrl != null && !auditAiUrl.isBlank()) {
            registry.add("smarttijara.ai-service.base-url", () -> auditAiUrl);
        }
        registry.add("smarttijara.conversation.auto-release-minutes", () -> 60);
    }

    @LocalServerPort int port;
    @Autowired SellerRepository sellerRepository;
    @Autowired ConversationService conversationService;
    @Autowired StringRedisTemplate redisTemplate;
    @Autowired JwtUtils jwtUtils;
    @Autowired ObjectMapper objectMapper;
    @Autowired EvolutionApiService evolutionApiService;
    @Autowired PasswordEncoder passwordEncoder;

    @Test
    void serveIsolatedAuditFixture() throws Exception {
        // WireMock 3.3.1's h2c endpoint returns EOF for Spring's streaming POST body.
        // HTTP/1.1 keeps this fake provider usable without changing production transport.
        JdkClientHttpRequestFactory deliveryFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofSeconds(2)).build());
        deliveryFactory.setReadTimeout(Duration.ofSeconds(5));
        Object deliveryTarget = AopTestUtils.getUltimateTargetObject(evolutionApiService);
        ReflectionTestUtils.setField(deliveryTarget, "restClient",
                RestClient.builder().baseUrl(evolution.baseUrl()).defaultHeader("apikey", "test-api-key")
                        .requestFactory(deliveryFactory).build());
        Path fixturePath = Path.of(System.getProperty("smarttijara.realtime.fixture"));
        Path stopPath = Path.of(fixturePath + ".stop");
        Map<String, Object> fixture = new LinkedHashMap<>();
        fixture.put("apiUrl", "http://localhost:" + port);
        fixture.put("redisUrl", "redis://" + redis.getHost() + ":" + redis.getMappedPort(6379));
        fixture.put("databaseUrl", postgres.getJdbcUrl().replaceFirst("^jdbc:", ""));
        fixture.put("databaseUsername", postgres.getUsername());
        fixture.put("databasePassword", postgres.getPassword());
        fixture.put("internalSecret", "smarttijara-test-internal-secret-at-least-32-bytes");
        fixture.put("webhookSecret", "smarttijara-test-webhook-secret-32-bytes");
        fixture.put("evolutionUrl", evolution.baseUrl());
        fixture.put("stopPath", stopPath.toString());
        com.smarttijara.security.SellerPlanResolver.SellerPlan[] plans =
                com.smarttijara.security.SellerPlanResolver.SellerPlan.values();
        String fixturePassword = "Synthetic-Audit-Password-2026!";
        for (int index = 1; index <= 3; index++) {
            Seller seller = new Seller();
            seller.setId(UUID.randomUUID());
            seller.setName("Realtime audit seller " + index);
            seller.setEmail("audit-" + seller.getId() + "@example.test");
            seller.setPassword(passwordEncoder.encode(fixturePassword));
            seller.setPersonalPhone("21260000000" + index);
            seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
            seller.setWhatsAppInstanceName("smarttijara-" + seller.getId());
            seller.setWhatsAppSetupAt(Instant.now());
            seller.setPlan(plans[index - 1]);
            sellerRepository.saveAndFlush(seller);
            redisTemplate.opsForValue().set("smarttijara:wa:status:" + seller.getId(), "READY");
            redisTemplate.opsForValue().set("smarttijara:wa:instance:" + seller.getId(), seller.getWhatsAppInstanceName());
            redisTemplate.opsForValue().set("smarttijara:seller:name:" + seller.getId(), seller.getName());
            String customerPhone = "21261100000" + index;
            ConversationDTOs.ConversationSummary conversation = conversationService.upsert(
                    seller.getId(), customerPhone, "Audit customer " + index,
                    "Synthetic audit history", "CUSTOMER", "HUMAN_TAKEN", 0, true,
                    "seed-" + index, Instant.now());
            fixture.put("seller" + index, Map.of("id", seller.getId(), "name", seller.getName(),
                    "email", seller.getEmail(), "token", jwtUtils.generateToken(seller.getId(), seller.getEmail(), Set.of("SELLER")),
                    "conversationId", conversation.id(), "customerPhone", customerPhone,
                    "plan", seller.getPlan().name(), "password", fixturePassword));
        }
        Files.writeString(fixturePath, objectMapper.writeValueAsString(fixture),
                java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE);
        Files.setPosixFilePermissions(fixturePath, PosixFilePermissions.fromString("rw-------"));
        System.out.println("REALTIME_AUDIT_READY fixture=" + fixturePath);
        Instant deadline = Instant.now().plus(Duration.ofMinutes(
                Integer.getInteger("smarttijara.realtime.duration-minutes", 12)));
        try {
            while (Instant.now().isBefore(deadline) && !Files.exists(stopPath)) {
                Thread.sleep(250L);
            }
        } finally {
            evolution.stop();
            Files.deleteIfExists(fixturePath);
            Files.deleteIfExists(stopPath);
        }
    }
}
