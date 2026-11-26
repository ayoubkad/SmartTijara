package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.instagram.SellerIntegrationStore;
import com.smarttijara.security.JwtUtils;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

@ExtendWith(MockitoExtension.class)
class GoogleIdentityServiceTest {

    @Mock SellerRepository repository;
    @Mock SellerPersistenceService persistence;
    @Mock PlatformTransactionManager transactionManager;
    @Mock SellerIntegrationStore integrationStore;
    @Mock JwtUtils jwtUtils;
    private GoogleIdentityService service;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(ignored -> new SimpleTransactionStatus());
        service = new GoogleIdentityService(repository, persistence, transactionManager, integrationStore, jwtUtils);
    }

    @Test
    void existingSubjectIsStableWhenProfileEmailAndNameChange() {
        Seller seller = seller();
        seller.setGoogleSubject("subject-123");
        when(repository.findByGoogleSubject("subject-123")).thenReturn(Optional.of(seller));

        Seller resolved = service.resolve("subject-123", "changed@example.com", false, "New Google Name");

        assertThat(resolved).isSameAs(seller);
        assertThat(resolved.getEmail()).isEqualTo("seller@example.com");
        assertThat(resolved.getName()).isEqualTo("Original Name");
        assertThat(resolved.getPersonalPhone()).isEqualTo("212612345678");
        verify(repository, never()).findByEmailForUpdate(anyString());
        verify(persistence, never()).createGoogleSeller(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void verifiedEmailSupersedesUnverifiedPreSeededAccountAndWipesCredentials() {
        Seller seller = seller();
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        seller.setWhatsAppSetupAt(null);
        seller.setOnboardingDismissedAt(Instant.now());
        when(repository.findByGoogleSubject("subject-123")).thenReturn(Optional.empty());
        when(repository.findByEmailForUpdate("seller@example.com")).thenReturn(Optional.of(seller));
        when(integrationStore.seller(seller.getId())).thenReturn(Optional.empty());
        when(repository.saveAndFlush(seller)).thenReturn(seller);

        Seller resolved = service.resolve("subject-123", " SELLER@EXAMPLE.COM ", true, "Google Name");

        assertThat(resolved.getId()).isEqualTo(seller.getId());
        assertThat(resolved.getGoogleSubject()).isEqualTo("subject-123");
        assertThat(resolved.getPassword()).isNull();
        assertThat(resolved.getPersonalPhone()).isNull();
        assertThat(resolved.getOnboardingDismissedAt()).isNull();
        assertThat(resolved.getName()).isEqualTo("Google Name");
        assertThat(resolved.isPhoneCompletionRequired()).isTrue();
        verify(jwtUtils).revokeAllSellerTokens(seller.getId());
        verify(repository, never()).deleteById(any());
        verify(persistence, never()).createGoogleSeller(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void establishedPasswordAccountWithActiveWhatsAppRejectsSilentUnauthenticatedMerge() {
        Seller seller = seller();
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        seller.setWhatsAppSetupAt(Instant.now());
        when(repository.findByGoogleSubject("subject-123")).thenReturn(Optional.empty());
        when(repository.findByEmailForUpdate("seller@example.com")).thenReturn(Optional.of(seller));

        assertThatThrownBy(() -> service.resolve("subject-123", " SELLER@EXAMPLE.COM ", true, "Google Name"))
                .isInstanceOf(GoogleIdentityService.GoogleIdentityException.class)
                .satisfies(error -> assertThat(((GoogleIdentityService.GoogleIdentityException) error).category())
                        .isEqualTo("linking_conflict"));

        assertThat(seller.getGoogleSubject()).isNull();
        assertThat(seller.getPassword()).isEqualTo("existing-hash");
        assertThat(seller.getPersonalPhone()).isEqualTo("212612345678");
        verify(repository, never()).saveAndFlush(any());
        verify(jwtUtils, never()).revokeAllSellerTokens(any());
    }

    @Test
    void newVerifiedIdentityUsesExistingSellerCreationService() {
        Seller created = seller();
        created.setPassword(null);
        created.setPersonalPhone(null);
        created.setGoogleSubject("new-subject");
        created.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        when(repository.findByGoogleSubject("new-subject")).thenReturn(Optional.empty());
        when(repository.findByEmailForUpdate("new@example.com")).thenReturn(Optional.empty());
        when(persistence.createGoogleSeller(any(UUID.class), eq("Google Name"), eq("new@example.com"),
                eq("new-subject"), anyString())).thenReturn(created);

        Seller resolved = service.resolve("new-subject", "New@Example.Com", true, " Google Name ");

        assertThat(resolved).isSameAs(created);
        assertThat(resolved.getPassword()).isNull();
        assertThat(resolved.getPersonalPhone()).isNull();
        assertThat(resolved.isPhoneCompletionRequired()).isTrue();
    }

    @Test
    void newLinkRequiresVerifiedEmailBeforeEmailLookup() {
        when(repository.findByGoogleSubject("unverified-subject")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resolve("unverified-subject", "seller@example.com", false, "Name"))
                .isInstanceOf(GoogleIdentityService.GoogleIdentityException.class)
                .satisfies(error -> assertThat(((GoogleIdentityService.GoogleIdentityException) error).category())
                        .isEqualTo("email_not_verified"));
        verify(repository, never()).findByEmailForUpdate(anyString());
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void emailCannotRelinkAnAccountToADifferentGoogleSubject() {
        Seller seller = seller();
        seller.setGoogleSubject("original-subject");
        when(repository.findByGoogleSubject("different-subject")).thenReturn(Optional.empty());
        when(repository.findByEmailForUpdate("seller@example.com")).thenReturn(Optional.of(seller));

        assertThatThrownBy(() -> service.resolve("different-subject", "seller@example.com", true, "Name"))
                .isInstanceOf(GoogleIdentityService.GoogleIdentityException.class)
                .satisfies(error -> assertThat(((GoogleIdentityService.GoogleIdentityException) error).category())
                        .isEqualTo("linking_conflict"));
        assertThat(seller.getGoogleSubject()).isEqualTo("original-subject");
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void uniqueInsertRaceReloadsTheWinnerInAFreshTransaction() {
        Seller winner = seller();
        winner.setGoogleSubject("racing-subject");
        when(repository.findByGoogleSubject("racing-subject"))
                .thenReturn(Optional.empty()).thenReturn(Optional.of(winner));
        when(repository.findByEmailForUpdate("race@example.com")).thenReturn(Optional.empty());
        when(persistence.createGoogleSeller(any(), anyString(), eq("race@example.com"), eq("racing-subject"), anyString()))
                .thenThrow(new DataIntegrityViolationException("unique constraint"));

        assertThat(service.resolve("racing-subject", "race@example.com", true, "Name")).isSameAs(winner);
        verify(transactionManager).rollback(any());
        verify(transactionManager).commit(any());
        verify(persistence).createGoogleSeller(any(), anyString(), eq("race@example.com"), eq("racing-subject"), anyString());
    }

    @Test
    void sameIdentityOnSecondLoginDoesNotCreateAnotherSeller() {
        Seller seller = seller();
        seller.setGoogleSubject("subject-123");
        when(repository.findByGoogleSubject("subject-123")).thenReturn(Optional.of(seller));

        assertThat(service.resolve("subject-123", "seller@example.com", true, "Name")).isSameAs(seller);
        assertThat(service.resolve("subject-123", "seller@example.com", true, "Name")).isSameAs(seller);
        verify(persistence, never()).createGoogleSeller(any(), anyString(), anyString(), anyString(), anyString());
    }

    private static Seller seller() {
        Seller seller = new Seller();
        seller.setId(UUID.randomUUID());
        seller.setName("Original Name");
        seller.setEmail("seller@example.com");
        seller.setPassword("existing-hash");
        seller.setPersonalPhone("212612345678");
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        return seller;
    }
}
