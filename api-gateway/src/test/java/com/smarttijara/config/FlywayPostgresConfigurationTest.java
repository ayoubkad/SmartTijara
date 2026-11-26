package com.smarttijara.config;

import static org.assertj.core.api.Assertions.assertThat;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;
import org.flywaydb.database.postgresql.TransactionalModel;
import org.junit.jupiter.api.Test;

class FlywayPostgresConfigurationTest {
    @Test void concurrentIndexMigrationsUseSessionLocksWithoutDisablingMigrationTransactions() {
        var config = new FluentConfiguration();
        var extension = config.getPluginRegister().getPlugin(PostgreSQLConfigurationExtension.class);
        extension.setTransactionalLock(true);
        var nested = new TransactionalModel();
        nested.setLock(true);
        extension.setTransactional(nested);
        new FlywayPostgresConfiguration().postgresMigrationLockCustomizer().customize(config);
        assertThat(extension.isTransactionalLock()).isFalse();
        assertThat(extension.getTransactional().getLock()).isFalse();
        assertThat(config.isExecuteInTransaction()).isTrue();
    }
}
