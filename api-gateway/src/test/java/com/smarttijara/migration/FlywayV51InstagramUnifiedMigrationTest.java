package com.smarttijara.migration;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.*;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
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
class FlywayV51InstagramUnifiedMigrationTest {
    @Container static final PostgreSQLContainer<?> postgres = create();

    @Test void upgradeFromV50PreservesCredentialsHistoryAttachmentsOrdersNotificationsAndWhatsApp() {
        var configuration = Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .executeInTransaction(false).configuration(Map.of("flyway.postgresql.transactional.lock", "false"));
        configuration.target("50").load().migrate();
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        UUID seller = UUID.randomUUID(), integration = UUID.randomUUID(), instagram = UUID.randomUUID(), whatsapp = UUID.randomUUID();
        UUID order = UUID.randomUUID(), attachment = UUID.randomUUID();
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Synthetic',?,'test',NOW(),NOW())", seller, seller + "@example.test");
        jdbc.update("""
                INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,token_ciphertext,token_expires_at,scopes,status,revision,connection_generation)
                VALUES (?,?,'INSTAGRAM','178414000000031','synthetic-encrypted-legacy',?,'instagram_business_basic,instagram_business_manage_messages','CONNECTED',7,4)
                """, integration, seller, Timestamp.from(Instant.now().plusSeconds(86400)));
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,created_at,updated_at)
                VALUES (?,?,'INSTAGRAM',?,'987654321000031','HUMAN_TAKEN',NOW(),NOW())
                """, instagram, seller, integration);
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,customer_phone,status,created_at,updated_at)
                VALUES (?,?,'WHATSAPP','212600000001','AI_HANDLING',NOW(),NOW())
                """, whatsapp, seller);
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at,
                    ai_processing_status,source_kind,source_subtype,attachment_count)
                VALUES (?,?,?,'historical.original.mid','CUSTOMER','Existing image message',NOW(),'COMPLETED','SUPPORTED_MEDIA','IMAGE',1)
                """, seller, instagram, integration);
        Long message = jdbc.queryForObject("SELECT id FROM conversation_messages WHERE conversation_id=?", Long.class, instagram);
        jdbc.update("""
                INSERT INTO conversation_message_attachments(id,message_id,position,provider_type,media_type,status,source_locator,storage_ref,mime_type,size_bytes)
                VALUES (?, ?,0,'image','image','READY','synthetic-encrypted-locator','synthetic/private/history.jpg','image/jpeg',123)
                """, attachment, message);
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,channel,provider_message_id,role,content,occurred_at,
                    delivery_status,source_message_id,ai_epoch)
                VALUES (?,?,'WHATSAPP','whatsapp.original.ai.mid','AI','Unchanged WhatsApp reply',NOW(),'SENT','whatsapp.original.source',3)
                """, seller, whatsapp);
        jdbc.update("""
                INSERT INTO provider_webhook_inbox(integration_id,integration_generation,provider_message_id,sender_id,content,occurred_at,status)
                VALUES (?,4,'historical.inbox.mid','987654321000031','Normalized retained source',NOW(),'PROCESSED')
                """, integration);
        jdbc.update("""
                INSERT INTO orders(id,seller_id,conversation_id,idempotency_key,delivery_name,delivery_phone,shipping_city,shipping_address)
                VALUES (?,?,?,'historical-order-key','Synthetic Buyer','212600000002','Synthetic City','Synthetic Address')
                """, order, seller, instagram);
        jdbc.update("INSERT INTO seller_order_notifications(order_id,seller_id,status) VALUES (?,?,'SENT')", order, seller);
        List<String> preservedTables = List.of("conversations", "conversation_messages", "conversation_message_attachments", "provider_webhook_inbox", "orders", "seller_order_notifications");
        Map<String, List<Map<String, Object>>> before = new java.util.LinkedHashMap<>();
        for (String table : preservedTables) before.put(table, jdbc.queryForList("SELECT * FROM " + table));
        var previousIntegration = jdbc.queryForMap("SELECT * FROM seller_integrations WHERE id=?", integration);
        var migrationHistory = jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");
        configuration.target("51").load().migrate();
        configuration.load().validate();
        assertThat(jdbc.queryForMap("SELECT * FROM seller_integrations WHERE id=?", integration))
                .containsAllEntriesOf(previousIntegration).containsEntry("connection_mode", "INSTAGRAM_LOGIN").containsEntry("token_non_expiring", false);
        for (String table : preservedTables) {
            var current = jdbc.queryForList("SELECT * FROM " + table);
            assertThat(current).as("preserved %s row count", table).hasSameSizeAs(before.get(table));
            for (int index = 0; index < current.size(); index++)
                assertThat(current.get(index)).as("preserved %s row %s", table, index).containsAllEntriesOf(before.get(table).get(index));
        }
        assertThat(jdbc.queryForObject("SELECT source_connection_mode FROM provider_webhook_inbox WHERE integration_id=?", String.class, integration))
                .isEqualTo("INSTAGRAM_LOGIN");
        assertThat(jdbc.queryForList("SELECT * FROM flyway_schema_history WHERE version <> '51' OR version IS NULL ORDER BY installed_rank")).isEqualTo(migrationHistory);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM instagram_unified_migrations", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM instagram_connection_epochs", Integer.class)).isZero();
        assertThatThrownBy(() -> jdbc.update("UPDATE seller_integrations SET token_non_expiring=TRUE WHERE id=?", integration))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE seller_integrations SET connection_mode='UNRECOGNIZED' WHERE id=?", integration))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
