package com.smarttijara.migration;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class FlywayV49InvalidResponseMetadataMigrationTest {
    @Container static final PostgreSQLContainer<?> postgres = create();
    private static JdbcTemplate jdbc;
    private static UUID seller, integration, conversation;
    private static List<Map<String, Object>> migrationsBefore, messagesBefore, failuresBefore;

    @BeforeAll static void upgrade() {
        configuration().target("48").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        seller = UUID.randomUUID(); integration = UUID.randomUUID(); conversation = UUID.randomUUID();
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Migration test',?,'test-hash',NOW(),NOW())",
                seller, seller + "@example.test");
        jdbc.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status) VALUES (?,?,'INSTAGRAM','synthetic-account','CONNECTED')",
                integration, seller);
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,created_at,updated_at)
                VALUES (?,?,'INSTAGRAM',?,'synthetic-participant','AI_HANDLING',NOW(),NOW())
                """, conversation, seller, integration);
        insertMessage("legacy", "AI", null, null); insertFailure(null, null);
        insertMessage("normal", "AI", "SUCCESS", null); insertFailure("SUCCESS", null);
        insertMessage("degraded", "AI", "DEGRADED", "TIMEOUT"); insertFailure("DEGRADED", "TIMEOUT");
        messagesBefore = jdbc.queryForList("SELECT * FROM conversation_messages WHERE conversation_id=? ORDER BY id", conversation);
        failuresBefore = jdbc.queryForList("SELECT * FROM failed_agent_replies WHERE seller_id=? ORDER BY id", seller);
        migrationsBefore = jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");
        assertThatThrownBy(() -> insertMessage("before-invalid-response", "AI", "DEGRADED", "INVALID_RESPONSE"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertFailure("DEGRADED", "INVALID_RESPONSE"))
                .isInstanceOf(DataIntegrityViolationException.class);
        configuration().target("49").load().migrate();
    }

    @Test void forwardMigrationPreservesAppliedHistoryAndEveryExistingRow() {
        configuration().target("49").load().validate();
        assertThat(jdbc.queryForList("SELECT * FROM flyway_schema_history WHERE version <> '49' OR version IS NULL ORDER BY installed_rank"))
                .isEqualTo(migrationsBefore);
        for (Map<String, Object> row : messagesBefore)
            assertThat(jdbc.queryForMap("SELECT * FROM conversation_messages WHERE id=?", row.get("id"))).isEqualTo(row);
        for (Map<String, Object> row : failuresBefore)
            assertThat(jdbc.queryForMap("SELECT * FROM failed_agent_replies WHERE id=?", row.get("id"))).isEqualTo(row);
        assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version='49'", Boolean.class)).isTrue();
    }

    @Test void invalidResponseCanPersistTruthfullyWithoutAnOrderOrNotification() {
        insertMessage("invalid-response", "AI", "DEGRADED", "INVALID_RESPONSE");
        insertFailure("DEGRADED", "INVALID_RESPONSE");
        assertThat(jdbc.queryForMap("SELECT generation_outcome,failure_category FROM conversation_messages WHERE provider_message_id='invalid-response'"))
                .containsEntry("generation_outcome", "DEGRADED").containsEntry("failure_category", "INVALID_RESPONSE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM failed_agent_replies WHERE failure_category='INVALID_RESPONSE'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seller_order_notifications", Integer.class)).isZero();
    }

    @Test void partialUnsafeUnknownAndNonAiMetadataRemainRejected() {
        for (Object[] invalid : List.of(new Object[]{null, "INVALID_RESPONSE"}, new Object[]{"DEGRADED", null},
                new Object[]{"SUCCESS", "INVALID_RESPONSE"}, new Object[]{"FAILED", "INVALID_RESPONSE"},
                new Object[]{"DEGRADED", "AUTH_ERROR"}, new Object[]{"DEGRADED", "TOOL_FAILURE"},
                new Object[]{"DEGRADED", "INVALID_REQUEST"}, new Object[]{"DEGRADED", "ARBITRARY_CODE"})) {
            assertThatThrownBy(() -> insertMessage("invalid." + UUID.randomUUID(), "AI", (String) invalid[0], (String) invalid[1]))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> insertFailure((String) invalid[0], (String) invalid[1]))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        for (String role : List.of("CUSTOMER", "HUMAN"))
            assertThatThrownBy(() -> insertMessage("invalid-role." + UUID.randomUUID(), role, "DEGRADED", "INVALID_RESPONSE"))
                    .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static void insertMessage(String id, String role, String outcome, String category) {
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,delivery_status,generation_outcome,failure_category)
                VALUES (?,?,?,?,?,'Synthetic reply',NOW(),'SENT',?,?)
                """, seller, conversation, integration, id, role, outcome, category);
    }

    private static void insertFailure(String outcome, String category) {
        jdbc.update("""
                INSERT INTO failed_agent_replies(seller_id,phone,agent_reply,error_reason,resolved,generation_outcome,failure_category)
                VALUES (?,'212600000001','Synthetic reply','Synthetic delivery error',TRUE,?,?)
                """, seller, outcome, category);
    }

    private static FluentConfiguration configuration() {
        return Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .executeInTransaction(false).configuration(Map.of("flyway.postgresql.transactional.lock", "false"));
    }
}
