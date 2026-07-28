package com.smarttijara.auth;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * A token-protected Redis lease so exactly one gateway replica runs the
 * expensive safety-net scan at a time.
 */
@Component
@RequiredArgsConstructor
public class WhatsAppHealthCheckRunLock {

    private static final String LOCK_KEY = "smarttijara:lock:whatsapp-healthcheck";
    private static final RedisScript<Long> RELEASE_IF_OWNER = new DefaultRedisScript<>(
            """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """,
            Long.class
    );

    private final StringRedisTemplate redisTemplate;

    /**
     * @return a unique lease token when this replica owns the run, otherwise empty.
     * @throws org.springframework.dao.DataAccessException when Redis is unavailable
     */
    public Optional<String> tryAcquire(Duration leaseDuration) {
        String token = UUID.randomUUID().toString();
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(LOCK_KEY, token, leaseDuration);
        return Boolean.TRUE.equals(acquired) ? Optional.of(token) : Optional.empty();
    }

    /** Releases only a lease still owned by this caller; an expired/reacquired lock is never deleted. */
    public void release(String token) {
        redisTemplate.execute(RELEASE_IF_OWNER, List.of(LOCK_KEY), token);
    }
}
