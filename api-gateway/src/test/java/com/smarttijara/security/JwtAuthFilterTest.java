package com.smarttijara.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.config.GatewaySecurityProperties;
import com.smarttijara.exception.ApiErrorCode;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtException;

class JwtAuthFilterTest {

    private JwtAuthFilter filter;
    private HttpServletRequest request;
    private PublicRouteMatcher publicRouteMatcher;
    private JwtUtils jwtUtils;
    private ApiProblemResponseWriter problemWriter;

    @BeforeEach
    void setUp() {
        jwtUtils = mock(JwtUtils.class);
        publicRouteMatcher = mock(PublicRouteMatcher.class);
        problemWriter = mock(ApiProblemResponseWriter.class);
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

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void jwtCookieAuthenticatesTheSameSellerAsBearerToken() throws Exception {
        MockHttpServletRequest cookieRequest = new MockHttpServletRequest("GET", "/api/products");
        cookieRequest.setCookies(new Cookie("jwt", "smarttijara-token"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        AuthenticatedSeller seller = new AuthenticatedSeller(UUID.randomUUID(), "seller@example.com", Set.of("SELLER"));
        when(jwtUtils.decode("smarttijara-token")).thenReturn(seller);

        filter.doFilterInternal(cookieRequest, response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isSameAs(seller);
        assertThat(SecurityContextHolder.getContext().getAuthentication().getCredentials()).isNull();
        verify(chain).doFilter(cookieRequest, response);
        verify(problemWriter, never()).write(any(), any(), any(), any(), any());
    }

    @Test
    void sseStreamRejectsQueryStringAccessTokenWithoutCookieOrBearerHeader() throws Exception {
        MockHttpServletRequest sseRequest = new MockHttpServletRequest("GET", "/api/conversations/stream");
        sseRequest.setParameter("access_token", "query-leaked-token");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilterInternal(sseRequest, response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(jwtUtils, never()).decode(any());
        verify(chain, never()).doFilter(sseRequest, response);
        verify(problemWriter).write(eq(sseRequest), eq(response), eq(HttpStatus.UNAUTHORIZED),
                eq(ApiErrorCode.AUTH_REQUIRED), any());
    }

    @Test
    void explicitInvalidBearerDoesNotFallBackToValidCookie() throws Exception {
        MockHttpServletRequest cookieRequest = new MockHttpServletRequest("GET", "/api/products");
        cookieRequest.addHeader("Authorization", "Bearer invalid-token");
        cookieRequest.setCookies(new Cookie("jwt", "valid-cookie-token"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        when(jwtUtils.decode("invalid-token")).thenThrow(new JwtException("invalid"));

        filter.doFilterInternal(cookieRequest, response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(jwtUtils, never()).decode("valid-cookie-token");
        verify(chain, never()).doFilter(cookieRequest, response);
        verify(problemWriter).write(eq(cookieRequest), eq(response), eq(HttpStatus.UNAUTHORIZED),
                eq(ApiErrorCode.AUTH_INVALID_TOKEN), any());
    }

    @Test
    void cookieIdentityStillRejectsConflictingTenantHeader() throws Exception {
        MockHttpServletRequest cookieRequest = new MockHttpServletRequest("GET", "/api/products");
        cookieRequest.setCookies(new Cookie("jwt", "smarttijara-token"));
        cookieRequest.addHeader("X-Tenant-Id", UUID.randomUUID().toString());
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        when(jwtUtils.decode("smarttijara-token")).thenReturn(
                new AuthenticatedSeller(UUID.randomUUID(), "seller@example.com", Set.of("SELLER")));

        filter.doFilterInternal(cookieRequest, response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(chain, never()).doFilter(cookieRequest, response);
        verify(problemWriter).write(eq(cookieRequest), eq(response), eq(HttpStatus.FORBIDDEN),
                eq(ApiErrorCode.TENANT_HEADER_MISMATCH), any());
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

    @ParameterizedTest
    @ValueSource(strings = {"missing_credentials", "unsupported_scheme", "blank_bearer", "invalid_or_expired_token"})
    void unauthorizedDiagnosticsIdentifyReasonWithoutLoggingCredentials(String reason) throws Exception {
        String privateValue = "private-credential-test-marker";
        MockHttpServletRequest rejected = new MockHttpServletRequest("GET", "/api/conversations/counts");
        if ("unsupported_scheme".equals(reason)) rejected.addHeader("Authorization", "Basic " + privateValue);
        if ("blank_bearer".equals(reason)) rejected.addHeader("Authorization", "Bearer ");
        if ("invalid_or_expired_token".equals(reason)) {
            rejected.addHeader("Authorization", "Bearer " + privateValue);
            when(jwtUtils.decode(privateValue)).thenThrow(new JwtException(privateValue));
        }
        FilterChain chain = mock(FilterChain.class);
        Logger logger = (Logger) LoggerFactory.getLogger(JwtAuthFilter.class);
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        logger.addAppender(captured);
        try {
            filter.doFilterInternal(rejected, new MockHttpServletResponse(), chain);
            verify(chain, never()).doFilter(any(), any());
            assertThat(captured.list).hasSize(1);
            assertThat(captured.list.getFirst().getFormattedMessage())
                    .contains("status=401", "reason=" + reason, "path=/api/conversations/counts")
                    .doesNotContain(privateValue);
            assertThat(captured.list.getFirst().getThrowableProxy()).isNull();
        } finally {
            logger.detachAppender(captured);
            captured.stop();
        }
    }
}
