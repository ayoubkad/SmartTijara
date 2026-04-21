package com.smarttijara.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.config.RateLimitProperties;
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

    public SellerPlanResolver(StringRedisTemplate redisTemplate,
                              RateLimitProperties rateLimitProperties,
                              SellerRepository sellerRepository) {
        this.redisTemplate = redisTemplate;
        this.rateLimitProperties = rateLimitProperties;
        this.sellerRepository = sellerRepository;
        this.sellerPlanCache = Caffeine.newBuilder()
                .maximumSize(rateLimitProperties.planCacheMaxSize())
                .expireAfterWrite(rateLimitProperties.planCacheTtl())
                .build();
    }

    /**
     * Returns the current plan for the seller.
     * Uses atomic Caffeine {@code get(key, loader)} to prevent thundering-herd on cache miss.
     */
    public SellerPlan resolve(UUID sellerId) {
        return sellerPlanCache.get(sellerId, this::resolveFromDb);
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

    private SellerPlan resolveFromDb(UUID sellerId) {
        String planKey = "%s:%s".formatted(rateLimitProperties.redis().planKeyPrefix(), sellerId);
        String rawPlan = redisTemplate.opsForValue().get(planKey);
        if (StringUtils.hasText(rawPlan)) {
            return SellerPlan.from(rawPlan);
        }
        return sellerRepository.findById(sellerId)
                .map(seller -> {
                    redisTemplate.opsForValue().set(
                            planKey,
                            seller.getPlan().name(),
                            rateLimitProperties.planCacheTtl()
                    );
                    return seller.getPlan();
                })
                .orElse(SellerPlan.FREE);
    }

    public void updatePlan(UUID sellerId, SellerPlan plan) {
        String planKey = "%s:%s".formatted(rateLimitProperties.redis().planKeyPrefix(), sellerId);
        sellerRepository.findById(sellerId)
                .ifPresent(seller -> {
                    seller.setPlan(plan);
                    sellerRepository.save(seller);
                });
        redisTemplate.opsForValue().set(planKey, plan.name(), rateLimitProperties.planCacheTtl());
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
