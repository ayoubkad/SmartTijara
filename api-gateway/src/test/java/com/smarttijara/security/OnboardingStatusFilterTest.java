package com.smarttijara.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.AuthDTOs;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@ExtendWith(MockitoExtension.class)
class OnboardingStatusFilterTest {

    @Mock private StringRedisTemplate redisTemplate;
    @Mock private SellerRepository sellerRepository;
    @Mock private ValueOperations<String, String> valueOperations;
    @Mock private HttpServletRequest request;
    @Mock private HttpServletResponse response;
    @Mock private FilterChain filterChain;

    private OnboardingStatusFilter filter;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final UUID sellerId = UUID.randomUUID();
    private StringWriter responseBody;

    @BeforeEach
    void setUp() throws Exception {
        filter = new OnboardingStatusFilter(sellerRepository, objectMapper);
        responseBody = new StringWriter();
        lenient().when(response.getWriter()).thenReturn(new PrintWriter(responseBody));
        Seller legacySeller = new Seller();
        legacySeller.setId(sellerId);
        legacySeller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        lenient().when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(legacySeller));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void setAuthenticatedSeller(UUID id) {
        AuthenticatedSeller principal = new AuthenticatedSeller(id, "seller", Set.of("SELLER"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, java.util.Collections.emptyList()));
    }

    @Test
    @DisplayName("Every WhatsApp state permits stored business data and dashboard access")
    void connectivityDoesNotGateBusinessData() throws Exception {
        setAuthenticatedSeller(sellerId);
        for (AuthDTOs.WhatsAppProvisioningStatus state : AuthDTOs.WhatsAppProvisioningStatus.values()) {
            Seller seller = new Seller();
            seller.setId(sellerId);
            seller.setWhatsAppStatus(state);
            when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));
            for (String path : new String[]{"/api/conversations", "/api/conversations/stream",
                    "/api/products", "/api/customers", "/api/orders", "/api/dashboard/overview"}) {
                when(request.getRequestURI()).thenReturn(path);
                filter.doFilterInternal(request, response, filterChain);
            }
        }
        verify(filterChain, org.mockito.Mockito.times(AuthDTOs.WhatsAppProvisioningStatus.values().length * 6))
                .doFilter(request, response);
        verify(response, never()).setStatus(any(Integer.class));
        verify(redisTemplate, never()).opsForValue();
    }

    @Test
    void unauthenticatedRequestsContinueToAuthenticationEnforcement() throws Exception {
        when(request.getRequestURI()).thenReturn("/api/products");
        filter.doFilterInternal(request, response, filterChain);
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Google-linked seller missing phone remains blocked even when Redis says READY")
    void missingGooglePhoneCannotBeBypassedByReadyWhatsAppCache() throws Exception {
        setAuthenticatedSeller(sellerId);
        Seller seller = googleSeller(null);
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));
        when(request.getRequestURI()).thenReturn("/api/products");
        lenient().when(valueOperations.get(WhatsAppRedisStatePublisher.statusKey(sellerId))).thenReturn("READY");

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(HttpStatus.FORBIDDEN.value());
        verify(filterChain, never()).doFilter(request, response);
        assertThat(responseBody.toString()).contains("PHONE_COMPLETION_REQUIRED", "/auth/phone");
    }

    @Test
    @DisplayName("Malformed saved phone cannot satisfy required Google profile completion")
    void invalidGooglePhoneStillRequiresManualCompletion() throws Exception {
        setAuthenticatedSeller(sellerId);
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(googleSeller("unknown")));
        when(request.getRequestURI()).thenReturn("/api/conversations");

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(HttpStatus.FORBIDDEN.value());
        verify(filterChain, never()).doFilter(request, response);
        assertThat(responseBody.toString()).contains("PHONE_COMPLETION_REQUIRED");
    }

    @Test
    @DisplayName("Deleted seller cannot use a stale JWT and READY cache for business APIs")
    void missingSellerCannotBypassGateUsingReadyCache() throws Exception {
        setAuthenticatedSeller(sellerId);
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.empty());
        when(request.getRequestURI()).thenReturn("/api/products");
        lenient().when(valueOperations.get(WhatsAppRedisStatePublisher.statusKey(sellerId))).thenReturn("READY");

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(HttpStatus.UNAUTHORIZED.value());
        verify(filterChain, never()).doFilter(request, response);
        assertThat(responseBody.toString()).contains("AUTH_REQUIRED", "/auth/login");
    }

    @Test
    @DisplayName("Only profile/session/phone/logout remain available before manual phone completion")
    void missingGooglePhoneAllowsOnlyCompletionResources() throws Exception {
        setAuthenticatedSeller(sellerId);
        lenient().when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(googleSeller(null)));

        for (String allowedPath : new String[]{
                "/api/auth/profile", "/api/auth/session", "/api/auth/profile/phone", "/api/auth/logout"
        }) {
            when(request.getRequestURI()).thenReturn(allowedPath);
            when(request.getMethod()).thenReturn(allowedPath.equals("/api/auth/profile")
                    || allowedPath.equals("/api/auth/session") ? "GET" : "POST");
            filter.doFilterInternal(request, response, filterChain);
        }

        verify(filterChain, org.mockito.Mockito.times(4)).doFilter(request, response);
        verify(response, never()).setStatus(HttpStatus.FORBIDDEN.value());
    }

    @Test
    @DisplayName("Auth namespace prompt and WhatsApp retries cannot bypass required phone completion")
    void missingGooglePhoneBlocksAuthAndOnboardingBusinessActions() throws Exception {
        setAuthenticatedSeller(sellerId);
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(googleSeller(null)));

        for (String protectedPath : new String[]{
                "/api/auth/prompt", "/api/auth/whatsapp/onboarding/retry", "/api/auth/onboarding/dismiss",
                "/api/whatsapp/onboarding/" + sellerId
        }) {
            when(request.getRequestURI()).thenReturn(protectedPath);
            filter.doFilterInternal(request, response, filterChain);
        }

        verify(response, org.mockito.Mockito.times(4)).setStatus(HttpStatus.FORBIDDEN.value());
        verify(filterChain, never()).doFilter(request, response);
    }

    @Test
    @DisplayName("Google seller with valid phone can read history while disconnected")
    void completedPhoneAllowsOfflineHistory() throws Exception {
        setAuthenticatedSeller(sellerId);
        Seller seller = googleSeller("+212612345678");
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL);
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));
        when(request.getRequestURI()).thenReturn("/api/conversations");
        filter.doFilterInternal(request, response, filterChain);
        verify(filterChain).doFilter(request, response);
        verify(response, never()).setStatus(HttpStatus.FORBIDDEN.value());
    }

    private Seller googleSeller(String phone) {
        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setGoogleSubject("google-stable-subject");
        seller.setPersonalPhone(phone);
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        return seller;
    }
}
