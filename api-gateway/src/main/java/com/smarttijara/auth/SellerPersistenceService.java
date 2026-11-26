package com.smarttijara.auth;

import com.smarttijara.auth.AuthDTOs.WhatsAppProvisioningStatus;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class SellerPersistenceService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SellerPersistenceService.class);

    private static final Duration STATUS_CACHE_TTL = Duration.ofHours(2);
    private static final Duration ABANDONED_ONBOARDING_TTL = Duration.ofDays(7);

    private static final Set<WhatsAppProvisioningStatus> INCOMPLETE_ONBOARDING_STATUSES = Set.of(
            WhatsAppProvisioningStatus.PENDING_ONBOARDING,
            WhatsAppProvisioningStatus.PENDING,
            WhatsAppProvisioningStatus.PROVISIONING,
            WhatsAppProvisioningStatus.AWAITING_SCAN,
            WhatsAppProvisioningStatus.EXPIRED,
            WhatsAppProvisioningStatus.FAILED
    );

    private static final Set<WhatsAppProvisioningStatus> PROTECTED_TERMINAL_STATUSES = Set.of(
            WhatsAppProvisioningStatus.READY,
            WhatsAppProvisioningStatus.DISCONNECTED_MANUAL
    );

    private static final Set<WhatsAppProvisioningStatus> EXPIRABLE_ONBOARDING_STATUSES = Set.of(
            WhatsAppProvisioningStatus.PENDING_ONBOARDING,
            WhatsAppProvisioningStatus.PENDING,
            WhatsAppProvisioningStatus.PROVISIONING,
            WhatsAppProvisioningStatus.AWAITING_SCAN,
            WhatsAppProvisioningStatus.EXPIRED
    );

    private static final Set<WhatsAppProvisioningStatus> ACTIVATABLE_ONBOARDING_STATUSES = Set.of(
            WhatsAppProvisioningStatus.PENDING_ONBOARDING,
            WhatsAppProvisioningStatus.AWAITING_SCAN,
            WhatsAppProvisioningStatus.EXPIRED,
            WhatsAppProvisioningStatus.DISCONNECTED
    );

    private static final Set<WhatsAppProvisioningStatus> DISCONNECTED_STATUSES = Set.of(
            WhatsAppProvisioningStatus.DISCONNECTED,
            WhatsAppProvisioningStatus.DISCONNECTED_MANUAL
    );

    private final SellerRepository sellerRepository;
    private final PasswordEncoder passwordEncoder;
    private final WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    private final StringRedisTemplate redisTemplate;
    private final ApplicationEventPublisher eventPublisher;

    private static boolean isOnboardingIncomplete(Seller seller) {
        return seller.getWhatsAppSetupAt() == null
                && INCOMPLETE_ONBOARDING_STATUSES.contains(seller.getWhatsAppStatus());
    }

    private static boolean isProtectedTerminalStatus(Seller seller) {
        if (seller == null) return true;
        return PROTECTED_TERMINAL_STATUSES.contains(seller.getWhatsAppStatus());
    }

    private static boolean isAbandoned(Seller seller) {
        if (seller.getCreatedAt() == null) return false;
        return Duration.between(seller.getCreatedAt(), Instant.now())
                .compareTo(ABANDONED_ONBOARDING_TTL) > 0;
    }

    private static boolean canReplaceAbandonedSeller(Seller existingSeller) {
        if (existingSeller == null || existingSeller.getGoogleSubject() != null) {
            return false;
        }
        return isOnboardingIncomplete(existingSeller) && isAbandoned(existingSeller);
    }

    @Transactional(rollbackFor = Exception.class)
    public Seller createOrUpdateOnboardingState(
            UUID id, String name, String email, String rawPassword, String personalPhone, String whatsappInstanceName) {
        return createOrUpdateOnboardingState(new OnboardingStateCommand(
                id, name, email, rawPassword, personalPhone, whatsappInstanceName));
    }

    private Seller createOrUpdateOnboardingState(OnboardingStateCommand cmd) {
        String normalizedEmail = cmd.normalizedEmail();
        reclaimAbandonedOnboardingIfPresent(cmd);
        Seller seller = buildPasswordSeller(cmd, cmd.toNewSellerSpec(normalizedEmail));
        return saveRegisteredSeller(seller);
    }

    private void reclaimAbandonedOnboardingIfPresent(OnboardingStateCommand cmd) {
        String normalizedEmail = cmd.normalizedEmail();
        if (!sellerRepository.existsByEmail(normalizedEmail)) return;
        Seller existingSeller = sellerRepository.findByEmailForUpdate(normalizedEmail).orElse(null);
        if (!canReplaceAbandonedSeller(existingSeller)) {
            log.warn("Registration blocked: email already exists email={}", normalizedEmail);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS");
        }
        log.info("Cleaning up abandoned PENDING_ONBOARDING seller={} (created {})",
                existingSeller.getId(), existingSeller.getCreatedAt());
        sellerRepository.deleteById(existingSeller.getId());
        sellerRepository.flush();
        afterCommit(() -> cleanupRedisForSeller(existingSeller.getId()));
    }

    private Seller buildPasswordSeller(OnboardingStateCommand cmd, NewSellerSpec spec) {
        Seller seller = newOnboardingSeller(spec);
        seller.setPassword(passwordEncoder.encode(cmd.rawPassword()));
        seller.setPersonalPhone(PhoneNormalizer.normalizeMoroccan(cmd.personalPhone()));
        return seller;
    }

    /** Uses the same seller/onboarding initialization without inventing a password or phone. */
    @Transactional(rollbackFor = Exception.class)
    public Seller createGoogleSeller(UUID id, String name, String email, String googleSubject,
            String whatsappInstanceName) {
        Seller seller = newOnboardingSeller(new NewSellerSpec(id, name, email, whatsappInstanceName));
        seller.setGoogleSubject(googleSubject);
        return saveRegisteredSeller(seller);
    }

    private static Seller newOnboardingSeller(NewSellerSpec spec) {
        Seller seller = new Seller();
        seller.setId(spec.id());
        seller.setName(spec.name());
        seller.setEmail(spec.email().trim().toLowerCase(Locale.ROOT));
        seller.setWhatsAppStatus(WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        seller.setWhatsAppInstanceName(spec.whatsappInstanceName());
        seller.setWhatsAppSetupAt(null);
        return seller;
    }

    private Seller saveRegisteredSeller(Seller seller) {
        Seller savedSeller = sellerRepository.saveAndFlush(seller);
        eventPublisher.publishEvent(new SellerRegisteredEvent(seller.getId(), seller.getWhatsAppInstanceName()));
        return savedSeller;
    }

    private void cleanupRedisForSeller(UUID sellerId) {
        try {
            redisTemplate.delete(List.of(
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
        Seller seller = sellerRepository.findByIdForUpdate(sellerId).orElse(null);
        if (isProtectedTerminalStatus(seller)) return;
        seller.setWhatsAppStatus(WhatsAppProvisioningStatus.FAILED);
        sellerRepository.saveAndFlush(seller);
        log.info("Marked onboarding status as FAILED in database for sellerId={}", sellerId);
    }

    /**
     * Persists the QR-ready state before publishing it to Redis. Keeping the
     * publication in an after-commit callback ensures a poller never observes
     * a QR that PostgreSQL would subsequently roll back.
     */
    @Transactional
    public boolean markOnboardingQrReady(UUID sellerId, String qrCodeBase64, Duration qrTtl) {
        Seller seller = sellerRepository.findByIdForUpdate(sellerId).orElse(null);
        if (isProtectedTerminalStatus(seller)) {
            return false;
        }
        seller.setWhatsAppStatus(WhatsAppProvisioningStatus.AWAITING_SCAN);
        sellerRepository.saveAndFlush(seller);
        afterCommit(() -> whatsAppRedisStatePublisher.storeQrCodeUnlessReady(sellerId, qrCodeBase64, qrTtl));
        return true;
    }

    /**
     * Atomically transitions an unscanned onboarding session to EXPIRED. A
     * concurrent connection webhook wins because READY is never overwritten.
     */
    @Transactional
    public boolean markOnboardingExpired(UUID sellerId) {
        Seller seller = sellerRepository.findByIdForUpdate(sellerId).orElse(null);
        if (isProtectedTerminalStatus(seller)) {
            return false;
        }
        if (!EXPIRABLE_ONBOARDING_STATUSES.contains(seller.getWhatsAppStatus())) {
            return false;
        }
        seller.setWhatsAppStatus(WhatsAppProvisioningStatus.EXPIRED);
        sellerRepository.saveAndFlush(seller);
        afterCommit(() -> whatsAppRedisStatePublisher.markExpiredUnlessReady(sellerId));
        log.info("Marked onboarding QR as expired sellerId={}", sellerId);
        return true;
    }

    @Transactional
    public Seller createSeller(
            UUID id, String name, String email, String rawPassword, String personalPhone, String whatsappInstanceName) {
        var cmd = new OnboardingStateCommand(id, name, email, rawPassword, personalPhone, whatsappInstanceName);
        Seller seller = buildPasswordSeller(cmd, cmd.toNewSellerSpec(email));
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
        Seller seller = sellerRepository.findByIdForUpdate(sellerId).orElse(null);
        if (seller == null) {
            return false; // Seller row not yet committed — caller should schedule async retry
        }
        WhatsAppProvisioningStatus currentStatus = seller.getWhatsAppStatus();
        if (currentStatus == WhatsAppProvisioningStatus.READY) {
            return true;
        }
        if (!ACTIVATABLE_ONBOARDING_STATUSES.contains(currentStatus)) {
            log.warn("Rejecting activation from ineligible status sellerId={} currentStatus={}",
                    sellerId, currentStatus);
            return false;
        }
        applyReadyActivation(seller);
        afterCommit(() -> onSellerActivated(sellerId));
        log.info("Seller WhatsApp onboarding activated sellerId={} previousStatus={}", sellerId, currentStatus);
        return true;
    }

    private void applyReadyActivation(Seller seller) {
        seller.setWhatsAppStatus(WhatsAppProvisioningStatus.READY);
        seller.setWhatsAppSetupAt(Instant.now());
        sellerRepository.saveAndFlush(seller);
    }

    private void onSellerActivated(UUID sellerId) {
        setStatusCacheToReady(sellerId);
        // Keep this legacy key eviction while older gateway nodes may still
        // use it during a rolling deployment. The canonical key is cleared
        // by the plan resolver on the next plan change.
        try {
            redisTemplate.delete("plan:" + sellerId);
            redisTemplate.delete("smarttijara:ratelimit:plan:" + sellerId);
        } catch (Exception e) {
            log.warn("Failed to evict Redis plan cache during activation sellerId={}", sellerId);
        }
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
            whatsAppRedisStatePublisher.cacheReadyUnlessManuallyDisconnected(sellerId, STATUS_CACHE_TTL);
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
        Seller seller = sellerRepository.findByIdForUpdate(sellerId).orElse(null);
        if (isProtectedTerminalStatus(seller)) {
            return;
        }
        seller.setWhatsAppStatus(WhatsAppProvisioningStatus.PENDING_ONBOARDING);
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
        Seller seller = sellerRepository.findByIdForUpdate(sellerId).orElse(null);
        if (seller == null) {
            return false;
        }
        if (!DISCONNECTED_STATUSES.contains(seller.getWhatsAppStatus())) {
            log.debug("Seller is not DISCONNECTED, skipping reconnection sellerId={} currentStatus={}",
                    sellerId, seller.getWhatsAppStatus());
            return false;
        }
        seller.setWhatsAppStatus(WhatsAppProvisioningStatus.AWAITING_SCAN);
        sellerRepository.saveAndFlush(seller);
        // Evict the stale DISCONNECTED entry from Redis so downstream
        // filters and gateways immediately read the authoritative AWAITING_SCAN.
        // We DELETE (not SET to READY) because the actual AWAITING_SCAN status
        // will be populated by storeQrCodeUnlessReady during provisioning.
        afterCommit(() -> whatsAppRedisStatePublisher.evictStatusCache(sellerId));
        log.info("Reconnected disconnected seller for QR regeneration sellerId={}", sellerId);
        return true;
    }

    @Transactional
    public boolean markSellerDisconnected(UUID sellerId) {
        int updated = sellerRepository.markWhatsAppDisconnectedIfNeeded(
                sellerId,
                WhatsAppProvisioningStatus.DISCONNECTED,
                WhatsAppProvisioningStatus.DISCONNECTED_MANUAL
        );
        if (updated == 0) {
            return false;
        }
        // This write is intentionally performed after the database transaction
        // commits. Publishing the Redis state first could expose DISCONNECTED
        // even when the database update later rolls back.
        afterCommit(() -> whatsAppRedisStatePublisher.markDisconnected(sellerId));
        log.info("Marked seller WhatsApp status as DISCONNECTED sellerId={}", sellerId);
        return true;
    }

    /** Commits merchant intent before any external logout; never deletes history or the seller. */
    @Transactional
    public Seller markSellerManuallyDisconnected(UUID sellerId) {
        Seller seller = sellerRepository.findByIdForUpdate(sellerId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "Authenticated seller is required."));
        seller.setWhatsAppStatus(WhatsAppProvisioningStatus.DISCONNECTED_MANUAL);
        Seller saved = sellerRepository.saveAndFlush(seller);
        afterCommit(() -> whatsAppRedisStatePublisher.markManuallyDisconnected(sellerId));
        return saved;
    }

    @Transactional(readOnly = true)
    public boolean isManuallyDisconnected(UUID sellerId) {
        return sellerRepository.findById(sellerId)
                .map(seller -> seller.getWhatsAppStatus() == WhatsAppProvisioningStatus.DISCONNECTED_MANUAL)
                .orElse(false);
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
