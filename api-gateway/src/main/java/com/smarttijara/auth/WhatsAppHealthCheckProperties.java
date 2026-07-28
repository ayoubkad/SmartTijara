package com.smarttijara.auth;

import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Bounded-work settings for the periodic Evolution API safety-net check.
 *
 * <p>The maximum work per run must remain comfortably below {@code lockAtMostFor};
 * this keeps the Redis lease valid even when Evolution is slow.</p>
 */
@Validated
@ConfigurationProperties(prefix = "smarttijara.healthcheck")
public record WhatsAppHealthCheckProperties(
        @Min(1) int batchSize,
        @Min(1) int maxSellersPerRun,
        @Min(1) int maxConcurrentChecks,
        @DurationMin(millis = 0) Duration maxJitter,
        @DurationMin(seconds = 1) Duration lockAtMostFor
) {
}
