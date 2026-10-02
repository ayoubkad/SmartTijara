package com.smarttijara.migration;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.assertThat;

import com.smarttijara.config.FlywayPostgresConfiguration;
import org.flywaydb.core.Flyway;
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real Boot auto-configuration, without test-only Flyway overrides. */
@Testcontainers
class FlywayProductionConfigurationTest {
    @Container
    static final PostgreSQLContainer<?> postgres = create();

    @Test
    void coldDatabaseCompletesConcurrentIndexMigrationWithSessionScopedLock() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, FlywayAutoConfiguration.class))
                .withUserConfiguration(FlywayPostgresConfiguration.class)
                .withPropertyValues(
                        "spring.datasource.url=" + postgres.getJdbcUrl(),
                        "spring.datasource.username=" + postgres.getUsername(),
                        "spring.datasource.password=" + postgres.getPassword(),
                        // A regression fails promptly instead of indefinitely waiting for its own transaction.
                        "spring.datasource.hikari.connection-init-sql=SET statement_timeout = '15s'",
                        "spring.flyway.locations=classpath:db/migration")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    Flyway flyway = context.getBean(Flyway.class);
                    assertThat(flyway.getConfiguration().isExecuteInTransaction()).isTrue();
                    assertThat(flyway.getConfiguration().getPluginRegister()
                            .getPlugin(PostgreSQLConfigurationExtension.class).isTransactionalLock()).isFalse();
                    assertThat(flyway.info().pending()).isEmpty();
                    assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("31");
                    JdbcTemplate jdbc = new JdbcTemplate(context.getBean(javax.sql.DataSource.class));
                    assertThat(jdbc.queryForObject("""
                            SELECT indisvalid FROM pg_index
                            WHERE indexrelid = 'idx_sellers_whatsapp_status_id'::regclass
                            """, Boolean.class)).isTrue();
                });
    }
}
