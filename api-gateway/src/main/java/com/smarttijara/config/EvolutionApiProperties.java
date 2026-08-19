package com.smarttijara.config;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "smarttijara.evolution")
public record EvolutionApiProperties(
        @NotBlank String baseUrl,
        @NotBlank String apiKey,
        @NotBlank String webhookSecret,
        @DurationMin(millis = 1) Duration connectTimeout,
        @DurationMin(millis = 1) Duration readTimeout,
        @DurationMin(millis = 1) Duration mediaReadTimeout
) {
    public EvolutionApiProperties {
        if (mediaReadTimeout == null) {
            mediaReadTimeout = Duration.ofSeconds(20);
        }
    }

    public Duration mediaReadTimeout() {
        return mediaReadTimeout != null ? mediaReadTimeout : Duration.ofSeconds(20);
    }
}
