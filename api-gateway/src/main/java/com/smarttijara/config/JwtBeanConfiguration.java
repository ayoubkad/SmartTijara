package com.smarttijara.config;

import java.nio.charset.StandardCharsets;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.util.Assert;

/**
 * JWT encoder/decoder beans extracted into their own configuration to break the
 * circular dependency: SecurityConfig → JwtAuthFilter → JwtUtils → JwtDecoder (was in SecurityConfig).
 */
@Configuration
public class JwtBeanConfiguration {

    private final GatewaySecurityProperties securityProperties;

    public JwtBeanConfiguration(GatewaySecurityProperties securityProperties) {
        this.securityProperties = securityProperties;
    }

    @Bean
    JwtDecoder jwtDecoder() {
        SecretKey secretKey = jwtSecretKey();
        NimbusJwtDecoder jwtDecoder = NimbusJwtDecoder.withSecretKey(secretKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        OAuth2TokenValidator<Jwt> validator = new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(securityProperties.jwt().issuer())
        );
        jwtDecoder.setJwtValidator(validator);
        return jwtDecoder;
    }

    @Bean
    JwtEncoder jwtEncoder() {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtSecretKey()));
    }

    private SecretKey jwtSecretKey() {
        String secret = securityProperties.jwt().secret();
        Assert.hasText(secret, "smarttijara.security.jwt.secret must be configured");

        // Reject obvious example/default values that may have leaked into deployment
        String lowered = secret.toLowerCase(java.util.Locale.ROOT);
        if (lowered.contains("change-me") || lowered.contains("example-jwt-secret")
                || lowered.equals("secret") || lowered.startsWith("default-")) {
            throw new IllegalStateException(
                    "smarttijara.security.jwt.secret looks like an example/default value. "
                    + "Generate a real secret, e.g. `openssl rand -base64 48`."
            );
        }

        byte[] secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        Assert.isTrue(secretBytes.length >= 32,
                "smarttijara.security.jwt.secret must contain at least 32 bytes for HS256");
        return new SecretKeySpec(secretBytes, "HmacSHA256");
    }
}
