package com.smarttijara.security;

import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.exception.ApiErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPattern.PathMatchInfo;
import org.springframework.web.util.pattern.PathPatternParser;

@Slf4j
@Component
@RequiredArgsConstructor
public class EvolutionWebhookSecurityFilter extends OncePerRequestFilter {

    private static final String SIGNATURE_HEADER = "X-Evolution-Signature";
    private static final String TIMESTAMP_HEADER = "X-Evolution-Timestamp";
    private static final String INSTANCE_KEY_PREFIX = "smarttijara:wa:instance:";
    private static final String HMAC_ALGO = "HmacSHA256";
    private static final Duration MAX_REQUEST_AGE = Duration.ofMinutes(5);

    private static final PathPatternParser PATH_PATTERN_PARSER = PathPatternParser.defaultInstance;
    private static final PathPattern WEBHOOK_WILDCARD_PATTERN = PATH_PATTERN_PARSER.parse("/api/chat/webhook/*");
    private static final PathPattern WEBHOOK_TEMPLATE_PATTERN = PATH_PATTERN_PARSER.parse("/api/chat/webhook/{sellerId}");

    private final StringRedisTemplate redisTemplate;
    private final ApiProblemResponseWriter problemWriter;
    private final EvolutionApiProperties evolutionProperties;
    private final Clock clock;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        PathContainer path = PathContainer.parsePath(request.getRequestURI());
        return !WEBHOOK_WILDCARD_PATTERN.matches(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        // Validate path & extract sellerId
        PathContainer path = PathContainer.parsePath(request.getRequestURI());
        PathMatchInfo pathMatchInfo = WEBHOOK_TEMPLATE_PATTERN.matchAndExtract(path);
        if (pathMatchInfo == null) {
            problemWriter.write(request, response, HttpStatus.BAD_REQUEST,
                    ApiErrorCode.VALIDATION_ERROR, "Invalid webhook path.");
            return;
        }

        Map<String, String> uriVariables = pathMatchInfo.getUriVariables();
        UUID sellerId;
        try {
            sellerId = UUID.fromString(uriVariables.get("sellerId"));
        } catch (IllegalArgumentException e) {
            problemWriter.write(request, response, HttpStatus.BAD_REQUEST,
                    ApiErrorCode.VALIDATION_ERROR, "Invalid sellerId format.");
            return;
        }

        // Verify the seller is provisioned
        if (!Boolean.TRUE.equals(redisTemplate.hasKey(INSTANCE_KEY_PREFIX + sellerId))) {
            log.warn("Webhook rejected — unknown sellerId={} remoteAddr={}", sellerId, request.getRemoteAddr());
            problemWriter.write(request, response, HttpStatus.NOT_FOUND,
                    ApiErrorCode.SELLER_NOT_FOUND,
                    "Seller not found or WhatsApp instance not provisioned.");
            return;
        }

        // Replay protection: timestamp must be within 5 minutes
        String timestampHeader = request.getHeader(TIMESTAMP_HEADER);
        if (!StringUtils.hasText(timestampHeader)) {
            problemWriter.write(request, response, HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_INVALID_TOKEN, "Missing webhook timestamp.");
            return;
        }
        long requestEpoch;
        try {
            requestEpoch = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException e) {
            problemWriter.write(request, response, HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_INVALID_TOKEN, "Invalid webhook timestamp format.");
            return;
        }
        long now = clock.instant().getEpochSecond();
        if (Math.abs(now - requestEpoch) > MAX_REQUEST_AGE.toSeconds()) {
            log.warn("Webhook rejected — stale timestamp sellerId={} skewSeconds={}",
                    sellerId, now - requestEpoch);
            problemWriter.write(request, response, HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_INVALID_TOKEN, "Webhook timestamp outside acceptable window.");
            return;
        }

        // Validate signature
        String signatureHeader = request.getHeader(SIGNATURE_HEADER);
        if (!StringUtils.hasText(signatureHeader)) {
            problemWriter.write(request, response, HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_INVALID_TOKEN, "Missing webhook signature.");
            return;
        }

        // Cache body so the controller can re-read it
        ContentCachingRequestWrapper wrapped = new ContentCachingRequestWrapper(request);
        byte[] body = readAllBytes(wrapped.getInputStream());

        String expected;
        try {
            expected = computeHmac(timestampHeader.trim(), body, evolutionProperties.webhookSecret());
        } catch (Exception e) {
            log.error("Failed to compute webhook HMAC", e);
            problemWriter.write(request, response, HttpStatus.INTERNAL_SERVER_ERROR,
                    ApiErrorCode.INTERNAL_ERROR, "Cannot verify signature.");
            return;
        }

        if (!constantTimeEquals(expected, signatureHeader.trim())) {
            log.warn("Webhook rejected — invalid signature sellerId={} remoteAddr={}",
                    sellerId, request.getRemoteAddr());
            problemWriter.write(request, response, HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_INVALID_TOKEN, "Invalid webhook signature.");
            return;
        }

        filterChain.doFilter(wrapped, response);
    }

    private static String computeHmac(String timestamp, byte[] body, String secret) throws Exception {
        Mac mac = Mac.getInstance(HMAC_ALGO);
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGO));
        mac.update(timestamp.getBytes(StandardCharsets.UTF_8));
        mac.update((byte) '.');
        mac.update(body);
        return HexFormat.of().formatHex(mac.doFinal());
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static byte[] readAllBytes(InputStream input) throws IOException {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            input.transferTo(out);
            return out.toByteArray();
        }
    }
}
