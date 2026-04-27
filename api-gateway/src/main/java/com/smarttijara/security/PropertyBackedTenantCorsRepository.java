package com.smarttijara.security;

import com.smarttijara.config.GatewaySecurityProperties;
import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class PropertyBackedTenantCorsRepository implements TenantCorsRepository {

    private final Map<String, TenantOriginConfig> originsByOrigin;
    private final boolean allowCredentials;

    public PropertyBackedTenantCorsRepository(GatewaySecurityProperties securityProperties) {
        this.allowCredentials = securityProperties.cors().allowCredentials();
        this.originsByOrigin = securityProperties.cors().staticOrigins().stream()
                .map(this::toConfig)
                .collect(Collectors.toUnmodifiableMap(
                        TenantOriginConfig::origin,
                        Function.identity(),
                        (left, right) -> {
                            throw new IllegalStateException(
                                    "Duplicate CORS origin configured: " + left.origin());
                        }
                ));
    }

    @PostConstruct
    void validateConfiguration() {
        if (originsByOrigin.isEmpty()) {
            // With allowCredentials=true and no origins, all browser requests fail.
            // This is a common misconfiguration footgun — surface it loudly.
            String message = "smarttijara.security.cors.static-origins is empty — "
                    + "no browser-based clients will be able to call the gateway. "
                    + "Configure at least one origin (e.g. https://app.smarttijara.com).";
            if (allowCredentials) {
                log.error("CORS MISCONFIGURED: {}", message);
            } else {
                log.warn("CORS not configured: {}", message);
            }
            return;
        }

        log.info("Loaded {} static CORS origin(s):", originsByOrigin.size());
        originsByOrigin.values().forEach(config ->
                log.info("  • {} → tenant {}", config.origin(), config.tenantId()));
    }

    @Override
    public Optional<TenantOriginConfig> findByOrigin(String origin) {
        return Optional.ofNullable(originsByOrigin.get(origin));
    }

    @Override
    public List<String> findAllOriginsByTenantId(UUID tenantId) {
        return originsByOrigin.values().stream()
                .filter(config -> config.tenantId().equals(tenantId))
                .map(TenantOriginConfig::origin)
                .toList();
    }

    private TenantOriginConfig toConfig(GatewaySecurityProperties.StaticOrigin staticOrigin) {
        String normalizedOrigin = OriginNormalizer.normalize(staticOrigin.origin())
                .orElseThrow(() -> new IllegalStateException(
                        "Invalid static CORS origin configured: " + staticOrigin.origin()
                        + " (must be http(s)://hostname[:port], no IP literals, no path)"));
        return new TenantOriginConfig(staticOrigin.tenantId(), normalizedOrigin);
    }
}
