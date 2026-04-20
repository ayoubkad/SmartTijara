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
        byte[] secret = securityProperties.jwt().secret().getBytes(StandardCharsets.UTF_8);
        Assert.isTrue(secret.length >= 32,
                "smarttijara.security.jwt.secret must contain at least 32 bytes for HS256");
        return new SecretKeySpec(secret, "HmacSHA256");
    }
}
