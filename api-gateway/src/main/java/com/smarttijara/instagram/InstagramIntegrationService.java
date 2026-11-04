package com.smarttijara.instagram;

import com.smarttijara.conversation.InstagramMessagingGateway;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
@RequiredArgsConstructor
public class InstagramIntegrationService implements InstagramMessagingGateway {
    private final InstagramProperties properties;
    private final InstagramApiClient api;
    private final SellerIntegrationStore store;
    private final IntegrationTokenCipher cipher;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;
    private final org.springframework.context.ApplicationEventPublisher events;

    public View view(UUID sellerId) {
        var integration = store.seller(sellerId).orElse(null);
        if (integration != null && "CONNECTED".equals(integration.status()) && expired(integration)) {
            invalidate(integration, "TOKEN_EXPIRED"); integration = store.seller(sellerId).orElse(null);
        }
        return new View(properties.isEnabled(), integration == null ? "DISCONNECTED" : integration.status(),
                integration == null ? null : integration.id(), integration == null ? null : integration.accountId(),
                integration == null ? null : integration.username(), integration == null ? null : integration.accountType(),
                integration == null ? null : integration.expiresAt(), integration == null ? List.of() : integration.scopes(),
                properties.getApiVersion().isBlank() ? null : properties.getApiVersion(), properties.isStoriesEnabled());
    }
    public SellerIntegrationStore.Integration connect(InstagramOAuthStateStore.Binding binding, String code) {
        requireEnabled();
        var token = api.exchangeCode(code);
        var profile = InstagramApiClient.oauthStage("profile_lookup", () -> api.profile(token.value()));
        log.info("event=instagram_oauth_account provider=INSTAGRAM account_id={} username={} account_type={}",
                profile.accountId(), safeUsername(profile.username()), profile.accountType());
        var owner = store.account(profile.accountId()).orElse(null);
        if (owner != null && !owner.sellerId().equals(binding.sellerId())) throw new InstagramApiClient.ConnectionFailure("account_in_use");
        var old = store.seller(binding.sellerId()).orElse(null);
        if (old != null && !old.accountId().equals(profile.accountId())) throw new InstagramApiClient.ConnectionFailure("account_mismatch");
        api.verifyCapabilities(profile.accountId(), token.value());
        // Subscription failure leaves no partially connected credential record.
        InstagramApiClient.oauthStage("subscription", () -> { api.subscribe(profile.accountId(), token.value()); return null; });
        String context = binding.sellerId() + ":INSTAGRAM:" + profile.accountId();
        try {
            var saved = InstagramApiClient.oauthStage("persistence", () -> new TransactionTemplate(transactionManager).execute(tx -> store.save(
                    binding.sellerId(), binding.revision(), profile, cipher.encrypt(token.value(), context),
                    Instant.now(clock).plusSeconds(token.expiresIn()), InstagramApiClient.SCOPES)));
            // Both stored V1 scopes were tested with this fresh credential, never inferred from configuration.
            log.info("event=instagram_connected provider=INSTAGRAM seller_id={} integration_id={}", binding.sellerId(), saved.id());
            // This transaction has committed; initial metadata sync is independent of OAuth response latency.
            try { events.publishEvent(new InstagramConnected(saved.sellerId())); }
            catch (RuntimeException e) { log.warn("event=instagram_initial_import_dispatch_failed provider=INSTAGRAM integration_id={}", saved.id()); }
            return saved;
        } catch (DataIntegrityViolationException e) { throw new InstagramApiClient.ConnectionFailure("account_in_use"); }
    }
    public View disconnect(UUID sellerId) {
        var value = store.seller(sellerId).orElse(null);
        if (value == null) return view(sellerId);
        // Local disable is reliable. A remote revoke/unsubscribe endpoint is not assumed from Facebook Login APIs.
        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(ignored -> store.disconnect(sellerId));
        log.info("event=instagram_disconnected provider=INSTAGRAM seller_id={} integration_id={}", sellerId, value.id());
        return view(sellerId);
    }
    public SellerIntegrationStore.Integration requireConnected(UUID sellerId) {
        requireEnabled();
        var value = store.seller(sellerId).orElseThrow(() -> unavailable("INSTAGRAM_UNAVAILABLE"));
        if (!"CONNECTED".equals(value.status()) || value.ciphertext() == null) throw unavailable("INSTAGRAM_RECONNECT_REQUIRED");
        if (expired(value)) { invalidate(value, "TOKEN_EXPIRED"); throw unavailable("INSTAGRAM_RECONNECT_REQUIRED"); }
        return value;
    }
    public String accessToken(SellerIntegrationStore.Integration value) {
        try { return cipher.decrypt(value.ciphertext(), value.encryptionContext()); }
        catch (IllegalStateException e) {
            invalidate(value, "REAUTH_REQUIRED");
            throw unavailable("INSTAGRAM_RECONNECT_REQUIRED");
        }
    }
    public <T> T call(SellerIntegrationStore.Integration value, java.util.function.Function<String, T> action) {
        try { return action.apply(accessToken(value)); }
        catch (InstagramApiClient.RateLimited e) { throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "INSTAGRAM_RATE_LIMITED"); }
        catch (InstagramApiException e) {
            if (e.authorizationFailure()) { invalidate(value, e.connectionStatus()); throw unavailable("INSTAGRAM_RECONNECT_REQUIRED"); }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "INSTAGRAM_TEMPORARILY_UNAVAILABLE");
        }
    }
    @Override
    public String sendText(UUID sellerId, UUID integrationId, String recipientId, String text, Instant lastCustomerMessageAt) {
        var value = requireConnected(sellerId);
        if (!value.id().equals(integrationId) || recipientId == null || !recipientId.matches("[0-9]{1,80}"))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Instagram conversation is unavailable.");
        Instant now = Instant.now(clock);
        if (lastCustomerMessageAt == null || lastCustomerMessageAt.isAfter(now.plusSeconds(60))
                || !lastCustomerMessageAt.plus(Duration.ofHours(24)).isAfter(now)) throw unavailable("INSTAGRAM_REPLY_WINDOW_CLOSED");
        if (text == null || text.isBlank() || text.getBytes(StandardCharsets.UTF_8).length > 1000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INSTAGRAM_MESSAGE_TOO_LONG");
        // Sends are never retried automatically: a transport timeout can occur after Meta accepted the message.
        return call(value, token -> api.sendText(value.accountId(), recipientId, text, token));
    }

    @Override
    public String sendImage(UUID sellerId, UUID integrationId, String recipientId, String imageUrl, Instant lastCustomerMessageAt) {
        var value = requireConnected(sellerId);
        if (!value.id().equals(integrationId) || recipientId == null || !recipientId.matches("[0-9]{1,80}"))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Instagram conversation is unavailable.");
        Instant now = Instant.now(clock);
        if (lastCustomerMessageAt == null || lastCustomerMessageAt.isAfter(now.plusSeconds(60))
                || !lastCustomerMessageAt.plus(Duration.ofHours(24)).isAfter(now)) throw unavailable("INSTAGRAM_REPLY_WINDOW_CLOSED");
        if (imageUrl == null || imageUrl.length() > 8192 || !imageUrl.startsWith("https://"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INSTAGRAM_IMAGE_UNAVAILABLE");
        return call(value, token -> api.sendImage(value.accountId(), recipientId, imageUrl, token));
    }
    @Scheduled(cron = "${smarttijara.instagram.renewal-cron:0 0 */6 * * *}")
    public void renewTokens() {
        if (!properties.isEnabled()) return;
        for (var value : store.connected()) {
            if (expired(value)) { invalidate(value, "TOKEN_EXPIRED"); continue; }
            // Health reads detect external revocation within six hours; renewal only near expiry, >=24h old.
            try {
                String token = accessToken(value);
                api.profile(token);
                if (value.expiresAt().isBefore(Instant.now(clock).plus(Duration.ofDays(7)))
                        && value.updatedAt().isBefore(Instant.now(clock).minus(Duration.ofHours(24)))) {
                    var renewed = api.refresh(token, value.scopes());
                    store.renew(value, cipher.encrypt(renewed.value(), value.encryptionContext()), Instant.now(clock).plusSeconds(renewed.expiresIn()));
                }
            } catch (InstagramApiException e) {
                if (e.authorizationFailure()) invalidate(value, e.connectionStatus());
                else log.warn("event=instagram_health_failed provider=INSTAGRAM integration_id={}", value.id());
            } catch (RuntimeException e) { log.warn("event=instagram_health_failed provider=INSTAGRAM integration_id={}", value.id()); }
        }
    }
    private boolean expired(SellerIntegrationStore.Integration value) { return value.expiresAt() == null || !value.expiresAt().isAfter(Instant.now(clock)); }
    private static String safeUsername(String value) { return value != null && value.matches("[A-Za-z0-9_.]{1,80}") ? value : "[redacted]"; }
    private boolean invalidate(SellerIntegrationStore.Integration value, String status) {
        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        boolean changed = Boolean.TRUE.equals(tx.execute(ignored -> store.invalidate(value, status)));
        if (changed) log.info("event=instagram_status_changed provider=INSTAGRAM integration_id={} status={}", value.id(), status);
        return changed;
    }
    public void requireEnabled() { if (!properties.isEnabled()) throw unavailable("INSTAGRAM_NOT_CONFIGURED"); }
    private static ResponseStatusException unavailable(String reason) { return new ResponseStatusException(HttpStatus.CONFLICT, reason); }
    public record View(boolean enabled, String status, UUID integrationId, String accountId, String username,
                       String accountType, Instant tokenExpiresAt, List<String> scopes, String apiVersion, boolean storiesEnabled) {}
    public record InstagramConnected(UUID sellerId) {}
}
