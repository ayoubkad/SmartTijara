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

/** Upgrade the exact applied V42 without repair or rewriting its history row. */
@Testcontainers
class FlywayV43AiGenerationOutcomeMigrationTest {
    @Container static final PostgreSQLContainer<?> postgres = create();
    private static JdbcTemplate jdbc;
    private static UUID seller, integration, conversation;
    private static List<Map<String, Object>> messagesBefore, failuresBefore;

    @BeforeAll static void upgrade() {
        configuration().target("42").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        assertThat(jdbc.queryForObject("SELECT checksum FROM flyway_schema_history WHERE version='42'", Integer.class))
                .isEqualTo(-1193848057);
        seller = UUID.randomUUID(); integration = UUID.randomUUID(); conversation = UUID.randomUUID();
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Migration test',?,'test-hash',NOW(),NOW())",
                seller, seller + "@example.test");
        jdbc.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status) VALUES (?,?,'INSTAGRAM','synthetic-account','CONNECTED')",
                integration, seller);
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,created_at,updated_at)
                VALUES (?,?,'INSTAGRAM',?,'synthetic-participant','AI_HANDLING',NOW(),NOW())
                """, conversation, seller, integration);
        // Demonstrate V42's SQL UNKNOWN hole on disposable rows, then remove only these fixtures before upgrade.
        insertMessage("hole", null, "TIMEOUT"); insertFailure(null, "TIMEOUT");
        jdbc.update("DELETE FROM conversation_messages WHERE conversation_id=?", conversation);
        jdbc.update("DELETE FROM failed_agent_replies WHERE seller_id=?", seller);
        insertMessage("legacy", null, null); insertFailure(null, null);
        insertMessage("normal", "SUCCESS", null); insertFailure("SUCCESS", null);
        insertMessage("degraded", "DEGRADED", "QUOTA_OR_RATE_LIMIT"); insertFailure("DEGRADED", "QUOTA_OR_RATE_LIMIT");
        messagesBefore = messages(); failuresBefore = failures();
        configuration().target("43").load().migrate();
    }

    @Test void immutableAppliedV42RemainsValidAndV43IsAppliedWithoutRepair() {
        configuration().target("43").load().validate();
        assertThat(jdbc.queryForObject("SELECT checksum FROM flyway_schema_history WHERE version='42'", Integer.class)).isEqualTo(-1193848057);
        assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version='43'", Boolean.class)).isTrue();
    }

    @Test void existingLegacyNormalAndDegradedRowsArePreservedExactly() {
        assertThat(messages()).isEqualTo(messagesBefore);
        assertThat(failures()).isEqualTo(failuresBefore);
    }

    @Test void tightenedConstraintsRejectPartialMetadataInBothExistingTables() {
        for (Object[] invalid : List.of(new Object[]{null, "TIMEOUT"}, new Object[]{"DEGRADED", null},
                new Object[]{"SUCCESS", "TIMEOUT"}, new Object[]{"DEGRADED", "AUTH_ERROR"}, new Object[]{"FAILED", "TIMEOUT"})) {
            assertThatThrownBy(() -> insertMessage("invalid." + UUID.randomUUID(), (String) invalid[0], (String) invalid[1]))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> insertFailure((String) invalid[0], (String) invalid[1]))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    private static void insertMessage(String id, String outcome, String category) {
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,delivery_status,generation_outcome,failure_category)
                VALUES (?,?,?,?,'AI','Synthetic reply',NOW(),'SENT',?,?)
                """, seller, conversation, integration, id, outcome, category);
    }

    private static void insertFailure(String outcome, String category) {
        jdbc.update("""
                INSERT INTO failed_agent_replies(seller_id,phone,agent_reply,error_reason,resolved,generation_outcome,failure_category)
                VALUES (?,'212600000001','Synthetic reply','Synthetic delivery error',TRUE,?,?)
                """, seller, outcome, category);
    }

    private static List<Map<String, Object>> messages() {
        return jdbc.queryForList("SELECT * FROM conversation_messages WHERE conversation_id=? ORDER BY id", conversation);
    }
    private static List<Map<String, Object>> failures() {
        return jdbc.queryForList("SELECT * FROM failed_agent_replies WHERE seller_id=? ORDER BY id", seller);
    }
    private static FluentConfiguration configuration() {
        return Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .executeInTransaction(false).configuration(Map.of("flyway.postgresql.transactional.lock", "false"));
    }
}
