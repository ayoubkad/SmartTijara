package com.smarttijara.security;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.exception.ApiErrorCode;
import com.smarttijara.security.SellerPlanResolver.SellerPlan;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Slf4j
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private static final DateTimeFormatter HOUR_BUCKET_FORMATTER =
            DateTimeFormatter.ofPattern("yyyyMMddHH").withZone(ZoneOffset.UTC);

    private static final RedisScript<Long> INCR_WITH_EXPIRE_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('INCR', KEYS[1])
            if current == 1 then
                redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
            end
            return current
            """,
            Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final ApiProblemResponseWriter apiProblemResponseWriter;
    private final RateLimitProperties rateLimitProperties;
    private final SellerPlanResolver sellerPlanResolver;
    private final Clock clock;
    private final Counter rateLimitExceededCounter;
    private final Counter rateLimitBackendUnavailableCounter;

    public RateLimitFilter(StringRedisTemplate redisTemplate,
                           ApiProblemResponseWriter apiProblemResponseWriter,
                           RateLimitProperties rateLimitProperties,
                           SellerPlanResolver sellerPlanResolver,
                           Clock clock,
                           MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.apiProblemResponseWriter = apiProblemResponseWriter;
        this.rateLimitProperties = rateLimitProperties;
        this.sellerPlanResolver = sellerPlanResolver;
        this.clock = clock;
        this.rateLimitExceededCounter = Counter.builder("gateway.ratelimit.exceeded")
                .description("Number of requests rejected due to rate limit")
                .register(meterRegistry);
        this.rateLimitBackendUnavailableCounter = Counter.builder("gateway.ratelimit.backend_unavailable")
                .description("Number of requests rejected due to rate limit backend unavailability")
                .register(meterRegistry);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // Skip rate limiting for error and async dispatches to avoid interfering with 
        // Spring's error handling and response commitment logic.
        return request.getDispatcherType() == jakarta.servlet.DispatcherType.ERROR
                || request.getDispatcherType() == jakarta.servlet.DispatcherType.ASYNC;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        var authenticatedSeller = AuthenticatedSellerResolver.currentSeller();
        if (authenticatedSeller.isEmpty()) {
            filterChain.doFilter(request, response);
            return;
        }

        AuthenticatedSeller seller = authenticatedSeller.get();
        SellerPlan sellerPlan;
        try {
            sellerPlan = sellerPlanResolver.resolve(seller.sellerId());
        } catch (RuntimeException exception) {
            log.error("Rate-limit backend unavailable for seller={}", seller.sellerId(), exception);
            rateLimitBackendUnavailableCounter.increment();
            writeServiceUnavailable(request, response);
            return;
        }

        if (sellerPlan == SellerPlan.PRO) {
            response.setHeader("X-RateLimit-Plan", sellerPlan.name());
            filterChain.doFilter(request, response);
            return;
        }

        long limit = sellerPlanResolver.limitFor(sellerPlan);
        long retryAfter = secondsUntilNextHourBucket();
        String counterKey = "%s:%s:%s".formatted(
                rateLimitProperties.redis().counterKeyPrefix(),
                seller.sellerId(),
                HOUR_BUCKET_FORMATTER.format(clock.instant())
        );

        Long requestCount;
        try {
            requestCount = redisTemplate.execute(
                    INCR_WITH_EXPIRE_SCRIPT,
                    Collections.singletonList(counterKey),
                    String.valueOf(Math.max(retryAfter, rateLimitProperties.counterTtl().toSeconds()))
            );
        } catch (RuntimeException exception) {
            log.error("Failed to update rate-limit counter for seller={} key={}", seller.sellerId(), counterKey, exception);
            rateLimitBackendUnavailableCounter.increment();
            writeServiceUnavailable(request, response);
            return;
        }

        if (requestCount == null) {
            log.error("Redis returned null while incrementing rate-limit counter key={}", counterKey);
            rateLimitBackendUnavailableCounter.increment();
            writeServiceUnavailable(request, response);
            return;
        }

        long remaining = Math.max(limit - requestCount, 0);
        addHeaders(response, sellerPlan, limit, remaining, retryAfter);

        if (requestCount > limit) {
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            rateLimitExceededCounter.increment();
            apiProblemResponseWriter.write(
                    request,
                    response,
                    HttpStatus.TOO_MANY_REQUESTS,
                    ApiErrorCode.RATE_LIMIT_EXCEEDED,
                    "Rate limit exceeded for the current billing plan."
            );
            return;
        }

        filterChain.doFilter(request, response);
    }

    private long secondsUntilNextHourBucket() {
        ZonedDateTime now = ZonedDateTime.ofInstant(Instant.now(clock), ZoneOffset.UTC);
        ZonedDateTime nextBucket = now.truncatedTo(ChronoUnit.HOURS).plusHours(1);
        return ChronoUnit.SECONDS.between(now, nextBucket);
    }

    private void addHeaders(HttpServletResponse response,
                            SellerPlan sellerPlan,
                            long limit,
                            long remaining,
                            long retryAfterSeconds) {
        response.setHeader("X-RateLimit-Plan", sellerPlan.name());
        response.setHeader("X-RateLimit-Limit", String.valueOf(limit));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(remaining));
        response.setHeader("X-RateLimit-Reset", String.valueOf(retryAfterSeconds));
    }

    private void writeServiceUnavailable(HttpServletRequest request,
                                         HttpServletResponse response) throws IOException {
        apiProblemResponseWriter.write(
                request,
                response,
                HttpStatus.SERVICE_UNAVAILABLE,
                ApiErrorCode.RATE_LIMIT_BACKEND_UNAVAILABLE,
                "Rate-limit backend is unavailable. Please retry shortly."
        );
    }
}
