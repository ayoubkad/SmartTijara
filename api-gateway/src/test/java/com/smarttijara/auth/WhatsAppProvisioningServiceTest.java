package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.web.client.ResourceAccessException;

/**
 * Tests for {@link WhatsAppProvisioningService}, focusing on:
 * - Double-check lock pattern (multi-tab race condition prevention)
 * - Lock TTL configuration
 * - QR code cache reuse to prevent duplicate createInstance() calls
 */
@ExtendWith(MockitoExtension.class)
class WhatsAppProvisioningServiceTest {

    @Mock
    private EvolutionOnboardingClient evolutionOnboardingClient;
    @Mock
    private EvolutionInstanceWebhookConfigurer evolutionInstanceWebhookConfigurer;
    @Mock
    private SellerRepository sellerRepository;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private SellerPersistenceService sellerPersistenceService;

    private WhatsAppProvisioningService service;
    private UUID sellerId;
    private String instanceName;

    @BeforeEach
    void setUp() {
        sellerId = UUID.randomUUID();
        instanceName = "smarttijara-" + sellerId;
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new WhatsAppProvisioningService(
                evolutionOnboardingClient,
                evolutionInstanceWebhookConfigurer,
                sellerRepository,
                redisTemplate,
                whatsAppRedisStatePublisher,
                sellerPersistenceService
        );
    }

    // ── Double-Check Lock Tests ─────────────────────────────────────────

    @Test
    void provisioningSkipsCreateInstanceWhenQrAlreadyInRedis() {
        // SCENARIO: Lock TTL expired, second thread enters provisionAndFetchQr() while
        // first thread already created the instance and stored the QR in Redis.
        // EXPECTED: Skip createInstance() and return the cached QR code.

        // Simulate: lock acquired (setIfAbsent returns true)
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        // Simulate: seller is not READY yet
        when(whatsAppRedisStatePublisher.isReady(sellerId)).thenReturn(false);
        when(whatsAppRedisStatePublisher.beginProvisioningUnlessReady(sellerId)).thenReturn(true);

        // Simulate: instance name resolution returns default
        when(valueOperations.get("smarttijara:wa:instance:" + sellerId)).thenReturn(null);
        when(sellerRepository.findById(sellerId)).thenReturn(java.util.Optional.empty());

        // Simulate: no orphaned instance to clean up
        // (sellerRepository.findById returns empty, so no dbInstanceName)

        // Simulate: isExistingInstanceAlive returns false (seller not found in DB → short-circuits)

        // KEY: QR code is already in Redis from concurrent provisioning
        when(whatsAppRedisStatePublisher.getQrCode(sellerId)).thenReturn("base64-qr-from-first-thread");

        // QR state is persisted before the post-commit Redis publication.
        when(sellerPersistenceService.markOnboardingQrReady(eq(sellerId), anyString(), any(Duration.class)))
                .thenReturn(true);

        service.provisionSellerInstance(sellerId, instanceName);

        // createInstance MUST NOT be called — QR was already cached
        verify(evolutionOnboardingClient, never()).createInstance(anyString());
        verify(sellerPersistenceService).markOnboardingQrReady(eq(sellerId), eq("base64-qr-from-first-thread"), any(Duration.class));
    }

    @Test
    void provisioningCallsCreateInstanceWhenQrNotInRedis() {
        // SCENARIO: Normal flow — no QR in Redis, no alive instance.
        // EXPECTED: createInstance() IS called.

        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(whatsAppRedisStatePublisher.isReady(sellerId)).thenReturn(false);
        when(whatsAppRedisStatePublisher.beginProvisioningUnlessReady(sellerId)).thenReturn(true);

        when(valueOperations.get("smarttijara:wa:instance:" + sellerId)).thenReturn(null);
        when(sellerRepository.findById(sellerId)).thenReturn(java.util.Optional.empty());

        // QR NOT in Redis
        when(whatsAppRedisStatePublisher.getQrCode(sellerId)).thenReturn(null);

        // createInstance returns a QR code
        when(evolutionOnboardingClient.createInstance(instanceName)).thenReturn("fresh-qr-base64");
        when(sellerPersistenceService.markOnboardingQrReady(eq(sellerId), eq("fresh-qr-base64"), any(Duration.class)))
                .thenReturn(true);

        service.provisionSellerInstance(sellerId, instanceName);

        // createInstance MUST be called — no cached QR
        verify(evolutionOnboardingClient).createInstance(instanceName);
    }

    @Test
    void provisioningSkipsWhenSellerAlreadyReady() {
        // Fast path: seller already connected, skip everything
        when(whatsAppRedisStatePublisher.isReady(sellerId)).thenReturn(true);

        service.provisionSellerInstance(sellerId, instanceName);

        // Lock MUST NOT be acquired
        verify(valueOperations, never()).setIfAbsent(anyString(), anyString(), any(Duration.class));
        // createInstance MUST NOT be called
        verify(evolutionOnboardingClient, never()).createInstance(anyString());
    }

    @Test
    void provisioningSkipsWhenLockNotAcquired() {
        // Another thread holds the lock
        when(whatsAppRedisStatePublisher.isReady(sellerId)).thenReturn(false);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        service.provisionSellerInstance(sellerId, instanceName);

        // createInstance MUST NOT be called — lock not acquired
        verify(evolutionOnboardingClient, never()).createInstance(anyString());
    }

    @Test
    void provisioningSkipsWhenBeginProvisioningFailsAfterLock() {
        // Lock acquired but seller became READY between isReady check and lock acquisition
        when(whatsAppRedisStatePublisher.isReady(sellerId)).thenReturn(false);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(whatsAppRedisStatePublisher.beginProvisioningUnlessReady(sellerId)).thenReturn(false);

        service.provisionSellerInstance(sellerId, instanceName);

        // createInstance MUST NOT be called — seller became READY
        verify(evolutionOnboardingClient, never()).createInstance(anyString());
    }

    @Test
    void provisioningTimeoutStoresOnlyASafeMerchantMessage() {
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(whatsAppRedisStatePublisher.isReady(sellerId)).thenReturn(false);
        when(whatsAppRedisStatePublisher.beginProvisioningUnlessReady(sellerId)).thenReturn(true);
        when(valueOperations.get("smarttijara:wa:instance:" + sellerId)).thenReturn(null);
        when(sellerRepository.findById(sellerId)).thenReturn(java.util.Optional.empty());
        when(whatsAppRedisStatePublisher.getQrCode(sellerId)).thenReturn(null);
        when(evolutionOnboardingClient.createInstance(instanceName)).thenThrow(
                new ResourceAccessException("I/O error on POST request for http://evolution:8080/instance/create: request timed out")
        );
        when(whatsAppRedisStatePublisher.markFailedUnlessReady(eq(sellerId), anyString())).thenReturn(true);

        service.provisionSellerInstance(sellerId, instanceName);

        verify(whatsAppRedisStatePublisher).markFailedUnlessReady(
                sellerId,
                "We couldn't set up WhatsApp right now. Please try again."
        );
        verify(sellerPersistenceService).markOnboardingFailed(sellerId);
    }

    @Test
    void provisioningReusesExistingInstanceWhenDisconnectedOrAliveInEvolution() {
        // SCENARIO: Seller disconnected, retrying onboarding. Instance already exists in Evolution API.
        // EXPECTED: Skip createInstance(), synchronize webhook, and fetch QR code directly.

        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(whatsAppRedisStatePublisher.isReady(sellerId)).thenReturn(false);
        when(whatsAppRedisStatePublisher.beginProvisioningUnlessReady(sellerId)).thenReturn(true);
        when(valueOperations.get("smarttijara:wa:instance:" + sellerId)).thenReturn(null);
        when(sellerRepository.findById(sellerId)).thenReturn(java.util.Optional.empty());

        // Instance exists in Evolution API (DISCONNECTED or CONNECTED state)
        when(evolutionOnboardingClient.doesInstanceExist(instanceName)).thenReturn(true);
        when(evolutionOnboardingClient.fetchQrCodeWithRetry(instanceName)).thenReturn("reconnection-qr-base64");
        when(sellerPersistenceService.markOnboardingQrReady(eq(sellerId), eq("reconnection-qr-base64"), any(Duration.class)))
                .thenReturn(true);

        service.provisionSellerInstance(sellerId, instanceName);

        // createInstance MUST NOT be called — instance already exists in Evolution API
        verify(evolutionOnboardingClient, never()).createInstance(anyString());
        // Webhook must be synchronized for provisioning (includeQrCode = true)
        verify(evolutionInstanceWebhookConfigurer).synchronizeInstanceWebhook(instanceName, sellerId, true);
        // QR code fetched for existing instance
        verify(evolutionOnboardingClient).fetchQrCodeWithRetry(instanceName);
    }

    @Test
    void retryReusesExistingInstanceWithoutDeletingIt() {
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(whatsAppRedisStatePublisher.isReady(sellerId)).thenReturn(false);
        when(whatsAppRedisStatePublisher.beginProvisioningUnlessReady(sellerId)).thenReturn(true);
        when(valueOperations.get("smarttijara:wa:instance:" + sellerId)).thenReturn(null);
        when(sellerRepository.findById(sellerId)).thenReturn(java.util.Optional.empty());
        when(evolutionOnboardingClient.doesInstanceExist(instanceName)).thenReturn(true);
        when(evolutionOnboardingClient.fetchQrCodeWithRetry(instanceName)).thenReturn("fresh-qr-base64");
        when(sellerPersistenceService.markOnboardingQrReady(eq(sellerId), eq("fresh-qr-base64"), any(Duration.class)))
                .thenReturn(true);

        service.retrySellerInstance(sellerId, instanceName);

        verify(evolutionOnboardingClient, never()).deleteInstanceSynchronous(anyString());
        verify(evolutionOnboardingClient, never()).createInstance(anyString());
        verify(evolutionOnboardingClient).fetchQrCodeWithRetry(instanceName);
    }

    @Test
    void provisioningHandles403ForbiddenWhenInstanceAlreadyExists() {
        // SCENARIO: createInstance returns 403 FORBIDDEN because instance exists in Evolution API.
        // EXPECTED: Catch 403 FORBIDDEN and fall through to fetchQrCodeWithRetry.

        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(whatsAppRedisStatePublisher.isReady(sellerId)).thenReturn(false);
        when(whatsAppRedisStatePublisher.beginProvisioningUnlessReady(sellerId)).thenReturn(true);
        when(valueOperations.get("smarttijara:wa:instance:" + sellerId)).thenReturn(null);
        when(sellerRepository.findById(sellerId)).thenReturn(java.util.Optional.empty());
        when(whatsAppRedisStatePublisher.getQrCode(sellerId)).thenReturn(null);

        // createInstance throws 403 FORBIDDEN
        when(evolutionOnboardingClient.createInstance(instanceName)).thenThrow(
                new com.smarttijara.exception.EvolutionApiException(
                        org.springframework.http.HttpStatus.FORBIDDEN,
                        "Instance already exists"
                )
        );
        when(evolutionOnboardingClient.fetchQrCodeWithRetry(instanceName)).thenReturn("qr-after-403");
        when(sellerPersistenceService.markOnboardingQrReady(eq(sellerId), eq("qr-after-403"), any(Duration.class)))
                .thenReturn(true);

        service.provisionSellerInstance(sellerId, instanceName);

        verify(evolutionOnboardingClient).createInstance(instanceName);
        verify(evolutionOnboardingClient).fetchQrCodeWithRetry(instanceName);
        verify(sellerPersistenceService).markOnboardingQrReady(eq(sellerId), eq("qr-after-403"), any(Duration.class));
    }
}
