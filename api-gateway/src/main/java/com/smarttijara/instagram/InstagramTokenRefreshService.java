package com.smarttijara.instagram;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Slf4j(topic = "com.smarttijara.instagram.InstagramIntegrationService")
final class InstagramTokenRefreshService {
    private final InstagramIntegrationContext ctx;
    private final PlatformTransactionManager transactionManager;

    InstagramTokenRefreshService(InstagramIntegrationContext ctx, PlatformTransactionManager transactionManager) {
        this.ctx = ctx;
        this.transactionManager = transactionManager;
    }

    void renewTokens() {
        if (!ctx.properties().isEnabled()) return;
        for (var value : ctx.store().connected()) {
            renewSingleIntegration(value);
        }
    }

    private void renewSingleIntegration(SellerIntegrationStore.Integration value) {
        if (expired(value)) {
            invalidate(value, "TOKEN_EXPIRED");
            return;
        }
        // Health reads detect external revocation within six hours; renewal only near expiry, >=24h old.
        try {
            String token = accessToken(value);
            if (value.mode() == InstagramConnectionMode.UNIFIED_LOGIN) {
                refreshUnifiedIntegration(value, token);
                return;
            }
            refreshLegacyIntegration(value, token);
        } catch (RuntimeException e) {
            handleRenewalFailure(value, e);
        }
    }

    private void refreshUnifiedIntegration(SellerIntegrationStore.Integration value, String token) {
        var metadata = ctx.api().unifiedTokenMetadata(token);
        ctx.api().unifiedProfile(value.accountId(), token);
        if (metadata != null && hasUnifiedLifecycleChanged(value, metadata)) {
            ctx.store().updateUnifiedLifecycle(value, metadata);
        }
    }

    private static boolean hasUnifiedLifecycleChanged(
            SellerIntegrationStore.Integration value, InstagramApiClient.UnifiedToken metadata) {
        if (metadata.nonExpiring() != value.nonExpiring()) return true;
        return !Objects.equals(metadata.expiresAt(), value.expiresAt());
    }

    private void refreshLegacyIntegration(SellerIntegrationStore.Integration value, String token) {
        ctx.api().profile(token);
        Instant now = Instant.now(ctx.clock());
        boolean nearExpiry = value.expiresAt().isBefore(now.plus(Duration.ofDays(7)));
        boolean oldEnough = value.updatedAt().isBefore(now.minus(Duration.ofHours(24)));
        if (nearExpiry && oldEnough) {
            var renewed = ctx.api().refresh(token, value.scopes());
            ctx.store().renew(value, ctx.cipher().encrypt(renewed.value(), value.encryptionContext()),
                    now.plusSeconds(renewed.expiresIn()));
        }
    }

    private void handleRenewalFailure(SellerIntegrationStore.Integration value, RuntimeException failure) {
        if (failure instanceof InstagramApiClient.ConnectionFailure connection) {
            handleConnectionRenewalFailure(value, connection);
            return;
        }
        if (failure instanceof InstagramApiException apiError && apiError.authorizationFailure()) {
            invalidate(value, apiError.connectionStatus());
            return;
        }
        log.warn("event=instagram_health_failed provider=INSTAGRAM integration_id={}", value.id());
    }

    private void handleConnectionRenewalFailure(
            SellerIntegrationStore.Integration value, InstagramApiClient.ConnectionFailure failure) {
        if (value.mode() == InstagramConnectionMode.UNIFIED_LOGIN) {
            String reason = "token_expired".equals(failure.outcome()) ? "TOKEN_EXPIRED" : "PERMISSION_REVOKED";
            invalidate(value, reason);
        } else {
            log.warn("event=instagram_health_failed provider=INSTAGRAM integration_id={}", value.id());
        }
    }

    boolean expired(SellerIntegrationStore.Integration value) {
        if (value.nonExpiring()) return false;
        return value.expiresAt() == null || !value.expiresAt().isAfter(Instant.now(ctx.clock()));
    }

    String accessToken(SellerIntegrationStore.Integration value) {
        try {
            return ctx.cipher().decrypt(value.ciphertext(), value.encryptionContext());
        } catch (IllegalStateException e) {
            invalidate(value, "REAUTH_REQUIRED");
            throw new ResponseStatusException(HttpStatus.CONFLICT, "INSTAGRAM_RECONNECT_REQUIRED");
        }
    }

    <T> T call(SellerIntegrationStore.Integration value, Function<String, T> action) {
        try {
            return action.apply(accessToken(value));
        } catch (InstagramApiClient.RateLimited e) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "INSTAGRAM_RATE_LIMITED");
        } catch (InstagramApiException e) {
            if (e.authorizationFailure()) {
                invalidate(value, e.connectionStatus());
                throw new ResponseStatusException(HttpStatus.CONFLICT, "INSTAGRAM_RECONNECT_REQUIRED");
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "INSTAGRAM_TEMPORARILY_UNAVAILABLE");
        }
    }

    boolean invalidate(SellerIntegrationStore.Integration value, String status) {
        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        boolean changed = Boolean.TRUE.equals(tx.execute(ignored -> ctx.store().invalidate(value, status)));
        if (changed) {
            log.info("event=instagram_status_changed provider=INSTAGRAM integration_id={} status={}", value.id(), status);
        }
        return changed;
    }
}
