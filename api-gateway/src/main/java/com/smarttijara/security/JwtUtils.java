package com.smarttijara.security;

import com.smarttijara.config.GatewaySecurityProperties;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
@RequiredArgsConstructor
public class JwtUtils {

    private final JwtDecoder jwtDecoder;
    private final GatewaySecurityProperties securityProperties;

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
