package com.smarttijara.testsupport;

import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

public final class PgVectorPostgresContainer {

    public static final String DEFAULT_IMAGE = "pgvector/pgvector:pg15";

    private PgVectorPostgresContainer() {
    }

    public static PostgreSQLContainer<?> create() {
        DockerImageName image = DockerImageName.parse(imageName())
                .asCompatibleSubstituteFor("postgres");

        return new PostgreSQLContainer<>(image)
                .withDatabaseName("smarttijara_test")
                .withUsername("test")
                .withPassword("test");
    }

    private static String imageName() {
        String propertyValue = System.getProperty("smarttijara.test.postgres.image");
        if (propertyValue != null && !propertyValue.isBlank()) {
            return propertyValue;
        }

        String envValue = System.getenv("TESTCONTAINERS_POSTGRES_IMAGE");
        if (envValue != null && !envValue.isBlank()) {
            return envValue;
        }

        return DEFAULT_IMAGE;
    }
}
