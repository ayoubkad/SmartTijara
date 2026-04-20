package com.smarttijara.security;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TenantCorsRepository {

    Optional<TenantOriginConfig> findByOrigin(String origin);

    List<String> findAllOriginsByTenantId(UUID tenantId);

    record TenantOriginConfig(UUID tenantId, String origin) {
    }
}
