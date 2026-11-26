package com.smarttijara.config;

import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class FlywayPostgresConfiguration {
    @Bean
    FlywayConfigurationCustomizer postgresMigrationLockCustomizer() {
        return configuration -> {
            // V22 builds an index concurrently: a transactional advisory lock waits on itself.
            // Session-level locking still serializes migrations while allowing that index build.
            var extension = configuration.getPluginRegister().getPlugin(PostgreSQLConfigurationExtension.class);
            extension.setTransactionalLock(false);
            if (extension.getTransactional() != null) extension.getTransactional().setLock(false);
        };
    }
}
