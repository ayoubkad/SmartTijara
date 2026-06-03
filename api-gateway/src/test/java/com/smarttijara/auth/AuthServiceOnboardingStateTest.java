package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.security.JwtUtils;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.password.PasswordEncoder;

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
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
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

        assertThat(response.status()).isEqualTo(AuthDTOs.WhatsAppProvisioningStatus.PENDING);
        assertThat(response.qrCodeBase64()).isNull();
        assertThat(response.detail()).isEqualTo("Refreshing WhatsApp QR code...");
    }
}
