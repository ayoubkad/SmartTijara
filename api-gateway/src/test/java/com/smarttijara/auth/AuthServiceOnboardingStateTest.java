package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.exception.EmailAlreadyExistsResponse;
import com.smarttijara.security.JwtUtils;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class AuthServiceOnboardingStateTest {

    @Mock
    private SellerRepository sellerRepository;
    @Mock
    private SellerPersistenceService sellerPersistenceService;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private JwtUtils jwtUtils;
    @Mock
    private WhatsAppProvisioningService whatsAppProvisioningService;
    @Mock
    private WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private RateLimitProperties rateLimitProperties;
    @Mock
    private ValueOperations<String, String> valueOperations;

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
                whatsAppRedisStatePublisher,
                redisTemplate,
                rateLimitProperties
        );
    }

    @Test
    void readyStateDoesNotRequireQrCode() {
        when(valueOperations.get("smarttijara:wa:status:" + sellerId)).thenReturn("READY");

        AuthDTOs.WhatsAppOnboardingResponse response = authService.getWhatsAppOnboarding(sellerId);

        assertThat(response.status()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.READY);
        assertThat(response.qrCodeBase64()).isNull();
        assertThat(response.detail()).isNull();
    }

    @Test
    void retryDoesNotDowngradeReadyStateOrStartProvisioning() {
        when(whatsAppRedisStatePublisher.resetForRetryUnlessReady(sellerId)).thenReturn(false);
        when(valueOperations.get("smarttijara:wa:status:" + sellerId)).thenReturn("READY");

        AuthDTOs.WhatsAppOnboardingResponse response = authService.retryWhatsAppProvisioning(sellerId);

        assertThat(response.status()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.READY);
        verify(whatsAppProvisioningService, never()).provisionSellerInstance(sellerId, "smarttijara-" + sellerId);
    }

    @Test
    void awaitingScanWithoutQrIsReportedAsExpiredRetryState() {
        when(valueOperations.get("smarttijara:wa:status:" + sellerId)).thenReturn("AWAITING_SCAN");

        AuthDTOs.WhatsAppOnboardingResponse response = authService.getWhatsAppOnboarding(sellerId);

        assertThat(response.status()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        assertThat(response.qrCodeBase64()).isNull();
        assertThat(response.detail()).isEqualTo("Refreshing WhatsApp QR code...");
    }

    @Test
    void registerBlocksAlreadyCompletedSeller() {
        Seller existing = createSeller(AuthDTOs.WhatsAppProvisioningStatus.READY, Instant.now());
        when(sellerRepository.existsByEmail("ready@example.com")).thenReturn(true);
        when(sellerRepository.findByEmailForUpdate("ready@example.com")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> authService.register(
                new AuthDTOs.RegisterRequest("ready@example.com", "Ready", "password123", "+212600000000")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getReason())
                        .isEqualTo(EmailAlreadyExistsResponse.ERROR_CODE));

        verify(sellerPersistenceService, never()).resetOnboarding(any());
    }

    @Test
    void registerCleansUpAbandonedPendingSellerOlderThan7Days() {
        Instant eightDaysAgo = Instant.now().minus(Duration.ofDays(8));
        Seller abandoned = createSeller(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING, eightDaysAgo);
        when(sellerRepository.existsByEmail("abandoned@example.com")).thenReturn(true);
        when(sellerRepository.findByEmailForUpdate("abandoned@example.com")).thenReturn(Optional.of(abandoned));
        lenient().when(rateLimitProperties.planCacheTtl()).thenReturn(Duration.ofHours(1));
        Seller newSeller = createSeller(null, Instant.now());
        newSeller.setId(UUID.randomUUID());
        newSeller.setName("New");
        when(sellerPersistenceService.createSeller(any(), eq("New"), eq("abandoned@example.com"), anyString(), anyString(), anyString()))
                .thenReturn(newSeller);
        when(jwtUtils.generateToken(any(UUID.class), anyString(), anySet())).thenReturn("jwt-new");

        AuthDTOs.RegisterResponse response = authService.register(
                new AuthDTOs.RegisterRequest("abandoned@example.com", "New", "password123", "+212600000000"));

        verify(sellerPersistenceService).deleteSeller(abandoned.getId());
        assertThat(response.token()).isEqualTo("jwt-new");
    }

    @Test
    void registerBlocksLegacySellerWithNullStatus() {
        Seller legacy = createSeller(null, Instant.now());
        when(sellerRepository.existsByEmail("legacy@example.com")).thenReturn(true);
        when(sellerRepository.findByEmailForUpdate("legacy@example.com")).thenReturn(Optional.of(legacy));

        assertThatThrownBy(() -> authService.register(
                new AuthDTOs.RegisterRequest("legacy@example.com", "Legacy", "password123", "+212600000000")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void registerBlocksPendingOnboardingWith409() {
        Seller pending = createSeller(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING, Instant.now());
        when(sellerRepository.existsByEmail("pending@example.com")).thenReturn(true);
        when(sellerRepository.findByEmailForUpdate("pending@example.com")).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> authService.register(
                new AuthDTOs.RegisterRequest("pending@example.com", "Test", "password123", "+212600000000")))
                .isInstanceOf(ResponseStatusException.class);

        verify(whatsAppProvisioningService, never()).provisionSellerInstance(any(), anyString());
    }

    private Seller createSeller(AuthDTOs.WhatsAppProvisioningStatus status, Instant createdAt) {
        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setName("Test Seller");
        seller.setEmail("test@example.com");
        seller.setPassword("hashed");
        seller.setWhatsAppStatus(status);
        seller.setWhatsAppInstanceName("smarttijara-" + sellerId);
        seller.setCreatedAt(createdAt);
        seller.setUpdatedAt(createdAt);
        return seller;
    }
}
