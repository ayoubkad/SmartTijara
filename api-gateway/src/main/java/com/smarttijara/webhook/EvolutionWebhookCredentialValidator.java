package com.smarttijara.webhook;

import com.smarttijara.config.EvolutionApiProperties;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
@RequiredArgsConstructor
public class EvolutionWebhookCredentialValidator {

    public static final String WEBHOOK_SECRET_HEADER = "X-Smarttijara-Webhook-Secret";

    /**
     * Optional query secret so the webhook URL can carry {@code EVOLUTION_WEBHOOK_SECRET} without Evolution custom headers
     * (append {@code ?webhook_secret=} to the webhook URL — use URL-encoding for special characters).
     */
    public static final String WEBHOOK_SECRET_QUERY_PARAM = "webhook_secret";

    private static final String BEARER_PREFIX = "Bearer ";

    private final EvolutionApiProperties evolutionProperties;
    private String normalizedApiKey;
    private String normalizedWebhookSecret;
    private JwtDecoder evolutionWebhookJwtDecoder;

    @PostConstruct
    void initJwtDecoder() {
        normalizedApiKey = evolutionProperties.apiKey().strip();
        normalizedWebhookSecret = evolutionProperties.webhookSecret().strip();
        SecretKey key = new SecretKeySpec(
                normalizedWebhookSecret.getBytes(StandardCharsets.UTF_8),
                "HmacSHA256");
        evolutionWebhookJwtDecoder = NimbusJwtDecoder.withSecretKey(key)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
    }

    /**
     * Accepts Evolution API webhook auth when either:
     * <ul>
     *     <li>{@code apikey} in JSON body or {@code apikey}/{@code x-api-key} HTTP headers match {@code EVOLUTION_API_KEY}
     *     (configured values are trimmed; avoids newline mismatches from {@code .env})</li>
     *     <li>{@link #WEBHOOK_SECRET_HEADER} equals {@code EVOLUTION_WEBHOOK_SECRET}</li>
     *     <li>Query parameter {@link #WEBHOOK_SECRET_QUERY_PARAM} equals {@code EVOLUTION_WEBHOOK_SECRET}</li>
     *     <li>{@code Authorization: Bearer} JWT signed with HS256 using the same secret as Evolution webhook {@code jwt_key}
     *     (typically set {@code jwt_key} to the same value as {@code EVOLUTION_WEBHOOK_SECRET}),
     *     or Bearer token equal to {@code EVOLUTION_WEBHOOK_SECRET} (plain secret, if not a valid JWT)</li>
     * </ul>
     */
    public boolean validate(HttpServletRequest request, EvolutionWebhookPayload payload) {
        if (matchesApiKey(resolveApiKey(payload, request))) {
            return true;
        }
        if (matchesWebhookSecret(request.getParameter(WEBHOOK_SECRET_QUERY_PARAM))) {
            return true;
        }
        if (matchesWebhookSecret(request.getHeader(WEBHOOK_SECRET_HEADER))) {
            return true;
        }
        return validateEvolutionBearerCredential(request.getHeader(HttpHeaders.AUTHORIZATION));
    }

    private String resolveApiKey(EvolutionWebhookPayload payload, HttpServletRequest request) {
        String fromPayload = stripIfHasText(payload != null ? payload.apiKey() : null);
        if (fromPayload != null) {
            return fromPayload;
        }
        String fromApiKeyHeader = stripIfHasText(request.getHeader("apikey"));
        if (fromApiKeyHeader != null) {
            return fromApiKeyHeader;
        }
        String fromGenericHeader = stripIfHasText(request.getHeader("x-api-key"));
        if (fromGenericHeader != null) {
            return fromGenericHeader;
        }
        return null;
    }

    private boolean matchesApiKey(String supplied) {
        String normalized = stripIfHasText(supplied);
        if (normalized == null) {
            return false;
        }
        return constantTimeEquals(normalizedApiKey, normalized);
    }

    private boolean matchesWebhookSecret(String raw) {
        String normalized = stripIfHasText(raw);
        if (normalized == null) {
            return false;
        }
        return constantTimeEquals(normalizedWebhookSecret, normalized);
    }

    private boolean validateEvolutionBearerCredential(String authorization) {
        if (!StringUtils.hasText(authorization)
                || !authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return false;
        }
        String token = authorization.substring(BEARER_PREFIX.length()).trim();
        if (!StringUtils.hasText(token)) {
            return false;
        }
        try {
            Jwt jwt = evolutionWebhookJwtDecoder.decode(token);
            if (!Objects.equals(jwt.getClaimAsString("app"), "evolution")) {
                return false;
            }
            return Objects.equals(jwt.getClaimAsString("action"), "webhook");
        } catch (JwtException | IllegalArgumentException ignored) {
            return matchesWebhookSecret(token);
        }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static String stripIfHasText(String value) {
        return StringUtils.hasText(value) ? value.strip() : null;
    }
}
