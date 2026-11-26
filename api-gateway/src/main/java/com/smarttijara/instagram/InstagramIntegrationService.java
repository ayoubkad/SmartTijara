package com.smarttijara.instagram;

import com.smarttijara.conversation.InstagramMessagingGateway;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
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
    private final ApplicationEventPublisher events;
    private InstagramCustomerProfileService avatarService;

    @Autowired(required = false)
    public void setAvatarService(InstagramCustomerProfileService avatarService) {
        this.avatarService = avatarService;
    }

    private InstagramIntegrationContext context() {
        return new InstagramIntegrationContext(properties, api, store, cipher, clock);
    }

    private InstagramTokenRefreshService tokenRefresh() {
        return new InstagramTokenRefreshService(context(), transactionManager);
    }

    private InstagramUnifiedOnboardingService unifiedOnboarding() {
        var ctx = context();
        return new InstagramUnifiedOnboardingService(
                ctx, transactionManager, events, new InstagramTokenRefreshService(ctx, transactionManager));
    }

    public View view(UUID sellerId) {
        var refresh = tokenRefresh();
        var integration = store.seller(sellerId).orElse(null);
        if (isConnectedAndExpired(integration, refresh)) {
            refresh.invalidate(integration, "TOKEN_EXPIRED");
            integration = store.seller(sellerId).orElse(null);
        }
        return buildView(integration);
    }

    private static boolean isConnectedAndExpired(
            SellerIntegrationStore.Integration integration, InstagramTokenRefreshService refresh) {
        return integration != null && "CONNECTED".equals(integration.status()) && refresh.expired(integration);
    }

    private View buildView(SellerIntegrationStore.Integration integration) {
        if (integration == null) {
            return new View(properties.isEnabled(), "DISCONNECTED", null, null, null, null, null, List.of(),
                    resolvedApiVersion(null), properties.isStoriesEnabled(), InstagramConnectionMode.INSTAGRAM_LOGIN,
                    properties.isUnifiedEnabled(), null);
        }
        return new View(properties.isEnabled(), integration.status(), integration.id(), integration.accountId(),
                integration.username(), integration.accountType(), integration.expiresAt(), integration.scopes(),
                resolvedApiVersion(integration), properties.isStoriesEnabled(), integration.mode(),
                properties.isUnifiedEnabled(), unifiedOnboarding().migrationView(integration));
    }

    private String resolvedApiVersion(SellerIntegrationStore.Integration integration) {
        if (integration != null && integration.mode() == InstagramConnectionMode.UNIFIED_LOGIN) {
            return properties.getUnifiedApiVersion();
        }
        return properties.getApiVersion().isBlank() ? null : properties.getApiVersion();
    }

    public SellerIntegrationStore.Integration connect(InstagramOAuthStateStore.Binding binding, String code) {
        requireEnabled();
        if (binding.mode() == InstagramConnectionMode.UNIFIED_LOGIN) {
            requireUnifiedEnabled();
            return unifiedOnboarding().connectUnified(binding, code);
        }
        if (store.seller(binding.sellerId()).map(v -> v.mode() == InstagramConnectionMode.UNIFIED_LOGIN).orElse(false)) {
            throw new InstagramApiClient.ConnectionFailure("migration_action_required");
        }
        var token = api.exchangeCode(code);
        var profile = InstagramApiClient.oauthStage("profile_lookup", () -> api.profile(token.value()));
        log.info("event=instagram_oauth_account provider=INSTAGRAM account_id={} username={} account_type={}",
                profile.accountId(), safeUsername(profile.username()), profile.accountType());
        validateLegacyOwnership(binding.sellerId(), profile.accountId());
        api.verifyCapabilities(profile.accountId(), token.value());
        // Subscription failure leaves no partially connected credential record.
        InstagramApiClient.oauthStage("subscription", () -> {
            api.subscribe(profile.accountId(), token.value());
            return null;
        });
        return persistLegacyConnection(binding, profile, token);
    }

    private void validateLegacyOwnership(UUID sellerId, String accountId) {
        var owner = store.account(accountId).orElse(null);
        if (owner != null && !owner.sellerId().equals(sellerId)) {
            throw new InstagramApiClient.ConnectionFailure("account_in_use");
        }
        var old = store.seller(sellerId).orElse(null);
        if (old != null && !old.accountId().equals(accountId)) {
            throw new InstagramApiClient.ConnectionFailure("account_mismatch");
        }
    }

    private SellerIntegrationStore.Integration persistLegacyConnection(
            InstagramOAuthStateStore.Binding binding, InstagramApiClient.Profile profile, InstagramApiClient.Token token) {
        String context = binding.sellerId() + ":INSTAGRAM:" + profile.accountId();
        try {
            var saved = InstagramApiClient.oauthStage("persistence", () -> new TransactionTemplate(transactionManager)
                    .execute(tx -> store.save(binding.sellerId(), binding.revision(), profile,
                            cipher.encrypt(token.value(), context),
                            Instant.now(clock).plusSeconds(token.expiresIn()), InstagramApiClient.SCOPES)));
            // Both stored V1 scopes were tested with this fresh credential, never inferred from configuration.
            log.info("event=instagram_connected provider=INSTAGRAM seller_id={} integration_id={}",
                    binding.sellerId(), saved.id());
            publishConnectedEvent(saved);
            return saved;
        } catch (DataIntegrityViolationException e) {
            throw new InstagramApiClient.ConnectionFailure("account_in_use");
        }
    }

    private void publishConnectedEvent(SellerIntegrationStore.Integration saved) {
        // This transaction has committed; initial metadata sync is independent of OAuth response latency.
        try {
            events.publishEvent(new InstagramConnected(saved.sellerId()));
        } catch (RuntimeException e) {
            log.warn("event=instagram_initial_import_dispatch_failed provider=INSTAGRAM integration_id={}", saved.id());
        }
    }

    public View disconnect(UUID sellerId) {
        var value = store.seller(sellerId).orElse(null);
        if (value == null) return view(sellerId);
        // Local disable is reliable. A remote revoke/unsubscribe endpoint is not assumed from Facebook Login APIs.
        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(ignored -> store.disconnect(sellerId));
        if (avatarService != null) avatarService.cleanupAvatarsOnDisconnect(sellerId);
        log.info("event=instagram_disconnected provider=INSTAGRAM seller_id={} integration_id={}", sellerId, value.id());
        return view(sellerId);
    }

    public View activateUnified(UUID sellerId) {
        var holder = new View[1];
        unifiedOnboarding().activateUnified(sellerId, this::requireUnifiedEnabled, () -> holder[0] = view(sellerId));
        return holder[0];
    }

    static String activationFailureReason(Throwable failure) {
        if (failure instanceof ResponseStatusException status && status.getReason() != null) return status.getReason();
        if (failure instanceof InstagramApiClient.ConnectionFailure connection) return connection.outcome();
        if (failure instanceof InstagramApiException) return "provider_error";
        return "internal_error";
    }

    public View rollbackUnified(UUID sellerId) {
        requireEnabled();
        unifiedOnboarding().rollbackUnified(sellerId);
        return view(sellerId);
    }

    public void requireUnifiedEnabled() {
        requireEnabled();
        if (!properties.isUnifiedEnabled()) throw unavailable("INSTAGRAM_UNIFIED_NOT_CONFIGURED");
    }

    /** A delayed previous-source event may introduce a participant absent from the cutover proof. */
    public boolean verifyRecipient(UUID sellerId, long generation, String recipient) {
        var current = requireConnected(sellerId);
        if (current.generation() != generation) return false;
        return call(current, token -> (current.mode() == InstagramConnectionMode.UNIFIED_LOGIN
                ? api.unifiedParticipants(current.accountId(), token)
                : api.legacyParticipants(current.accountId(), token)).contains(recipient));
    }

    public SellerIntegrationStore.Integration requireConnected(UUID sellerId) {
        requireEnabled();
        var value = store.seller(sellerId).orElseThrow(() -> unavailable("INSTAGRAM_UNAVAILABLE"));
        if (!"CONNECTED".equals(value.status()) || value.ciphertext() == null) {
            throw unavailable("INSTAGRAM_RECONNECT_REQUIRED");
        }
        if (tokenRefresh().expired(value)) {
            tokenRefresh().invalidate(value, "TOKEN_EXPIRED");
            throw unavailable("INSTAGRAM_RECONNECT_REQUIRED");
        }
        return value;
    }

    public String accessToken(SellerIntegrationStore.Integration value) {
        return tokenRefresh().accessToken(value);
    }

    public <T> T call(SellerIntegrationStore.Integration value, Function<String, T> action) {
        return tokenRefresh().call(value, action);
    }

    @Override
    public String sendText(UUID sellerId, UUID integrationId, String recipientId,
                           String text, Instant lastCustomerMessageAt) {
        var req = new InstagramSendRequest(sellerId, integrationId, recipientId, text, lastCustomerMessageAt);
        var value = validateSendWindow(req);
        assertValidMessageText(text);
        // Sends are never retried automatically: a transport timeout can occur after Meta accepted the message.
        return call(value, token -> value.mode() == InstagramConnectionMode.INSTAGRAM_LOGIN
                ? api.sendText(value.accountId(), recipientId, text, token)
                : api.sendText(value.mode(), value.accountId(), recipientId, text, token));
    }

    @Override
    public String sendImage(UUID sellerId, UUID integrationId, String recipientId,
                            String imageUrl, Instant lastCustomerMessageAt) {
        var req = new InstagramSendRequest(sellerId, integrationId, recipientId, imageUrl, lastCustomerMessageAt);
        var value = validateSendWindow(req);
        assertValidImageUrl(imageUrl);
        return call(value, token -> value.mode() == InstagramConnectionMode.INSTAGRAM_LOGIN
                ? api.sendImage(value.accountId(), recipientId, imageUrl, token)
                : api.sendImage(value.mode(), value.accountId(), recipientId, imageUrl, token));
    }

    @Override
    public String sendVideo(VideoSendCommand command) {
        var req = new InstagramSendRequest(
                command.sellerId(), command.integrationId(), command.recipientId(),
                command.videoUrl(), command.lastCustomerMessageAt());
        var value = validateSendWindow(req);
        assertValidImageUrl(command.videoUrl());
        return call(value, token -> api.sendVideo(new InstagramApiClient.OutboundVideoRequest(
                value.mode(), value.accountId(), command.recipientId(), command.videoUrl(), token)));
    }

    private static void assertValidMessageText(String text) {
        if (text == null || text.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INSTAGRAM_MESSAGE_TOO_LONG");
        }
        if (text.getBytes(StandardCharsets.UTF_8).length > 1000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INSTAGRAM_MESSAGE_TOO_LONG");
        }
    }

    private static void assertValidImageUrl(String imageUrl) {
        if (imageUrl == null || imageUrl.length() > 8192) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INSTAGRAM_IMAGE_UNAVAILABLE");
        }
        if (!imageUrl.startsWith("https://")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INSTAGRAM_IMAGE_UNAVAILABLE");
        }
    }

    private SellerIntegrationStore.Integration validateSendWindow(InstagramSendRequest req) {
        var value = requireConnected(req.sellerId());
        assertValidRecipient(value, req);
        assertReplyWindowOpen(req.lastCustomerMessageAt());
        return value;
    }

    private static void assertValidRecipient(SellerIntegrationStore.Integration value, InstagramSendRequest req) {
        if (!value.id().equals(req.integrationId()) || req.recipientId() == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Instagram conversation is unavailable.");
        }
        if (!req.recipientId().matches("[0-9]{1,80}")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Instagram conversation is unavailable.");
        }
    }

    private void assertReplyWindowOpen(Instant lastCustomerMessageAt) {
        Instant now = Instant.now(clock);
        if (lastCustomerMessageAt == null || lastCustomerMessageAt.isAfter(now.plusSeconds(60))) {
            throw unavailable("INSTAGRAM_REPLY_WINDOW_CLOSED");
        }
        if (!lastCustomerMessageAt.plus(Duration.ofHours(24)).isAfter(now)) {
            throw unavailable("INSTAGRAM_REPLY_WINDOW_CLOSED");
        }
    }

    @Scheduled(cron = "${smarttijara.instagram.renewal-cron:0 0 */6 * * *}")
    public void renewTokens() {
        tokenRefresh().renewTokens();
    }

    private static String safeUsername(String value) {
        return value != null && value.matches("[A-Za-z0-9_.]{1,80}") ? value : "[redacted]";
    }

    public void requireEnabled() {
        if (!properties.isEnabled()) throw unavailable("INSTAGRAM_NOT_CONFIGURED");
    }

    private static ResponseStatusException unavailable(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }

    public record View(boolean enabled, String status, UUID integrationId, String accountId, String username,
                       String accountType, Instant tokenExpiresAt, List<String> scopes, String apiVersion,
                       boolean storiesEnabled, InstagramConnectionMode connectionMode, boolean unifiedEnabled,
                       MigrationView migration) {}

    public record MigrationView(String status, String accountId, String username, boolean webhookVerified,
                                boolean identityVerified, boolean canActivate, boolean canRollback, String failure) {}

    public record InstagramConnected(UUID sellerId) {}
}
