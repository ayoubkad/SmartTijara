package com.smarttijara.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.smarttijara.config.GatewaySecurityProperties;
import com.smarttijara.config.JwtBeanConfiguration;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.util.ReflectionTestUtils;

class JwtUtilsRevocationTest {

    private JwtUtils jwtUtils;
    private Map<String, String> redisMap;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        GatewaySecurityProperties props = new GatewaySecurityProperties(
                List.of("POST:/api/auth/login"),
                "X-Tenant-Id",
                "X-Seller-Id",
                "X-Request-Id",
                new GatewaySecurityProperties.InternalApiProperties("X-SmartTijara-Internal-Secret",
                        "test-internal-service-secret-at-least-32-bytes"),
                new GatewaySecurityProperties.JwtProperties(
                        "unit-test-jwt-signing-secret-at-least-32-bytes-long",
                        "smarttijara",
                        "seller_id",
                        "roles"),
                new GatewaySecurityProperties.CorsProperties(
                        10, Duration.ofMinutes(1), false,
                        List.of("GET"), List.of("Content-Type"), List.of("X-Request-Id"),
                        Duration.ofMinutes(1), List.of())
        );
        JwtBeanConfiguration jwtConfig = new JwtBeanConfiguration(props);
        JwtDecoder decoder = ReflectionTestUtils.invokeMethod(jwtConfig, "jwtDecoder");
        JwtEncoder encoder = ReflectionTestUtils.invokeMethod(jwtConfig, "jwtEncoder");

        redisMap = new HashMap<>();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(ops);
        when(ops.get(anyString())).thenAnswer(inv -> redisMap.get(inv.getArgument(0)));
        doAnswer(inv -> {
            redisMap.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(ops).set(anyString(), anyString(), any(Duration.class));
        when(ops.increment(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            long next = Long.parseLong(redisMap.getOrDefault(key, "0")) + 1L;
            redisMap.put(key, Long.toString(next));
            return next;
        });

        Clock clock = Clock.fixed(Instant.now().truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC);
        jwtUtils = new JwtUtils(decoder, encoder, props, clock, redisTemplate);
    }

    @Test
    void logoutRevokesIndividualJwtJtiWithoutAffectingOtherSessions() {
        UUID sellerId = UUID.randomUUID();
        String tokenA = jwtUtils.generateToken(sellerId, "Merchant", Set.of("SELLER"));
        String tokenB = jwtUtils.generateToken(sellerId, "Merchant", Set.of("SELLER"));

        assertThat(jwtUtils.decode(tokenA).sellerId()).isEqualTo(sellerId);
        jwtUtils.revokeToken(tokenA);

        assertThatThrownBy(() -> jwtUtils.decode(tokenA))
                .isInstanceOf(JwtException.class)
                .hasMessageContaining("revoked");
        assertThat(jwtUtils.decode(tokenB).sellerId()).isEqualTo(sellerId);
    }

    @Test
    void revokeAllSellerTokensInvalidatesPreIssuedTokensAndAllowsFreshlyIssuedToken() {
        UUID sellerId = UUID.randomUUID();
        String preSeededToken = jwtUtils.generateToken(sellerId, "Attacker", Set.of("SELLER"));

        jwtUtils.revokeAllSellerTokens(sellerId);

        assertThatThrownBy(() -> jwtUtils.decode(preSeededToken))
                .isInstanceOf(JwtException.class)
                .hasMessageContaining("superseded");

        String legitimateToken = jwtUtils.generateToken(sellerId, "Google Owner", Set.of("SELLER"));
        assertThat(jwtUtils.decode(legitimateToken).sellerId()).isEqualTo(sellerId);
    }
}
