package com.smarttijara.web;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static com.smarttijara.testsupport.CsrfTestSupport.givenWithCsrf;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
public class FrontendIntegrationTest {

    // 🚀 تحسين 1: إضافة 'final' لمنع إعادة التهيئة العشوائية وتسريع الـ Build
    @Container
    static final PostgreSQLContainer<?> postgres = create();

    @Container
    static final GenericContainer<?> redis = new GenericContainer<>("redis:7.2.5-alpine3.20")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", redis::getFirstMappedPort);
        // إعدادات الـ CORS لتشمل مسار تطبيق Next.js
        registry.add("smarttijara.security.cors.static-origins[0].tenant-id",
                () -> "00000000-0000-0000-0000-000000000001");
        registry.add("smarttijara.security.cors.static-origins[0].origin", () -> "http://localhost:3000");
    }

    @LocalServerPort
    private int port;

    @BeforeEach
    void setup() {
        RestAssured.port = port;
        // 🚀 تحسين 2: طباعة تفاصيل الطلب والاستجابة تلقائياً "فقط" عند فشل الاختبار (لتسهيل الـ Debugging)
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }

    @Test
    @DisplayName("1. CORS Pre-flight Test: Next.js can communicate with Backend")
    void nextJsCorsPreflightSucceeds() {
        Response response = given()
                .header("Origin", "http://localhost:3000")
                .header("Access-Control-Request-Method", "POST")
                // 🚀 تحسين 3: محاكاة الـ Headers الحقيقية التي يرسلها Next.js (Token + JSON)
                .header("Access-Control-Request-Headers", "authorization, content-type, x-xsrf-token")
                .when()
                .options("/api/auth/register")
                .then()
                .statusCode(200)
                .extract().response();

        // التأكد من أن السيرفر يوافق على النطاق والطرق
        assertThat(response.header("Access-Control-Allow-Origin")).isEqualTo("http://localhost:3000");
        assertThat(response.header("Access-Control-Allow-Methods")).contains("POST");

        // التأكد من أن السيرفر يسمح بمرور الـ Token (Authorization Header)
        assertThat(response.header("Access-Control-Allow-Headers")).containsIgnoringCase("authorization");
        assertThat(response.header("Access-Control-Allow-Headers")).containsIgnoringCase("content-type");
        assertThat(response.header("Access-Control-Allow-Headers")).containsIgnoringCase("x-xsrf-token");
    }

    @Test
    @DisplayName("2. State-changing browser requests without CSRF token are rejected")
    void postWithoutCsrfTokenReturns403() {
        Response response = given()
                .baseUri("http://localhost")
                .port(port)
                .contentType(ContentType.JSON)
                .body(Map.of("email", "missing-csrf@test.com", "password", "password123"))
                .when()
                .post("/api/auth/login")
                .then()
                .statusCode(403)
                .extract().response();

        assertThat(response.jsonPath().getString("code")).isEqualTo("ACCESS_DENIED");
    }

    @Test
    @DisplayName("3. State-changing browser requests with CSRF token reach the controller")
    void postWithCsrfTokenIsNotRejectedByCsrf() {
        Response response = givenWithCsrf(port)
                .contentType(ContentType.JSON)
                .body(Map.of("email", "unknown@test.com", "password", "wrong-password"))
                .when()
                .post("/api/auth/login")
                .then()
                .extract().response();

        assertThat(response.getStatusCode()).isNotEqualTo(403);
    }

    @Test
    @DisplayName("4. Evolution webhooks remain exempt from CSRF")
    void webhookPostWithoutCsrfTokenIsNotRejectedByCsrf() {
        Response response = given()
                .baseUri("http://localhost")
                .port(port)
                .header("X-Smarttijara-Webhook-Secret", "smarttijara-test-webhook-secret-32-bytes")
                .contentType(ContentType.JSON)
                .body("{}")
                .when()
                .post("/api/chat/webhook/{sellerId}", UUID.randomUUID())
                .then()
                .extract().response();
 
        assertThat(response.getStatusCode()).isEqualTo(404);
        assertThat(response.jsonPath().getString("code")).isEqualTo("SELLER_NOT_FOUND");
    }

    @Test
    @DisplayName("5. Unauthenticated Next.js requests are blocked correctly")
    void unauthenticatedRequestReturns401ProblemDetail() {
        Response response = given()
                .header("Origin", "http://localhost:3000")
                .accept(ContentType.JSON)
                .when()
                .get("/api/products")
                .then()
                .statusCode(401)
                .extract().response();

        // التأكد من هيكل الخطأ (RFC 9457) لكي يتعامل معه الـ Frontend بشكل صحيح
        assertThat(response.jsonPath().getString("code")).isEqualTo("AUTH_REQUIRED");
        assertThat(response.jsonPath().getString("detail")).isNotBlank();
    }
}
