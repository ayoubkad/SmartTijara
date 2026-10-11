package com.smarttijara.webhook;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Single writer for WhatsApp connectivity metadata in Redis (status, revision, pub/sub).
 */
@Component
@RequiredArgsConstructor
public class WhatsAppRedisStatePublisher {

    public static final String STATUS_PENDING = "PENDING_ONBOARDING";
    public static final String STATUS_PROVISIONING = "PROVISIONING";
    public static final String STATUS_READY = "READY";
    public static final String STATUS_DISCONNECTED = "DISCONNECTED";
    public static final String STATUS_DISCONNECTED_MANUAL = "DISCONNECTED_MANUAL";
    public static final String STATUS_AWAITING_SCAN = "AWAITING_SCAN";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String STATUS_FAILED = "FAILED";

    private static final String STATUS_KEY_PREFIX = "smarttijara:wa:status:";
    private static final String QR_KEY_PREFIX = "smarttijara:wa:qr:";
    private static final String ERROR_KEY_PREFIX = "smarttijara:wa:error:";
    private static final String LEGACY_QR_KEY_PREFIX = "smarttijara:whatsapp:qrcode:";
    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v6:";
    private static final String WHATSAPP_SETTINGS_STATUS_CACHE_KEY_PREFIX = "smarttijara:whatsapp:status:";
    private static final String REVISION_KEY_PREFIX = "smarttijara:wa:revision:";
    private static final String QR_UPDATED_AT_KEY_PREFIX = "smarttijara:wa:qr:updated_at:";
    private static final String ONBOARDING_STARTED_AT_KEY_PREFIX = "smarttijara:wa:onboarding:started_at:";
    private static final String EVENTS_CHANNEL_PREFIX = "smarttijara:wa:events:";

    private static final RedisScript<Long> SET_STATUS_UNLESS_READY_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('GET', KEYS[1])
            if current == ARGV[1] or current == 'DISCONNECTED_MANUAL' then
                return 0
            end
            redis.call('SET', KEYS[1], ARGV[2])
            redis.call('DEL', KEYS[2])
            redis.call('SET', KEYS[3], ARGV[3])
            return 1
            """,
            Long.class
    );

    private static final RedisScript<Long> RESET_FOR_RETRY_UNLESS_READY_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('GET', KEYS[1])
            if current == ARGV[1] or current == 'DISCONNECTED_MANUAL' then
                return 0
            end
            redis.call('SET', KEYS[1], ARGV[2])
            redis.call('DEL', KEYS[2], KEYS[3], KEYS[4], KEYS[5], KEYS[6], KEYS[7], KEYS[8])
            return 1
            """,
            Long.class
    );

    private static final RedisScript<Long> STORE_QR_UNLESS_READY_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('GET', KEYS[1])
            if current == ARGV[1] or current == 'DISCONNECTED_MANUAL' then
                return 0
            end
            redis.call('SET', KEYS[1], ARGV[2])
            redis.call('SET', KEYS[2], ARGV[3], 'EX', tonumber(ARGV[4]))
            redis.call('SET', KEYS[7], ARGV[5])
            redis.call('SET', KEYS[8], ARGV[5])
            redis.call('DEL', KEYS[3], KEYS[4], KEYS[5], KEYS[6])
            return 1
            """,
            Long.class
    );

    private static final RedisScript<Long> MARK_FAILED_UNLESS_READY_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('GET', KEYS[1])
            if current == ARGV[1] or current == 'DISCONNECTED_MANUAL' then
                return 0
            end
            redis.call('SET', KEYS[1], ARGV[2])
            redis.call('SET', KEYS[2], ARGV[3])
            redis.call('DEL', KEYS[3], KEYS[4], KEYS[5], KEYS[6], KEYS[7])
            return 1
            """,
            Long.class
    );

    private static final RedisScript<Long> MARK_CONNECTED_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('GET', KEYS[1]) == 'DISCONNECTED_MANUAL' then
                return 0
            end
            redis.call('SET', KEYS[1], ARGV[1])
            redis.call('DEL', KEYS[2], KEYS[3], KEYS[4], KEYS[5], KEYS[6], KEYS[7], KEYS[8])
            return 1
            """,
            Long.class
    );

    private static final RedisScript<Long> MARK_DISCONNECTED_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('GET', KEYS[1]) == 'DISCONNECTED_MANUAL' and ARGV[1] ~= 'DISCONNECTED_MANUAL' then
                return 0
            end
            redis.call('SET', KEYS[1], ARGV[1])
            redis.call('DEL', KEYS[2], KEYS[3], KEYS[4], KEYS[5])
            return 1
            """,
            Long.class
    );

    private static final RedisScript<Long> MARK_EXPIRED_UNLESS_READY_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('GET', KEYS[1])
            if current == ARGV[1] or current == 'DISCONNECTED_MANUAL' then
                return 0
            end
            redis.call('SET', KEYS[1], ARGV[2])
            redis.call('DEL', KEYS[2], KEYS[3], KEYS[4], KEYS[5], KEYS[6], KEYS[7], KEYS[8])
            return 1
            """,
            Long.class
    );

    private final StringRedisTemplate redisTemplate;

    public String getStatus(UUID sellerId) {
        return redisTemplate.opsForValue().get(statusKey(sellerId));
    }

    /**
     * Returns the cached QR code for a seller, or null if not present.
     * Used as a double-check lock guard: if QR is already cached, another thread
     * has already completed provisioning — skip createInstance() to prevent duplicates.
     */
    public String getQrCode(UUID sellerId) {
        return redisTemplate.opsForValue().get(qrKey(sellerId));
    }

    public boolean isReady(UUID sellerId) {
        return STATUS_READY.equalsIgnoreCase(getStatus(sellerId));
    }

    public boolean beginProvisioningUnlessReady(UUID sellerId) {
        Long updated = redisTemplate.execute(
                SET_STATUS_UNLESS_READY_SCRIPT,
                List.of(statusKey(sellerId), errorKey(sellerId), onboardingStartedAtKey(sellerId)),
                STATUS_READY,
                STATUS_PROVISIONING,
                Instant.now().toString()
        );
        boolean changed = changed(updated);
        if (changed) {
            publishStateChange(sellerId, "onboarding.provisioning");
        }
        return changed;
    }

    public boolean resetForRetryUnlessReady(UUID sellerId) {
        Long updated = redisTemplate.execute(
                RESET_FOR_RETRY_UNLESS_READY_SCRIPT,
                List.of(
                        statusKey(sellerId),
                        qrKey(sellerId),
                        errorKey(sellerId),
                        legacyQrKey(sellerId),
                        dashboardOverviewCacheKey(sellerId),
                        whatsappSettingsStatusCacheKey(sellerId),
                        qrUpdatedAtKey(sellerId),
                        onboardingStartedAtKey(sellerId)
                ),
                STATUS_READY,
                STATUS_PENDING
        );
        boolean changed = changed(updated);
        if (changed) {
            publishStateChange(sellerId, "onboarding.retry");
        }
        return changed;
    }

    public boolean storeQrCodeUnlessReady(UUID sellerId, String qrCodeBase64, Duration ttl) {
        if (!StringUtils.hasText(qrCodeBase64)) {
            return false;
        }

        Long updated = redisTemplate.execute(
                STORE_QR_UNLESS_READY_SCRIPT,
                List.of(
                        statusKey(sellerId),
                        qrKey(sellerId),
                        errorKey(sellerId),
                        legacyQrKey(sellerId),
                        dashboardOverviewCacheKey(sellerId),
                        whatsappSettingsStatusCacheKey(sellerId),
                        qrUpdatedAtKey(sellerId),
                        onboardingStartedAtKey(sellerId)
                ),
                STATUS_READY,
                STATUS_AWAITING_SCAN,
                qrCodeBase64,
                String.valueOf(Math.max(ttl.toSeconds(), 1)),
                Instant.now().toString()
        );
        boolean changed = changed(updated);
        if (changed) {
            publishStateChange(sellerId, "qrcode.updated");
        }
        return changed;
    }

    public boolean markFailedUnlessReady(UUID sellerId, String detail) {
        String safeDetail = StringUtils.hasText(detail) ? detail : "WhatsApp provisioning failed.";
        Long updated = redisTemplate.execute(
                MARK_FAILED_UNLESS_READY_SCRIPT,
                List.of(
                        statusKey(sellerId),
                        errorKey(sellerId),
                        qrKey(sellerId),
                        dashboardOverviewCacheKey(sellerId),
                        whatsappSettingsStatusCacheKey(sellerId),
                        qrUpdatedAtKey(sellerId),
                        onboardingStartedAtKey(sellerId)
                ),
                STATUS_READY,
                STATUS_FAILED,
                safeDetail
        );
        boolean changed = changed(updated);
        if (changed) {
            publishStateChange(sellerId, "onboarding.failed");
        }
        return changed;
    }

    /**
     * Clears onboarding QR/error artifacts after PostgreSQL commits {@code READY}.
     * Does not write the status key — use {@link #evictStatusCache(UUID)} post-commit
     * so gateway cache-miss paths always read the authoritative DB state.
     */
    public void clearOnboardingArtifacts(UUID sellerId) {
        redisTemplate.delete(List.of(
                qrKey(sellerId),
                legacyQrKey(sellerId),
                errorKey(sellerId),
                dashboardOverviewCacheKey(sellerId),
                whatsappSettingsStatusCacheKey(sellerId),
                qrUpdatedAtKey(sellerId),
                onboardingStartedAtKey(sellerId)
        ));
        publishStateChange(sellerId, "connection.connected");
    }

    /**
     * Purges the cached WhatsApp status after a successful READY commit in PostgreSQL.
     * Prevents stale Redis backfill from racing with concurrent webhook activation threads.
     */
    public void evictStatusCache(UUID sellerId) {
        redisTemplate.delete(statusKey(sellerId));
    }

    /** @deprecated Prefer {@link #clearOnboardingArtifacts(UUID)} + {@link #evictStatusCache(UUID)} after DB commit. */
    @Deprecated
    public void markConnected(UUID sellerId) {
        Long updated = redisTemplate.execute(
                MARK_CONNECTED_SCRIPT,
                List.of(
                        statusKey(sellerId),
                        qrKey(sellerId),
                        legacyQrKey(sellerId),
                        errorKey(sellerId),
                        dashboardOverviewCacheKey(sellerId),
                        whatsappSettingsStatusCacheKey(sellerId),
                        qrUpdatedAtKey(sellerId),
                        onboardingStartedAtKey(sellerId)
                ),
                STATUS_READY
        );
        if (changed(updated)) {
            publishStateChange(sellerId, "connection.connected");
        }
    }

    public void cacheReadyUnlessManuallyDisconnected(UUID sellerId, Duration ttl) {
        redisTemplate.execute(new DefaultRedisScript<Long>(
                "if redis.call('GET', KEYS[1]) == 'DISCONNECTED_MANUAL' then return 0 end "
                        + "redis.call('SET', KEYS[1], 'READY', 'EX', ARGV[1]); return 1", Long.class),
                List.of(statusKey(sellerId)), String.valueOf(ttl.toSeconds()));
    }

    public void markDisconnected(UUID sellerId) {
        markDisconnected(sellerId, STATUS_DISCONNECTED);
    }

    public void markManuallyDisconnected(UUID sellerId) {
        markDisconnected(sellerId, STATUS_DISCONNECTED_MANUAL);
    }

    private void markDisconnected(UUID sellerId, String status) {
        Long updated = redisTemplate.execute(
                MARK_DISCONNECTED_SCRIPT,
                List.of(
                        statusKey(sellerId),
                        qrKey(sellerId),
                        legacyQrKey(sellerId),
                        dashboardOverviewCacheKey(sellerId),
                        whatsappSettingsStatusCacheKey(sellerId)
                ),
                status
        );
        if (changed(updated)) {
            publishStateChange(sellerId, "connection.disconnected");
        }
    }

    /**
     * Atomically invalidates a QR code unless a concurrent webhook already
     * marked the instance connected. The database transition is performed by
     * {@code SellerPersistenceService} before this post-commit cache update.
     */
    public boolean markExpiredUnlessReady(UUID sellerId) {
        Long updated = redisTemplate.execute(
                MARK_EXPIRED_UNLESS_READY_SCRIPT,
                List.of(
                        statusKey(sellerId),
                        qrKey(sellerId),
                        legacyQrKey(sellerId),
                        errorKey(sellerId),
                        dashboardOverviewCacheKey(sellerId),
                        whatsappSettingsStatusCacheKey(sellerId),
                        qrUpdatedAtKey(sellerId),
                        onboardingStartedAtKey(sellerId)
                ),
                STATUS_READY,
                STATUS_EXPIRED
        );
        boolean changed = changed(updated);
        if (changed) {
            publishStateChange(sellerId, "onboarding.expired");
        }
        return changed;
    }

    public java.util.Optional<Instant> getOnboardingStartedAt(UUID sellerId) {
        String value = redisTemplate.opsForValue().get(onboardingStartedAtKey(sellerId));
        if (!StringUtils.hasText(value)) {
            return java.util.Optional.empty();
        }
        try {
            return java.util.Optional.of(Instant.parse(value));
        } catch (java.time.format.DateTimeParseException ignored) {
            return java.util.Optional.empty();
        }
    }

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

    public static String qrKey(UUID sellerId) {
        return QR_KEY_PREFIX + sellerId;
    }

    public static String errorKey(UUID sellerId) {
        return ERROR_KEY_PREFIX + sellerId;
    }

    private static String legacyQrKey(UUID sellerId) {
        return LEGACY_QR_KEY_PREFIX + sellerId;
    }

    private static String dashboardOverviewCacheKey(UUID sellerId) {
        return DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId;
    }

    private static String whatsappSettingsStatusCacheKey(UUID sellerId) {
        return WHATSAPP_SETTINGS_STATUS_CACHE_KEY_PREFIX + sellerId;
    }

    private static String qrUpdatedAtKey(UUID sellerId) {
        return QR_UPDATED_AT_KEY_PREFIX + sellerId;
    }

    private static String onboardingStartedAtKey(UUID sellerId) {
        return ONBOARDING_STARTED_AT_KEY_PREFIX + sellerId;
    }

    private static boolean changed(Long value) {
        return value != null && value == 1L;
    }
}
