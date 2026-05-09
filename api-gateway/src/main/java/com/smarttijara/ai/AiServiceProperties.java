package com.smarttijara.ai;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "smarttijara.ai-service")
public record AiServiceProperties(
        @NotBlank String baseUrl,
        @DurationMin(millis = 1) Duration connectTimeout,
        @DurationMin(millis = 1) Duration readTimeout,
        // Optional longer ceiling reserved for /ingest and /ingest/batch where
        // batched embedding of large payloads is legitimate.
        @DurationMin(millis = 1) Duration ingestReadTimeout
) {
}
