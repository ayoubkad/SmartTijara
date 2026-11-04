package com.smarttijara.migration;

import static org.assertj.core.api.Assertions.*;

import com.smarttijara.testsupport.PgVectorPostgresContainer;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class FlywayV48InstagramMessageMediaMigrationTest {
    @Container static final PostgreSQLContainer<?> postgres = PgVectorPostgresContainer.create();
    private static JdbcTemplate jdbc;
    private static final UUID seller = UUID.randomUUID();
    private static final UUID conversation = UUID.randomUUID();
    private static final UUID product = UUID.randomUUID();

    @BeforeAll static void upgrade() {
        configuration().target("47").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        UUID integration = UUID.randomUUID();
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Migration test',?,'test',now(),now())",
                seller, seller + "@example.test");
        jdbc.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status) VALUES (?,?,'INSTAGRAM','synthetic-account','CONNECTED')",
                integration, seller);
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,created_at,updated_at)
                VALUES (?,?,'INSTAGRAM',?,'synthetic-participant','AI_HANDLING',now(),now())
                """, conversation, seller, integration);
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at,
                    outbound_product_id,outbound_image_url,presented_product_ids)
                VALUES (?,?,?,'migration-existing-image','AI','Existing catalog image',now(),?,
                    'https://res.cloudinary.com/synthetic/image/upload/product.png',ARRAY[?]::uuid[])
                """, seller, conversation, integration, product, product);
        configuration().load().migrate();
    }

    @Test void deployedMigrationChecksumsRemainExactWithoutRepair() {
        configuration().load().validate();
        assertThat(jdbc.queryForObject("SELECT checksum FROM flyway_schema_history WHERE version='46'", Integer.class)).isEqualTo(-808056111);
        assertThat(jdbc.queryForObject("SELECT checksum FROM flyway_schema_history WHERE version='47'", Integer.class)).isEqualTo(-1664853737);
        assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version='48'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE version IN ('46','47','48')", Integer.class)).isEqualTo(3);
    }

    @Test void existingImagesAndPresentationAssociationsArePreservedWithoutBackfill() {
        assertThat(jdbc.queryForMap("""
                SELECT content,outbound_product_id,outbound_image_url,presented_product_ids[1] AS presented_product
                FROM conversation_messages WHERE seller_id=? AND conversation_id=? AND provider_message_id='migration-existing-image'
                """, seller, conversation))
                .containsEntry("content", "Existing catalog image")
                .containsEntry("outbound_product_id", product)
                .containsEntry("outbound_image_url", "https://res.cloudinary.com/synthetic/image/upload/product.png")
                .containsEntry("presented_product", product);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_message_attachments", Integer.class)).isZero();
    }

    @Test void newPrivateMediaSchemaAndDeletionTriggerAreInstalled() {
        assertThat(jdbc.queryForObject("SELECT to_regclass('conversation_media_deletions')::text", String.class))
                .isEqualTo("conversation_media_deletions");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_trigger WHERE tgname='trg_conversation_media_deletion' AND NOT tgisinternal", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_schema='public' AND table_name='provider_webhook_inbox' AND column_name='attachment_descriptors'
                """, Integer.class)).isEqualTo(1);
    }

    private static FluentConfiguration configuration() {
        return Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .executeInTransaction(false).configuration(Map.of("flyway.postgresql.transactional.lock", "false"));
    }
}
