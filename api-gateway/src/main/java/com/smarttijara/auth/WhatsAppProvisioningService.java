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
    private static final String PROVISIONING_FAILURE_MESSAGE =
            "We couldn't set up WhatsApp right now. Please try again.";
    /** Evolution QR payloads are intentionally short lived; the UI exposes a
     * deterministic regeneration CTA after this deadline. */
    private static final Duration WHATSAPP_QRCODE_TTL = Duration.ofSeconds(60);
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
        provisionSellerInstanceInternal(sellerId, defaultInstanceName);
    }

    /**
     * Used by the retry endpoint. Unlike initial registration this executes in
     * the request thread so the endpoint can return the freshly generated QR
     * payload instead of making the browser wait for a later polling cycle.
     */
    public void retrySellerInstance(UUID sellerId, String defaultInstanceName) {
        purgeExistingInstance(sellerId, defaultInstanceName);
        provisionSellerInstanceInternal(sellerId, defaultInstanceName);
    }

    private void purgeExistingInstance(UUID sellerId, String defaultInstanceName) {
        String instanceName = resolveInstanceName(sellerId, defaultInstanceName);
        log.info("Purging Evolution instance and clearing stale Redis keys for sellerId={} instance={}", sellerId, instanceName);
        try {
            evolutionOnboardingClient.deleteInstanceSynchronous(instanceName);
        } catch (Exception ex) {
            log.warn("Failed to delete Evolution instance during purge sellerId={} instance={} error={}",
                    sellerId, instanceName, ex.getMessage());
        }

        try {
            redisTemplate.delete("smarttijara:wa:qr:" + sellerId);
            redisTemplate.delete("smarttijara:wa:error:" + sellerId);
        } catch (Exception ex) {
            log.warn("Failed to clear stale Redis keys during purge sellerId={} error={}", sellerId, ex.getMessage());
        }
    }

    private void provisionSellerInstanceInternal(UUID sellerId, String defaultInstanceName) {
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

            Seller seller = sellerRepository.findById(sellerId).orElse(null);
            if (seller != null) {
                AuthDTOs.WhatsAppProvisioningStatus status = seller.getWhatsAppStatus();
                if (status == AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED
                        || status == AuthDTOs.WhatsAppProvisioningStatus.FAILED
                        || status == AuthDTOs.WhatsAppProvisioningStatus.EXPIRED) {
                    purgeExistingInstance(sellerId, defaultInstanceName);
                }
            }

            String qrCode = provisionAndFetchQr(sellerId, defaultInstanceName);
            boolean stored = sellerPersistenceService.markOnboardingQrReady(sellerId, qrCode, WHATSAPP_QRCODE_TTL);
            if (!stored) {
                log.info("Discarded WhatsApp QR because seller connected before provisioning completed sellerId={}", sellerId);
            }
        } catch (EvolutionInstanceAlreadyConnectedException exception) {
            markSellerConnected(sellerId, defaultInstanceName);
            log.info("Marked WhatsApp connected from Evolution connect response sellerId={} error={}",
                    sellerId,
                    exception.getMessage());
        } catch (RuntimeException exception) {
            try {
                String existingInstanceName = redisTemplate.opsForValue().get(INSTANCE_KEY_PREFIX + sellerId);
                String instanceName = StringUtils.hasText(existingInstanceName) ? existingInstanceName : defaultInstanceName;
                if (evolutionOnboardingClient.isInstanceConnected(instanceName)) {
                    markSellerConnected(sellerId, instanceName);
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

    private void markSellerConnected(UUID sellerId, String instanceName) {
        if (sellerPersistenceService.activateSellerOnboarding(sellerId, instanceName)) {
            whatsAppRedisStatePublisher.markConnected(sellerId);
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

        // Idempotent reuse: if an instance already exists in Evolution API,
        // reuse it instead of creating a new one. This handles seller onboarding retries
        // after disconnection without attempting a fresh /instance/create call.
        if (isExistingInstanceInEvolution(sellerId, instanceName)) {
            log.info("Reusing existing Evolution instance sellerId={} instance={}", sellerId, instanceName);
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
            int statusValue = exception.status().value();
            if (statusValue != HttpStatus.CONFLICT.value() && statusValue != HttpStatus.FORBIDDEN.value()) {
                throw exception;
            }
            // Layer 2 safety net: Evolution already has this instance (created by another thread
            // or lingering session). Fall through to fetchQrCodeWithRetry — both tabs converge
            // on the SAME QR code from the same Evolution session.
            log.info("Evolution instance already exists (status {} — multi-tab/reconnection convergence), "
                    + "fetching QR sellerId={} instance={}", statusValue, sellerId, instanceName);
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
     * Checks if an Evolution instance already exists in Evolution API (whether connected or disconnected).
     * Prevents calling /instance/create when retrying onboarding for a seller who disconnected.
     */
    private boolean isExistingInstanceInEvolution(UUID sellerId, String instanceName) {
        try {
            return evolutionOnboardingClient.doesInstanceExist(instanceName);
        } catch (Exception ex) {
            log.warn("Instance existence check failed sellerId={} instance={} error={}",
                    sellerId, instanceName, ex.getMessage());
            return false; // Fail-safe: create a new instance if existence check is inconclusive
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
        // Exception messages can include Evolution's URL, request path, or transport
        // details. They remain in the server log above, but must never enter the
        // onboarding response that is sent to a merchant.
        return PROVISIONING_FAILURE_MESSAGE;
    }
}
