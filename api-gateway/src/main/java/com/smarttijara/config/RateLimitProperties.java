package com.smarttijara.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Duration;
import java.util.List;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "smarttijara.ratelimit")
public record RateLimitProperties(
        /** Master switch – set to {@code false} to bypass the filter entirely without removing any config. */
        @org.springframework.boot.context.properties.bind.DefaultValue("true") boolean enabled,
        @Valid RedisProperties redis,
        @Valid PlanProperties free,
        @Valid PlanProperties starter,
        /** Common dashboard protection, independent of a merchant's commercial plan. */
        @NotNull @Valid TokenBucketProperties authenticated,
        /** Each SSE handshake consumes one token; stream events do not consume tokens. */
        @NotNull @Valid TokenBucketProperties sse,
        /** Explicit WhatsApp actions share a separate, bounded budget. */
        @NotNull @Valid TokenBucketProperties whatsappControl,
        /** Token-bucket capacity (burst ceiling) and refill rate for anonymous clients (IP-keyed). */
        @Valid TokenBucketProperties anonymous,
        @DurationMin(millis = 1) Duration counterTtl,
        @DurationMin(millis = 1) Duration planCacheTtl,
        @Positive long planCacheMaxSize,
        /** Token-bucket key TTL in Redis (prevents stale-key accumulation). */
        @DurationMin(seconds = 1) Duration bucketTtl,
        /** Paths excluded from all rate limiting (e.g. health checks, actuator). */
        @NotNull List<String> excludedPaths
) {

    public record RedisProperties(
            @NotBlank String planKeyPrefix,
            @NotBlank String counterKeyPrefix,
            @NotBlank String bucketKeyPrefix
    ) {
    }

    public record PlanProperties(
            @Positive long requestsPerHour
    ) {
    }

    /**
     * Token-bucket rate limiter configuration.
     *
     * @param capacity  maximum tokens the bucket can hold (burst ceiling)
     * @param refillRate tokens added per second
     */
    public record TokenBucketProperties(
            @Positive long capacity,
            @PositiveOrZero long refillRate
    ) {
    }
}
