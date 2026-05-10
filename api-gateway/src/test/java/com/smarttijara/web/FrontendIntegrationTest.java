package com.smarttijara.web;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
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
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
public class FrontendIntegrationTest {

    // 🚀 تحسين 1: إضافة 'final' لمنع إعادة التهيئة العشوائية وتسريع الـ Build
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
                    DockerImageName.parse("pgvector/pgvector:pg15").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("smarttijara_test")
            .withUsername("test")
            .withPassword("test");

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
                .header("Access-Control-Request-Headers", "authorization, content-type")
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
    }

    @Test
    @DisplayName("2. Unauthenticated Next.js requests are blocked correctly")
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
