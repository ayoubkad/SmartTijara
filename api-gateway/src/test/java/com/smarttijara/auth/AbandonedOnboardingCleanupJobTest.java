package com.smarttijara.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;

@ExtendWith(MockitoExtension.class)
class AbandonedOnboardingCleanupJobTest {

    @Mock private SellerRepository sellerRepository;
    @Mock private SellerPersistenceService sellerPersistenceService;
    @Mock private StringRedisTemplate redisTemplate;

    @InjectMocks
    private AbandonedOnboardingCleanupJob job;

    @Test
    void purgeDeletesSellersAndBatchesRedisStatusKeys() {
        UUID sellerId = UUID.randomUUID();
        when(sellerRepository.findIdsByWhatsAppStatusAndCreatedAtBefore(
                eq(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING),
                any(Instant.class)
        )).thenReturn(List.of(sellerId));
        when(redisTemplate.delete(org.mockito.ArgumentMatchers.<String>anyCollection())).thenReturn(1L);

        job.purgeAbandonedOnboardingAccounts();

        verify(sellerPersistenceService).deleteSeller(sellerId);
        verify(redisTemplate).delete(eq(List.of(WhatsAppRedisStatePublisher.statusKey(sellerId))));
    }

    @Test
    void purgeSkipsRedisWhenNoAbandonedSellers() {
        when(sellerRepository.findIdsByWhatsAppStatusAndCreatedAtBefore(
                eq(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING),
                any(Instant.class)
        )).thenReturn(List.of());

        job.purgeAbandonedOnboardingAccounts();

        verify(sellerPersistenceService, never()).deleteSeller(org.mockito.ArgumentMatchers.any());
        verify(redisTemplate, never()).delete(org.mockito.ArgumentMatchers.<String>anyCollection());
    }
}
