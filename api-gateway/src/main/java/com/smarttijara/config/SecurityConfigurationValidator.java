package com.smarttijara.config;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/** Fail startup with safe messages before accepting internal service credentials. */
@Component
public final class SecurityConfigurationValidator {
    public SecurityConfigurationValidator(GatewaySecurityProperties properties, Environment environment) {
        validateSecret(properties.internalApi().secret(), "SMARTTIJARA_INTERNAL_API_SECRET");
        if (environment.acceptsProfiles(Profiles.of("prod", "production"))
                && !environment.getProperty("smarttijara.security.auth-cookie-secure", Boolean.class, true)) {
            throw new IllegalStateException("Secure authentication cookies are required in production.");
        }
    }

    static void validateSecret(String secret, String propertyName) {
        String lowered = secret == null ? "" : secret.toLowerCase(Locale.ROOT);
        if (secret == null || secret.isBlank() || secret.getBytes(StandardCharsets.UTF_8).length < 32
                || secret.chars().distinct().count() < 8
                || lowered.contains("change-me") || lowered.contains("changeme")
                || lowered.contains("change-in-prod") || lowered.startsWith("example-")
                || lowered.startsWith("default-") || lowered.startsWith("your-")
                || lowered.equals("smarttijara-internal-service-secret-at-least-32-chars-2026!")) {
            // Never include the rejected value in an exception or log.
            throw new IllegalStateException(propertyName + " must be an explicit, non-default secret of at least 32 bytes.");
        }
    }
}
