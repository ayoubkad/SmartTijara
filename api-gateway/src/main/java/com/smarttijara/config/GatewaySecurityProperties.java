package com.smarttijara.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "smarttijara.security")
public record GatewaySecurityProperties(
        @NotEmpty List<@NotBlank String> publicRoutes,
        @NotBlank String tenantHeaderName,
        @NotBlank String sellerHeaderName,
        @NotBlank String requestIdHeaderName,
        @Valid InternalApiProperties internalApi,
        @Valid JwtProperties jwt,
        @Valid CorsProperties cors
) {

    public record InternalApiProperties(
            @NotBlank String headerName,
            @NotBlank String secret
    ) {
    }

    public record JwtProperties(
            @NotBlank String secret,
            @NotBlank String issuer,
            @NotBlank String sellerIdClaim,
            @NotBlank String rolesClaim
    ) {
    }

    public record CorsProperties(
            @Positive long cacheMaxSize,
            @DurationMin(millis = 1) Duration cacheTtl,
            boolean allowCredentials,
            @NotEmpty List<@NotBlank String> allowedMethods,
            @NotEmpty List<@NotBlank String> allowedHeaders,
            @NotEmpty List<@NotBlank String> exposedHeaders,
            @DurationMin(millis = 1) Duration maxAge,
            @Valid List<StaticOrigin> staticOrigins
    ) {
    }

    public record StaticOrigin(
            UUID tenantId,
            @NotBlank String origin
    ) {
    }
}
