package com.smarttijara.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.config.RateLimitProperties.TokenBucketProperties;
import com.smarttijara.exception.ApiProblemFactory;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

final class RateLimitTestSupport {
    static final String PREFIX = "rate-limit-test:bucket";

    static RateLimitProperties properties() {
        return new RateLimitProperties(true,
                new RateLimitProperties.RedisProperties("rate-limit-test:plan", "rate-limit-test:counter", PREFIX),
                new RateLimitProperties.PlanProperties(1000), new RateLimitProperties.PlanProperties(5000),
                new TokenBucketProperties(25, 10), new TokenBucketProperties(10, 1),
                new TokenBucketProperties(5, 1), new TokenBucketProperties(10, 5),
                Duration.ofHours(1), Duration.ofMinutes(5), 10000, Duration.ofHours(2),
                List.of("/actuator/**", "/health", "/api/internal/**", "/api/webhook/notify-seller",
                        "/api/whatsapp/onboarding/*", "/api/auth/whatsapp/onboarding"));
    }

    static RateLimitFilter filter(StringRedisTemplate redis, JwtUtils jwt, Clock clock, MeterRegistry meters) {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        return new RateLimitFilter(redis, new ApiProblemResponseWriter(mapper, new ApiProblemFactory(clock)),
                properties(), new EvolutionApiProperties("http://localhost", "test-key", "test-webhook-secret",
                Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1)), jwt, clock, meters);
    }

    static MockHttpServletResponse request(RateLimitFilter filter, UUID sellerId, String method, String path) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        if (sellerId != null) {
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    new AuthenticatedSeller(sellerId, "synthetic@example.test", Set.of("SELLER")), null, List.of()));
        }
        try {
            filter.doFilter(request, response, (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(200));
            return response;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    static final class MutableClock extends Clock {
        private final AtomicReference<Instant> instant = new AtomicReference<>(Instant.parse("2026-10-02T13:00:00Z"));

        void advance(Duration elapsed) { instant.updateAndGet(now -> now.plus(elapsed)); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return instant.get(); }
    }
}
