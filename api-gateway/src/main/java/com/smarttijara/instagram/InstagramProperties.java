package com.smarttijara.instagram;

import jakarta.annotation.PostConstruct;
import java.net.URI;
import java.util.Base64;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "smarttijara.instagram")
public class InstagramProperties {
    private boolean enabled;
    private boolean storiesEnabled;
    private String clientId = "";
    private String clientSecret = "";
    private String webhookAppSecret = "";
    private String webhookVerifyToken = "";
    private String encryptionKey = "";
    private String redirectUri = "";
    private String settingsUri = "http://localhost:3000/dashboard/settings";
    private String apiVersion = "";
    private boolean unifiedEnabled;
    private String metaAppId = "";
    private String metaAppSecret = "";
    private String unifiedConfigId = "";
    private String unifiedApiVersion = "";
    private boolean unifiedNonExpiringTokens;
    private boolean unifiedSourceRoutingVerified;
    private boolean mediaEnabled = true;
    private int mediaMaxBytes = 8_000_000;
    private long mediaMaxPixels = 40_000_000;
    private int mediaTimeoutSeconds = 15;
    private int mediaRetentionDays = 90;
    private int mediaAccessSeconds = 300;

    @PostConstruct
    public void validate() {
        validateMediaLimits();
        if (enabled) {
            validateEnabledConfiguration();
        }
    }

    private void validateEnabledConfiguration() {
        if (!hasRequiredOAuthEndpoints()) {
            throw new IllegalStateException(
                    "Enabled Instagram requires explicit credentials, webhook secrets and API version.");
        }
        validateEncryptionKey();
        validateUri(redirectUri, "/api/integrations/instagram/callback");
        validateUri(settingsUri, "/dashboard/settings");
        if (unifiedEnabled && !hasValidUnifiedCredentials()) {
            throw new IllegalStateException(
                    "Unified Login requires explicit Meta app credentials, configuration ID and API version.");
        }
    }

    private void validateMediaLimits() {
        if (!hasValidMediaSizeLimits() || !hasValidMediaTimeouts()) {
            throw new IllegalStateException("Invalid Instagram media limits");
        }
    }

    private boolean hasValidMediaSizeLimits() {
        return inPositiveRange(mediaMaxBytes, 8_000_000) && inPositiveRange(mediaMaxPixels, 40_000_000);
    }

    private boolean hasValidMediaTimeouts() {
        if (!inPositiveRange(mediaTimeoutSeconds, 30) || !inPositiveRange(mediaRetentionDays, 365)) {
            return false;
        }
        return inPositiveRange(mediaAccessSeconds, 900);
    }

    private static boolean inPositiveRange(long value, long max) {
        return value >= 1 && value <= max;
    }

    private boolean hasRequiredOAuthEndpoints() {
        if (clientId.isBlank() || clientSecret.isBlank()) return false;
        return hasValidWebhookSecrets() && apiVersion.matches("v[0-9]+\\.[0-9]+");
    }

    private boolean hasValidWebhookSecrets() {
        return !webhookAppSecret.isBlank() && !webhookVerifyToken.isBlank();
    }

    private void validateEncryptionKey() {
        try {
            if (Base64.getDecoder().decode(encryptionKey).length != 32) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("INSTAGRAM_ENCRYPTION_KEY must encode 32 random bytes in Base64.");
        }
    }

    private boolean hasValidUnifiedCredentials() {
        if (!metaAppId.matches("[0-9]+") || metaAppSecret.isBlank()) return false;
        return unifiedConfigId.matches("[0-9]+") && unifiedApiVersion.matches("v[0-9]+\\.[0-9]+");
    }

    static void validateUri(String raw, String path) {
        URI uri = URI.create(raw);
        if (!isAllowedCallbackUri(uri, path)) {
            throw new IllegalStateException(
                    "Instagram redirect/settings URI must be a fixed HTTPS URL (HTTP loopback allowed).");
        }
    }

    private static boolean isAllowedCallbackUri(URI uri, String path) {
        if (!hasCleanAuthorityAndNoMetadata(uri)) return false;
        if (!path.equals(uri.getPath())) return false;
        return isAllowedScheme(uri);
    }

    private static boolean hasCleanAuthorityAndNoMetadata(URI uri) {
        if (uri.getHost() == null || uri.getUserInfo() != null) return false;
        return uri.getQuery() == null && uri.getFragment() == null;
    }

    private static boolean isAllowedScheme(URI uri) {
        if ("https".equals(uri.getScheme())) return true;
        return isLoopbackHost(uri) && "http".equals(uri.getScheme());
    }

    private static boolean isLoopbackHost(URI uri) {
        return "localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
    }
}
