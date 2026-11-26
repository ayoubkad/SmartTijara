package com.smarttijara.instagram;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Slf4j(topic = "com.smarttijara.instagram.InstagramIntegrationService")
final class InstagramUnifiedOnboardingService {
    private final InstagramIntegrationContext ctx;
    private final PlatformTransactionManager transactionManager;
    private final ApplicationEventPublisher events;
    private final InstagramTokenRefreshService tokenSupport;

    InstagramUnifiedOnboardingService(InstagramIntegrationContext ctx,
                                      PlatformTransactionManager transactionManager,
                                      ApplicationEventPublisher events,
                                      InstagramTokenRefreshService tokenSupport) {
        this.ctx = ctx;
        this.transactionManager = transactionManager;
        this.events = events;
        this.tokenSupport = tokenSupport;
    }

    private record UnifiedCutoverParams(
            UUID sellerId,
            SellerIntegrationStore.Integration current,
            SellerIntegrationStore.Migration candidate,
            InstagramApiClient.UnifiedToken checked,
            Set<String> participants
    ) {}

    private record PreparedMigration(
            SellerIntegrationStore.Integration current,
            SellerIntegrationStore.Migration candidate
    ) {}

    private static final class ActivationStage {
        String name = "precondition";
    }

    private record UnifiedConnectPersistRequest(
            InstagramOAuthStateStore.Binding binding,
            InstagramApiClient.Profile profile,
            InstagramApiClient.UnifiedToken token,
            boolean identity
    ) {}

    SellerIntegrationStore.Integration connectUnified(InstagramOAuthStateStore.Binding binding, String code) {
        var token = ctx.api().exchangeUnifiedCode(code);
        var accounts = ctx.api().assignedAccounts(token.value());
        var old = ctx.store().seller(binding.sellerId()).orElse(null);
        long currentRevision = old == null ? -1L : old.revision();
        if (currentRevision != binding.revision()) throw new InstagramApiClient.ConnectionFailure("invalid_state");
        var profile = selectMatchingProfile(binding.sellerId(), old, accounts);
        ctx.api().verifyUnifiedCapabilities(profile.accountId(), token.value());
        Set<String> participants = fetchUnifiedParticipantsForConnect(profile.accountId(), token.value());
        boolean identity = old == null || identitiesVerified(old, participants);
        ctx.api().subscribeUnified(profile.accountId(), token.value());
        boolean autoActivate = ctx.properties().isUnifiedSourceRoutingVerified() && !isActiveLegacy(old);
        return persistUnifiedConnection(new UnifiedConnectPersistRequest(binding, profile, token, identity), autoActivate);
    }

    private InstagramApiClient.Profile selectMatchingProfile(
            UUID sellerId, SellerIntegrationStore.Integration old, List<InstagramApiClient.Profile> accounts) {
        if (accounts.isEmpty()) throw new InstagramApiClient.ConnectionFailure("no_accounts");
        var matching = old == null ? accounts
                : accounts.stream().filter(a -> a.accountId().equals(old.accountId())).toList();
        if (matching.isEmpty()) throw new InstagramApiClient.ConnectionFailure("account_mismatch");
        if (matching.size() != 1) throw new InstagramApiClient.ConnectionFailure("ambiguous_accounts");
        var profile = matching.get(0);
        assertAccountUnclaimed(sellerId, profile.accountId());
        return profile;
    }

    private void assertAccountUnclaimed(UUID sellerId, String accountId) {
        var owner = ctx.store().account(accountId).orElse(null);
        if (owner != null && !owner.sellerId().equals(sellerId)) {
            throw new InstagramApiClient.ConnectionFailure("account_in_use");
        }
    }

    private Set<String> fetchUnifiedParticipantsForConnect(String accountId, String accessToken) {
        try {
            return ctx.api().unifiedParticipants(accountId, accessToken);
        } catch (Exception e) {
            log.warn("event=instagram_participants_fetch_failed provider=INSTAGRAM stage=connect_unified account_id={} error={}",
                    accountId, e.getMessage());
            return Set.of();
        }
    }

    private SellerIntegrationStore.Integration persistUnifiedConnection(
            UnifiedConnectPersistRequest req, boolean autoActivate) {
        String encrypted = ctx.cipher().encrypt(
                req.token().value(), unifiedContext(req.binding().sellerId(), req.profile().accountId()));
        try {
            var saved = executeUnifiedConnectTransaction(req, encrypted, autoActivate);
            if (autoActivate) publishConnected(saved);
            return saved;
        } catch (DataIntegrityViolationException e) {
            throw new InstagramApiClient.ConnectionFailure("account_in_use");
        }
    }

    private SellerIntegrationStore.Integration executeUnifiedConnectTransaction(
            UnifiedConnectPersistRequest req, String encrypted, boolean autoActivate) {
        return new TransactionTemplate(transactionManager).execute(tx -> {
            SellerIntegrationStore.Integration result = autoActivate
                    ? ctx.store().directActivateUnified(req.binding(), req.profile(), encrypted,
                            req.token().expiresAt(), req.token().nonExpiring(), req.token().businessId(),
                            req.token().scopes(), Instant.now(ctx.clock()))
                    : ctx.store().stageUnified(req.binding(), req.profile(), encrypted,
                            req.token().expiresAt(), req.token().nonExpiring(), req.token().businessId(),
                            req.token().scopes(), req.identity(), Instant.now(ctx.clock()));
            ctx.store().bindUnifiedConfiguration(
                    result.id(), ctx.properties().getMetaAppId(), ctx.properties().getUnifiedConfigId());
            return result;
        });
    }

    private void publishConnected(SellerIntegrationStore.Integration saved) {
        log.info("event=instagram_connected provider=INSTAGRAM mode=UNIFIED_LOGIN seller_id={} integration_id={}",
                saved.sellerId(), saved.id());
        try {
            events.publishEvent(new InstagramIntegrationService.InstagramConnected(saved.sellerId()));
        } catch (RuntimeException e) {
            log.warn("event=instagram_initial_import_dispatch_failed provider=INSTAGRAM integration_id={}", saved.id());
        }
    }

    void activateUnified(UUID sellerId, Runnable requireUnifiedEnabled, Runnable onBeforeResponse) {
        long started = System.nanoTime();
        var stage = new ActivationStage();
        try {
            requireUnifiedEnabled.run();
            var prepared = prepareActivationCandidate(sellerId, stage);
            stage.name = "token_validation";
            String token = ctx.cipher().decrypt(
                    prepared.candidate().ciphertext(), unifiedContext(sellerId, prepared.current().accountId()));
            var checked = validateUnifiedProvider(prepared.current(), prepared.candidate(), token, stage);
            stage.name = "participant_validation";
            Set<String> participants = fetchUnifiedParticipantsForActivation(prepared.current().accountId(), token);
            stage.name = "cutover";
            executeCutover(new UnifiedCutoverParams(sellerId, prepared.current(), prepared.candidate(), checked, participants));
            stage.name = "response_view";
            onBeforeResponse.run();
            log.info("event=instagram_unified_activate seller_id={} outcome=success reason=activated stage={} duration_ms={}",
                    sellerId, stage.name, (System.nanoTime() - started) / 1_000_000);
        } catch (RuntimeException e) {
            log.warn("event=instagram_unified_activate seller_id={} outcome=failure reason={} stage={} duration_ms={}",
                    sellerId, InstagramIntegrationService.activationFailureReason(e), stage.name,
                    (System.nanoTime() - started) / 1_000_000);
            throw e;
        }
    }

    private PreparedMigration prepareActivationCandidate(UUID sellerId, ActivationStage stage) {
        stage.name = "integration_lookup";
        var current = ctx.store().seller(sellerId).orElseThrow(() -> unavailable("INSTAGRAM_UNAVAILABLE"));
        stage.name = "migration_lookup";
        var candidate = refreshCandidateIdentityIfReady(current);
        stage.name = "source_routing_validation";
        validateActivationPreconditions(current, candidate);
        return new PreparedMigration(current, candidate);
    }

    private SellerIntegrationStore.Migration refreshCandidateIdentityIfReady(SellerIntegrationStore.Integration current) {
        var rawCandidate = ctx.store().migration(current.id())
                .orElseThrow(() -> unavailable("INSTAGRAM_MIGRATION_NOT_READY"));
        if (!rawCandidate.identityVerified() && identitiesVerified(current, null)) {
            ctx.store().verifyMigrationIdentity(current.id());
            return ctx.store().migration(current.id()).orElse(rawCandidate);
        }
        return rawCandidate;
    }

    private void validateActivationPreconditions(
            SellerIntegrationStore.Integration current, SellerIntegrationStore.Migration candidate) {
        assertMigrationConfigurationValid(current);
        assertCandidateReadyForActivation(candidate);
    }

    private void assertMigrationConfigurationValid(SellerIntegrationStore.Integration current) {
        if (!sourceRoutingVerified()) throw unavailable("INSTAGRAM_SOURCE_ROUTING_NOT_VERIFIED");
        if (!ctx.store().configurationMatches(
                current.id(), ctx.properties().getMetaAppId(), ctx.properties().getUnifiedConfigId())) {
            throw unavailable("INSTAGRAM_MIGRATION_CHANGED");
        }
    }

    private void assertCandidateReadyForActivation(SellerIntegrationStore.Migration candidate) {
        if (!hasVerifiedWebhookAndIdentity(candidate)) throw unavailable("INSTAGRAM_MIGRATION_NOT_READY");
        if (!hasUnexpiredUnifiedToken(candidate)) throw unavailable("INSTAGRAM_RECONNECT_REQUIRED");
    }

    private InstagramApiClient.UnifiedToken validateUnifiedProvider(
            SellerIntegrationStore.Integration current, SellerIntegrationStore.Migration candidate,
            String token, ActivationStage stage) {
        try {
            var checked = ctx.api().unifiedTokenMetadata(token);
            if (!checked.businessId().equals(candidate.businessId())) {
                throw new InstagramApiClient.ConnectionFailure("account_mismatch");
            }
            stage.name = "assigned_accounts_validation";
            if (ctx.api().assignedAccounts(token).stream().noneMatch(a -> a.accountId().equals(current.accountId()))) {
                throw new InstagramApiClient.ConnectionFailure("account_mismatch");
            }
            stage.name = "capability_validation";
            ctx.api().verifyUnifiedCapabilities(current.accountId(), token);
            stage.name = "unified_webhook_subscription";
            ctx.api().subscribeUnified(current.accountId(), token);
            return checked;
        } catch (InstagramApiException | InstagramApiClient.ConnectionFailure e) {
            ctx.store().failMigration(current.id(), "provider_validation_failed");
            throw unavailable("INSTAGRAM_MIGRATION_VALIDATION_FAILED");
        }
    }

    private Set<String> fetchUnifiedParticipantsForActivation(String accountId, String token) {
        try {
            return ctx.api().unifiedParticipants(accountId, token);
        } catch (Exception e) {
            log.warn("event=instagram_participants_fetch_failed provider=INSTAGRAM stage=activate_unified account_id={} reason={}",
                    accountId, InstagramIntegrationService.activationFailureReason(e));
            return Set.of();
        }
    }

    private void executeCutover(UnifiedCutoverParams params) {
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            var locked = ctx.store().lockSwitch(params.sellerId());
            var latest = ctx.store().migration(locked.id())
                    .orElseThrow(() -> unavailable("INSTAGRAM_MIGRATION_NOT_READY"));
            if (locked.revision() != params.current().revision() || !latest.equals(params.candidate())) {
                throw unavailable("INSTAGRAM_MIGRATION_CHANGED");
            }
            if (!identitiesVerified(locked, params.participants())) {
                throw unavailable("INSTAGRAM_IDENTITY_NOT_VERIFIED");
            }
            if (ctx.store().workPending(locked.id())) throw unavailable("INSTAGRAM_MIGRATION_WORK_PENDING");
            ctx.store().activate(locked, params.candidate().withLifecycle(params.checked()), Instant.now(ctx.clock()));
        });
    }

    void rollbackUnified(UUID sellerId) {
        var current = ctx.store().seller(sellerId).orElseThrow(() -> unavailable("INSTAGRAM_UNAVAILABLE"));
        var saved = ctx.store().migration(current.id())
                .orElseThrow(() -> unavailable("INSTAGRAM_ROLLBACK_UNAVAILABLE"));
        if (current.mode() != InstagramConnectionMode.UNIFIED_LOGIN || !canRollback(saved)) {
            throw unavailable("INSTAGRAM_ROLLBACK_UNAVAILABLE");
        }
        String legacy = ctx.cipher().decrypt(saved.legacyCiphertext(), sellerId + ":INSTAGRAM:" + current.accountId());
        var profile = ctx.api().profile(legacy);
        if (!profile.accountId().equals(current.accountId())) throw unavailable("INSTAGRAM_IDENTITY_NOT_VERIFIED");
        ctx.api().verifyCapabilities(current.accountId(), legacy);
        var participants = ctx.api().legacyParticipants(current.accountId(), legacy);
        commitRollback(sellerId, current, saved, participants);
    }

    private void commitRollback(UUID sellerId, SellerIntegrationStore.Integration current,
                                SellerIntegrationStore.Migration saved, Set<String> participants) {
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            var locked = ctx.store().lockSwitch(sellerId);
            if (locked.revision() != current.revision() || !ctx.store().migration(locked.id()).orElseThrow().equals(saved)) {
                throw unavailable("INSTAGRAM_MIGRATION_CHANGED");
            }
            if (!identitiesVerified(locked, participants)) throw unavailable("INSTAGRAM_IDENTITY_NOT_VERIFIED");
            if (ctx.store().workPending(locked.id())) throw unavailable("INSTAGRAM_MIGRATION_WORK_PENDING");
            ctx.store().rollback(locked, saved, Instant.now(ctx.clock()));
        });
    }

    InstagramIntegrationService.MigrationView migrationView(SellerIntegrationStore.Integration current) {
        var candidate = ctx.store().migration(current.id()).orElse(null);
        if (candidate == null) return null;
        if (!candidate.identityVerified() && identitiesVerified(current, null)) {
            ctx.store().verifyMigrationIdentity(current.id());
            candidate = ctx.store().migration(current.id()).orElse(candidate);
        }
        boolean ready = isCandidateReadyForActivation(current, candidate);
        boolean rollbackReady = current.mode() == InstagramConnectionMode.UNIFIED_LOGIN && canRollback(candidate);
        return new InstagramIntegrationService.MigrationView(
                candidate.status(), current.accountId(), candidate.username(),
                candidate.webhookVerifiedAt() != null, candidate.identityVerified(),
                ready, rollbackReady, candidate.failure());
    }

    private boolean isCandidateReadyForActivation(
            SellerIntegrationStore.Integration current, SellerIntegrationStore.Migration candidate) {
        if (!hasVerifiedWebhookAndIdentity(candidate) || !hasUnexpiredUnifiedToken(candidate)) return false;
        if (!sourceRoutingVerified() || !ctx.properties().isUnifiedEnabled()) return false;
        return ctx.store().configurationMatches(
                current.id(), ctx.properties().getMetaAppId(), ctx.properties().getUnifiedConfigId());
    }

    private static boolean hasVerifiedWebhookAndIdentity(SellerIntegrationStore.Migration candidate) {
        return "UNIFIED_VERIFIED".equals(candidate.status())
                && candidate.identityVerified()
                && candidate.webhookVerifiedAt() != null;
    }

    private boolean hasUnexpiredUnifiedToken(SellerIntegrationStore.Migration candidate) {
        if (candidate.nonExpiring()) return true;
        return candidate.expiresAt() != null && candidate.expiresAt().isAfter(Instant.now(ctx.clock()));
    }

    boolean isActiveLegacy(SellerIntegrationStore.Integration current) {
        if (current == null || !"CONNECTED".equals(current.status())) return false;
        if (current.mode() != InstagramConnectionMode.INSTAGRAM_LOGIN || current.ciphertext() == null) return false;
        return !tokenSupport.expired(current);
    }

    boolean identitiesVerified(SellerIntegrationStore.Integration integration, Set<String> providerIds) {
        var existingCustomers = ctx.store().customerIds(integration.id());
        if (existingCustomers.isEmpty()) return true;
        if (!"CONNECTED".equals(integration.status()) || integration.ciphertext() == null) return true;
        if (tokenSupport.expired(integration)) return true;
        return providerIds != null && providerIds.containsAll(existingCustomers);
    }

    private boolean sourceRoutingVerified() {
        if (!ctx.properties().isUnifiedSourceRoutingVerified() || ctx.properties().getMetaAppSecret().isBlank()) {
            return false;
        }
        return !ctx.properties().getMetaAppSecret().equals(ctx.properties().getWebhookAppSecret());
    }

    boolean canRollback(SellerIntegrationStore.Migration saved) {
        if (saved.legacyCiphertext() == null || !"CONNECTED".equals(saved.legacyStatus())) return false;
        return saved.legacyExpiresAt() != null && saved.legacyExpiresAt().isAfter(Instant.now(ctx.clock()));
    }

    private static String unifiedContext(UUID sellerId, String accountId) {
        return sellerId + ":INSTAGRAM:" + accountId + ":UNIFIED_LOGIN";
    }

    private static ResponseStatusException unavailable(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }
}
