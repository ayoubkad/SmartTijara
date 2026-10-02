package com.smarttijara.config;

import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;
import org.flywaydb.database.postgresql.TransactionalModel;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class FlywayPostgresConfiguration {
    @Bean
    FlywayConfigurationCustomizer sessionScopedPostgresMigrationLock() {
        return configuration -> {
            // Boot 3.2 does not bind Flyway 10's PostgreSQL extension settings.
            // A transaction-scoped lock holds a transaction open while V22's
            // CREATE INDEX CONCURRENTLY waits for that same transaction to end.
            // Retain migration serialization using the session-scoped lock.
            PostgreSQLConfigurationExtension extension = configuration.getPluginRegister()
                    .getPlugin(PostgreSQLConfigurationExtension.class);
            extension.setTransactionalLock(false);
            TransactionalModel transactional = extension.getTransactional();
            if (transactional != null) {
                transactional.setLock(false);
            }
        };
    }
}
