package com.smarttijara.webhook.stream;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Configuration for the Redis Streams-based webhook pipeline.
 *
 * The stream provides three properties the previous direct-{@code @Async} path
 * lacked:
 * <ol>
 *     <li><b>Back-pressure</b>: bursts of webhooks queue in Redis instead of
 *         exhausting the JVM thread pool.</li>
 *     <li><b>Durability</b>: a JVM crash mid-processing leaves the entry in the
 *         consumer-group pending list; another worker picks it up.</li>
 *     <li><b>Horizontal scaling</b>: spinning up a second api-gateway pod with
 *         the same {@code groupName} automatically shares load via Redis Streams
 *         consumer groups.</li>
 * </ol>
 */
@Validated
@ConfigurationProperties(prefix = "smarttijara.webhook.streams")
public record WebhookStreamProperties(
        boolean enabled,
        @NotBlank String streamKey,
        @NotBlank String groupName,
        @NotBlank String consumerNamePrefix,
        @Min(1) int concurrency,
        @Min(1) int batchSize,
        @DurationMin(millis = 1) Duration pollTimeout,
        @DurationMin(millis = 1) Duration claimMinIdle,
        @Min(1) int maxDeliveries,
        @NotBlank String deadLetterStreamKey
) {
}
