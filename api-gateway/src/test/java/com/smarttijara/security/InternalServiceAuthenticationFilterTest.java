package com.smarttijara.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.config.GatewaySecurityProperties;
import com.smarttijara.exception.ApiErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class InternalServiceAuthenticationFilterTest {

    private static final String HEADER = "X-Internal-Service-Secret";
    private static final String SECRET = "a-test-only-internal-service-secret";

    @Mock private ApiProblemResponseWriter problemWriter;
    @Mock private HttpServletRequest request;
    @Mock private HttpServletResponse response;
    @Mock private FilterChain filterChain;

    private InternalServiceAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        GatewaySecurityProperties properties = new GatewaySecurityProperties(
                List.of("/api/auth/**"),
                "X-Tenant-Id",
                "X-Seller-Id",
                "X-Request-Id",
                new GatewaySecurityProperties.InternalApiProperties(HEADER, SECRET),
                new GatewaySecurityProperties.JwtProperties("jwt-signing-secret", "smarttijara", "sellerId", "roles"),
                new GatewaySecurityProperties.CorsProperties(
                        10,
                        Duration.ofMinutes(1),
                        false,
                        List.of("GET"),
                        List.of("Content-Type"),
                        List.of("X-Request-Id"),
                        Duration.ofMinutes(1),
                        List.of())
        );
        filter = new InternalServiceAuthenticationFilter(properties, problemWriter);
    }

    @Test
    void rejectsMissingCredentialOnInternalEndpoint() throws Exception {
        when(request.getRequestURI()).thenReturn("/api/internal/chat/send-reply");

        filter.doFilterInternal(request, response, filterChain);

        verify(problemWriter).write(
                eq(request),
                eq(response),
                eq(HttpStatus.UNAUTHORIZED),
                eq(ApiErrorCode.AUTH_INVALID_TOKEN),
                eq("Internal service authentication is required.")
        );
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void acceptsExactCredentialForProtectedWebhook() throws Exception {
        when(request.getHeader(HEADER)).thenReturn(SECRET);

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(problemWriter, never()).write(any(), any(), any(), any(), any());
    }

    @Test
    void checkoutReviewRemainsInsideAuthenticatedInternalNamespace() throws Exception {
        when(request.getRequestURI()).thenReturn("/api/internal/conversations/checkout/review");
        org.assertj.core.api.Assertions.assertThat(filter.shouldNotFilter(request)).isFalse();
        filter.doFilterInternal(request, response, filterChain);
        verify(problemWriter).write(eq(request), eq(response), eq(HttpStatus.UNAUTHORIZED),
                eq(ApiErrorCode.AUTH_INVALID_TOKEN), eq("Internal service authentication is required."));
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void onlyTargetsTheExplicitServiceEndpoints() {
        when(request.getRequestURI()).thenReturn("/api/products");

        org.assertj.core.api.Assertions.assertThat(filter.shouldNotFilter(request)).isTrue();

        when(request.getRequestURI()).thenReturn("/api/internal/chat/get-media");
        org.assertj.core.api.Assertions.assertThat(filter.shouldNotFilter(request)).isFalse();
    }

    @Test
    void rejectsShortOrPlaceholderInternalSecretsAtStartup() {
        for (String badSecret : List.of("", "too-short-secret",
                "smarttijara-internal-service-secret-at-least-32-chars-2026!",
                "please-change-me-internal-secret-32-bytes!!")) {
            GatewaySecurityProperties badProps = new GatewaySecurityProperties(
                    List.of("/api/auth/**"),
                    "X-Tenant-Id",
                    "X-Seller-Id",
                    "X-Request-Id",
                    new GatewaySecurityProperties.InternalApiProperties(HEADER, badSecret),
                    new GatewaySecurityProperties.JwtProperties("jwt-signing-secret", "smarttijara", "sellerId", "roles"),
                    new GatewaySecurityProperties.CorsProperties(
                            10, Duration.ofMinutes(1), false,
                            List.of("GET"), List.of("Content-Type"), List.of("X-Request-Id"),
                            Duration.ofMinutes(1), List.of())
            );
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> new InternalServiceAuthenticationFilter(badProps, problemWriter)
            ).isInstanceOf(RuntimeException.class);
        }
    }
}
