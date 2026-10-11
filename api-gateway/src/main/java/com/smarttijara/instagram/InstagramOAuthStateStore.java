package com.smarttijara.instagram;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class InstagramOAuthStateStore {
    private final StringRedisTemplate redis;
    private final SecureRandom random = new SecureRandom();
    public String issue(UUID sellerId, long revision) {
        byte[] bytes = new byte[32]; random.nextBytes(bytes);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        redis.opsForValue().set(key(state), sellerId + ":" + revision, Duration.ofMinutes(10));
        return state;
    }
    public Binding consume(String state, String browserCookie) {
        if (state == null || browserCookie == null || !state.matches("[A-Za-z0-9_-]{43}")
                || !MessageDigest.isEqual(state.getBytes(StandardCharsets.UTF_8), browserCookie.getBytes(StandardCharsets.UTF_8)))
            throw new InstagramApiClient.ConnectionFailure("invalid_state");
        String value = redis.opsForValue().getAndDelete(key(state));
        if (value == null) throw new InstagramApiClient.ConnectionFailure("invalid_state");
        try {
            String[] parts = value.split(":");
            return new Binding(UUID.fromString(parts[0]), Long.parseLong(parts[1]));
        } catch (RuntimeException e) { throw new InstagramApiClient.ConnectionFailure("invalid_state"); }
    }
    static String key(String state) {
        try { return "smarttijara:instagram:oauth:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(state.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException("OAuth state unavailable."); }
    }
    public record Binding(UUID sellerId, long revision) {}
}
