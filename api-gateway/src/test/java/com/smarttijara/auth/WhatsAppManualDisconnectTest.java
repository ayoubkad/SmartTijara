package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.security.JwtUtils;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class WhatsAppManualDisconnectTest {
    @Mock SellerRepository repository;
    @Mock PasswordEncoder encoder;
    @Mock WhatsAppRedisStatePublisher publisher;
    @Mock StringRedisTemplate redis;
    @Mock ApplicationEventPublisher events;
    @Mock EvolutionOnboardingClient evolution;
    @Mock WhatsAppProvisioningService provisioning;
    @Mock JwtUtils jwt;
    @Mock RateLimitProperties rateLimits;
    SellerPersistenceService persistence;
    Seller seller;
    final Instant lastConnected = Instant.parse("2026-10-02T10:00:00Z");

    @BeforeEach
    void setup() {
        persistence = new SellerPersistenceService(repository, encoder, publisher, redis, events);
        seller = new Seller();
        seller.setId(UUID.randomUUID());
        seller.setWhatsAppInstanceName("smarttijara-" + seller.getId());
        seller.setWhatsAppSetupAt(lastConnected);
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        lenient().when(repository.findByIdForUpdate(seller.getId())).thenReturn(Optional.of(seller));
        lenient().when(repository.saveAndFlush(seller)).thenReturn(seller);
    }

    @Test
    void manualLogoutCommitsIntentBeforeProviderCallAndRetainsHistoryAndFreshness() {
        AuthService auth = new AuthService(repository, persistence, encoder, jwt, provisioning,
                evolution, publisher, redis, rateLimits);
        when(evolution.logoutInstance(seller.getWhatsAppInstanceName())).thenReturn(true);
        var response = auth.disconnectWhatsApp(seller.getId());
        var order = inOrder(repository, publisher, evolution);
        order.verify(repository).saveAndFlush(seller);
        order.verify(publisher).markManuallyDisconnected(seller.getId());
        order.verify(evolution).logoutInstance(seller.getWhatsAppInstanceName());
        assertThat(response.whatsappStatus()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL);
        assertThat(response.providerDisconnected()).isTrue();
        assertThat(response.lastConnectedAt()).isEqualTo(lastConnected);
        assertThat(response.errorMessage()).isNull();
        verify(repository, never()).deleteById(any());
        verify(evolution, never()).deleteInstance(any());
        verify(evolution, never()).deleteInstanceSynchronous(any());
    }

    @Test
    void failedProviderLogoutKeepsIntentAndReportsConfirmationFailure() {
        AuthService auth = new AuthService(repository, persistence, encoder, jwt, provisioning,
                evolution, publisher, redis, rateLimits);
        var response = auth.disconnectWhatsApp(seller.getId());
        assertThat(seller.getWhatsAppStatus()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL);
        assertThat(response.providerDisconnected()).isFalse();
        assertThat(response.errorMessage()).contains("Réessayez");
        assertThat(response.lastConnectedAt()).isEqualTo(lastConnected);
    }

    @Test
    void staleOpenQrFailureAndResetCannotUndoManualDecision() {
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL);
        assertThat(persistence.activateSellerOnboarding(seller.getId(), seller.getWhatsAppInstanceName())).isFalse();
        assertThat(persistence.markOnboardingQrReady(seller.getId(), "synthetic-qr", Duration.ofSeconds(60))).isFalse();
        assertThat(persistence.markOnboardingExpired(seller.getId())).isFalse();
        persistence.markOnboardingFailed(seller.getId());
        persistence.resetOnboarding(seller.getId());
        assertThat(seller.getWhatsAppStatus()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL);
        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(publisher, evolution);
    }

    @Test
    void unexpectedSignalNeverOverwritesManualIntentionOrPublishesSpuriousChange() {
        assertThat(persistence.markSellerDisconnected(seller.getId())).isFalse();
        verify(repository).markWhatsAppDisconnectedIfNeeded(seller.getId(),
                AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED,
                AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL);
        verifyNoInteractions(publisher);
    }

    @Test
    void explicitReconnectClearsManualDecisionThenReadyRestoresLiveState() {
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL);
        assertThat(persistence.reconnectDisconnectedSeller(seller.getId())).isTrue();
        assertThat(seller.getWhatsAppStatus()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN);
        assertThat(seller.getWhatsAppSetupAt()).isEqualTo(lastConnected);
        assertThat(persistence.activateSellerOnboarding(seller.getId(), seller.getWhatsAppInstanceName())).isTrue();
        assertThat(seller.getWhatsAppStatus()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.READY);
        assertThat(seller.getWhatsAppSetupAt()).isAfter(lastConnected);
    }

    @Test
    void qrAndExpiryPreserveLastConfirmedConnection() {
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN);
        assertThat(persistence.markOnboardingQrReady(seller.getId(), "synthetic-qr", Duration.ofSeconds(60))).isTrue();
        assertThat(persistence.markOnboardingExpired(seller.getId())).isTrue();
        assertThat(seller.getWhatsAppSetupAt()).isEqualTo(lastConnected);
    }

    @Test
    void backgroundProvisioningDoesNotContactEvolutionForManualState() {
        when(repository.findById(seller.getId())).thenReturn(Optional.of(seller));
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL);
        var service = new WhatsAppProvisioningService(evolution, mock(EvolutionInstanceWebhookConfigurer.class),
                repository, redis, publisher, persistence);
        service.provisionSellerInstance(seller.getId(), seller.getWhatsAppInstanceName());
        verifyNoInteractions(evolution, publisher, redis);
    }

    @Test
    void newManualLogoutDuringProviderProbeWinsOverInFlightReconnect() {
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL);
        when(repository.findById(seller.getId())).thenReturn(Optional.of(seller));
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(evolution.isInstanceConnected(seller.getWhatsAppInstanceName())).thenAnswer(invocation -> {
            persistence.markSellerManuallyDisconnected(seller.getId());
            return false;
        });
        AuthService auth = new AuthService(repository, persistence, encoder, jwt, provisioning,
                evolution, publisher, redis, rateLimits);

        auth.retryWhatsAppProvisioning(seller.getId());

        assertThat(seller.getWhatsAppStatus()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL);
        verify(publisher, never()).resetForRetryUnlessReady(seller.getId());
        verifyNoInteractions(provisioning);
    }
}
