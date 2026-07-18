package com.smarttijara;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.retry.annotation.EnableRetry;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableAsync
@EnableScheduling
@EnableRetry
@EnableJpaAuditing
@EnableCaching
// TODO: Integrate OpenTelemetry & Tempo tracing using micrometer-tracing in the future:
// 1. Add 'io.micrometer:micrometer-tracing-bridge-otel' dependency.
// 2. Add 'io.opentelemetry:opentelemetry-exporter-otlp' dependency.
// 3. Configure management.otlp.metrics.export.url and management.zipkin.tracing.endpoint in application.yml.
public class ApiGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(ApiGatewayApplication.class, args);
    }
}
