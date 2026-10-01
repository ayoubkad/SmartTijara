package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.security.JwtUtils;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class AuthServicePhoneCompletionTest {
    @Mock SellerRepository repository;
    @Mock SellerPersistenceService persistence;
    @Mock PasswordEncoder encoder;
    @Mock JwtUtils jwt;
    @Mock WhatsAppProvisioningService provisioning;
    @Mock EvolutionOnboardingClient evolution;
    @Mock WhatsAppRedisStatePublisher publisher;
    @Mock StringRedisTemplate redis;
    @Mock RateLimitProperties rateLimitProperties;
    @Mock ValueOperations<String, String> values;

    private AuthService service;
    private Seller seller;

    @BeforeEach
    void setUp() {
        service = new AuthService(repository, persistence, encoder, jwt, provisioning, evolution,
                publisher, redis, rateLimitProperties);
        seller = new Seller();
        seller.setId(UUID.randomUUID());
        seller.setName("Google Seller");
        seller.setEmail("seller@example.com");
        seller.setGoogleSubject("google-subject");
        seller.setWhatsAppInstanceName("smarttijara-" + seller.getId());
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        lenient().when(redis.opsForValue()).thenReturn(values);
        lenient().when(jwt.generateToken(seller.getId(), seller.getName(), Set.of("SELLER"))).thenReturn("app-jwt");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0612345678", "+212 6 12 34 56 78", "00212 6 12 34 56 78", "612345678", "+212 (0) 6 12 34 56 78"})
    void manuallySubmittedPhoneIsNormalizedAndSavedIntoExistingField(String submittedPhone) {
        when(repository.findByIdForUpdate(seller.getId())).thenReturn(Optional.of(seller));
        when(repository.saveAndFlush(seller)).thenReturn(seller);

        AuthDTOs.ProfileResponse profile = service.completePersonalPhone(seller.getId(), submittedPhone);

        assertThat(seller.getPersonalPhone()).isEqualTo("212612345678");
        assertThat(profile.personalPhone()).isEqualTo("212612345678");
        assertThat(profile.phoneCompletionRequired()).isFalse();
        assertThat(profile.whatsappStatus()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        assertThat(seller.getPassword()).isNull();
        verify(repository).findByIdForUpdate(seller.getId());
        verify(repository).saveAndFlush(seller);
        verifyNoInteractions(encoder, provisioning, evolution);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "not-a-phone", "12345", "1234567890123456"})
    void invalidPhoneIsRejectedWithoutUpdatingSeller(String submittedPhone) {
        assertThatThrownBy(() -> service.completePersonalPhone(seller.getId(), submittedPhone))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));

        assertThat(seller.getPersonalPhone()).isNull();
        verifyNoInteractions(repository);
    }

    @Test
    void completionCannotReplaceAnExistingValidPersonalPhone() {
        seller.setPersonalPhone("+212612345678");
        when(repository.findByIdForUpdate(seller.getId())).thenReturn(Optional.of(seller));

        assertThatThrownBy(() -> service.completePersonalPhone(seller.getId(), "+212699999999"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        assertThat(seller.getPersonalPhone()).isEqualTo("+212612345678");
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void legacyPasswordOnlyAccountCannotBypassProfilePasswordCheckThroughCompletion() {
        seller.setGoogleSubject(null);
        seller.setPassword("password-hash");
        when(repository.findByIdForUpdate(seller.getId())).thenReturn(Optional.of(seller));

        assertThatThrownBy(() -> service.completePersonalPhone(seller.getId(), "0612345678"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getReason())
                        .isEqualTo("PROFILE_COMPLETION_NOT_REQUIRED"));

        assertThat(seller.getPersonalPhone()).isNull();
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void repeatedSubmissionAfterCompletionCannotChangeSavedPhone() {
        when(repository.findByIdForUpdate(seller.getId())).thenReturn(Optional.of(seller));
        when(repository.saveAndFlush(seller)).thenReturn(seller);
        service.completePersonalPhone(seller.getId(), "0612345678");

        assertThatThrownBy(() -> service.completePersonalPhone(seller.getId(), "0699999999"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getReason())
                        .isEqualTo("PERSONAL_PHONE_ALREADY_COMPLETED"));
        assertThat(seller.getPersonalPhone()).isEqualTo("212612345678");
        verify(repository).saveAndFlush(seller);
    }

    @Test
    void invalidLegacyPhoneCanBeCompleted() {
        seller.setPersonalPhone("old-invalid-value");
        when(repository.findByIdForUpdate(seller.getId())).thenReturn(Optional.of(seller));
        when(repository.saveAndFlush(seller)).thenReturn(seller);

        assertThat(service.completePersonalPhone(seller.getId(), "0612345678").phoneCompletionRequired()).isFalse();
        assertThat(seller.getPersonalPhone()).isEqualTo("212612345678");
    }

    @Test
    void completionReturnsOnlyTheAuthenticatedSellerProfile() {
        UUID anotherSellerId = UUID.randomUUID();
        when(repository.findByIdForUpdate(seller.getId())).thenReturn(Optional.of(seller));
        when(repository.saveAndFlush(seller)).thenReturn(seller);

        assertThat(service.completePersonalPhone(seller.getId(), "0612345678").id()).isEqualTo(seller.getId());
        verify(repository, never()).findByIdForUpdate(anotherSellerId);
    }

    @Test
    void deletedAccountCannotCompletePhoneOrResumeSession() {
        when(repository.findByIdForUpdate(seller.getId())).thenReturn(Optional.empty());
        when(repository.findById(seller.getId())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.completePersonalPhone(seller.getId(), "0612345678"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
        assertThatThrownBy(() -> service.getSession(seller.getId(), "existing-jwt")).isInstanceOf(ResponseStatusException.class);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void googleAuthenticationRequiresPhoneBeforeWhatsAppOnboarding() {
        AuthDTOs.AuthResponse response = service.authenticateSeller(seller);

        assertThat(response.redirectTo()).isEqualTo("/auth/phone");
        assertThat(response.token()).isEqualTo("app-jwt");
        verify(jwt).generateToken(seller.getId(), seller.getName(), Set.of("SELLER"));
        verify(values).set("smarttijara:seller:name:" + seller.getId(), seller.getName());
        verify(values).set("smarttijara:wa:instance:" + seller.getId(), seller.getWhatsAppInstanceName());
    }

    @Test
    void phoneCompletionResumesExistingOnboardingThenSecondLoginSkipsPhone() {
        when(repository.findByIdForUpdate(seller.getId())).thenReturn(Optional.of(seller));
        when(repository.saveAndFlush(seller)).thenReturn(seller);
        when(repository.findById(seller.getId())).thenReturn(Optional.of(seller));
        service.completePersonalPhone(seller.getId(), "0612345678");

        AuthDTOs.AuthResponse session = service.getSession(seller.getId(), "existing-jwt");
        assertThat(session.redirectTo()).isEqualTo("/auth/onboarding");
        assertThat(session.token()).isEqualTo("existing-jwt");
        verify(jwt, never()).generateToken(any(), anyString(), any());
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        assertThat(service.authenticateSeller(seller).redirectTo()).isEqualTo("/dashboard");
    }

    @Test
    void existingValidPhoneIsPreservedAndPhoneStepSkipped() {
        seller.setPersonalPhone("+212612345678");
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);

        assertThat(service.authenticateSeller(seller).redirectTo()).isEqualTo("/dashboard");
        assertThat(seller.getPersonalPhone()).isEqualTo("+212612345678");
    }

    @Test
    void readingSessionReusesTheValidatedJwtWithoutIssuingARefreshToken() {
        seller.setPersonalPhone("212612345678");
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        when(repository.findById(seller.getId())).thenReturn(Optional.of(seller));

        AuthDTOs.AuthResponse first = service.getSession(seller.getId(), "original-jwt");
        AuthDTOs.AuthResponse second = service.getSession(seller.getId(), "original-jwt");

        assertThat(first.token()).isEqualTo("original-jwt");
        assertThat(second.token()).isEqualTo("original-jwt");
        assertThat(second.redirectTo()).isEqualTo("/dashboard");
        verify(jwt, never()).generateToken(any(), anyString(), any());
    }

    @Test
    void readingSessionRequiresTheAuthenticatedJwt() {
        assertThatThrownBy(() -> service.getSession(seller.getId(), null))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(repository);
        verify(jwt, never()).generateToken(any(), anyString(), any());
    }

    @Test
    void googleOnlyAccountCannotUsePasswordLogin() {
        when(repository.findByEmail("seller@example.com")).thenReturn(Optional.of(seller));

        assertThatThrownBy(() -> service.login(new AuthDTOs.LoginRequest("seller@example.com", "anything")))
                .isInstanceOf(BadCredentialsException.class);
        verifyNoInteractions(encoder);
        verify(jwt, never()).generateToken(any(), anyString(), any());
    }

    @Test
    void optionalPhoneBehaviorForLegacyPasswordAccountsIsPreserved() {
        seller.setGoogleSubject(null);
        seller.setPassword("password-hash");
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        when(repository.findByEmail("seller@example.com")).thenReturn(Optional.of(seller));
        when(encoder.matches("password123", "password-hash")).thenReturn(true);

        assertThat(service.login(new AuthDTOs.LoginRequest("seller@example.com", "password123")).redirectTo())
                .isEqualTo("/dashboard");
        assertThat(AuthDTOs.ProfileResponse.fromEntity(seller).phoneCompletionRequired()).isFalse();
    }
}
