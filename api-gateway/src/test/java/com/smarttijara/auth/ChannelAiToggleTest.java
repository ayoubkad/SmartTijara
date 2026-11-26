package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.security.AuthenticatedSeller;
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
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class ChannelAiToggleTest {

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
    @Mock private SellerService sellerService;

    private AuthService authService;
    private AuthController authController;
    private UUID sellerId;
    private Seller seller;
    private AuthenticatedSeller authenticatedSeller;

    @BeforeEach
    void setUp() {
        sellerId = UUID.randomUUID();
        seller = new Seller();
        seller.setId(sellerId);
        seller.setName("Test Seller");
        seller.setEmail("seller@test.com");
        seller.setWhatsappAiEnabled(true);
        seller.setInstagramAiEnabled(true);
        authenticatedSeller = new AuthenticatedSeller(sellerId, seller.getEmail(), Set.of("ROLE_SELLER"));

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
        authController = new AuthController(authService, sellerService);
    }

    @Test
    @DisplayName("toggleChannelAi disables and enables WhatsApp AI successfully")
    void toggleWhatsAppAi() {
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));
        when(sellerRepository.save(any(Seller.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AuthDTOs.ProfileResponse response = authService.toggleChannelAi(sellerId, "WHATSAPP", false);
        assertThat(response.whatsappAiEnabled()).isFalse();
        assertThat(seller.isWhatsappAiEnabled()).isFalse();

        response = authService.toggleChannelAi(sellerId, "WHATSAPP", true);
        assertThat(response.whatsappAiEnabled()).isTrue();
        assertThat(seller.isWhatsappAiEnabled()).isTrue();
    }

    @Test
    @DisplayName("toggleChannelAi disables and enables Instagram AI successfully")
    void toggleInstagramAi() {
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));
        when(sellerRepository.save(any(Seller.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AuthDTOs.ProfileResponse response = authService.toggleChannelAi(sellerId, "INSTAGRAM", false);
        assertThat(response.instagramAiEnabled()).isFalse();
        assertThat(seller.isInstagramAiEnabled()).isFalse();

        response = authService.toggleChannelAi(sellerId, "INSTAGRAM", true);
        assertThat(response.instagramAiEnabled()).isTrue();
        assertThat(seller.isInstagramAiEnabled()).isTrue();
    }

    @Test
    @DisplayName("toggleChannelAi throws Bad Request on invalid channel")
    void toggleInvalidChannel() {
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        assertThatThrownBy(() -> authService.toggleChannelAi(sellerId, "TELEGRAM", false))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    @DisplayName("controller toggleChannelAi returns 400 Bad Request when enabled is omitted")
    void controllerToggleMissingEnabledReturnsBadRequest() {
        assertThatThrownBy(() -> authController.toggleChannelAi(authenticatedSeller, "WHATSAPP", null, null))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> authController.toggleChannelAi(
                authenticatedSeller, "INSTAGRAM", null, new AuthDTOs.ChannelAiToggleRequest(null)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));

        verify(sellerRepository, never()).save(any());
    }

    @Test
    @DisplayName("controller toggleChannelAi accepts enabled from query param or request body")
    void controllerToggleAcceptsQueryOrBody() {
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));
        when(sellerRepository.save(any(Seller.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AuthDTOs.ProfileResponse fromQuery = authController.toggleChannelAi(authenticatedSeller, "WHATSAPP", false, null);
        assertThat(fromQuery.whatsappAiEnabled()).isFalse();

        AuthDTOs.ProfileResponse fromBody = authController.toggleChannelAi(
                authenticatedSeller, "INSTAGRAM", null, new AuthDTOs.ChannelAiToggleRequest(false));
        assertThat(fromBody.instagramAiEnabled()).isFalse();
    }
}
