package com.smarttijara.auth;

import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Hard-deletes sellers who never completed WhatsApp onboarding within the retention window
 * and purges their Redis status keys to prevent orphaned cache entries at scale.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AbandonedOnboardingCleanupJob {

    private static final Duration ABANDONED_ONBOARDING_TTL = Duration.ofDays(7);

    private final SellerRepository sellerRepository;
    private final SellerPersistenceService sellerPersistenceService;
    private final StringRedisTemplate redisTemplate;

    @Scheduled(cron = "${smarttijara.auth.abandoned-onboarding-cron:0 0 3 * * *}")
    public void purgeAbandonedOnboardingAccounts() {
        Instant cutoff = Instant.now().minus(ABANDONED_ONBOARDING_TTL);
        List<UUID> abandonedSellerIds = sellerRepository.findIdsByWhatsAppStatusAndCreatedAtBefore(
                AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING,
                cutoff
        );

        if (abandonedSellerIds.isEmpty()) {
            log.debug("Abandoned onboarding cleanup: no sellers older than {} to purge", cutoff);
            return;
        }

        log.info("Abandoned onboarding cleanup: purging {} seller(s) created before {}", abandonedSellerIds.size(), cutoff);

        List<String> statusKeysToDelete = new ArrayList<>(abandonedSellerIds.size());
        for (UUID sellerId : abandonedSellerIds) {
            try {
                sellerPersistenceService.deleteSeller(sellerId);
                statusKeysToDelete.add(WhatsAppRedisStatePublisher.statusKey(sellerId));
            } catch (Exception deleteError) {
                log.error("Abandoned onboarding cleanup: failed to delete seller={} errorType={}", sellerId, deleteError.getClass().getSimpleName());
            }
        }

        if (!statusKeysToDelete.isEmpty()) {
            try {
                Long removed = redisTemplate.delete(statusKeysToDelete);
                log.info("Abandoned onboarding cleanup: removed {} Redis status key(s)", removed);
            } catch (Exception redisError) {
                log.error("Abandoned onboarding cleanup: Redis status key purge failed count={} errorType={}",
                        statusKeysToDelete.size(), redisError.getClass().getSimpleName());
            }
        }
    }
}
