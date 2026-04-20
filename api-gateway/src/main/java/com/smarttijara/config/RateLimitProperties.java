package com.smarttijara.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "smarttijara.ratelimit")
public record RateLimitProperties(
        @Valid RedisProperties redis,
        @Valid PlanProperties free,
        @Valid PlanProperties starter,
        @DurationMin(millis = 1) Duration counterTtl,
        @DurationMin(millis = 1) Duration planCacheTtl,
        @Positive long planCacheMaxSize
) {

    public record RedisProperties(
            @NotBlank String planKeyPrefix,
            @NotBlank String counterKeyPrefix
    ) {
    }

    public record PlanProperties(
            @Positive long requestsPerHour
    ) {
    }
}
