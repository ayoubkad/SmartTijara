package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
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
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class AuthServiceRegisterConflictTest {

    @Mock private SellerRepository sellerRepository;
    @Mock private SellerPersistenceService sellerPersistenceService;
    @Mock private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    @Mock private JwtUtils jwtUtils;
    @Mock private WhatsAppProvisioningService whatsAppProvisioningService;
    @Mock private WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private RateLimitProperties rateLimitProperties;
    @Mock private ValueOperations<String, String> valueOperations;

    private AuthService authService;

    @BeforeEach
    void setUp() {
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
    @DisplayName("registerThrows409WhenEmailAlreadyExists")
    void registerThrows409WhenEmailAlreadyExists() {
        when(sellerRepository.existsByEmail("taken@example.com")).thenReturn(true);
        when(sellerRepository.findByEmailForUpdate("taken@example.com"))
                .thenReturn(Optional.of(activeSeller(AuthDTOs.WhatsAppProvisioningStatus.READY)));

        assertThatThrownBy(() -> authService.register(
                new AuthDTOs.RegisterRequest("taken@example.com", "Test", "password123", "+212600000000")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException conflict = (ResponseStatusException) ex;
                    assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(conflict.getReason()).isEqualTo(EmailAlreadyExistsResponse.ERROR_CODE);
                });

        verify(sellerPersistenceService, never()).createSeller(any(), anyString(), anyString(), anyString(), anyString(), anyString());
        verify(passwordEncoder, never()).encode(anyString());
    }

    private static Seller activeSeller(AuthDTOs.WhatsAppProvisioningStatus status) {
        Seller seller = new Seller();
        seller.setId(UUID.randomUUID());
        seller.setEmail("taken@example.com");
        seller.setPassword("hashed");
        seller.setWhatsAppStatus(status);
        seller.setCreatedAt(Instant.now());
        return seller;
    }
}
