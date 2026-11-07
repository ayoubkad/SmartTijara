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
        if (mediaMaxBytes < 1 || mediaMaxBytes > 8_000_000 || mediaMaxPixels < 1 || mediaMaxPixels > 40_000_000
                || mediaTimeoutSeconds < 1 || mediaTimeoutSeconds > 30 || mediaRetentionDays < 1 || mediaRetentionDays > 365
                || mediaAccessSeconds < 1 || mediaAccessSeconds > 900)
            throw new IllegalStateException("Invalid Instagram media limits");
        if (!enabled) return;
        if (clientId.isBlank() || clientSecret.isBlank() || webhookAppSecret.isBlank()
                || webhookVerifyToken.isBlank() || !apiVersion.matches("v[0-9]+\\.[0-9]+")) {
            throw new IllegalStateException("Enabled Instagram requires explicit credentials, webhook secrets and API version.");
        }
        try {
            if (Base64.getDecoder().decode(encryptionKey).length != 32) throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("INSTAGRAM_ENCRYPTION_KEY must encode 32 random bytes in Base64.");
        }
        validateUri(redirectUri, "/api/integrations/instagram/callback");
        validateUri(settingsUri, "/dashboard/settings");
        if (unifiedEnabled && (!metaAppId.matches("[0-9]+") || metaAppSecret.isBlank()
                || !unifiedConfigId.matches("[0-9]+") || !unifiedApiVersion.matches("v[0-9]+\\.[0-9]+")))
            throw new IllegalStateException("Unified Login requires explicit Meta app credentials, configuration ID and API version.");
    }

    static void validateUri(String raw, String path) {
        URI uri = URI.create(raw);
        boolean loopback = "localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || !path.equals(uri.getPath())
                || !("https".equals(uri.getScheme()) || (loopback && "http".equals(uri.getScheme())))) {
            throw new IllegalStateException("Instagram redirect/settings URI must be a fixed HTTPS URL (HTTP loopback allowed).");
        }
    }
}
