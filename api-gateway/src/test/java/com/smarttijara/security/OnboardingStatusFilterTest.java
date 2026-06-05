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
        filter = new OnboardingStatusFilter(redisTemplate, sellerRepository, objectMapper);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        responseBody = new StringWriter();
        lenient().when(response.getWriter()).thenReturn(new PrintWriter(responseBody));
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
    @DisplayName("Blocks AWAITING_SCAN status (allowlist: only READY passes)")
    void blocksAwaitingScan() throws Exception {
        setAuthenticatedSeller(sellerId);
        when(request.getRequestURI()).thenReturn("/api/products");
        when(valueOperations.get(WhatsAppRedisStatePublisher.statusKey(sellerId))).thenReturn("AWAITING_SCAN");

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(HttpStatus.FORBIDDEN.value());
        verify(filterChain, never()).doFilter(request, response);
        OnboardingGateResponse body = objectMapper.readValue(responseBody.toString(), OnboardingGateResponse.class);
        assertThat(body.error()).isEqualTo(OnboardingGateResponse.ERROR_CODE);
    }

    @Test
    @DisplayName("Blocks PENDING_ONBOARDING in Redis")
    void blocksPendingOnboardingInRedis() throws Exception {
        setAuthenticatedSeller(sellerId);
        when(request.getRequestURI()).thenReturn("/api/dashboard/overview");
        when(valueOperations.get(WhatsAppRedisStatePublisher.statusKey(sellerId))).thenReturn("PENDING_ONBOARDING");

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(HttpStatus.FORBIDDEN.value());
        verify(filterChain, never()).doFilter(request, response);
    }

    @Test
    @DisplayName("Falls back to DB on cache miss and blocks non-READY status")
    void blocksOnDatabaseFallback() throws Exception {
        setAuthenticatedSeller(sellerId);
        when(request.getRequestURI()).thenReturn("/api/products");
        when(valueOperations.get(WhatsAppRedisStatePublisher.statusKey(sellerId))).thenReturn(null);

        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN);
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(HttpStatus.FORBIDDEN.value());
        verify(valueOperations).set(
                eq(WhatsAppRedisStatePublisher.statusKey(sellerId)),
                eq(AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN.name())
        );
        verify(filterChain, never()).doFilter(request, response);
    }

    @Test
    @DisplayName("Allows request when Redis status is READY")
    void allowsWhenReadyInRedis() throws Exception {
        setAuthenticatedSeller(sellerId);
        when(request.getRequestURI()).thenReturn("/api/dashboard/overview");
        when(valueOperations.get(WhatsAppRedisStatePublisher.statusKey(sellerId))).thenReturn("READY");

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(response, never()).setStatus(HttpStatus.FORBIDDEN.value());
    }

    @Test
    @DisplayName("Allows request when DB fallback shows READY after cache miss without backfill")
    void allowsOnDatabaseReadyFallback() throws Exception {
        setAuthenticatedSeller(sellerId);
        when(request.getRequestURI()).thenReturn("/api/products");
        when(valueOperations.get(WhatsAppRedisStatePublisher.statusKey(sellerId))).thenReturn(null);

        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(valueOperations, never()).set(eq(WhatsAppRedisStatePublisher.statusKey(sellerId)), any());
    }

    @Test
    @DisplayName("Excluded paths pass through regardless of status")
    void excludedPathsPassThrough() throws Exception {
        setAuthenticatedSeller(sellerId);
        lenient().when(valueOperations.get(WhatsAppRedisStatePublisher.statusKey(sellerId))).thenReturn("AWAITING_SCAN");

        for (String excludedPath : new String[]{
                "/api/auth/login",
                "/api/auth/profile",
                "/api/auth/whatsapp/onboarding",
                "/api/whatsapp/onboarding/" + sellerId,
                "/actuator/health",
                "/error"
        }) {
            when(request.getRequestURI()).thenReturn(excludedPath);
            filter.doFilterInternal(request, response, filterChain);
        }

        verify(filterChain, org.mockito.Mockito.times(6)).doFilter(request, response);
        verify(response, never()).setStatus(HttpStatus.FORBIDDEN.value());
    }

    @Test
    @DisplayName("Unauthenticated requests pass through without Redis check")
    void unauthenticatedPassThrough() throws Exception {
        when(request.getRequestURI()).thenReturn("/api/products");

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(valueOperations, never()).get(any());
    }
}
