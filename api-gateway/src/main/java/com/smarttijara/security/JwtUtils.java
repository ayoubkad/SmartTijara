package com.smarttijara.security;

import com.smarttijara.config.GatewaySecurityProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
@RequiredArgsConstructor
public class JwtUtils {

    private static final Duration ACCESS_TOKEN_TTL = Duration.ofHours(12);

    private final JwtDecoder jwtDecoder;
    private final JwtEncoder jwtEncoder;
    private final GatewaySecurityProperties securityProperties;
    private final Clock clock;

    public String generateToken(UUID sellerId, String subject, Set<String> roles) {
        Instant issuedAt = Instant.now(clock);

        JwtClaimsSet.Builder claimsBuilder = JwtClaimsSet.builder()
                .issuer(securityProperties.jwt().issuer())
                .issuedAt(issuedAt)
                .expiresAt(issuedAt.plus(ACCESS_TOKEN_TTL))
                .subject(StringUtils.hasText(subject) ? subject.trim() : sellerId.toString())
                .claim(securityProperties.jwt().sellerIdClaim(), sellerId.toString());

        if (roles != null && !roles.isEmpty()) {
            claimsBuilder.claim(securityProperties.jwt().rolesClaim(), roles);
        }

        JwsHeader headers = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(headers, claimsBuilder.build())).getTokenValue();
    }

    public AuthenticatedSeller decode(String token) {
        Jwt jwt = jwtDecoder.decode(token);
        UUID sellerId = extractSellerId(jwt);
        return new AuthenticatedSeller(
                sellerId,
                StringUtils.hasText(jwt.getSubject()) ? jwt.getSubject() : sellerId.toString(),
                extractRoles(jwt)
        );
    }

    private UUID extractSellerId(Jwt jwt) {
        Object rawSellerId = jwt.getClaims().get(securityProperties.jwt().sellerIdClaim());
        if (!(rawSellerId instanceof String sellerId) || !StringUtils.hasText(sellerId)) {
            throw new JwtException("JWT is missing the seller identifier claim.");
        }

        try {
            return UUID.fromString(sellerId);
        } catch (IllegalArgumentException exception) {
            throw new JwtException("JWT seller identifier is not a valid UUID.", exception);
        }
    }

    private Set<String> extractRoles(Jwt jwt) {
        String rolesClaimName = securityProperties.jwt().rolesClaim();
        Object rawRoles = jwt.getClaims().get(rolesClaimName);

        return switch (rawRoles) {
            case null -> Set.of();
            case Collection<?> collection -> collection.stream()
                    .filter(Objects::nonNull)
                    .map(Object::toString)
                    .map(String::trim)
                    .filter(StringUtils::hasText)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            case String rawText -> Arrays.stream(rawText.split(","))
                    .map(String::trim)
                    .filter(StringUtils::hasText)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            default -> throw new JwtException("JWT roles claim has an unsupported format.");
        };
    }
}
