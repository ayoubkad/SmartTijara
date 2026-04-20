package com.smarttijara.security;

import com.smarttijara.config.GatewaySecurityProperties;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class PropertyBackedTenantCorsRepository implements TenantCorsRepository {

    private final Map<String, TenantOriginConfig> originsByOrigin;

    public PropertyBackedTenantCorsRepository(GatewaySecurityProperties securityProperties) {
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
                        "Invalid static CORS origin configured: " + staticOrigin.origin()));
        return new TenantOriginConfig(staticOrigin.tenantId(), normalizedOrigin);
    }
}
