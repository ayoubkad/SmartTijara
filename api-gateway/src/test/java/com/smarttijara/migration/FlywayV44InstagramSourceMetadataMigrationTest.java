package com.smarttijara.migration;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.*;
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
class FlywayV44InstagramSourceMetadataMigrationTest {
    @Container static final PostgreSQLContainer<?> postgres = create();
    private static JdbcTemplate jdbc;
    private static UUID seller, integration, conversation;

    @BeforeAll static void upgrade() {
        configuration().target("43").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        seller = UUID.randomUUID(); integration = UUID.randomUUID(); conversation = UUID.randomUUID();
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Migration fixture',?,'test-hash',NOW(),NOW())",
                seller, seller+"@example.test");
        jdbc.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status) VALUES (?,?,'INSTAGRAM','synthetic-account','CONNECTED')",
                integration, seller);
        jdbc.update("INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,created_at,updated_at) VALUES (?,?,'INSTAGRAM',?,'synthetic-participant','AI_HANDLING',NOW(),NOW())",
                conversation, seller, integration);
        jdbc.update("INSERT INTO provider_webhook_inbox(integration_id,integration_generation,provider_message_id,sender_id,content,occurred_at) VALUES (?,1,'legacy-inbox','synthetic-participant','Legacy text',NOW())", integration);
        jdbc.update("INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at) VALUES (?,?,?,'legacy-message','CUSTOMER','Legacy text',NOW())",
                seller, conversation, integration);
        configuration().load().migrate();
    }

    @Test void previouslyAppliedMigrationsRemainImmutableAndLegacyRowsAreNotBackfilled() {
        configuration().load().validate();
        assertThat(jdbc.queryForObject("SELECT checksum FROM flyway_schema_history WHERE version='42'", Integer.class)).isEqualTo(-1193848057);
        assertThat(jdbc.queryForObject("SELECT checksum FROM flyway_schema_history WHERE version='43'", Integer.class)).isEqualTo(-1403140161);
        assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version='44'", Boolean.class)).isTrue();
        for (String table : new String[]{"conversation_messages", "provider_webhook_inbox"}) {
            assertThat(jdbc.queryForMap("SELECT content,source_kind,source_subtype,attachment_count FROM "+table+" WHERE provider_message_id LIKE 'legacy-%'"))
                    .containsEntry("content", "Legacy text").containsEntry("source_kind", null)
                    .containsEntry("source_subtype", null).containsEntry("attachment_count", null);
        }
    }

    @Test void invalidOrPartialMetadataCannotEnterEitherDurableTable() {
        for (String table : new String[]{"conversation_messages", "provider_webhook_inbox"}) {
            String where = " WHERE provider_message_id LIKE 'legacy-%'";
            for (String invalid : new String[]{"source_subtype='IMAGE'", "source_kind='UNSUPPORTED_MEDIA'",
                    "attachment_count=1", "source_kind='FAKE',source_subtype='IMAGE'",
                    "source_kind='SUPPORTED_TEXT',source_subtype='PRIVATE_VALUE'",
                    "source_kind='SUPPORTED_TEXT',source_subtype='TEXT',attachment_count=-1"}) {
                assertThatThrownBy(() -> jdbc.update("UPDATE "+table+" SET "+invalid+where))
                        .isInstanceOf(DataIntegrityViolationException.class);
            }
        }
    }

    @Test void recognizedAndUnknownKindsCanBeStoredWithoutPrivatePayloads() {
        jdbc.update("INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at,source_kind,source_subtype,attachment_count) VALUES (?,?,?,'typed-fixture','CUSTOMER','Synthetic label',NOW(),'UNSUPPORTED_MEDIA','IMAGE',1)",
                seller, conversation, integration);
        assertThat(jdbc.queryForMap("SELECT source_kind,source_subtype,attachment_count FROM conversation_messages WHERE provider_message_id='typed-fixture'"))
                .containsEntry("source_kind", "UNSUPPORTED_MEDIA").containsEntry("source_subtype", "IMAGE").containsEntry("attachment_count", 1);
        jdbc.update("UPDATE conversation_messages SET source_kind='UNKNOWN_EVENT',source_subtype='UNKNOWN' WHERE provider_message_id='typed-fixture'");
    }

    private static FluentConfiguration configuration() {
        return Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .executeInTransaction(false).configuration(Map.of("flyway.postgresql.transactional.lock", "false"));
    }
}
