package com.smarttijara.security;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.config.RateLimitProperties.TokenBucketProperties;
import com.smarttijara.exception.ApiErrorCode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

@Slf4j
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    /**
     * Atomic Redis Token-Bucket script.
     *
     * KEYS[1] — bucket token count
     * KEYS[2] — last refill timestamp (epoch seconds)
     * ARGV[1] — capacity (max tokens)
     * ARGV[2] — refill rate (tokens/second)
     * ARGV[3] — tokens requested (always 1)
     * ARGV[4] — current epoch second
     * ARGV[5] — bucket TTL seconds
     *
     * Returns {allowed(0|1), remainingTokens, capacity}
     */
    private static final RedisScript<List> TOKEN_BUCKET_SCRIPT = new DefaultRedisScript<>(
            """
            local tokens_key   = KEYS[1]
            local ts_key       = KEYS[2]
            local capacity     = tonumber(ARGV[1])
            local rate         = tonumber(ARGV[2])
            local requested    = tonumber(ARGV[3])
            local now          = tonumber(ARGV[4])
            local ttl          = tonumber(ARGV[5])

            local tokens       = tonumber(redis.call('GET', tokens_key) or capacity)
            local last_refill  = tonumber(redis.call('GET', ts_key) or now)

            local elapsed = math.max(0, now - last_refill)
            tokens = math.min(capacity, tokens + elapsed * rate)

            local allowed = 0
            if tokens >= requested then
                tokens = tokens - requested
                allowed = 1
            end

            redis.call('SET', tokens_key, tokens, 'EX', ttl)
            redis.call('SET', ts_key, now, 'EX', ttl)

            return {allowed, math.floor(tokens), capacity}
            """,
            List.class
    );

    private static final String ANONYMOUS_KEY = "anonymous";

    private final StringRedisTemplate redisTemplate;
    private final ApiProblemResponseWriter apiProblemResponseWriter;
    private final RateLimitProperties rateLimitProperties;
    private final Clock clock;
    private final Counter rateLimitExceededCounter;
    private final Counter rateLimitBackendUnavailableCounter;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public RateLimitFilter(StringRedisTemplate redisTemplate,
                           ApiProblemResponseWriter apiProblemResponseWriter,
                           RateLimitProperties rateLimitProperties,
                           Clock clock,
                           MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.apiProblemResponseWriter = apiProblemResponseWriter;
        this.rateLimitProperties = rateLimitProperties;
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
        if (request.getDispatcherType() == jakarta.servlet.DispatcherType.ERROR
                || request.getDispatcherType() == jakarta.servlet.DispatcherType.ASYNC) {
            return true;
        }
        return isExcludedPath(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        var authenticatedSeller = AuthenticatedSellerResolver.currentSeller();

        if (authenticatedSeller.isPresent()) {
            filterAuthenticated(request, response, filterChain, authenticatedSeller.get());
        } else {
            filterAnonymous(request, response, filterChain);
        }
    }

    // ── Authenticated path ──────────────────────────────────────────────────

    private void filterAuthenticated(HttpServletRequest request,
                                     HttpServletResponse response,
                                     FilterChain filterChain,
                                     AuthenticatedSeller seller) throws ServletException, IOException {
        TokenBucketProperties bucket = rateLimitProperties.authenticated();
        String clientKey = "seller:" + seller.sellerId();

        BucketResult result = evaluateBucket(request, response, clientKey, bucket);
        if (result == null) {
            // Backend unavailable — error response already written.
            return;
        }

        addHeaders(response, bucket.capacity(), result.remaining(), result.retryAfterSeconds());

        if (!result.allowed()) {
            rateLimitExceededCounter.increment();
            apiProblemResponseWriter.write(
                    request, response,
                    HttpStatus.TOO_MANY_REQUESTS,
                    ApiErrorCode.RATE_LIMIT_EXCEEDED,
                    "Rate limit exceeded for authenticated requests."
            );
            return;
        }

        filterChain.doFilter(request, response);
    }

    // ── Anonymous path ──────────────────────────────────────────────────────

    private void filterAnonymous(HttpServletRequest request,
                                 HttpServletResponse response,
                                 FilterChain filterChain) throws ServletException, IOException {
        TokenBucketProperties bucket = rateLimitProperties.anonymous();
        String clientIp = resolveClientIp(request);
        String clientKey = "anon:" + clientIp;

        BucketResult result = evaluateBucket(request, response, clientKey, bucket);
        if (result == null) {
            // Backend unavailable — error response already written.
            return;
        }

        addHeaders(response, bucket.capacity(), result.remaining(), result.retryAfterSeconds());

        if (!result.allowed()) {
            rateLimitExceededCounter.increment();
            apiProblemResponseWriter.write(
                    request, response,
                    HttpStatus.TOO_MANY_REQUESTS,
                    ApiErrorCode.RATE_LIMIT_EXCEEDED,
                    "Rate limit exceeded for anonymous requests."
            );
            return;
        }

        filterChain.doFilter(request, response);
    }

    // ── Token-bucket evaluation ─────────────────────────────────────────────

    /**
     * Evaluates the token bucket atomically in Redis.
     *
     * @return {@code null} if the Redis backend is unavailable (caller should
     *         fail-closed); otherwise the bucket result with allowed flag and
     *         remaining tokens.
     */
    private BucketResult evaluateBucket(HttpServletRequest request,
                                        HttpServletResponse response,
                                        String clientKey,
                                        TokenBucketProperties bucket) {
        long nowEpochSecond = clock.instant().getEpochSecond();
        String tokensKey = rateLimitProperties.redis().bucketKeyPrefix() + ":" + clientKey;
        String tsKey = tokensKey + ":ts";
        long bucketTtlSeconds = Math.max(rateLimitProperties.bucketTtl().toSeconds(), 60);

        List<Long> scriptResult;
        try {
            @SuppressWarnings("unchecked")
            List<Long> raw = (List<Long>) redisTemplate.execute(
                    TOKEN_BUCKET_SCRIPT,
                    List.of(tokensKey, tsKey),
                    String.valueOf(bucket.capacity()),
                    String.valueOf(bucket.refillRate()),
                    "1",
                    String.valueOf(nowEpochSecond),
                    String.valueOf(bucketTtlSeconds)
            );
            scriptResult = raw;
        } catch (RuntimeException exception) {
            log.error("Rate-limit backend unavailable clientKey={}", clientKey, exception);
            rateLimitBackendUnavailableCounter.increment();
            writeServiceUnavailable(request, response);
            return null;
        }

        if (scriptResult == null || scriptResult.size() < 3) {
            log.error("Redis token-bucket script returned null/empty clientKey={}", clientKey);
            rateLimitBackendUnavailableCounter.increment();
            writeServiceUnavailable(request, response);
            return null;
        }

        boolean allowed = scriptResult.get(0) == 1L;
        long remaining = scriptResult.get(1);
        long capacity = scriptResult.get(2);
        long retryAfterSeconds = (capacity - remaining) / Math.max(bucket.refillRate(), 1);

        return new BucketResult(allowed, remaining, retryAfterSeconds);
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private record BucketResult(boolean allowed, long remaining, long retryAfterSeconds) {}

    private boolean isExcludedPath(String path) {
        List<String> excluded = rateLimitProperties.excludedPaths();
        if (excluded == null || excluded.isEmpty()) {
            return false;
        }
        return excluded.stream().anyMatch(pattern -> pathMatcher.match(pattern, path));
    }

    /**
     * Best-effort client IP resolution respecting upstream proxy headers.
     */
    private static String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return Optional.ofNullable(request.getRemoteAddr()).orElse(ANONYMOUS_KEY);
    }

    private void addHeaders(HttpServletResponse response,
                            long limit,
                            long remaining,
                            long retryAfterSeconds) {
        response.setHeader("X-RateLimit-Limit", String.valueOf(limit));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(remaining));
        response.setHeader("X-RateLimit-Reset", String.valueOf(retryAfterSeconds));
        response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
    }

    private void writeServiceUnavailable(HttpServletRequest request,
                                         HttpServletResponse response) {
        if (response.isCommitted()) {
            return;
        }
        try {
            apiProblemResponseWriter.write(
                    request,
                    response,
                    HttpStatus.SERVICE_UNAVAILABLE,
                    ApiErrorCode.RATE_LIMIT_BACKEND_UNAVAILABLE,
                    "Rate-limit backend is unavailable. Please retry shortly."
            );
        } catch (IOException ioException) {
            log.error("Failed to write rate-limit backend-unavailable response", ioException);
        }
    }
}
