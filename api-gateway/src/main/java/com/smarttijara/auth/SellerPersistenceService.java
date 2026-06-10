package com.smarttijara.auth;

import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.time.Duration;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class SellerPersistenceService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SellerPersistenceService.class);

    private final SellerRepository sellerRepository;
    private final PasswordEncoder passwordEncoder;
    private final WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    private final StringRedisTemplate redisTemplate;
    private final ApplicationEventPublisher eventPublisher;

    private static final Duration STATUS_CACHE_TTL = Duration.ofHours(2);
    private static final Duration ABANDONED_ONBOARDING_TTL = Duration.ofDays(7);

    private boolean isOnboardingIncomplete(Seller seller) {
        AuthDTOs.WhatsAppProvisioningStatus status = seller.getWhatsAppStatus();
        return status != null && status != AuthDTOs.WhatsAppProvisioningStatus.READY;
    }

    private boolean isAbandoned(Seller seller) {
        if (seller.getCreatedAt() == null) {
            return false;
        }
        return Duration.between(seller.getCreatedAt(), java.time.Instant.now())
                .compareTo(ABANDONED_ONBOARDING_TTL) > 0;
    }

    @Transactional(rollbackFor = Exception.class)
    public Seller createOrUpdateOnboardingState(UUID id, String name, String email, String rawPassword, String personalPhone, String whatsappInstanceName) {
        String normalizedEmail = email.trim().toLowerCase(java.util.Locale.ROOT);

        if (sellerRepository.existsByEmail(normalizedEmail)) {
            var existingSeller = sellerRepository.findByEmailForUpdate(normalizedEmail).orElse(null);
            if (existingSeller != null
                    && isOnboardingIncomplete(existingSeller)
                    && isAbandoned(existingSeller)) {
                log.info("Cleaning up abandoned PENDING_ONBOARDING seller={} (created {})",
                        existingSeller.getId(), existingSeller.getCreatedAt());
                sellerRepository.deleteById(existingSeller.getId());
                sellerRepository.flush();
                cleanupRedisForSeller(existingSeller.getId());
            } else {
                log.warn("Registration blocked: email already exists email={}", normalizedEmail);
                throw new ResponseStatusException(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS");
            }
        }

        Seller seller = new Seller();
        seller.setId(id);
        seller.setName(name);
        seller.setEmail(normalizedEmail);
        seller.setPassword(passwordEncoder.encode(rawPassword));
        seller.setPersonalPhone(PhoneNormalizer.normalizeMoroccan(personalPhone));
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        seller.setWhatsAppInstanceName(whatsappInstanceName);
        seller.setWhatsAppSetupAt(null);
        Seller savedSeller = sellerRepository.saveAndFlush(seller);

        eventPublisher.publishEvent(new SellerRegisteredEvent(id, whatsappInstanceName));

        return savedSeller;
    }

    private void cleanupRedisForSeller(UUID sellerId) {
        try {
            redisTemplate.delete(java.util.List.of(
                    "plan:" + sellerId,
                    "smarttijara:ratelimit:plan:" + sellerId,
                    "smarttijara:seller:name:" + sellerId,
                    WhatsAppRedisStatePublisher.statusKey(sellerId),
                    WhatsAppRedisStatePublisher.qrKey(sellerId),
                    WhatsAppRedisStatePublisher.errorKey(sellerId),
                    "smarttijara:wa:instance:" + sellerId
            ));
        } catch (Exception ex) {
            log.error("Compensation: Redis cleanup failed sellerId={}", sellerId, ex);
        }
    }

    @Transactional
    public void markOnboardingFailed(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId).orElse(null);
        if (seller != null) {
            seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.FAILED);
            sellerRepository.saveAndFlush(seller);
            log.info("Marked onboarding status as FAILED in database for sellerId={}", sellerId);
        }
    }

    @Transactional
    public Seller createSeller(UUID id, String name, String email, String rawPassword, String personalPhone, String whatsappInstanceName) {
        Seller seller = new Seller();
        seller.setId(id);
        seller.setName(name);
        seller.setEmail(email);
        seller.setPassword(passwordEncoder.encode(rawPassword));
        seller.setPersonalPhone(PhoneNormalizer.normalizeMoroccan(personalPhone));
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        seller.setWhatsAppInstanceName(whatsappInstanceName);
        seller.setWhatsAppSetupAt(null);
        return sellerRepository.saveAndFlush(seller);
    }

    @Transactional
    public void deleteSeller(UUID id) {
        sellerRepository.deleteById(id);
    }

    /**
     * Activates a seller's WhatsApp connection by transitioning their status to READY.
     * Accepts explicit reconnection from DISCONNECTED, as well as initial onboarding flows
     * from PENDING_ONBOARDING and AWAITING_SCAN.
     *
     * This method is intentionally non-blocking and single-attempt.
     * Retry logic is handled asynchronously by the caller (MessageProcessingService)
     * to avoid thread starvation under high concurrency.
     *
     * After committing the DB update, the Redis status cache is evicted to guarantee
     * that the API Gateway immediately drops stale filter restrictions on the next read.
     *
     * @return true if the seller was found and activated, false if not found, already READY,
     *         or in an ineligible state (e.g. FAILED)
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean activateSellerOnboarding(UUID sellerId, String instanceName) {
        Seller seller = sellerRepository.findById(sellerId).orElse(null);
        if (seller == null) {
            return false; // Seller row not yet committed — caller should schedule async retry
        }

        if (seller.getWhatsAppStatus() == AuthDTOs.WhatsAppProvisioningStatus.READY) {
            return true;
        }

        // Guard: only allow activation from valid pre-READY states.
        // Reject transitions from FAILED, PROVISIONING, or unknown states
        // to prevent accidental state corruption.
        AuthDTOs.WhatsAppProvisioningStatus currentStatus = seller.getWhatsAppStatus();
        if (currentStatus != AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING
                && currentStatus != AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN
                && currentStatus != AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED) {
            log.warn("Rejecting activation from ineligible status sellerId={} currentStatus={}",
                    sellerId, currentStatus);
            return false;
        }

        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        seller.setWhatsAppSetupAt(java.time.Instant.now());
        sellerRepository.saveAndFlush(seller);

        // Evict the Redis status cache so the API Gateway immediately reads
        // the authoritative READY state from PostgreSQL on the next request,
        // rather than serving a stale DISCONNECTED filter.
        setStatusCacheToReady(sellerId);

        // Evict the Redis plan cache so the gateway immediately re-evaluates the plan
        try {
            redisTemplate.delete("plan:" + sellerId);
        } catch (Exception e) {
            log.warn("Failed to evict Redis plan cache during activation sellerId={} error={}",
                    sellerId, e.getMessage());
        }

        log.info("Seller WhatsApp onboarding activated sellerId={} previousStatus={}", sellerId, currentStatus);
        return true;
    }

    /**
     * Sets the Redis status cache to READY after a successful PostgreSQL commit.
     *
     * CRITICAL: The AI service's {@code resolve_whatsapp_status()} reads this
     * exact Redis key and defaults {@code null} → {@code DISCONNECTED}. Deleting
     * the key (eviction) causes a cross-service desync where PostgreSQL says READY
     * but the AI dashboard returns DISCONNECTED.
     *
     * We SET (not DELETE) the key so the AI service immediately sees READY.
     * The TTL prevents stale-key accumulation if the seller is later deleted.
     */
    private void setStatusCacheToReady(UUID sellerId) {
        try {
            redisTemplate.opsForValue().set(
                    WhatsAppRedisStatePublisher.statusKey(sellerId),
                    WhatsAppRedisStatePublisher.STATUS_READY,
                    STATUS_CACHE_TTL
            );
        } catch (Exception e) {
            log.warn("Failed to set WhatsApp READY status in Redis after DB commit sellerId={} error={}",
                    sellerId, e.getMessage());
        }
    }

    /**
     * Resets a seller's WhatsApp onboarding state back to PENDING_ONBOARDING.
     * Used when a seller re-attempts registration after a browser crash or network loss
     * during the QR scan phase.
     */
    @Transactional
    public void resetOnboarding(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId).orElse(null);
        if (seller == null) {
            return;
        }
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        seller.setWhatsAppSetupAt(null);
        sellerRepository.saveAndFlush(seller);
    }

    /**
     * Transitions a disconnected seller back to AWAITING_SCAN so the onboarding
     * page can display a fresh QR code for reconnection.
     *
     * Post-commit, the Redis status cache is evicted to guarantee the API Gateway
     * and OnboardingStatusFilter read the authoritative DB state on next request.
     *
     * This is a soft transition — the Evolution API provisioning task (spawned
     * asynchronously by the caller) will store the actual QR code in Redis.
     *
     * @return true if the seller was found and reconnected, false if not found
     *         or not in DISCONNECTED state
     */
    @Transactional
    public boolean reconnectDisconnectedSeller(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId).orElse(null);
        if (seller == null) {
            return false;
        }

        if (seller.getWhatsAppStatus() != AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED) {
            log.debug("Seller is not DISCONNECTED, skipping reconnection sellerId={} currentStatus={}",
                    sellerId, seller.getWhatsAppStatus());
            return false;
        }

        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN);
        sellerRepository.saveAndFlush(seller);

        // Evict the stale DISCONNECTED entry from Redis so downstream
        // filters and gateways immediately read the authoritative AWAITING_SCAN.
        // We DELETE (not SET to READY) because the actual AWAITING_SCAN status
        // will be populated by storeQrCodeUnlessReady during provisioning.
        whatsAppRedisStatePublisher.evictStatusCache(sellerId);

        log.info("Reconnected disconnected seller for QR regeneration sellerId={}", sellerId);
        return true;
    }
}