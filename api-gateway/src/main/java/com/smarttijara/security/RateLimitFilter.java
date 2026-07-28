package com.smarttijara.security;
 
import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.config.RateLimitProperties.TokenBucketProperties;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.exception.ApiErrorCode;
import com.smarttijara.security.SellerPlanResolver.SellerPlan;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import org.springframework.web.util.pattern.PathPattern.PathMatchInfo;
 
@Slf4j
@Component
public class RateLimitFilter extends OncePerRequestFilter {
 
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
    private static final String WEBHOOK_SECRET_HEADER = "X-Smarttijara-Webhook-Secret";
 
    private static final PathPatternParser PATH_PATTERN_PARSER = PathPatternParser.defaultInstance;
    private static final PathPattern WEBHOOK_TEMPLATE_PATTERN = PATH_PATTERN_PARSER.parse("/api/chat/webhook/{sellerId}");
 
    private final StringRedisTemplate redisTemplate;
    private final ApiProblemResponseWriter apiProblemResponseWriter;
    private final RateLimitProperties rateLimitProperties;
    private final EvolutionApiProperties evolutionApiProperties;
    private final SellerPlanResolver sellerPlanResolver;
    private final JwtUtils jwtUtils;
    private final Clock clock;
    private final Counter rateLimitExceededCounter;
    private final Counter rateLimitBackendUnavailableCounter;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();
    private final Cache<String, Boolean> provisionedSellerCache;
 
    public RateLimitFilter(StringRedisTemplate redisTemplate,
                           ApiProblemResponseWriter apiProblemResponseWriter,
                           RateLimitProperties rateLimitProperties,
                           EvolutionApiProperties evolutionApiProperties,
                           SellerPlanResolver sellerPlanResolver,
                           JwtUtils jwtUtils,
                           Clock clock,
                           MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.apiProblemResponseWriter = apiProblemResponseWriter;
        this.rateLimitProperties = rateLimitProperties;
        this.evolutionApiProperties = evolutionApiProperties;
        this.sellerPlanResolver = sellerPlanResolver;
        this.jwtUtils = jwtUtils;
        this.clock = clock;
        this.provisionedSellerCache = Caffeine.newBuilder()
                .maximumSize(10000)
                .expireAfterWrite(Duration.ofSeconds(15))
                .build();
        this.rateLimitExceededCounter = Counter.builder("gateway.ratelimit.exceeded")
                .description("Number of requests rejected due to rate limit")
                .register(meterRegistry);
        this.rateLimitBackendUnavailableCounter = Counter.builder("gateway.ratelimit.backend_unavailable")
                .description("Number of requests rejected due to rate limit backend unavailability")
                .register(meterRegistry);
    }
 
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // ── Master switch ────────────────────────────────────────────────────
        // When smarttijara.ratelimit.enabled=false the filter is a no-op:
        // it stays in the chain so SecurityConfig needs no change, but every
        // request passes through immediately.  Set enabled=true to re-activate.
        if (!rateLimitProperties.enabled()) {
            return true;
        }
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
        String path = request.getRequestURI();
 
        // 1. Webhook Protection & Token Bucket Flow
        PathContainer pathContainer = PathContainer.parsePath(path);
        PathMatchInfo matchInfo = WEBHOOK_TEMPLATE_PATTERN.matchAndExtract(pathContainer);
        if (matchInfo != null) {
            String sellerIdStr = matchInfo.getUriVariables().get("sellerId");
            if (StringUtils.hasText(sellerIdStr)) {
                UUID sellerId;
                try {
                    sellerId = UUID.fromString(sellerIdStr);
                } catch (IllegalArgumentException invalidSellerId) {
                    apiProblemResponseWriter.write(
                            request, response, HttpStatus.BAD_REQUEST,
                            ApiErrorCode.VALIDATION_ERROR, "Invalid sellerId format."
                    );
                    return;
                }
                // Pre-validate Evolution Webhook Secret header before any Redis checks
                String incomingSecret = request.getHeader(WEBHOOK_SECRET_HEADER);
                String expectedSecret = evolutionApiProperties.webhookSecret();
                if (!secretsMatch(incomingSecret, expectedSecret)) {
                    log.warn("Webhook request rejected: Missing or invalid secret for sellerId={}", sellerId);
                    apiProblemResponseWriter.write(
                            request, response,
                            HttpStatus.UNAUTHORIZED,
                            ApiErrorCode.AUTH_INVALID_TOKEN,
                            "Invalid or missing webhook secret."
                    );
                    return;
                }

                // Verify the seller is provisioned via local Caffeine cache to shield Redis under flood
                String sellerCacheKey = sellerId.toString();
                Boolean isProvisioned = provisionedSellerCache.getIfPresent(sellerCacheKey);
                if (isProvisioned == null) {
                    try {
                        isProvisioned = Boolean.TRUE.equals(redisTemplate.hasKey("smarttijara:wa:instance:" + sellerId));
                        provisionedSellerCache.put(sellerCacheKey, isProvisioned);
                    } catch (Exception e) {
                        log.error("Failed to check provisioning status in Redis, defaulting to false", e);
                        isProvisioned = false;
                    }
                }

                if (!isProvisioned) {
                    log.warn("Webhook rejected in rate-limiter — unknown sellerId={} (short-circuited)", sellerId);
                    apiProblemResponseWriter.write(
                            request, response,
                            HttpStatus.NOT_FOUND,
                            ApiErrorCode.SELLER_NOT_FOUND,
                            "Seller not found or WhatsApp instance not provisioned."
                    );
                    return;
                }
 
                // If secret is valid, use dedicated webhook token bucket (capacity: 1000, refill: 500)
                TokenBucketProperties webhookBucket = new TokenBucketProperties(1000, 500);
                String clientKey = rateLimitProperties.redis().bucketKeyPrefix() + ":webhook:" + sellerId;
                BucketResult result = evaluateBucket(request, response, clientKey, webhookBucket);
                if (result == null) {
                    return; // Fail closed / service unavailable already handled
                }
 
                addHeaders(response, webhookBucket.capacity(), result.remaining(), result.retryAfterSeconds());
 
                if (!result.allowed()) {
                    rateLimitExceededCounter.increment();
                    apiProblemResponseWriter.write(
                            request, response,
                            HttpStatus.TOO_MANY_REQUESTS,
                            ApiErrorCode.RATE_LIMIT_EXCEEDED,
                            "Rate limit exceeded for webhooks."
                    );
                    return;
                }
 
                filterChain.doFilter(request, response);
                return;
            }
        }
 
        // 2. Non-Webhook Paths
        AuthenticatedSeller seller = null;
        org.springframework.security.core.Authentication auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthenticatedSeller principalSeller) {
            seller = principalSeller;
        } else {
            String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (StringUtils.hasText(authHeader) && authHeader.startsWith("Bearer ")) {
                String token = authHeader.substring(7).trim();
                try {
                    seller = jwtUtils.decode(token);
                } catch (Exception e) {
                    // CRITICAL SRE Safeguard: If verification fails, do NOT increment anonymous bucket
                    // Bypass rate limiter completely and let JwtAuthFilter handle rejection
                    log.warn("JWT verification failed for request path={}, skipping rate limiter errorType={}",
                            LogSanitizer.sanitize(path), e.getClass().getSimpleName());
                    filterChain.doFilter(request, response);
                    return;
                }
            }
        }

        if (seller != null && seller.sellerId() != null) {
            // Valid authenticated seller, resolve dynamic plan limits
            UUID sellerId = seller.sellerId();
            SellerPlan plan = sellerPlanResolver.resolve(sellerId);
            TokenBucketProperties tenantBucket = resolveBucketProperties(plan);
            String clientKey = rateLimitProperties.redis().bucketKeyPrefix() + ":tenant:" + sellerId;

            BucketResult result = evaluateBucket(request, response, clientKey, tenantBucket);
            if (result == null) {
                return;
            }

            addHeaders(response, tenantBucket.capacity(), result.remaining(), result.retryAfterSeconds());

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
            return;
        }
 
        // 3. True Anonymous Requests (no JWT at all)
        TokenBucketProperties anonymousBucket = rateLimitProperties.anonymous();
        String clientIp = resolveClientIp(request);
        String clientKey = rateLimitProperties.redis().bucketKeyPrefix() + ":anonymous:" + clientIp;
 
        BucketResult result = evaluateBucket(request, response, clientKey, anonymousBucket);
        if (result == null) {
            return;
        }
 
        addHeaders(response, anonymousBucket.capacity(), result.remaining(), result.retryAfterSeconds());
 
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
 
    private BucketResult evaluateBucket(HttpServletRequest request,
                                        HttpServletResponse response,
                                        String clientKey,
                                        TokenBucketProperties bucket) {
        long nowEpochSecond = clock.instant().getEpochSecond();
        // The key in Redis is clientKey directly
        String tokensKey = clientKey;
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
            log.error("Rate-limit backend unavailable clientKey={}", LogSanitizer.sanitize(clientKey), exception);
            rateLimitBackendUnavailableCounter.increment();
            writeServiceUnavailable(request, response);
            return null;
        }
 
        if (scriptResult == null || scriptResult.size() < 3) {
            log.error("Redis token-bucket script returned null/empty clientKey={}", LogSanitizer.sanitize(clientKey));
            rateLimitBackendUnavailableCounter.increment();
            writeServiceUnavailable(request, response);
            return null;
        }
 
        boolean allowed = scriptResult.get(0) == 1L;
        long remaining = scriptResult.get(1);
        long capacity = scriptResult.get(2);
        long retryAfterSeconds = allowed
                ? 0
                : Math.max(1, (long) Math.ceil(1.0d / Math.max(bucket.refillRate(), 1)));
 
        return new BucketResult(allowed, remaining, retryAfterSeconds);
    }
 
    private TokenBucketProperties resolveBucketProperties(SellerPlan plan) {
        if (plan == null) {
            return rateLimitProperties.authenticated();
        }
        return switch (plan) {
            case FREE -> {
                long requestsPerHour = rateLimitProperties.free().requestsPerHour();
                long refillRate = Math.max(1, requestsPerHour / 3600);
                long capacity = Math.max(10, requestsPerHour / 100);
                yield new TokenBucketProperties(capacity, refillRate);
            }
            case STARTER -> {
                long requestsPerHour = rateLimitProperties.starter().requestsPerHour();
                long refillRate = Math.max(1, requestsPerHour / 3600);
                long capacity = Math.max(50, requestsPerHour / 100);
                yield new TokenBucketProperties(capacity, refillRate);
            }
            case PRO -> new TokenBucketProperties(1000, 100);
        };
    }
 
    private record BucketResult(boolean allowed, long remaining, long retryAfterSeconds) {}
 
    private boolean isExcludedPath(String path) {
        List<String> excluded = rateLimitProperties.excludedPaths();
        if (excluded == null || excluded.isEmpty()) {
            return false;
        }
        return excluded.stream().anyMatch(pattern -> pathMatcher.match(pattern, path));
    }
 
    private static String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank() && forwarded.length() <= 64) {
            String candidate = forwarded.split(",", 2)[0].trim();
            if (candidate.matches("[0-9a-fA-F:.]{1,45}")) {
                return candidate;
            }
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank() && realIp.length() <= 45
                && realIp.matches("[0-9a-fA-F:.]{1,45}")) {
            return realIp.trim();
        }
        return Optional.ofNullable(request.getRemoteAddr()).orElse(ANONYMOUS_KEY);
    }

    private static boolean secretsMatch(String suppliedSecret, String expectedSecret) {
        if (!StringUtils.hasText(suppliedSecret) || !StringUtils.hasText(expectedSecret)) {
            return false;
        }
        return MessageDigest.isEqual(
                expectedSecret.getBytes(StandardCharsets.UTF_8),
                suppliedSecret.trim().getBytes(StandardCharsets.UTF_8)
        );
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
