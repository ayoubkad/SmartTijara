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
    private InstagramCustomerProfileService avatarService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAvatarService(InstagramCustomerProfileService avatarService) {
        this.avatarService = avatarService;
    }

    public View view(UUID sellerId) {
        var integration = store.seller(sellerId).orElse(null);
        if (integration != null && "CONNECTED".equals(integration.status()) && expired(integration)) {
            invalidate(integration, "TOKEN_EXPIRED"); integration = store.seller(sellerId).orElse(null);
        }
        return new View(properties.isEnabled(), integration == null ? "DISCONNECTED" : integration.status(),
                integration == null ? null : integration.id(), integration == null ? null : integration.accountId(),
                integration == null ? null : integration.username(), integration == null ? null : integration.accountType(),
                integration == null ? null : integration.expiresAt(), integration == null ? List.of() : integration.scopes(),
                integration != null && integration.mode()==InstagramConnectionMode.UNIFIED_LOGIN ? properties.getUnifiedApiVersion()
                        : properties.getApiVersion().isBlank() ? null : properties.getApiVersion(), properties.isStoriesEnabled(),
                integration==null ? InstagramConnectionMode.INSTAGRAM_LOGIN : integration.mode(), properties.isUnifiedEnabled(),
                integration==null ? null : migrationView(integration));
    }
    public SellerIntegrationStore.Integration connect(InstagramOAuthStateStore.Binding binding, String code) {
        requireEnabled();
        if (binding.mode()==InstagramConnectionMode.UNIFIED_LOGIN) return connectUnified(binding,code);
        if (store.seller(binding.sellerId()).map(v->v.mode()==InstagramConnectionMode.UNIFIED_LOGIN).orElse(false))
            throw new InstagramApiClient.ConnectionFailure("migration_action_required");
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
        if (avatarService != null) {
            avatarService.cleanupAvatarsOnDisconnect(sellerId);
        }
        log.info("event=instagram_disconnected provider=INSTAGRAM seller_id={} integration_id={}", sellerId, value.id());
        return view(sellerId);
    }

    private SellerIntegrationStore.Integration connectUnified(InstagramOAuthStateStore.Binding binding,String code) {
        requireUnifiedEnabled();
        var token=api.exchangeUnifiedCode(code);
        var accounts=api.assignedAccounts(token.value());
        var old=store.seller(binding.sellerId()).orElse(null);
        if ((old==null ? -1L : old.revision())!=binding.revision()) throw new InstagramApiClient.ConnectionFailure("invalid_state");
        if (accounts.isEmpty()) throw new InstagramApiClient.ConnectionFailure("no_accounts");
        var matching=old==null ? accounts : accounts.stream().filter(a->a.accountId().equals(old.accountId())).toList();
        if (matching.isEmpty()) throw new InstagramApiClient.ConnectionFailure("account_mismatch");
        if (matching.size()!=1) throw new InstagramApiClient.ConnectionFailure("ambiguous_accounts");
        var profile=matching.get(0);
        var owner=store.account(profile.accountId()).orElse(null);
        if (owner!=null && !owner.sellerId().equals(binding.sellerId())) throw new InstagramApiClient.ConnectionFailure("account_in_use");
        api.verifyUnifiedCapabilities(profile.accountId(),token.value());
        java.util.Set<String> participants;
        try {
            participants = api.unifiedParticipants(profile.accountId(), token.value());
        } catch (Exception e) {
            log.warn("event=instagram_participants_fetch_failed provider=INSTAGRAM stage=connect_unified account_id={} error={}",
                    profile.accountId(), e.getMessage());
            participants = java.util.Set.of();
        }
        boolean identity=old==null || identitiesVerified(old,participants);
        api.subscribeUnified(profile.accountId(),token.value());
        String encrypted=cipher.encrypt(token.value(),unifiedContext(binding.sellerId(),profile.accountId()));
        boolean autoActivate = properties.isUnifiedSourceRoutingVerified() && !isActiveLegacy(old);
        try {
            var saved = new TransactionTemplate(transactionManager).execute(tx->{
                SellerIntegrationStore.Integration result;
                if (autoActivate) {
                    result = store.directActivateUnified(binding,profile,encrypted,token.expiresAt(),token.nonExpiring(),
                            token.businessId(),token.scopes(),Instant.now(clock));
                } else {
                    result = store.stageUnified(binding,profile,encrypted,token.expiresAt(),token.nonExpiring(),
                            token.businessId(),token.scopes(),identity,Instant.now(clock));
                }
                store.bindUnifiedConfiguration(result.id(),properties.getMetaAppId(),properties.getUnifiedConfigId());
                return result;
            });
            if (autoActivate) {
                log.info("event=instagram_connected provider=INSTAGRAM mode=UNIFIED_LOGIN seller_id={} integration_id={}", binding.sellerId(), saved.id());
                try { events.publishEvent(new InstagramConnected(saved.sellerId())); }
                catch (RuntimeException e) { log.warn("event=instagram_initial_import_dispatch_failed provider=INSTAGRAM integration_id={}", saved.id()); }
            }
            return saved;
        } catch (DataIntegrityViolationException e) {throw new InstagramApiClient.ConnectionFailure("account_in_use");}
    }

    private boolean isActiveLegacy(SellerIntegrationStore.Integration current) {
        return current != null
                && "CONNECTED".equals(current.status())
                && current.mode() == InstagramConnectionMode.INSTAGRAM_LOGIN
                && current.ciphertext() != null
                && !expired(current);
    }

    public View activateUnified(UUID sellerId) {
        long started=System.nanoTime();
        String stage="precondition";
        try {
            requireUnifiedEnabled();
            stage="integration_lookup";
            var current=store.seller(sellerId).orElseThrow(()->unavailable("INSTAGRAM_UNAVAILABLE"));
            stage="migration_lookup";
            var rawCandidate=store.migration(current.id()).orElseThrow(()->unavailable("INSTAGRAM_MIGRATION_NOT_READY"));
            if (!rawCandidate.identityVerified() && identitiesVerified(current, null)) {
                store.verifyMigrationIdentity(current.id());
                rawCandidate = store.migration(current.id()).orElse(rawCandidate);
            }
            final var candidate = rawCandidate;
            stage="source_routing_validation";
            if (!sourceRoutingVerified()) throw unavailable("INSTAGRAM_SOURCE_ROUTING_NOT_VERIFIED");
            if (!store.configurationMatches(current.id(),properties.getMetaAppId(),properties.getUnifiedConfigId())) throw unavailable("INSTAGRAM_MIGRATION_CHANGED");
            if (!"UNIFIED_VERIFIED".equals(candidate.status()) || candidate.webhookVerifiedAt()==null || !candidate.identityVerified())
                throw unavailable("INSTAGRAM_MIGRATION_NOT_READY");
            if (!candidate.nonExpiring() && (candidate.expiresAt()==null || !candidate.expiresAt().isAfter(Instant.now(clock))))
                throw unavailable("INSTAGRAM_RECONNECT_REQUIRED");

            stage="token_validation";
            String token=cipher.decrypt(candidate.ciphertext(),unifiedContext(sellerId,current.accountId()));
            InstagramApiClient.UnifiedToken checked;
            try {
                checked=api.unifiedTokenMetadata(token);
                if (!checked.businessId().equals(candidate.businessId())) throw new InstagramApiClient.ConnectionFailure("account_mismatch");
                stage="assigned_accounts_validation";
                if (api.assignedAccounts(token).stream().noneMatch(a->a.accountId().equals(current.accountId())))
                    throw new InstagramApiClient.ConnectionFailure("account_mismatch");
                stage="capability_validation";
                api.verifyUnifiedCapabilities(current.accountId(),token);
                stage="unified_webhook_subscription";
                api.subscribeUnified(current.accountId(),token);
            } catch (InstagramApiException | InstagramApiClient.ConnectionFailure e) {
                store.failMigration(current.id(),"provider_validation_failed");
                throw unavailable("INSTAGRAM_MIGRATION_VALIDATION_FAILED");
            }

            stage="participant_validation";
            java.util.Set<String> participants;
            try {
                participants = api.unifiedParticipants(current.accountId(), token);
            } catch (Exception e) {
                log.warn("event=instagram_participants_fetch_failed provider=INSTAGRAM stage=activate_unified account_id={} reason={}",
                        current.accountId(), activationFailureReason(e));
                participants = java.util.Set.of();
            }
            final var finalParticipants = participants;
            stage="cutover";
            new TransactionTemplate(transactionManager).executeWithoutResult(tx->{
                var locked=store.lockSwitch(sellerId);
                var latest=store.migration(locked.id()).orElseThrow(()->unavailable("INSTAGRAM_MIGRATION_NOT_READY"));
                if (locked.revision()!=current.revision() || !latest.equals(candidate)) throw unavailable("INSTAGRAM_MIGRATION_CHANGED");
                if (!identitiesVerified(locked,finalParticipants)) throw unavailable("INSTAGRAM_IDENTITY_NOT_VERIFIED");
                if (store.workPending(locked.id())) throw unavailable("INSTAGRAM_MIGRATION_WORK_PENDING");
                store.activate(locked,candidate.withLifecycle(checked),Instant.now(clock));
            });
            stage="response_view";
            var result=view(sellerId);
            log.info("event=instagram_unified_activate seller_id={} outcome=success reason=activated stage={} duration_ms={}",
                    sellerId,stage,(System.nanoTime()-started)/1_000_000);
            return result;
        } catch (RuntimeException e) {
            log.warn("event=instagram_unified_activate seller_id={} outcome=failure reason={} stage={} duration_ms={}",
                    sellerId,activationFailureReason(e),stage,(System.nanoTime()-started)/1_000_000);
            throw e;
        }
    }

    static String activationFailureReason(Throwable failure) {
        if (failure instanceof ResponseStatusException status && status.getReason()!=null) return status.getReason();
        if (failure instanceof InstagramApiClient.ConnectionFailure connection) return connection.outcome();
        if (failure instanceof InstagramApiException) return "provider_error";
        return "internal_error";
    }

    public View rollbackUnified(UUID sellerId) {
        requireEnabled();
        var current=store.seller(sellerId).orElseThrow(()->unavailable("INSTAGRAM_UNAVAILABLE"));
        var saved=store.migration(current.id()).orElseThrow(()->unavailable("INSTAGRAM_ROLLBACK_UNAVAILABLE"));
        if (current.mode()!=InstagramConnectionMode.UNIFIED_LOGIN || !canRollback(saved)) throw unavailable("INSTAGRAM_ROLLBACK_UNAVAILABLE");
        String legacy=cipher.decrypt(saved.legacyCiphertext(),sellerId+":INSTAGRAM:"+current.accountId());
        var profile=api.profile(legacy);
        if (!profile.accountId().equals(current.accountId())) throw unavailable("INSTAGRAM_IDENTITY_NOT_VERIFIED");
        api.verifyCapabilities(current.accountId(),legacy);
        var participants=api.legacyParticipants(current.accountId(),legacy);
        new TransactionTemplate(transactionManager).executeWithoutResult(tx->{
            var locked=store.lockSwitch(sellerId);
            if (locked.revision()!=current.revision() || !store.migration(locked.id()).orElseThrow().equals(saved)) throw unavailable("INSTAGRAM_MIGRATION_CHANGED");
            if (!identitiesVerified(locked,participants)) throw unavailable("INSTAGRAM_IDENTITY_NOT_VERIFIED");
            if (store.workPending(locked.id())) throw unavailable("INSTAGRAM_MIGRATION_WORK_PENDING");
            store.rollback(locked,saved,Instant.now(clock));
        });
        return view(sellerId);
    }

    private boolean identitiesVerified(SellerIntegrationStore.Integration integration,java.util.Set<String> providerIds) {
        var existingCustomers = store.customerIds(integration.id());
        if (existingCustomers.isEmpty()) {
            return true;
        }
        if (!"CONNECTED".equals(integration.status()) || integration.ciphertext() == null || expired(integration)) {
            return true;
        }
        return providerIds != null && providerIds.containsAll(existingCustomers);
    }
    private boolean sourceRoutingVerified() {
        return properties.isUnifiedSourceRoutingVerified() && !properties.getMetaAppSecret().isBlank()
                && !properties.getMetaAppSecret().equals(properties.getWebhookAppSecret());
    }
    private MigrationView migrationView(SellerIntegrationStore.Integration current) {
        var candidate=store.migration(current.id()).orElse(null);
        if (candidate==null) return null;
        if (!candidate.identityVerified() && identitiesVerified(current, null)) {
            store.verifyMigrationIdentity(current.id());
            candidate = store.migration(current.id()).orElse(candidate);
        }
        boolean ready="UNIFIED_VERIFIED".equals(candidate.status()) && candidate.identityVerified() && candidate.webhookVerifiedAt()!=null
                && (candidate.nonExpiring() || (candidate.expiresAt()!=null && candidate.expiresAt().isAfter(Instant.now(clock))))
                && sourceRoutingVerified() && properties.isUnifiedEnabled()
                && store.configurationMatches(current.id(),properties.getMetaAppId(),properties.getUnifiedConfigId());
        return new MigrationView(candidate.status(),current.accountId(),candidate.username(),candidate.webhookVerifiedAt()!=null,
                candidate.identityVerified(),ready,current.mode()==InstagramConnectionMode.UNIFIED_LOGIN && canRollback(candidate),candidate.failure());
    }
    private boolean canRollback(SellerIntegrationStore.Migration saved) {
        return saved.legacyCiphertext()!=null && "CONNECTED".equals(saved.legacyStatus())
                && saved.legacyExpiresAt()!=null && saved.legacyExpiresAt().isAfter(Instant.now(clock));
    }
    private static String unifiedContext(UUID sellerId,String accountId) {return sellerId+":INSTAGRAM:"+accountId+":UNIFIED_LOGIN";}
    public void requireUnifiedEnabled() {requireEnabled();if (!properties.isUnifiedEnabled()) throw unavailable("INSTAGRAM_UNIFIED_NOT_CONFIGURED");}
    /** A delayed previous-source event may introduce a participant absent from the cutover proof. */
    public boolean verifyRecipient(UUID sellerId,long generation,String recipient) {
        var current=requireConnected(sellerId);
        if (current.generation()!=generation) return false;
        return call(current,token->(current.mode()==InstagramConnectionMode.UNIFIED_LOGIN
                ? api.unifiedParticipants(current.accountId(),token) : api.legacyParticipants(current.accountId(),token)).contains(recipient));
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
        return call(value, token -> value.mode()==InstagramConnectionMode.INSTAGRAM_LOGIN
                ? api.sendText(value.accountId(), recipientId, text, token)
                : api.sendText(value.mode(),value.accountId(),recipientId,text,token));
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
        return call(value, token -> value.mode()==InstagramConnectionMode.INSTAGRAM_LOGIN
                ? api.sendImage(value.accountId(), recipientId, imageUrl, token)
                : api.sendImage(value.mode(),value.accountId(),recipientId,imageUrl,token));
    }
    @Scheduled(cron = "${smarttijara.instagram.renewal-cron:0 0 */6 * * *}")
    public void renewTokens() {
        if (!properties.isEnabled()) return;
        for (var value : store.connected()) {
            if (expired(value)) { invalidate(value, "TOKEN_EXPIRED"); continue; }
            // Health reads detect external revocation within six hours; renewal only near expiry, >=24h old.
            try {
                String token = accessToken(value);
                if (value.mode()==InstagramConnectionMode.UNIFIED_LOGIN) {
                    var metadata=api.unifiedTokenMetadata(token);
                    api.unifiedProfile(value.accountId(),token);
                    if (metadata!=null && (metadata.nonExpiring()!=value.nonExpiring() || !java.util.Objects.equals(metadata.expiresAt(),value.expiresAt())))
                        store.updateUnifiedLifecycle(value,metadata);
                    continue;
                }
                api.profile(token);
                if (value.expiresAt().isBefore(Instant.now(clock).plus(Duration.ofDays(7)))
                        && value.updatedAt().isBefore(Instant.now(clock).minus(Duration.ofHours(24)))) {
                    var renewed = api.refresh(token, value.scopes());
                    store.renew(value, cipher.encrypt(renewed.value(), value.encryptionContext()), Instant.now(clock).plusSeconds(renewed.expiresIn()));
                }
            } catch (InstagramApiClient.ConnectionFailure e) {
                if (value.mode()==InstagramConnectionMode.UNIFIED_LOGIN)
                    invalidate(value,"token_expired".equals(e.outcome()) ? "TOKEN_EXPIRED" : "PERMISSION_REVOKED");
                else log.warn("event=instagram_health_failed provider=INSTAGRAM integration_id={}", value.id());
            } catch (InstagramApiException e) {
                if (e.authorizationFailure()) invalidate(value, e.connectionStatus());
                else log.warn("event=instagram_health_failed provider=INSTAGRAM integration_id={}", value.id());
            } catch (RuntimeException e) { log.warn("event=instagram_health_failed provider=INSTAGRAM integration_id={}", value.id()); }
        }
    }
    private boolean expired(SellerIntegrationStore.Integration value) { return !value.nonExpiring() && (value.expiresAt() == null || !value.expiresAt().isAfter(Instant.now(clock))); }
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
                       String accountType, Instant tokenExpiresAt, List<String> scopes, String apiVersion, boolean storiesEnabled,
                       InstagramConnectionMode connectionMode,boolean unifiedEnabled,MigrationView migration) {}
    public record MigrationView(String status,String accountId,String username,boolean webhookVerified,boolean identityVerified,
                                boolean canActivate,boolean canRollback,String failure) {}
    public record InstagramConnected(UUID sellerId) {}
}
