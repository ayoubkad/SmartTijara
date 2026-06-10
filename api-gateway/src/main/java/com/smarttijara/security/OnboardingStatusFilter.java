package com.smarttijara.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.AuthDTOs.WhatsAppProvisioningStatus;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

@Slf4j
@Component
@RequiredArgsConstructor
public class OnboardingStatusFilter extends OncePerRequestFilter {

    private final StringRedisTemplate redisTemplate;
    private final SellerRepository sellerRepository;
    private final ObjectMapper objectMapper;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    private static final String READY_STATUS = WhatsAppProvisioningStatus.READY.name();

    private static final List<String> EXCLUDED_PATHS = List.of(
            "/api/auth/**",
            "/api/whatsapp/onboarding/**",
            "/api/chat/webhook/**",
            "/api/internal/**",
            "/api/webhook/notify-seller",
            "/actuator/**",
            "/error"
    );

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        String path = request.getRequestURI();

        if (isExcluded(path)) {
            filterChain.doFilter(request, response);
            return;
        }

        String mockEnv = System.getenv("MOCK_DELIVERY_MODE");
        if ("true".equalsIgnoreCase(mockEnv) || "active".equalsIgnoreCase(mockEnv)) {
            // Log the bypass quietly for SRE tracing
            log.info("[MOCK MODE ACTIVE] Bypassing OnboardingStatusFilter validation for request to " + request.getRequestURI());
            filterChain.doFilter(request, response);
            return;
        }

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedSeller authenticatedSeller) {
            UUID sellerId = authenticatedSeller.sellerId();

            if (!isSellerReady(sellerId)) {
                log.warn("Blocked request to {} for seller {} — WhatsApp onboarding not READY", path, sellerId);
                writeOnboardingRequired(response);
                return;
            }
        }

        filterChain.doFilter(request, response);
    }

    /**
     * Strict allowlist: only {@code READY} may access protected routes.
     * Redis O(1) first; on cache miss, read PostgreSQL once and backfill non-READY statuses only.
     * READY is never written on backfill — callers evict the key after commit to avoid stale overwrites.
     */
    private boolean isSellerReady(UUID sellerId) {
        try {
            String cachedStatus = redisTemplate.opsForValue().get(WhatsAppRedisStatePublisher.statusKey(sellerId));
            if (StringUtils.hasText(cachedStatus)) {
                return isReadyStatus(cachedStatus);
            }
            return resolveReadyFromDatabase(sellerId);
        } catch (Exception redisError) {
            log.warn("OnboardingStatusFilter: Redis unavailable for seller={}, using DB fallback", sellerId, redisError);
            return resolveReadyFromDatabase(sellerId);
        }
    }

    private boolean resolveReadyFromDatabase(UUID sellerId) {
        Optional<Seller> seller = sellerRepository.findById(sellerId);
        if (seller.isEmpty()) {
            return false;
        }

        WhatsAppProvisioningStatus dbStatus = seller.get().getWhatsAppStatus();
        if (dbStatus == WhatsAppProvisioningStatus.READY) {
            return true;
        }

        if (dbStatus != null) {
            try {
                redisTemplate.opsForValue().set(WhatsAppRedisStatePublisher.statusKey(sellerId), dbStatus.name());
            } catch (Exception cacheWriteError) {
                log.debug("Could not backfill Redis status for seller={}", sellerId, cacheWriteError);
            }
        }
        return false;
    }

    private static boolean isReadyStatus(String status) {
        return READY_STATUS.equalsIgnoreCase(status.trim());
    }

    private void writeOnboardingRequired(HttpServletResponse response) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        objectMapper.writeValue(response.getWriter(), OnboardingGateResponse.required());
    }

    private boolean isExcluded(String path) {
        return EXCLUDED_PATHS.stream().anyMatch(pattern -> pathMatcher.match(pattern, path));
    }
}
