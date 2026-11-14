package com.smarttijara.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class RateLimitFilterTest {
    private final UUID sellerId = UUID.randomUUID();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final JwtUtils jwt = mock(JwtUtils.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private RateLimitFilter filter;
    private final List<String> keys = new ArrayList<>();
    private final List<List<String>> arguments = new ArrayList<>();
    private List<Long> result = List.of(1L, 4L, 5L);

    @BeforeEach
    void setUp() {
        filter = RateLimitTestSupport.filter(redis, jwt, new RateLimitTestSupport.MutableClock(), meters);
        doAnswer(invocation -> {
            keys.add(((List<String>) invocation.getArgument(1)).getFirst());
            Object[] args = (Object[]) invocation.getRawArguments()[2];
            arguments.add(java.util.Arrays.stream(args).map(Object::toString).toList());
            return result;
        }).when(redis).execute(any(RedisScript.class), anyList(), any(Object[].class));
    }

    @AfterEach
    void cleanup() { SecurityContextHolder.clearContext(); meters.close(); }

    @ParameterizedTest
    @ValueSource(strings = {"/api/auth/whatsapp/reconnect", "/api/auth/whatsapp/disconnect",
            "/api/auth/whatsapp/onboarding/retry", "/api/whatsapp/onboarding/other-seller/retry"})
    void everyWhatsAppActionAliasUsesVerifiedSellerAndControlBudget(String path) throws Exception {
        assertThat(RateLimitTestSupport.request(filter, sellerId, "POST", path).getStatus()).isEqualTo(200);
        assertThat(keys).containsExactly(RateLimitTestSupport.PREFIX + ":whatsapp_control:" + sellerId);
        assertThat(arguments.getFirst().subList(0, 2)).containsExactly("5", "1");
        verifyNoInteractions(jwt);
    }

    @Test
    void dashboardAndHandshakeUseSeparateConfiguredBudgets() throws Exception {
        RateLimitTestSupport.request(filter, sellerId, "GET", "/api/auth/profile");
        RateLimitTestSupport.request(filter, sellerId, "GET", "/api/conversations/stream");
        assertThat(keys).containsExactly(RateLimitTestSupport.PREFIX + ":dashboard:" + sellerId,
                RateLimitTestSupport.PREFIX + ":sse:" + sellerId);
        assertThat(arguments.get(0).subList(0, 2)).containsExactly("25", "10");
        assertThat(arguments.get(1).subList(0, 2)).containsExactly("10", "1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/auth/whatsapp/onboarding", "/api/whatsapp/onboarding/synthetic-id",
            "/actuator/health/readiness", "/actuator/prometheus", "/api/internal/chat/send-reply"})
    void statusAndInternalReadsStayExempt(String path) throws Exception {
        assertThat(RateLimitTestSupport.request(filter, sellerId, "GET", path).getStatus()).isEqualTo(200);
        verifyNoInteractions(redis, jwt);
    }

    @Test
    void rejectedRequestsExposeRetryAfterAndBoundedPolicyMetric() throws Exception {
        result = List.of(0L, 0L, 25L);
        MockHttpServletResponse response = RateLimitTestSupport.request(filter, sellerId, "GET", "/api/products");
        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("1");
        assertThat(response.getHeader("X-RateLimit-Remaining")).isEqualTo("0");
        assertThat(response.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");
        assertThat(meters.get("gateway.ratelimit.exceeded").tag("policy", "dashboard").counter().count()).isEqualTo(1);
        assertThat(meters.getMeters()).allSatisfy(meter ->
                assertThat(meter.getId().getTags()).allSatisfy(tag -> assertThat(tag.getKey()).isEqualTo("policy")));
    }

    @Test
    void redisExceptionsAndMalformedScriptResultsFailClosed() throws Exception {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new IllegalStateException("synthetic failure"));
        MockHttpServletResponse failed = RateLimitTestSupport.request(filter, sellerId, "GET", "/api/products");
        assertThat(failed.getStatus()).isEqualTo(503);
        assertThat(failed.getContentAsString()).contains("RATE_LIMIT_BACKEND_UNAVAILABLE");
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(null);
        assertThat(RateLimitTestSupport.request(filter, sellerId, "GET", "/api/products").getStatus()).isEqualTo(503);
        assertThat(meters.get("gateway.ratelimit.backend_unavailable").tag("policy", "dashboard").counter().count()).isEqualTo(2);
    }

    @Test
    void anonymousRequestsRetainTheirIndependentIpBudget() throws Exception {
        RateLimitTestSupport.request(filter, null, "POST", "/api/auth/login");
        assertThat(keys.getFirst()).contains(":anonymous:");
        assertThat(arguments.getFirst().subList(0, 2)).containsExactly("10", "5");
    }

    @Test
    void malformedBearerAndSpoofedIpHeadersCannotBypassAnonymousRateLimit() throws Exception {
        when(jwt.decode("malformed-token")).thenThrow(new org.springframework.security.oauth2.jwt.JwtException("bad"));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr("198.51.100.7");
        request.addHeader("Authorization", "Bearer malformed-token");
        request.addHeader("X-Forwarded-For", "203.0.113.99, 198.51.100.7");
        request.addHeader("X-Real-IP", "203.0.113.88");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(200));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(keys).containsExactly(RateLimitTestSupport.PREFIX + ":anonymous:198.51.100.7");
        assertThat(arguments.getFirst().subList(0, 2)).containsExactly("10", "5");
    }

    @Test
    void webhookSecretIsCheckedBeforeRedisOrRateLimitConsumption() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/chat/webhook/" + sellerId);
        request.addHeader("X-Smarttijara-Webhook-Secret", "invalid-test-secret");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> { throw new AssertionError("must not dispatch webhook"); });
        assertThat(response.getStatus()).isEqualTo(401);
        verifyNoInteractions(redis, jwt);
    }
}
