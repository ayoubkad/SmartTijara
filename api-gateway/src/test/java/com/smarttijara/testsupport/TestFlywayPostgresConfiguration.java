package com.smarttijara.testsupport;

import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;
import org.flywaydb.database.postgresql.TransactionalModel;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("test")
public class TestFlywayPostgresConfiguration {

    @Bean
    FlywayConfigurationCustomizer pgVectorTestFlywayCustomizer() {
        return this::disableTransactionalPostgresLock;
    }

    private void disableTransactionalPostgresLock(FluentConfiguration configuration) {
        PostgreSQLConfigurationExtension extension = configuration.getPluginRegister()
                .getPlugin(PostgreSQLConfigurationExtension.class);
        extension.setTransactionalLock(false);

        TransactionalModel transactional = extension.getTransactional();
        if (transactional != null) {
            transactional.setLock(false);
        }
    }
}
