package com.smarttijara.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.config.RateLimitProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Resolves the billing plan for a given seller.
 * Uses a Caffeine local cache backed by Redis for distributed plan storage.
 */
@Slf4j
@Component
public class SellerPlanResolver {

    private final StringRedisTemplate redisTemplate;
    private final RateLimitProperties rateLimitProperties;
    private final SellerRepository sellerRepository;
    private final Cache<UUID, SellerPlan> sellerPlanCache;
    private final Counter negativeCacheHitCounter;
    private final Counter cacheMissCounter;
    private final Counter cacheHitCounter;

    public SellerPlanResolver(StringRedisTemplate redisTemplate,
                              RateLimitProperties rateLimitProperties,
                              SellerRepository sellerRepository,
                              MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.rateLimitProperties = rateLimitProperties;
        this.sellerRepository = sellerRepository;
        this.sellerPlanCache = Caffeine.newBuilder()
                .maximumSize(rateLimitProperties.planCacheMaxSize())
                .expireAfterWrite(rateLimitProperties.planCacheTtl())
                .build();
        this.negativeCacheHitCounter = meterRegistry.counter("smarttijara_plan_cache_negative_hits_total");
        this.cacheMissCounter = meterRegistry.counter("smarttijara_plan_cache_misses_total");
        this.cacheHitCounter = meterRegistry.counter("smarttijara_plan_cache_hits_total");
    }

    /**
     * Returns the current plan for the seller.
     * Queries Redis first (key plan:{sellerId}, TTL 60s), falling back to database,
     * and defaulting to FREE if Redis is completely unavailable.
     */
    public SellerPlan resolve(UUID sellerId) {
        if (sellerId == null) {
            return SellerPlan.FREE;
        }

        // 1. Check local Caffeine cache first (O(1) in-memory, no Redis/IO contention)
        SellerPlan cachedLocal = sellerPlanCache.getIfPresent(sellerId);
        if (cachedLocal != null) {
            return cachedLocal;
        }

        String redisKey = redisPlanKey(sellerId);
        try {
            SellerPlan redisPlan = fromRedis(redisTemplate.opsForValue().get(redisKey));
            if (redisPlan != null) {
                sellerPlanCache.put(sellerId, redisPlan);
                return redisPlan;
            }
        } catch (Exception e) {
            log.warn("Redis unavailable during plan resolution sellerId={}; applying FREE plan", sellerId);
            return SellerPlan.FREE;
        }

        // Caffeine performs the mapping atomically per seller key. This removes
        // striped-lock contention while preserving single-flight DB fallbacks.
        return sellerPlanCache.get(sellerId, ignored -> resolveCacheMiss(sellerId, redisKey));
    }

    private SellerPlan resolveCacheMiss(UUID sellerId, String redisKey) {
        try {
            SellerPlan redisPlan = fromRedis(redisTemplate.opsForValue().get(redisKey));
            if (redisPlan != null) {
                return redisPlan;
            }
        } catch (Exception exception) {
            log.warn("Redis unavailable during plan resolution cache-miss sellerId={}; applying FREE plan", sellerId);
            return SellerPlan.FREE;
        }

        cacheMissCounter.increment();
        try {
            SellerPlan plan = sellerRepository.findPlanById(sellerId).orElse(null);
            if (plan == null) {
                negativeCacheHitCounter.increment();
                writeRedisPlan(redisKey, "NOT_FOUND", Duration.ofSeconds(30), sellerId);
                return SellerPlan.FREE;
            }
            writeRedisPlan(redisKey, plan.name(), rateLimitProperties.planCacheTtl(), sellerId);
            return plan;
        } catch (Exception exception) {
            log.warn("Database unavailable during plan resolution sellerId={}; applying FREE plan", sellerId);
            return SellerPlan.FREE;
        }
    }

    public void evict(UUID sellerId) {
        sellerPlanCache.invalidate(sellerId);
        try {
            redisTemplate.delete(redisPlanKey(sellerId));
        } catch (Exception e) {
            log.warn("Failed to delete plan key from Redis for sellerId={}", sellerId, e);
        }
    }

    public long limitFor(SellerPlan sellerPlan) {
        return switch (sellerPlan) {
            case FREE -> rateLimitProperties.free().requestsPerHour();
            case STARTER -> rateLimitProperties.starter().requestsPerHour();
            case PRO -> Long.MAX_VALUE;
        };
    }

    @org.springframework.transaction.annotation.Transactional
    public void updatePlan(UUID sellerId, SellerPlan plan) {
        if (sellerRepository.updatePlanIfExists(sellerId, plan) == 0) {
            return;
        }
        afterCommit(() -> evict(sellerId));
        log.info("seller_plan_updated sellerId={} plan={}", sellerId, plan);
    }

    private SellerPlan fromRedis(String cachedPlan) {
        if (!StringUtils.hasText(cachedPlan)) {
            return null;
        }
        if ("NOT_FOUND".equals(cachedPlan)) {
            negativeCacheHitCounter.increment();
            return SellerPlan.FREE;
        }
        cacheHitCounter.increment();
        return SellerPlan.from(cachedPlan);
    }

    private void writeRedisPlan(String redisKey, String value, Duration ttl, UUID sellerId) {
        try {
            redisTemplate.opsForValue().set(redisKey, value, ttl);
        } catch (Exception exception) {
            log.warn("Failed to write plan cache sellerId={}", sellerId);
        }
    }

    private String redisPlanKey(UUID sellerId) {
        return rateLimitProperties.redis().planKeyPrefix() + ":" + sellerId;
    }

    private static void afterCommit(Runnable action) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        org.springframework.transaction.support.TransactionSynchronizationManager
                .registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        action.run();
                    }
                });
    }

    public enum SellerPlan {
        FREE,
        STARTER,
        PRO;

        private static SellerPlan from(String rawPlan) {
            try {
                return SellerPlan.valueOf(rawPlan.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException exception) {
                org.slf4j.LoggerFactory.getLogger(SellerPlanResolver.class)
                        .warn("Unknown seller plan '{}', defaulting to FREE", rawPlan);
                return FREE;
            }
        }
    }
}
