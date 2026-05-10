package com.smarttijara.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
@ActiveProfiles("test")
@Slf4j
class FlywayV3MigrationTest {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
                    DockerImageName.parse("pgvector/pgvector:pg15").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("smarttijara_test")
            .withUsername("test")
            .withPassword("test");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Flyway flyway;

    @DynamicPropertySource
    static void dynamicProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("smarttijara.evolution.base-url", () -> "http://localhost:19998");
        registry.add("smarttijara.evolution.api-key", () -> "test-api-key");
        registry.add("smarttijara.evolution.webhook-secret", () -> "test-webhook-secret-32-bytes-minimum!!");
        registry.add("smarttijara.security.jwt.secret", () -> "test-jwt-secret-32-bytes-minimum!!!");
    }

    @Test
    @DisplayName("Flyway V3 adds a non-null sellers.plan column defaulted to FREE")
    void sellersPlanColumnHasExpectedDefault() {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                """
                SELECT data_type, column_default, is_nullable
                FROM information_schema.columns
                WHERE table_schema = 'public'
                  AND table_name = 'sellers'
                  AND column_name = 'plan'
                """
        );

        assertThat(row.get("data_type")).isEqualTo("character varying");
        assertThat(String.valueOf(row.get("column_default"))).containsIgnoringCase("FREE");
        assertThat(row.get("is_nullable")).isEqualTo("NO");
    }

    @Test
    @DisplayName("Flyway marks V3 migration as SUCCESS in migration history")
    void v3MigrationStateIsSuccess() {
        MigrationInfo migration = Arrays.stream(flyway.info().all())
                .filter(info -> info.getVersion() != null)
                .filter(info -> "3".equals(info.getVersion().getVersion()))
                .findFirst()
                .orElse(null);

        assertThat(migration).isNotNull();
        assertThat(migration.getState()).isEqualTo(MigrationState.SUCCESS);
    }
}
