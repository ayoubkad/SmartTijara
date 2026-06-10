package com.smarttijara.security;
 
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.config.RateLimitProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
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
    private final ReentrantLock[] locks;
    private final Counter negativeCacheHitCounter;
    private final Counter cacheMissCounter;
    private final Counter cacheHitCounter;
    private final io.micrometer.core.instrument.Timer lockWaitTimer;
 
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
        this.locks = new ReentrantLock[256];
        for (int i = 0; i < 256; i++) {
            this.locks[i] = new ReentrantLock();
        }
        this.negativeCacheHitCounter = meterRegistry.counter("smarttijara_plan_cache_negative_hits_total");
        this.cacheMissCounter = meterRegistry.counter("smarttijara_plan_cache_misses_total");
        this.cacheHitCounter = meterRegistry.counter("smarttijara_plan_cache_hits_total");
        this.lockWaitTimer = meterRegistry.timer("smarttijara_plan_lock_wait_seconds");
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

        String redisKey = "plan:" + sellerId;
        try {
            String cachedPlan = redisTemplate.opsForValue().get(redisKey);
            if (StringUtils.hasText(cachedPlan)) {
                if ("NOT_FOUND".equals(cachedPlan)) {
                    negativeCacheHitCounter.increment();
                    sellerPlanCache.put(sellerId, SellerPlan.FREE);
                    return SellerPlan.FREE;
                }
                cacheHitCounter.increment();
                SellerPlan plan = SellerPlan.from(cachedPlan);
                sellerPlanCache.put(sellerId, plan);
                return plan;
            }
        } catch (Exception e) {
            log.error("Redis completely unavailable during plan resolve check for sellerId={}, failing back to FREE", sellerId, e);
            return SellerPlan.FREE;
        }
 
        ReentrantLock lock = locks[sellerId.hashCode() & 0xFF];
        boolean acquired = false;
        long lockStart = System.nanoTime();
        try {
            acquired = lock.tryLock(5, java.util.concurrent.TimeUnit.SECONDS);
            if (!acquired) {
                log.warn("Rate limiting lock acquisition timeout (5s) for sellerId={} - falling back to direct DB lookup", sellerId);
                SellerPlan plan = fetchFromDbFallback(sellerId);
                sellerPlanCache.put(sellerId, plan);
                return plan;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Lock acquisition interrupted for sellerId={}, falling back to FREE", sellerId, e);
            return SellerPlan.FREE;
        }
 
        try {
            lockWaitTimer.record(System.nanoTime() - lockStart, java.util.concurrent.TimeUnit.NANOSECONDS);
 
            try {
                String cachedPlan = redisTemplate.opsForValue().get(redisKey);
                if (StringUtils.hasText(cachedPlan)) {
                    if ("NOT_FOUND".equals(cachedPlan)) {
                        negativeCacheHitCounter.increment();
                        sellerPlanCache.put(sellerId, SellerPlan.FREE);
                        return SellerPlan.FREE;
                    }
                    cacheHitCounter.increment();
                    SellerPlan plan = SellerPlan.from(cachedPlan);
                    sellerPlanCache.put(sellerId, plan);
                    return plan;
                }
            } catch (Exception e) {
                log.error("Redis completely unavailable during plan resolve check double-check for sellerId={}, failing back to FREE", sellerId, e);
                return SellerPlan.FREE;
            }
 
            cacheMissCounter.increment();
 
            SellerPlan plan = null;
            boolean found = false;
            try {
                var sellerOpt = sellerRepository.findById(sellerId);
                if (sellerOpt.isPresent()) {
                    plan = sellerOpt.get().getPlan();
                    found = true;
                }
            } catch (Exception e) {
                log.error("Database unavailable during plan resolve check for sellerId={}", sellerId, e);
                return SellerPlan.FREE;
            }
 
            if (!found) {
                try {
                    redisTemplate.opsForValue().set(redisKey, "NOT_FOUND", Duration.ofSeconds(30));
                } catch (Exception e) {
                    log.warn("Failed to write plan to Redis for sellerId={}", sellerId, e);
                }
                sellerPlanCache.put(sellerId, SellerPlan.FREE);
                return SellerPlan.FREE;
            } else {
                try {
                    redisTemplate.opsForValue().set(redisKey, plan.name(), Duration.ofSeconds(60));
                } catch (Exception e) {
                    log.warn("Failed to write plan to Redis for sellerId={}", sellerId, e);
                }
                sellerPlanCache.put(sellerId, plan);
                return plan;
            }
        } finally {
            if (acquired) {
                lock.unlock();
            }
        }
    }
 
    private SellerPlan fetchFromDbFallback(UUID sellerId) {
        try {
            return sellerRepository.findById(sellerId)
                    .map(Seller::getPlan)
                    .orElse(SellerPlan.FREE);
        } catch (Exception e) {
            log.error("Database unavailable during plan resolve fallback for sellerId={}", sellerId, e);
            return SellerPlan.FREE;
        }
    }
 
    public void evict(UUID sellerId) {
        sellerPlanCache.invalidate(sellerId);
    }
 
    public long limitFor(SellerPlan sellerPlan) {
        return switch (sellerPlan) {
            case FREE -> rateLimitProperties.free().requestsPerHour();
            case STARTER -> rateLimitProperties.starter().requestsPerHour();
            case PRO -> Long.MAX_VALUE;
        };
    }
 
    public void updatePlan(UUID sellerId, SellerPlan plan) {
        String planKey = "plan:" + sellerId;
        sellerRepository.findById(sellerId)
                .ifPresent(seller -> {
                    seller.setPlan(plan);
                    sellerRepository.save(seller);
                });
        try {
            redisTemplate.opsForValue().set(planKey, plan.name(), Duration.ofSeconds(60));
        } catch (Exception e) {
            log.warn("Failed to write updated plan to Redis for sellerId={}", sellerId, e);
        }
        sellerPlanCache.invalidate(sellerId);
        log.info("seller_plan_updated sellerId={} plan={}", sellerId, plan);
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
