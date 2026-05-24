package com.smarttijara.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.config.GatewaySecurityProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

@Slf4j
@Component
public class TenantCorsConfigurationSource implements CorsConfigurationSource {

    private static final CorsConfiguration DENY_ALL = buildDenyAll();

    private final TenantCorsRepository tenantCorsRepository;
    private final GatewaySecurityProperties securityProperties;
    private final Cache<String, CorsConfiguration> corsCache;

    public TenantCorsConfigurationSource(TenantCorsRepository tenantCorsRepository,
                                         GatewaySecurityProperties securityProperties) {
        this.tenantCorsRepository = tenantCorsRepository;
        this.securityProperties = securityProperties;
        this.corsCache = Caffeine.newBuilder()
                .maximumSize(securityProperties.cors().cacheMaxSize())
                .expireAfterWrite(securityProperties.cors().cacheTtl())
                .build();
    }

    @Override
    public CorsConfiguration getCorsConfiguration(HttpServletRequest request) {
        String originHeader = request.getHeader("Origin");
        if (originHeader == null || originHeader.isBlank()) {
            return null;
        }

        String normalizedOrigin = OriginNormalizer.normalize(originHeader).orElse(null);
        if (normalizedOrigin == null) {
            log.warn("Blocked malformed CORS origin header={}", LogSanitizer.sanitize(originHeader));
            return DENY_ALL;
        }

        return corsCache.get(normalizedOrigin, this::loadForOrigin);
    }

    public void evict(String origin) {
        OriginNormalizer.normalize(origin).ifPresent(corsCache::invalidate);
    }

    public void evictTenant(UUID tenantId) {
        tenantCorsRepository.findAllOriginsByTenantId(tenantId).forEach(corsCache::invalidate);
    }

    public void evictAll() {
        corsCache.invalidateAll();
    }

    private CorsConfiguration loadForOrigin(String normalizedOrigin) {
        return tenantCorsRepository.findByOrigin(normalizedOrigin)
                .map(this::buildConfig)
                .orElseGet(() -> {
                    log.warn("Blocked unknown tenant origin={}", normalizedOrigin);
                    return DENY_ALL;
                });
    }

    private CorsConfiguration buildConfig(TenantCorsRepository.TenantOriginConfig tenantConfig) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.of(tenantConfig.origin()));
        config.setAllowedMethods(List.copyOf(securityProperties.cors().allowedMethods()));
        config.setAllowedHeaders(List.copyOf(securityProperties.cors().allowedHeaders()));
        config.setExposedHeaders(List.copyOf(securityProperties.cors().exposedHeaders()));
        config.setAllowCredentials(securityProperties.cors().allowCredentials());
        config.setMaxAge(securityProperties.cors().maxAge());
        return config;
    }

    private static CorsConfiguration buildDenyAll() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.of());
        config.setAllowedMethods(List.of("OPTIONS"));
        config.setMaxAge(60L);
        return config;
    }
}
