package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.util.UUID;
import java.util.Optional;
import java.time.Instant;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class SellerPersistenceServiceGoogleTest {
    @Mock SellerRepository repository;
    @Mock PasswordEncoder encoder;
    @Mock WhatsAppRedisStatePublisher publisher;
    @Mock StringRedisTemplate redis;
    @Mock ApplicationEventPublisher events;

    @Test
    void googleCreationRetainsSellerOnboardingAndLeavesPhoneAndPasswordMissing() {
        when(repository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));
        SellerPersistenceService service = new SellerPersistenceService(repository, encoder, publisher, redis, events);
        UUID id = UUID.randomUUID();

        Seller seller = service.createGoogleSeller(id, "Google Name", "Name@Example.Com", "google-subject", "smarttijara-" + id);

        assertThat(seller.getId()).isEqualTo(id);
        assertThat(seller.getEmail()).isEqualTo("name@example.com");
        assertThat(seller.getGoogleSubject()).isEqualTo("google-subject");
        assertThat(seller.getPassword()).isNull();
        assertThat(seller.getPersonalPhone()).isNull();
        assertThat(seller.getWhatsAppStatus()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        assertThat(seller.getWhatsAppInstanceName()).isEqualTo("smarttijara-" + id);
        assertThat(seller.isPhoneCompletionRequired()).isTrue();
        verifyNoInteractions(encoder);
        verify(events).publishEvent(new SellerRegisteredEvent(id, "smarttijara-" + id));
    }

    @Test
    void passwordRegistrationStillEncodesPasswordAndStoresManuallyEnteredPhone() {
        when(repository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(encoder.encode("password123")).thenReturn("password-hash");
        SellerPersistenceService service = new SellerPersistenceService(repository, encoder, publisher, redis, events);
        UUID id = UUID.randomUUID();

        Seller seller = service.createOrUpdateOnboardingState(id, "Seller", "seller@example.com",
                "password123", "+212 6 12 34 56 78", "smarttijara-" + id);

        assertThat(seller.getPassword()).isEqualTo("password-hash");
        assertThat(seller.getPersonalPhone()).isEqualTo("212612345678");
        assertThat(seller.getGoogleSubject()).isNull();
        verify(events).publishEvent(new SellerRegisteredEvent(id, "smarttijara-" + id));
    }

    @Test
    void passwordRegistrationCannotReplaceAnAbandonedGoogleLinkedAccount() {
        Seller existing = new Seller();
        existing.setId(UUID.randomUUID());
        existing.setGoogleSubject("existing-google-subject");
        existing.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        existing.setCreatedAt(Instant.now().minus(Duration.ofDays(8)));
        when(repository.existsByEmail("seller@example.com")).thenReturn(true);
        when(repository.findByEmailForUpdate("seller@example.com")).thenReturn(Optional.of(existing));
        SellerPersistenceService service = new SellerPersistenceService(repository, encoder, publisher, redis, events);

        assertThatThrownBy(() -> service.createOrUpdateOnboardingState(UUID.randomUUID(), "Replacement",
                "seller@example.com", "password123", "0612345678", "replacement-instance"))
                .isInstanceOf(ResponseStatusException.class);
        verify(repository, never()).deleteById(any());
        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(encoder, events);
    }
}
