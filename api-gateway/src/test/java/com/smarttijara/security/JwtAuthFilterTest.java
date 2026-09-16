package com.smarttijara.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.smarttijara.config.GatewaySecurityProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JwtAuthFilterTest {

    private JwtAuthFilter filter;
    private HttpServletRequest request;
    private PublicRouteMatcher publicRouteMatcher;

    @BeforeEach
    void setUp() {
        JwtUtils jwtUtils = mock(JwtUtils.class);
        publicRouteMatcher = mock(PublicRouteMatcher.class);
        ApiProblemResponseWriter problemWriter = mock(ApiProblemResponseWriter.class);
        GatewaySecurityProperties securityProperties = new GatewaySecurityProperties(
                List.of("POST:/api/auth/login"),
                "X-Tenant-Id",
                "X-Seller-Id",
                "X-Request-Id",
                new GatewaySecurityProperties.InternalApiProperties("X-Internal-Secret", "secret"),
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

        filter = new JwtAuthFilter(
                jwtUtils,
                publicRouteMatcher,
                problemWriter,
                securityProperties,
                new SimpleMeterRegistry()
        );
        request = mock(HttpServletRequest.class);
    }

    @Test
    void shouldNotFilter_bypassesInternalOrdersEndpoint() {
        when(request.getRequestURI()).thenReturn("/api/internal/orders");
        when(request.getDispatcherType()).thenReturn(DispatcherType.REQUEST);

        assertThat(filter.shouldNotFilter(request)).isTrue();
    }

    @Test
    void shouldNotFilter_bypassesInternalChatEndpoints() {
        when(request.getRequestURI()).thenReturn("/api/internal/chat/send-reply");
        when(request.getDispatcherType()).thenReturn(DispatcherType.REQUEST);

        assertThat(filter.shouldNotFilter(request)).isTrue();
    }

    @Test
    void shouldNotFilter_bypassesNotifySellerEndpoint() {
        when(request.getRequestURI()).thenReturn("/api/webhook/notify-seller");
        when(request.getDispatcherType()).thenReturn(DispatcherType.REQUEST);

        assertThat(filter.shouldNotFilter(request)).isTrue();
    }

    @Test
    void shouldNotFilter_bypassesEvolutionWebhooks() {
        when(request.getRequestURI()).thenReturn("/api/chat/webhook/c4865f58-17cb-4fb8-a236-8eee3374adef");
        when(request.getDispatcherType()).thenReturn(DispatcherType.REQUEST);

        assertThat(filter.shouldNotFilter(request)).isTrue();
    }

    @Test
    void shouldNotFilter_delegatesToPublicRouteMatcherForOtherPaths() {
        when(request.getRequestURI()).thenReturn("/api/orders");
        when(request.getDispatcherType()).thenReturn(DispatcherType.REQUEST);
        when(publicRouteMatcher.matches(request)).thenReturn(false);

        assertThat(filter.shouldNotFilter(request)).isFalse();
    }
}
