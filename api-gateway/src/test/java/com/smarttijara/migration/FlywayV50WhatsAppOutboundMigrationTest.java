package com.smarttijara.migration;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.*;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class FlywayV50WhatsAppOutboundMigrationTest {
    @Container static final PostgreSQLContainer<?> postgres = create();

    @Test void forwardUpgradePreservesInstagramAndEnablesOwnedWhatsAppReservations() {
        var config = Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .executeInTransaction(false).configuration(Map.of("flyway.postgresql.transactional.lock", "false"));
        config.target("49").load().migrate();
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        UUID seller=UUID.randomUUID(), integration=UUID.randomUUID(), instagram=UUID.randomUUID(), whatsapp=UUID.randomUUID();
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Synthetic',?,'test',NOW(),NOW())",seller,seller+"@example.test");
        jdbc.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status) VALUES (?,?,'INSTAGRAM','synthetic','CONNECTED')",integration,seller);
        jdbc.update("INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,created_at,updated_at) VALUES (?,?,'INSTAGRAM',?,'synthetic','AI_HANDLING',NOW(),NOW())",instagram,seller,integration);
        jdbc.update("INSERT INTO conversations(id,seller_id,channel,customer_phone,status,created_at,updated_at) VALUES (?,?,'WHATSAPP','212600000001','AI_HANDLING',NOW(),NOW())",whatsapp,seller);
        jdbc.update("INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at,delivery_status,source_message_id) VALUES (?,?,?,'mid.accepted','AI','Exact existing content',NOW(),'SENT','mid.source')",seller,instagram,integration);
        var prior=jdbc.queryForMap("SELECT * FROM conversation_messages WHERE conversation_id=?",instagram);
        var migrations=jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");
        assertThatThrownBy(()->jdbc.update("INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at) VALUES (?,?,NULL,'ai.new','AI','Synthetic',NOW())",seller,whatsapp))
                .isInstanceOf(DataIntegrityViolationException.class);
        config.target("50").load().migrate();
        config.load().validate();
        assertThat(jdbc.queryForMap("SELECT * FROM conversation_messages WHERE conversation_id=?",instagram))
                .containsAllEntriesOf(prior).containsEntry("channel","INSTAGRAM").containsEntry("ai_epoch",null);
        assertThat(jdbc.queryForList("SELECT * FROM flyway_schema_history WHERE version <> '50' OR version IS NULL ORDER BY installed_rank")).isEqualTo(migrations);
        jdbc.update("INSERT INTO conversation_messages(seller_id,conversation_id,channel,provider_message_id,role,content,occurred_at,delivery_status,source_message_id,ai_epoch) VALUES (?,?,'WHATSAPP','ai.new','AI','Synthetic',NOW(),'SENDING','source-wa',0)",seller,whatsapp);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_messages WHERE channel='WHATSAPP'",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seller_order_notifications",Integer.class)).isZero();
    }
}
