package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.security.JwtUtils;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class AuthServiceLoginTest {

    @Mock private SellerRepository sellerRepository;
    @Mock private SellerPersistenceService sellerPersistenceService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtUtils jwtUtils;
    @Mock private WhatsAppProvisioningService whatsAppProvisioningService;
    @Mock private EvolutionOnboardingClient evolutionOnboardingClient;
    @Mock private WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private RateLimitProperties rateLimitProperties;
    @Mock private ValueOperations<String, String> valueOperations;

    private AuthService authService;
    private UUID sellerId;

    @BeforeEach
    void setUp() {
        sellerId = UUID.randomUUID();
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        authService = new AuthService(
                sellerRepository,
                sellerPersistenceService,
                passwordEncoder,
                jwtUtils,
                whatsAppProvisioningService,
                evolutionOnboardingClient,
                whatsAppRedisStatePublisher,
                redisTemplate,
                rateLimitProperties
        );
    }

    @Test
    @DisplayName("login returns onboarding redirect when WhatsApp status is AWAITING_SCAN")
    void loginRedirectsAwaitingScanSeller() {
        Seller seller = pendingSeller();
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN);
        when(sellerRepository.findByEmail("scan@example.com")).thenReturn(Optional.of(seller));
        when(passwordEncoder.matches("password123", "hashed")).thenReturn(true);
        when(jwtUtils.generateToken(sellerId, "Seller", Set.of("SELLER"))).thenReturn("jwt-token");

        AuthDTOs.AuthResponse response = authService.login(
                new AuthDTOs.LoginRequest("scan@example.com", "password123"));

        assertThat(response.redirectTo()).isEqualTo("/auth/onboarding");
        verify(valueOperations).set(
                eq("smarttijara:wa:status:" + sellerId),
                eq(AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN.name())
        );
    }

    @Test
    @DisplayName("login returns onboarding redirect when WhatsApp status is PENDING_ONBOARDING")
    void loginRedirectsPendingOnboardingSeller() {
        Seller seller = pendingSeller();
        when(sellerRepository.findByEmail("seller@example.com")).thenReturn(Optional.of(seller));
        when(passwordEncoder.matches("password123", "hashed")).thenReturn(true);
        when(jwtUtils.generateToken(sellerId, "Seller", Set.of("SELLER"))).thenReturn("jwt-token");

        AuthDTOs.AuthResponse response = authService.login(
                new AuthDTOs.LoginRequest("seller@example.com", "password123"));

        assertThat(response.token()).isEqualTo("jwt-token");
        assertThat(response.sellerId()).isEqualTo(sellerId);
        assertThat(response.whatsappProvisioningStatus())
                .isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        assertThat(response.redirectTo()).isEqualTo("/auth/onboarding");
        verify(valueOperations).set(
                eq("smarttijara:wa:status:" + sellerId),
                eq(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING.name())
        );
    }

    @Test
    @DisplayName("login returns dashboard redirect when WhatsApp status is READY")
    void loginRedirectsReadySellerToDashboard() {
        Seller seller = pendingSeller();
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        when(sellerRepository.findByEmail("ready@example.com")).thenReturn(Optional.of(seller));
        when(passwordEncoder.matches("password123", "hashed")).thenReturn(true);
        when(jwtUtils.generateToken(sellerId, "Seller", Set.of("SELLER"))).thenReturn("jwt-token");

        AuthDTOs.AuthResponse response = authService.login(
                new AuthDTOs.LoginRequest("ready@example.com", "password123"));

        assertThat(response.redirectTo()).isEqualTo("/dashboard");
        assertThat(response.whatsappProvisioningStatus()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.READY);
    }

    @Test
    @DisplayName("login rejects unknown email with BadCredentialsException")
    void loginRejectsUnknownEmail() {
        when(sellerRepository.findByEmail("missing@example.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login(
                new AuthDTOs.LoginRequest("missing@example.com", "password123")))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    @DisplayName("login rejects wrong password with BadCredentialsException")
    void loginRejectsWrongPassword() {
        Seller seller = pendingSeller();
        when(sellerRepository.findByEmail("seller@example.com")).thenReturn(Optional.of(seller));
        when(passwordEncoder.matches("wrong", "hashed")).thenReturn(false);

        assertThatThrownBy(() -> authService.login(
                new AuthDTOs.LoginRequest("seller@example.com", "wrong")))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void manualAndUnexpectedDisconnectedLoginRemainInDashboard() {
        for (var status : java.util.List.of(AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED,
                AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL)) {
            Seller seller = pendingSeller();
            seller.setWhatsAppStatus(status);
            when(sellerRepository.findByEmail("offline@example.com")).thenReturn(Optional.of(seller));
            when(passwordEncoder.matches("password123", "hashed")).thenReturn(true);
            assertThat(authService.login(new AuthDTOs.LoginRequest("offline@example.com", "password123"))
                    .redirectTo()).isEqualTo("/dashboard");
        }
    }

    @Test
    void reconnectingPreviouslyConnectedSessionRemainsInDashboard() {
        Seller seller = pendingSeller();
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN);
        seller.setWhatsAppSetupAt(java.time.Instant.now().minusSeconds(120));
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));
        assertThat(authService.getSession(sellerId, "valid-session-token").redirectTo()).isEqualTo("/dashboard");
    }

    private Seller pendingSeller() {
        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setName("Seller");
        seller.setEmail("seller@example.com");
        seller.setPassword("hashed");
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        return seller;
    }
}
