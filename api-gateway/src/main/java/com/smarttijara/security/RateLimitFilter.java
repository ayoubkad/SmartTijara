package com.smarttijara.security;
 
import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.config.RateLimitProperties.TokenBucketProperties;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.exception.ApiErrorCode;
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
import java.util.EnumMap;
import java.util.Map;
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
    private final JwtUtils jwtUtils;
    @org.springframework.lang.Nullable
    private final PublicRouteMatcher publicRouteMatcher;
    private final Clock clock;
    private final Map<Policy, Counter> rateLimitExceededCounters = new EnumMap<>(Policy.class);
    private final Map<Policy, Counter> rateLimitBackendUnavailableCounters = new EnumMap<>(Policy.class);
    private final AntPathMatcher pathMatcher = new AntPathMatcher();
    private final Cache<String, Boolean> provisionedSellerCache;
 
    public RateLimitFilter(StringRedisTemplate redisTemplate,
                           ApiProblemResponseWriter apiProblemResponseWriter,
                           RateLimitProperties rateLimitProperties,
                           EvolutionApiProperties evolutionApiProperties,
                           JwtUtils jwtUtils,
                           Clock clock,
                           MeterRegistry meterRegistry) {
        this(redisTemplate, apiProblemResponseWriter, rateLimitProperties, evolutionApiProperties,
                jwtUtils, null, clock, meterRegistry);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public RateLimitFilter(StringRedisTemplate redisTemplate,
                           ApiProblemResponseWriter apiProblemResponseWriter,
                           RateLimitProperties rateLimitProperties,
                           EvolutionApiProperties evolutionApiProperties,
                           JwtUtils jwtUtils,
                           @org.springframework.lang.Nullable PublicRouteMatcher publicRouteMatcher,
                           Clock clock,
                           MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.apiProblemResponseWriter = apiProblemResponseWriter;
        this.rateLimitProperties = rateLimitProperties;
        this.evolutionApiProperties = evolutionApiProperties;
        this.jwtUtils = jwtUtils;
        this.publicRouteMatcher = publicRouteMatcher;
        this.clock = clock;
        this.provisionedSellerCache = Caffeine.newBuilder()
                .maximumSize(10000)
                .expireAfterWrite(Duration.ofSeconds(15))
                .build();
        for (Policy policy : Policy.values()) {
            rateLimitExceededCounters.put(policy, Counter.builder("gateway.ratelimit.exceeded")
                    .description("Number of requests rejected due to rate limit")
                    .tag("policy", policy.label)
                    .register(meterRegistry));
            rateLimitBackendUnavailableCounters.put(policy, Counter.builder("gateway.ratelimit.backend_unavailable")
                    .description("Number of requests rejected due to rate limit backend unavailability")
                    .tag("policy", policy.label)
                    .register(meterRegistry));
        }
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
        // A broad custom onboarding exclusion must never exempt an action alias.
        return !isWhatsAppControl(request) && isExcludedPath(request.getRequestURI());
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
                BucketResult result = evaluateBucket(request, response, clientKey, webhookBucket, Policy.WEBHOOK);
                if (result == null) {
                    return; // Fail closed / service unavailable already handled
                }
 
                addHeaders(response, webhookBucket.capacity(), result.remaining(), result.retryAfterSeconds());
 
                if (!result.allowed()) {
                    recordRejection(request, Policy.WEBHOOK, result);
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
        boolean isPublicRoute = publicRouteMatcher != null && publicRouteMatcher.matches(request);
        org.springframework.security.core.Authentication auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (!isPublicRoute && auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof AuthenticatedSeller principalSeller) {
            seller = principalSeller;
        } else if (!isPublicRoute) {
            String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (StringUtils.hasText(authHeader) && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
                String token = authHeader.substring(7).trim();
                try {
                    seller = jwtUtils.decode(token);
                } catch (Exception e) {
                    // Protected routes run JwtAuthFilter before RateLimitFilter; never bypass
                    // rate limiting on unauthenticated/public routes when a malformed Bearer is sent.
                    log.debug("JWT verification failed in rate limiter path={} errorType={}, enforcing anonymous bucket",
                            LogSanitizer.sanitize(path), e.getClass().getSimpleName());
                }
            }
        }

        if (seller != null && seller.sellerId() != null) {
            UUID sellerId = seller.sellerId();
            Policy policy = authenticatedPolicy(request);
            TokenBucketProperties tenantBucket = switch (policy) {
                case SSE -> rateLimitProperties.sse();
                case WHATSAPP_CONTROL -> rateLimitProperties.whatsappControl();
                default -> rateLimitProperties.authenticated();
            };
            // Always key by the verified identity, never by client headers or a path sellerId.
            String clientKey = rateLimitProperties.redis().bucketKeyPrefix() + ":" + policy.label + ":" + sellerId;

            BucketResult result = evaluateBucket(request, response, clientKey, tenantBucket, policy);
            if (result == null) {
                return;
            }

            addHeaders(response, tenantBucket.capacity(), result.remaining(), result.retryAfterSeconds());

            if (!result.allowed()) {
                recordRejection(request, policy, result);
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
 
        BucketResult result = evaluateBucket(request, response, clientKey, anonymousBucket, Policy.ANONYMOUS);
        if (result == null) {
            return;
        }
 
        addHeaders(response, anonymousBucket.capacity(), result.remaining(), result.retryAfterSeconds());
 
        if (!result.allowed()) {
            recordRejection(request, Policy.ANONYMOUS, result);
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
                                        TokenBucketProperties bucket,
                                        Policy policy) {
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
            log.error("Rate-limit backend unavailable policy={} errorType={}", policy.label, exception.getClass().getSimpleName());
            rateLimitBackendUnavailableCounters.get(policy).increment();
            writeServiceUnavailable(request, response);
            return null;
        }
 
        if (scriptResult == null || scriptResult.size() < 3) {
            log.error("Redis token-bucket script returned null/empty policy={}", policy.label);
            rateLimitBackendUnavailableCounters.get(policy).increment();
            writeServiceUnavailable(request, response);
            return null;
        }
 
        boolean allowed = scriptResult.get(0) == 1L;
        long remaining = scriptResult.get(1);
        long retryAfterSeconds = allowed
                ? 0
                : Math.max(1, (long) Math.ceil(1.0d / Math.max(bucket.refillRate(), 1)));
 
        return new BucketResult(allowed, remaining, retryAfterSeconds);
    }
 
    private static Policy authenticatedPolicy(HttpServletRequest request) {
        if ("GET".equals(request.getMethod()) && "/api/conversations/stream".equals(request.getRequestURI())) {
            return Policy.SSE;
        }
        return isWhatsAppControl(request) ? Policy.WHATSAPP_CONTROL : Policy.DASHBOARD;
    }

    private static boolean isWhatsAppControl(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) {
            return false;
        }
        String path = request.getRequestURI();
        return "/api/auth/whatsapp/reconnect".equals(path)
                || "/api/auth/whatsapp/disconnect".equals(path)
                || "/api/auth/whatsapp/onboarding/retry".equals(path)
                || path.matches("/api/whatsapp/onboarding/[^/]+/retry");
    }

    private void recordRejection(HttpServletRequest request, Policy policy, BucketResult result) {
        rateLimitExceededCounters.get(policy).increment();
        log.info("Rate limit rejected policy={} method={} path={} remaining={} retryAfterSeconds={}",
                policy.label, LogSanitizer.sanitize(request.getMethod()), LogSanitizer.sanitize(request.getRequestURI()),
                result.remaining(), result.retryAfterSeconds());
    }

    private enum Policy {
        DASHBOARD("dashboard"), SSE("sse"), WHATSAPP_CONTROL("whatsapp_control"),
        ANONYMOUS("anonymous"), WEBHOOK("webhook");

        private final String label;

        Policy(String label) {
            this.label = label;
        }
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
        // Rely exclusively on request.getRemoteAddr() (updated by ForwardedHeaderFilter only when
        // behind a trusted reverse proxy). Directly trusting X-Forwarded-For[0] or X-Real-IP
        // lets anonymous callers spoof headers to evade per-IP limits and create unbounded Redis keys.
        String remoteAddr = request.getRemoteAddr();
        if (remoteAddr != null && !remoteAddr.isBlank() && remoteAddr.length() <= 45
                && remoteAddr.matches("[0-9a-fA-F:.]{1,45}")) {
            return remoteAddr.trim();
        }
        return ANONYMOUS_KEY;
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
