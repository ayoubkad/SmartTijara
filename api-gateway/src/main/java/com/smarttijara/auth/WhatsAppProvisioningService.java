package com.smarttijara.auth;

import com.smarttijara.exception.EvolutionApiException;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class WhatsAppProvisioningService {

    private static final String INSTANCE_KEY_PREFIX = "smarttijara:wa:instance:";
    private static final String PROVISIONING_LOCK_KEY_PREFIX = "smarttijara:wa:provisioning:lock:";
    private static final Duration WHATSAPP_QRCODE_TTL = Duration.ofSeconds(240);
    // Lock TTL must exceed the worst-case total provisioning time (instance creation +
    // webhook sync + QR fetch retries). 10 minutes provides a generous safety margin over
    // the ~30-90 second typical flow, preventing lock expiry from allowing concurrent
    // createInstance() calls in the multi-tab scenario.
    private static final Duration PROVISIONING_LOCK_TTL = Duration.ofMinutes(10);

    private static final RedisScript<Long> RELEASE_LOCK_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """,
            Long.class
    );

    private final EvolutionOnboardingClient evolutionOnboardingClient;
    private final EvolutionInstanceWebhookConfigurer evolutionInstanceWebhookConfigurer;
    private final SellerRepository sellerRepository;
    private final StringRedisTemplate redisTemplate;
    private final WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    private final SellerPersistenceService sellerPersistenceService;

    @Async("webhookExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSellerRegistered(SellerRegisteredEvent event) {
        provisionSellerInstance(event.sellerId(), event.instanceName());
    }

    @Async
    public void provisionSellerInstance(UUID sellerId, String defaultInstanceName) {
        if (whatsAppRedisStatePublisher.isReady(sellerId)) {
            log.info("Skipping WhatsApp provisioning because seller is already connected sellerId={}", sellerId);
            return;
        }

        String lockKey = PROVISIONING_LOCK_KEY_PREFIX + sellerId;
        String lockToken = UUID.randomUUID().toString();
        if (!acquireProvisioningLock(lockKey, lockToken)) {
            log.info("WhatsApp provisioning is already running sellerId={}", sellerId);
            return;
        }

        try {
            if (!whatsAppRedisStatePublisher.beginProvisioningUnlessReady(sellerId)) {
                log.info("Skipping WhatsApp provisioning after lock because seller is already connected sellerId={}", sellerId);
                return;
            }

            String qrCode = provisionAndFetchQr(sellerId, defaultInstanceName);
            boolean stored = whatsAppRedisStatePublisher.storeQrCodeUnlessReady(sellerId, qrCode, WHATSAPP_QRCODE_TTL);
            if (!stored) {
                log.info("Discarded WhatsApp QR because seller connected before provisioning completed sellerId={}", sellerId);
            }
        } catch (EvolutionInstanceAlreadyConnectedException exception) {
            whatsAppRedisStatePublisher.markConnected(sellerId);
            log.info("Marked WhatsApp connected from Evolution connect response sellerId={} error={}",
                    sellerId,
                    exception.getMessage());
        } catch (RuntimeException exception) {
            try {
                String existingInstanceName = redisTemplate.opsForValue().get(INSTANCE_KEY_PREFIX + sellerId);
                String instanceName = StringUtils.hasText(existingInstanceName) ? existingInstanceName : defaultInstanceName;
                if (evolutionOnboardingClient.isInstanceConnected(instanceName)) {
                    whatsAppRedisStatePublisher.markConnected(sellerId);
                    log.info("Provisioning failed but instance is connected in Evolution API; marked as READY. sellerId={}", sellerId);
                    return;
                }
            } catch (Exception e) {
                log.warn("Fallback connection check failed sellerId={} error={}", sellerId, e.getMessage());
            }

            if (whatsAppRedisStatePublisher.isReady(sellerId)) {
                log.info("Ignoring WhatsApp provisioning failure because seller is already connected sellerId={} error={}",
                        sellerId,
                        exception.getMessage());
                return;
            }

            log.error("WhatsApp provisioning failed sellerId={}", sellerId, exception);
            boolean failedRedis = whatsAppRedisStatePublisher.markFailedUnlessReady(sellerId, resolveErrorDetail(exception));
            if (failedRedis) {
                sellerPersistenceService.markOnboardingFailed(sellerId);
            }
        } finally {
            releaseProvisioningLock(lockKey, lockToken);
        }
    }

    /**
     * MULTI-TAB SAFETY — 3 layers of protection against concurrent createInstance():
     * <ol>
     *   <li><b>Distributed Lock</b> ({@code acquireProvisioningLock}): Only ONE thread per seller
     *       can enter the critical section. 10-minute TTL prevents expiry during slow Evolution API.</li>
     *   <li><b>409 CONFLICT handler</b>: If the lock expires (e.g., GC pause > TTL) and a second
     *       thread calls createInstance(), Evolution returns 409. The handler catches this gracefully
     *       and falls through to fetchQrCodeWithRetry — both tabs converge on the SAME QR code.</li>
     *   <li><b>storeQrCodeUnlessReady</b> (caller): Atomic SETNX in Redis ensures only one thread
     *       writes the QR code. The second thread's QR is silently discarded.</li>
     * </ol>
     */
    private String provisionAndFetchQr(UUID sellerId, String defaultInstanceName) {
        // Multi-tab safety: resolve instance name from Redis → DB → default (3-tier fallback).
        // Ensures all tabs/devices always converge on the same instance name.
        String instanceName = resolveInstanceName(sellerId, defaultInstanceName);

        // Orphaned instance cleanup: if the DB has a stale instance name that differs
        // from the expected one (e.g. from a previous registration cycle), delete it
        // before creating the new one to prevent memory leaks in the Evolution container.
        cleanupOrphanedInstance(sellerId, instanceName);

        // Idempotent reuse: if an instance already exists and is alive in Evolution,
        // reuse it instead of creating a new one. This synchronizes all open tabs
        // to the exact same QR state and prevents orphaned session leaks.
        if (isExistingInstanceAlive(sellerId, instanceName)) {
            log.info("Reusing existing alive Evolution instance sellerId={} instance={}", sellerId, instanceName);
            evolutionInstanceWebhookConfigurer.synchronizeInstanceWebhook(instanceName, sellerId);
            if (whatsAppRedisStatePublisher.isReady(sellerId)) {
                return null;
            }
            return evolutionOnboardingClient.fetchQrCodeWithRetry(instanceName);
        }

        // ── Double-check lock: QR already in Redis from concurrent provisioning ──
        // If the lock TTL expired and a second thread entered this method while the first
        // thread already created the instance and stored the QR, skip createInstance() entirely.
        // This is a cheap Redis lookup (O(1)) that eliminates the Evolution API call.
        String existingQr = whatsAppRedisStatePublisher.getQrCode(sellerId);
        if (StringUtils.hasText(existingQr)) {
            log.info("QR already cached in Redis from concurrent provisioning — skipping createInstance sellerId={}", sellerId);
            return existingQr;
        }

        String immediateQrCode = null;

        try {
            immediateQrCode = evolutionOnboardingClient.createInstance(instanceName);
        } catch (EvolutionApiException exception) {
            if (exception.status().value() != HttpStatus.CONFLICT.value()) {
                throw exception;
            }
            // Layer 2 safety net: Evolution already has this instance (created by another thread
            // after lock TTL expiry). Fall through to fetchQrCodeWithRetry — both tabs converge
            // on the SAME QR code from the same Evolution session.
            log.info("Evolution instance already exists (409 CONFLICT — multi-tab convergence), "
                    + "fetching QR sellerId={} instance={}", sellerId, instanceName);
        }

        evolutionInstanceWebhookConfigurer.synchronizeInstanceWebhook(instanceName, sellerId);

        if (StringUtils.hasText(immediateQrCode)) {
            return immediateQrCode;
        }

        if (whatsAppRedisStatePublisher.isReady(sellerId)) {
            log.info("WhatsApp connected via webhook before QR fetch sellerId={}", sellerId);
            return null;
        }

        return evolutionOnboardingClient.fetchQrCodeWithRetry(instanceName);
    }

    /**
     * Checks if an existing Evolution instance is still alive and usable.
     * This is the idempotency guard: prevents creating redundant parallel sessions
     * when multiple tabs or retry requests arrive for the same seller.
     */
    private boolean isExistingInstanceAlive(UUID sellerId, String instanceName) {
        try {
            // Only check reuse for sellers still in PENDING_ONBOARDING
            boolean isPending = sellerRepository.findById(sellerId)
                    .map(s -> s.getWhatsAppStatus() == AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING)
                    .orElse(false);
            if (!isPending) {
                return false;
            }
            return evolutionOnboardingClient.isInstanceConnected(instanceName);
        } catch (Exception ex) {
            log.warn("Instance health check failed sellerId={} instance={} error={}",
                    sellerId, instanceName, ex.getMessage());
            return false; // Fail-safe: create a new instance if health check is inconclusive
        }
    }

    /**
     * 3-tier instance name resolution: Redis → DB → default.
     * Prevents multi-tab divergence where different tabs use different instance names.
     */
    private String resolveInstanceName(UUID sellerId, String defaultInstanceName) {
        // Tier 1: Redis (fast path)
        String redisName = redisTemplate.opsForValue().get(INSTANCE_KEY_PREFIX + sellerId);
        if (StringUtils.hasText(redisName)) {
            return redisName;
        }

        // Tier 2: DB fallback (when Redis key was evicted or Redis was temporarily down)
        try {
            String dbName = sellerRepository.findById(sellerId)
                    .map(Seller::getWhatsAppInstanceName)
                    .orElse(null);
            if (StringUtils.hasText(dbName)) {
                // Restore Redis for future fast lookups
                redisTemplate.opsForValue().set(INSTANCE_KEY_PREFIX + sellerId, dbName);
                return dbName;
            }
        } catch (Exception ex) {
            log.warn("Failed to resolve instance name from DB sellerId={} error={}", sellerId, ex.getMessage());
        }

        // Tier 3: Default (new registration)
        return defaultInstanceName;
    }

    /**
     * Deletes any orphaned Evolution instance that doesn't match the current instance name.
     * This prevents memory leaks when old instances linger in the Evolution container
     * after a seller resumes onboarding or re-registers.
     */
    private void cleanupOrphanedInstance(UUID sellerId, String currentInstanceName) {
        try {
            String dbInstanceName = sellerRepository.findById(sellerId)
                    .map(Seller::getWhatsAppInstanceName)
                    .orElse(null);

            if (StringUtils.hasText(dbInstanceName) && !dbInstanceName.equals(currentInstanceName)) {
                log.info("Cleaning up orphaned Evolution instance. sellerId={} oldInstance={} newInstance={}",
                        sellerId, dbInstanceName, currentInstanceName);
                evolutionOnboardingClient.deleteInstanceSynchronous(dbInstanceName);
            }
        } catch (Exception ex) {
            log.warn("Orphaned instance cleanup failed sellerId={} error={}", sellerId, ex.getMessage());
        }
    }

    private boolean acquireProvisioningLock(String lockKey, String lockToken) {
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(lockKey, lockToken, PROVISIONING_LOCK_TTL);
        return Boolean.TRUE.equals(acquired);
    }

    private void releaseProvisioningLock(String lockKey, String lockToken) {
        redisTemplate.execute(RELEASE_LOCK_SCRIPT, List.of(lockKey), lockToken);
    }

    private static String resolveErrorDetail(RuntimeException exception) {
        if (exception instanceof EvolutionApiException evolutionApiException
                && StringUtils.hasText(evolutionApiException.detail())) {
            return evolutionApiException.detail();
        }
        if (StringUtils.hasText(exception.getMessage())) {
            return exception.getMessage();
        }
        return "WhatsApp provisioning failed.";
    }
}
