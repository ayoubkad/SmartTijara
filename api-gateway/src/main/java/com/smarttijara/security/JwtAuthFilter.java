package com.smarttijara.security;

import com.smarttijara.config.GatewaySecurityProperties;
import com.smarttijara.auth.AuthCookies;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.exception.ApiErrorCode;
import jakarta.servlet.DispatcherType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collection;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
public class JwtAuthFilter extends OncePerRequestFilter {

    public static final String AUTHENTICATED_TOKEN_ATTRIBUTE = JwtAuthFilter.class.getName() + ".token";

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String SSE_TOKEN_PARAMETER = "access_token";
    private static final String CONVERSATION_STREAM_PATH = "/api/conversations/stream";

    private final JwtUtils jwtUtils;
    private final PublicRouteMatcher publicRouteMatcher;
    private final ApiProblemResponseWriter apiProblemResponseWriter;
    private final GatewaySecurityProperties securityProperties;
    private final Counter invalidTokenCounter;
    private final Counter tenantMismatchCounter;

    public JwtAuthFilter(JwtUtils jwtUtils,
                         PublicRouteMatcher publicRouteMatcher,
                         ApiProblemResponseWriter apiProblemResponseWriter,
                         GatewaySecurityProperties securityProperties,
                         MeterRegistry meterRegistry) {
        this.jwtUtils = jwtUtils;
        this.publicRouteMatcher = publicRouteMatcher;
        this.apiProblemResponseWriter = apiProblemResponseWriter;
        this.securityProperties = securityProperties;
        this.invalidTokenCounter = Counter.builder("gateway.auth.invalid_token")
                .description("Number of requests with invalid or expired JWT tokens")
                .register(meterRegistry);
        this.tenantMismatchCounter = Counter.builder("gateway.auth.tenant_mismatch")
                .description("Number of requests where tenant header did not match the JWT seller")
                .register(meterRegistry);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (request.getDispatcherType() == DispatcherType.ERROR
                || request.getDispatcherType() == DispatcherType.ASYNC
                || "/error".equals(path)) {
            return true;
        }
        if (path != null && (path.startsWith("/api/chat/webhook/")
                || path.startsWith("/api/internal/")
                || "/api/webhook/notify-seller".equals(path))) {
            return true;
        }
        return publicRouteMatcher.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() != null) {
            filterChain.doFilter(request, response);
            return;
        }

        String authorizationHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        // Password and Google logins issue the same HttpOnly SmartTijara JWT cookie.
        // An explicit bearer header keeps priority and must pass normal validation.
        if (!StringUtils.hasText(authorizationHeader) && request.getCookies() != null) {
            for (jakarta.servlet.http.Cookie cookie : request.getCookies()) {
                if (AuthCookies.JWT_COOKIE.equals(cookie.getName()) && StringUtils.hasText(cookie.getValue())) {
                    authorizationHeader = BEARER_PREFIX + cookie.getValue();
                    break;
                }
            }
        }
        if (!StringUtils.hasText(authorizationHeader) && CONVERSATION_STREAM_PATH.equals(request.getRequestURI())) {
            String tokenParameter = request.getParameter(SSE_TOKEN_PARAMETER);
            if (StringUtils.hasText(tokenParameter)) {
                authorizationHeader = BEARER_PREFIX + tokenParameter.trim();
            }
        }
        if (!StringUtils.hasText(authorizationHeader)) {
            SecurityContextHolder.clearContext();
            logUnauthorized(request, "missing_credentials");
            apiProblemResponseWriter.write(
                    request,
                    response,
                    HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_REQUIRED,
                    "Authentication is required to access this resource."
            );
            return;
        }

        if (!authorizationHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            clearContextAndWriteUnauthorized(request, response, "unsupported_scheme", "Authorization header must use the Bearer scheme.");
            return;
        }

        String token = authorizationHeader.substring(BEARER_PREFIX.length()).trim();
        if (!StringUtils.hasText(token)) {
            clearContextAndWriteUnauthorized(request, response, "blank_bearer", "Bearer token must not be blank.");
            return;
        }

        try {
            AuthenticatedSeller seller = jwtUtils.decode(token);
            if (hasTenantHeaderMismatch(request, seller)) {
                SecurityContextHolder.clearContext();
                tenantMismatchCounter.increment();
                apiProblemResponseWriter.write(
                        request,
                        response,
                        HttpStatus.FORBIDDEN,
                        ApiErrorCode.TENANT_HEADER_MISMATCH,
                        "Client-supplied tenant headers do not match the authenticated seller."
                );
                return;
            }

            // Request-scoped only: bootstrap returns this validated token without renewing its expiry.
            request.setAttribute(AUTHENTICATED_TOKEN_ATTRIBUTE, token);
            UsernamePasswordAuthenticationToken authentication =
                    UsernamePasswordAuthenticationToken.authenticated(
                            seller,
                            null,   // Do not store the raw token in the SecurityContext
                            toAuthorities(seller)
                    );
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(authentication);
            SecurityContextHolder.setContext(context);
            filterChain.doFilter(request, response);
        } catch (JwtException | IllegalArgumentException exception) {
            invalidTokenCounter.increment();
            clearContextAndWriteUnauthorized(request, response, "invalid_or_expired_token", "The supplied access token is invalid or expired.");
        }
    }

    /**
     * Checks if any client-supplied tenant/seller header conflicts with the JWT-authenticated seller.
     * Uses simple short-circuit instead of Stream to avoid allocation on every request.
     */
    private boolean hasTenantHeaderMismatch(HttpServletRequest request, AuthenticatedSeller seller) {
        String canonicalSellerId = seller.sellerId().toString();
        return headerMismatches(request, securityProperties.tenantHeaderName(), canonicalSellerId)
                || headerMismatches(request, securityProperties.sellerHeaderName(), canonicalSellerId);
    }

    private static boolean headerMismatches(HttpServletRequest request, String headerName, String expectedValue) {
        String headerValue = request.getHeader(headerName);
        return StringUtils.hasText(headerValue) && !expectedValue.equals(headerValue.trim());
    }

    private Collection<? extends GrantedAuthority> toAuthorities(AuthenticatedSeller seller) {
        return seller.roles().stream()
                .map(role -> role.startsWith("ROLE_") ? role : "ROLE_" + role.toUpperCase(Locale.ROOT))
                .map(SimpleGrantedAuthority::new)
                .toList();
    }

    private void clearContextAndWriteUnauthorized(HttpServletRequest request,
                                                  HttpServletResponse response,
                                                  String reason,
                                                  String detail) throws IOException {
        SecurityContextHolder.clearContext();
        logUnauthorized(request, reason);
        apiProblemResponseWriter.write(
                request,
                response,
                HttpStatus.UNAUTHORIZED,
                ApiErrorCode.AUTH_INVALID_TOKEN,
                detail
        );
    }

    private static void logUnauthorized(HttpServletRequest request, String reason) {
        log.info("Authentication rejected status=401 reason={} method={} path={}", reason,
                LogSanitizer.sanitize(request.getMethod()), LogSanitizer.sanitize(request.getRequestURI()));
    }
}
