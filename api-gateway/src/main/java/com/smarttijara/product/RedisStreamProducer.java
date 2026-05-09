package com.smarttijara.product;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class RedisStreamProducer {

    private final StringRedisTemplate redisTemplate;
    
    private static final String STREAM_KEY = "ingestion:events";

    /**
     * Publishes a product ingestion event to Redis Streams.
     * This decouples the AI processing from the main HTTP/Transaction thread.
     */
    public void publishProductEvent(UUID sellerId, UUID productId, String content, Map<String, String> metadata) {
        try {
            Map<String, String> payload = new HashMap<>();
            payload.put("sellerId", sellerId.toString());
            payload.put("productId", productId.toString());
            payload.put("content", content != null ? content : "");
            payload.put("metadata", metadata != null ? metadata.toString() : "{}");
            // Retry tracking handled by consumer via delivery_count, 
            // but we can pass explicit context here if needed.

            redisTemplate.opsForStream().add(STREAM_KEY, payload);
            log.info("Published ingestion event to stream productId={}", productId);
            
        } catch (Exception e) {
            // Failure to publish to Redis must NOT fail the main transaction.
            // The reconciliation job will eventually pick up PENDING products.
            log.warn("Redis Stream publish failed (reconciliation will handle it). productId={} error={}", 
                    productId, e.getMessage());
        }
    }
}
