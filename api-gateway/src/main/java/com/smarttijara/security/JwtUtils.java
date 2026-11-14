package com.smarttijara.security;

import com.smarttijara.config.GatewaySecurityProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.lang.Nullable;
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
public class JwtUtils {

    private static final Duration ACCESS_TOKEN_TTL = Duration.ofHours(12);
    private static final Duration TOKEN_VERSION_TTL = Duration.ofDays(30);
    public static final String REVOKED_JTI_KEY_PREFIX = "smarttijara:auth:revoked-jti:";
    public static final String TOKEN_VERSION_KEY_PREFIX = "smarttijara:auth:token-version:";
    public static final String TOKEN_VERSION_CLAIM = "token_version";

    private final JwtDecoder jwtDecoder;
    private final JwtEncoder jwtEncoder;
    private final GatewaySecurityProperties securityProperties;
    private final Clock clock;
    @Nullable
    private final StringRedisTemplate redisTemplate;

    public JwtUtils(JwtDecoder jwtDecoder,
                    JwtEncoder jwtEncoder,
                    GatewaySecurityProperties securityProperties,
                    Clock clock) {
        this(jwtDecoder, jwtEncoder, securityProperties, clock, null);
    }

    @Autowired
    public JwtUtils(JwtDecoder jwtDecoder,
                    JwtEncoder jwtEncoder,
                    GatewaySecurityProperties securityProperties,
                    Clock clock,
                    @Nullable StringRedisTemplate redisTemplate) {
        this.jwtDecoder = jwtDecoder;
        this.jwtEncoder = jwtEncoder;
        this.securityProperties = securityProperties;
        this.clock = clock;
        this.redisTemplate = redisTemplate;
    }

    public String generateToken(UUID sellerId, String subject, Set<String> roles) {
        Instant issuedAt = Instant.now(clock);
        long tokenVersion = currentTokenVersion(sellerId);

        JwtClaimsSet.Builder claimsBuilder = JwtClaimsSet.builder()
                .id(UUID.randomUUID().toString())
                .issuer(securityProperties.jwt().issuer())
                .issuedAt(issuedAt)
                .expiresAt(issuedAt.plus(ACCESS_TOKEN_TTL))
                .subject(StringUtils.hasText(subject) ? subject.trim() : sellerId.toString())
                .claim(securityProperties.jwt().sellerIdClaim(), sellerId.toString())
                .claim(TOKEN_VERSION_CLAIM, tokenVersion);

        if (roles != null && !roles.isEmpty()) {
            claimsBuilder.claim(securityProperties.jwt().rolesClaim(), roles);
        }

        JwsHeader headers = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(headers, claimsBuilder.build())).getTokenValue();
    }

    public AuthenticatedSeller decode(String token) {
        Jwt jwt = jwtDecoder.decode(token);
        UUID sellerId = extractSellerId(jwt);
        verifyNotRevoked(jwt, token, sellerId);
        return new AuthenticatedSeller(
                sellerId,
                StringUtils.hasText(jwt.getSubject()) ? jwt.getSubject() : sellerId.toString(),
                extractRoles(jwt)
        );
    }

    /** Denylists a single JWT (by jti or token digest) in Redis for its remaining lifetime. */
    public void revokeToken(String rawToken) {
        if (!StringUtils.hasText(rawToken) || redisTemplate == null) {
            return;
        }
        try {
            String trimmed = rawToken.trim();
            Jwt jwt = jwtDecoder.decode(trimmed);
            Instant expiresAt = jwt.getExpiresAt();
            Duration remaining = expiresAt != null
                    ? Duration.between(Instant.now(clock), expiresAt)
                    : ACCESS_TOKEN_TTL;
            if (remaining.isNegative() || remaining.isZero()) {
                return;
            }
            ValueOperations<String, String> ops = redisTemplate.opsForValue();
            if (ops != null) {
                ops.set(REVOKED_JTI_KEY_PREFIX + resolveTokenRevocationId(jwt, trimmed), "1", remaining);
            }
        } catch (JwtException | IllegalArgumentException ignored) {
            // Invalid or already-expired tokens cannot authenticate anyway.
        }
    }

    /** Advances the seller's session epoch so all previously issued JWTs are immediately rejected. */
    public void revokeAllSellerTokens(UUID sellerId) {
        if (sellerId == null || redisTemplate == null) {
            return;
        }
        ValueOperations<String, String> ops = redisTemplate.opsForValue();
        if (ops != null) {
            String key = TOKEN_VERSION_KEY_PREFIX + sellerId;
            ops.increment(key);
            redisTemplate.expire(key, TOKEN_VERSION_TTL);
        }
    }

    private void verifyNotRevoked(Jwt jwt, String rawToken, UUID sellerId) {
        if (redisTemplate == null) {
            return;
        }
        ValueOperations<String, String> ops = redisTemplate.opsForValue();
        if (ops == null) {
            return;
        }
        String revocationId = resolveTokenRevocationId(jwt, rawToken);
        if ("1".equals(ops.get(REVOKED_JTI_KEY_PREFIX + revocationId))) {
            throw new JwtException("JWT has been revoked.");
        }
        long requiredVersion = parseLongOrZero(ops.get(TOKEN_VERSION_KEY_PREFIX + sellerId));
        if (requiredVersion > 0) {
            long tokenVersion = extractTokenVersion(jwt);
            if (tokenVersion < requiredVersion) {
                throw new JwtException("JWT session version has been superseded.");
            }
        }
    }

    private long currentTokenVersion(UUID sellerId) {
        if (sellerId == null || redisTemplate == null) {
            return 0L;
        }
        ValueOperations<String, String> ops = redisTemplate.opsForValue();
        if (ops == null) {
            return 0L;
        }
        return parseLongOrZero(ops.get(TOKEN_VERSION_KEY_PREFIX + sellerId));
    }

    private static long extractTokenVersion(Jwt jwt) {
        Object claim = jwt.getClaims().get(TOKEN_VERSION_CLAIM);
        if (claim instanceof Number number) {
            return number.longValue();
        }
        if (claim instanceof String text) {
            return parseLongOrZero(text);
        }
        return 0L;
    }

    private static long parseLongOrZero(String raw) {
        if (!StringUtils.hasText(raw)) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static String resolveTokenRevocationId(Jwt jwt, String rawToken) {
        String jti = jwt.getId();
        return StringUtils.hasText(jti) ? jti.trim() : sha256Hex(rawToken);
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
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
