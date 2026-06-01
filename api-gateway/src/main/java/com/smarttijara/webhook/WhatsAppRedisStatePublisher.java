package com.smarttijara.webhook;

import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Single writer for WhatsApp connectivity metadata in Redis (status, revision, pub/sub).
 */
@Component
@RequiredArgsConstructor
public class WhatsAppRedisStatePublisher {

    public static final String STATUS_READY = "READY";
    public static final String STATUS_DISCONNECTED = "DISCONNECTED";
    public static final String STATUS_AWAITING_SCAN = "AWAITING_SCAN";

    private static final String STATUS_KEY_PREFIX = "smarttijara:wa:status:";
    private static final String REVISION_KEY_PREFIX = "smarttijara:wa:revision:";
    private static final String QR_UPDATED_AT_KEY_PREFIX = "smarttijara:wa:qr:updated_at:";
    private static final String EVENTS_CHANNEL_PREFIX = "smarttijara:wa:events:";

    private final StringRedisTemplate redisTemplate;

    public void publishStateChange(UUID sellerId, String eventType) {
        redisTemplate.opsForValue().increment(REVISION_KEY_PREFIX + sellerId);
        redisTemplate.convertAndSend(EVENTS_CHANNEL_PREFIX + sellerId, eventType);
    }

    public void recordQrUpdated(UUID sellerId) {
        redisTemplate.opsForValue().set(QR_UPDATED_AT_KEY_PREFIX + sellerId, Instant.now().toString());
        publishStateChange(sellerId, "qrcode.updated");
    }

    public static String statusKey(UUID sellerId) {
        return STATUS_KEY_PREFIX + sellerId;
    }
}
