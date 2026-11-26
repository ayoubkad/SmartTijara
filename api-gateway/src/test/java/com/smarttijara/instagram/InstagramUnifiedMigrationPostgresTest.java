package com.smarttijara.instagram;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smarttijara.conversation.ConversationService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real disposable database, real admission/store transactions; provider calls are synthetic mocks only. */
@Testcontainers
class InstagramUnifiedMigrationPostgresTest {
    @Container static final PostgreSQLContainer<?> postgres = create();
    private static JdbcTemplate jdbc;
    private static DataSourceTransactionManager transactionManager;
    private static SellerIntegrationStore store;
    private static TransactionTemplate transaction;
    private UUID seller, foreignSeller, integration, conversation;
    private String account;
    private Instant now;
    private static final String CUSTOMER = "987654321000031";

    @BeforeAll static void database() {
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .executeInTransaction(false).configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
                .load().migrate();
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        transactionManager = new DataSourceTransactionManager(dataSource);
        transaction = new TransactionTemplate(transactionManager);
        store = new SellerIntegrationStore(jdbc);
    }

    @BeforeEach void seed() {
        seller = UUID.randomUUID(); foreignSeller = UUID.randomUUID(); integration = UUID.randomUUID(); conversation = UUID.randomUUID();
        account = Long.toUnsignedString(UUID.randomUUID().getMostSignificantBits());
        now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        for (UUID owner : List.of(seller, foreignSeller)) jdbc.update("""
                INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Synthetic migration seller',?,'test',NOW(),NOW())
                """, owner, owner + "@example.test");
        jdbc.update("""
                INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,username,account_type,
                    token_ciphertext,token_expires_at,scopes,status,revision,connection_generation)
                VALUES (?,?,'INSTAGRAM',?,'existing_merchant','BUSINESS','synthetic-encrypted-legacy',?,?,'CONNECTED',0,9)
                """, integration, seller, account, Timestamp.from(now.plusSeconds(86400)), String.join(",", InstagramApiClient.SCOPES));
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,created_at,updated_at)
                VALUES (?,?,'INSTAGRAM',?,?,'AI_HANDLING',NOW(),NOW())
                """, conversation, seller, integration, CUSTOMER);
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,ai_processing_status)
                VALUES (?,?,?,'historical.original.provider.mid','CUSTOMER','Unchanged historical content',?,'COMPLETED')
                """, seller, conversation, integration, Timestamp.from(now.minusSeconds(60)));
    }

    @AfterEach void cleanup() {
        jdbc.update("DELETE FROM instagram_connection_epochs WHERE integration_id=?", integration);
        jdbc.update("DELETE FROM instagram_unified_migrations WHERE integration_id=?", integration);
        jdbc.update("DELETE FROM provider_webhook_inbox WHERE integration_id=?", integration);
        jdbc.update("DELETE FROM conversations WHERE seller_id IN (?,?)", seller, foreignSeller);
        jdbc.update("DELETE FROM seller_integrations WHERE seller_id IN (?,?)", seller, foreignSeller);
        jdbc.update("DELETE FROM sellers WHERE id IN (?,?)", seller, foreignSeller);
    }

    @Test void stagingPreservesWorkingLegacyCredentialIdentityHistoryAndConnectionGeneration() {
        var before = store.seller(seller).orElseThrow();
        var history = jdbc.queryForList("SELECT * FROM conversation_messages WHERE conversation_id=?", conversation);
        var staged = stage("synthetic-encrypted-unified", now.plusSeconds(7200), false, true);
        assertThat(staged.id()).isEqualTo(before.id());
        assertThat(staged.accountId()).isEqualTo(before.accountId());
        assertThat(staged.mode()).isEqualTo(InstagramConnectionMode.INSTAGRAM_LOGIN);
        assertThat(staged.ciphertext()).isEqualTo(before.ciphertext());
        assertThat(staged.expiresAt()).isEqualTo(before.expiresAt());
        assertThat(staged.generation()).isEqualTo(before.generation());
        assertThat(staged.revision()).isEqualTo(before.revision() + 1);
        var candidate = store.migration(integration).orElseThrow();
        assertThat(candidate.ciphertext()).isEqualTo("synthetic-encrypted-unified");
        assertThat(candidate.legacyCiphertext()).isEqualTo(before.ciphertext());
        assertThat(candidate.status()).isEqualTo("UNIFIED_PENDING");
        assertThat(candidate.webhookVerifiedAt()).isNull();
        assertThat(store.admitSource(staged, InstagramConnectionMode.INSTAGRAM_LOGIN, now)).isTrue();
        assertThat(store.admitSource(staged, InstagramConnectionMode.UNIFIED_LOGIN, now)).isFalse();
        assertThat(jdbc.queryForList("SELECT * FROM conversation_messages WHERE conversation_id=?", conversation)).isEqualTo(history);
    }

    @Test void pendingUnifiedWebhookRecordsProofWithoutPersistingAnotherCustomerOrAiSource() {
        stage("synthetic-encrypted-unified", now.plusSeconds(7200), false, true);
        inbox().accept(envelope("pending.synthetic.mid", now), InstagramConnectionMode.UNIFIED_LOGIN);
        assertThat(store.migration(integration).orElseThrow().status()).isEqualTo("UNIFIED_VERIFIED");
        assertThat(store.migration(integration).orElseThrow().webhookVerifiedAt()).isEqualTo(now);
        assertThat(inboxCount()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_messages WHERE conversation_id=?", Integer.class, conversation)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class)).isZero();
    }

    @Test void verifyMigrationIdentityPromotesStatusWhenWebhookAlreadyObserved() {
        stage("synthetic-encrypted-unified", now.plusSeconds(7200), false, false);
        inbox().accept(envelope("pending.synthetic.mid", now), InstagramConnectionMode.UNIFIED_LOGIN);
        assertThat(store.migration(integration).orElseThrow().status()).isEqualTo("UNIFIED_PENDING");
        assertThat(store.migration(integration).orElseThrow().identityVerified()).isFalse();
        assertThat(store.migration(integration).orElseThrow().webhookVerifiedAt()).isEqualTo(now);

        store.verifyMigrationIdentity(integration);
        var healed = store.migration(integration).orElseThrow();
        assertThat(healed.status()).isEqualTo("UNIFIED_VERIFIED");
        assertThat(healed.identityVerified()).isTrue();
    }

    @Test void activationAndRollbackRetainEventTimeSourceOwnershipAcrossDifferentProviderIds() {
        stage("synthetic-encrypted-unified", now.plusSeconds(7200), false, true);
        var inbox = inbox();
        inbox.accept(envelope("legacy.before", now), InstagramConnectionMode.INSTAGRAM_LOGIN);
        processed();
        transaction.executeWithoutResult(tx -> store.activate(store.lockSwitch(seller), store.migration(integration).orElseThrow(), now.plusMillis(10)));
        var active = store.seller(seller).orElseThrow();
        assertThat(active.id()).isEqualTo(integration);
        assertThat(active.mode()).isEqualTo(InstagramConnectionMode.UNIFIED_LOGIN);
        assertThat(active.generation()).isEqualTo(10);
        inbox.accept(envelope("unified.different-id.before", now), InstagramConnectionMode.UNIFIED_LOGIN);
        inbox.accept(envelope("legacy.before", now), InstagramConnectionMode.INSTAGRAM_LOGIN);
        inbox.accept(envelope("legacy.different-id.during", now.plusMillis(11)), InstagramConnectionMode.INSTAGRAM_LOGIN);
        inbox.accept(envelope("unified.during", now.plusMillis(11)), InstagramConnectionMode.UNIFIED_LOGIN);
        assertThat(inboxCount()).isEqualTo(2);
        processed();
        transaction.executeWithoutResult(tx -> store.rollback(store.lockSwitch(seller), store.migration(integration).orElseThrow(), now.plusMillis(20)));
        var restored = store.seller(seller).orElseThrow();
        assertThat(restored.id()).isEqualTo(integration);
        assertThat(restored.ciphertext()).isEqualTo("synthetic-encrypted-legacy");
        assertThat(restored.mode()).isEqualTo(InstagramConnectionMode.INSTAGRAM_LOGIN);
        assertThat(restored.generation()).isEqualTo(11);
        // Old deliveries remain assigned to their original epoch after rollback.
        inbox.accept(envelope("legacy.different-id.during", now.plusMillis(11)), InstagramConnectionMode.INSTAGRAM_LOGIN);
        inbox.accept(envelope("unified.during", now.plusMillis(11)), InstagramConnectionMode.UNIFIED_LOGIN);
        inbox.accept(envelope("unified.different-id.after", now.plusMillis(21)), InstagramConnectionMode.UNIFIED_LOGIN);
        inbox.accept(envelope("legacy.after", now.plusMillis(21)), InstagramConnectionMode.INSTAGRAM_LOGIN);
        assertThat(inboxCount()).isEqualTo(3);
        assertThat(jdbc.queryForList("SELECT provider_message_id FROM provider_webhook_inbox WHERE integration_id=? ORDER BY occurred_at", String.class, integration))
                .containsExactly("legacy.before", "unified.during", "legacy.after");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM instagram_connection_epochs WHERE integration_id=?", Integer.class, integration)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT provider_message_id FROM conversation_messages WHERE conversation_id=?", String.class, conversation))
                .isEqualTo("historical.original.provider.mid");
    }

    @Test void activationReconnectsDisconnectedLegacyRowAndOpensUnifiedSourceEpoch() {
        jdbc.update("UPDATE seller_integrations SET status='DISCONNECTED',token_ciphertext=NULL WHERE id=?", integration);
        stage("synthetic-encrypted-unified", now.plusSeconds(7200), false, true);
        transaction.executeWithoutResult(tx -> store.observeUnifiedWebhook(store.lockIngress(store.seller(seller).orElseThrow()), now));
        assertThat(store.migration(integration).orElseThrow().status()).isEqualTo("UNIFIED_VERIFIED");

        transaction.executeWithoutResult(tx -> store.activate(store.lockSwitch(seller), store.migration(integration).orElseThrow(), now.plusMillis(10)));

        var active = store.seller(seller).orElseThrow();
        assertThat(active.status()).isEqualTo("CONNECTED");
        assertThat(active.mode()).isEqualTo(InstagramConnectionMode.UNIFIED_LOGIN);
        assertThat(active.ciphertext()).isEqualTo("synthetic-encrypted-unified");
        assertThat(store.migration(integration).orElseThrow().status()).isEqualTo("UNIFIED_ACTIVE");
        assertThat(jdbc.queryForObject("SELECT connection_mode FROM instagram_connection_epochs WHERE integration_id=? AND ends_at IS NULL", String.class, integration))
                .isEqualTo("UNIFIED_LOGIN");
        assertThat(jdbc.queryForObject("SELECT legacy_status FROM instagram_unified_migrations WHERE integration_id=?", String.class, integration))
                .isEqualTo("DISCONNECTED");
    }

    @Test void disconnectThenUnifiedReconnectDirectlyActivatesAndRestoresOpenEpoch() {
        // Step 1: Seller is on UNIFIED_ACTIVE via direct activation
        transaction.executeWithoutResult(tx -> store.directActivateUnified(
                new InstagramOAuthStateStore.Binding(seller, 0, InstagramConnectionMode.UNIFIED_LOGIN),
                new InstagramApiClient.Profile(account, "unified_merchant", "PROFESSIONAL"),
                "synthetic-encrypted-unified-1", now.plusSeconds(7200), false, "biz_999",
                List.of("instagram_business_basic", "instagram_business_manage_messages"), now));

        var initial = store.seller(seller).orElseThrow();
        assertThat(initial.status()).isEqualTo("CONNECTED");
        assertThat(initial.mode()).isEqualTo(InstagramConnectionMode.UNIFIED_LOGIN);
        assertThat(store.migration(integration).orElseThrow().status()).isEqualTo("UNIFIED_ACTIVE");
        assertThat(store.migration(integration).orElseThrow().identityVerified()).isTrue();
        assertThat(store.migration(integration).orElseThrow().webhookVerifiedAt()).isNotNull();
        assertThat(store.admitSource(initial, InstagramConnectionMode.UNIFIED_LOGIN, now)).isTrue();

        // Step 2: Seller disconnects Instagram
        transaction.executeWithoutResult(tx -> store.disconnect(seller));
        var disconnected = store.seller(seller).orElseThrow();
        assertThat(disconnected.status()).isEqualTo("DISCONNECTED");
        assertThat(disconnected.ciphertext()).isNull();

        // Step 3: Seller reconnects via Unified Login
        var reconnected = transaction.execute(tx -> store.directActivateUnified(
                new InstagramOAuthStateStore.Binding(seller, disconnected.revision(), InstagramConnectionMode.UNIFIED_LOGIN),
                new InstagramApiClient.Profile(account, "unified_merchant", "PROFESSIONAL"),
                "synthetic-encrypted-unified-2", now.plusSeconds(7200), false, "biz_999",
                List.of("instagram_business_basic", "instagram_business_manage_messages"), now.plusSeconds(30)));

        assertThat(reconnected.status()).isEqualTo("CONNECTED");
        assertThat(reconnected.mode()).isEqualTo(InstagramConnectionMode.UNIFIED_LOGIN);
        assertThat(reconnected.ciphertext()).isEqualTo("synthetic-encrypted-unified-2");
        assertThat(reconnected.revision()).isEqualTo(disconnected.revision() + 1);

        var migration = store.migration(integration).orElseThrow();
        assertThat(migration.status()).isEqualTo("UNIFIED_ACTIVE");
        assertThat(migration.identityVerified()).isTrue();
        assertThat(migration.webhookVerifiedAt()).isNotNull();
        assertThat(migration.ciphertext()).isEqualTo("synthetic-encrypted-unified-2");
        assertThat(migration.failure()).isNull();

        assertThat(store.admitSource(reconnected, InstagramConnectionMode.UNIFIED_LOGIN, now.plusSeconds(30))).isTrue();
    }

    @Test void firstTimeSellerDirectActivationOnPostgresCreatesConnectedUnifiedRowAndEpoch() {
        UUID newSeller = UUID.randomUUID();
        String newAccount = "178499999999";
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'New seller',?,'test',NOW(),NOW())",
                newSeller, newSeller + "@example.test");
        try {
            var saved = transaction.execute(tx -> store.directActivateUnified(
                    new InstagramOAuthStateStore.Binding(newSeller, -1, InstagramConnectionMode.UNIFIED_LOGIN),
                    new InstagramApiClient.Profile(newAccount, "brand_new_merchant", "PROFESSIONAL"),
                    "synthetic-new-unified-cipher", now.plusSeconds(7200), false, "biz_brand_new",
                    List.of("instagram_business_basic", "instagram_business_manage_messages"), now));

            assertThat(saved.sellerId()).isEqualTo(newSeller);
            assertThat(saved.status()).isEqualTo("CONNECTED");
            assertThat(saved.mode()).isEqualTo(InstagramConnectionMode.UNIFIED_LOGIN);
            assertThat(saved.activeEpoch()).isEqualTo(InstagramConnectionMode.UNIFIED_LOGIN);
            assertThat(saved.accountId()).isEqualTo(newAccount);
            assertThat(saved.username()).isEqualTo("brand_new_merchant");

            var migration = store.migration(saved.id()).orElseThrow();
            assertThat(migration.status()).isEqualTo("UNIFIED_ACTIVE");
            assertThat(migration.identityVerified()).isTrue();
            assertThat(migration.webhookVerifiedAt()).isNotNull();

            assertThat(store.admitSource(saved, InstagramConnectionMode.UNIFIED_LOGIN, now)).isTrue();
        } finally {
            jdbc.update("DELETE FROM instagram_connection_epochs WHERE integration_id IN (SELECT id FROM seller_integrations WHERE seller_id=?)", newSeller);
            jdbc.update("DELETE FROM instagram_unified_migrations WHERE integration_id IN (SELECT id FROM seller_integrations WHERE seller_id=?)", newSeller);
            jdbc.update("DELETE FROM seller_integrations WHERE seller_id=?", newSeller);
            jdbc.update("DELETE FROM sellers WHERE id=?", newSeller);
        }
    }

    @Test void concurrentSameSourceReplayAndInactiveDeliveryPersistOneInboxRow() throws Exception {
        var inbox = inbox();
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(3)) {
            var one = workers.submit(() -> { await(start); inbox.accept(envelope("legacy.concurrent", now)); });
            var replay = workers.submit(() -> { await(start); inbox.accept(envelope("legacy.concurrent", now)); });
            var alternate = workers.submit(() -> { await(start); inbox.accept(envelope("unified.concurrent.different-mid", now), InstagramConnectionMode.UNIFIED_LOGIN); });
            start.countDown();
            one.get(10, TimeUnit.SECONDS); replay.get(10, TimeUnit.SECONDS); alternate.get(10, TimeUnit.SECONDS);
        }
        assertThat(inboxCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT provider_message_id FROM provider_webhook_inbox WHERE integration_id=?", String.class, integration))
                .isEqualTo("legacy.concurrent");
    }

    @Test void ingressLockSerializesSwitchSoAnAcceptedPendingEventCannotBeLost() throws Exception {
        stage("synthetic-encrypted-unified", now.plusSeconds(7200), false, true);
        var ingressLocked = new CountDownLatch(1);
        var releaseIngress = new CountDownLatch(1);
        var switchAttempting = new CountDownLatch(1);
        var switchAcquired = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var incoming = workers.submit(() -> transaction.executeWithoutResult(tx -> {
                store.lockIngress(store.seller(seller).orElseThrow());
                ingressLocked.countDown(); await(releaseIngress);
                inbox().accept(envelope("legacy.accepted.before.switch", now));
            }));
            assertThat(ingressLocked.await(10, TimeUnit.SECONDS)).isTrue();
            var switching = workers.submit(() -> transaction.execute(tx -> {
                switchAttempting.countDown();
                var locked = store.lockSwitch(seller); switchAcquired.countDown();
                // Production service applies this same guard while holding the switch lock.
                if (store.workPending(locked.id())) return false;
                store.activate(locked, store.migration(locked.id()).orElseThrow(), now.plusMillis(10));
                return true;
            }));
            try {
                assertThat(switchAttempting.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(switchAcquired.await(100, TimeUnit.MILLISECONDS)).isFalse();
            } finally { releaseIngress.countDown(); }
            incoming.get(10, TimeUnit.SECONDS);
            assertThat(switching.get(10, TimeUnit.SECONDS)).isFalse();
        } finally { releaseIngress.countDown(); }
        assertThat(store.seller(seller).orElseThrow().mode()).isEqualTo(InstagramConnectionMode.INSTAGRAM_LOGIN);
        assertThat(inboxCount()).isEqualTo(1);
        assertThat(store.workPending(integration)).isTrue();
    }

    @Test void staleRevisionAndForeignSellerCannotReplaceOrClaimAnotherAccountsCredential() {
        stage("first-unified-credential", now.plusSeconds(7200), false, true);
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> store.stageUnified(
                new InstagramOAuthStateStore.Binding(seller, 0, InstagramConnectionMode.UNIFIED_LOGIN), profile(), "stale-overwrite",
                now.plusSeconds(7200), false, "12345", InstagramApiClient.UNIFIED_SCOPES, true, now)))
                .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class, e -> assertThat(e.outcome()).isEqualTo("invalid_state"));
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> store.stageUnified(
                new InstagramOAuthStateStore.Binding(foreignSeller, -1, InstagramConnectionMode.UNIFIED_LOGIN), profile(), "foreign-overwrite",
                now.plusSeconds(7200), false, "12345", InstagramApiClient.UNIFIED_SCOPES, true, now)))
                .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class, e -> assertThat(e.outcome()).isEqualTo("account_in_use"));
        assertThat(store.migration(integration).orElseThrow().ciphertext()).isEqualTo("first-unified-credential");
        assertThat(store.seller(seller).orElseThrow().ciphertext()).isEqualTo("synthetic-encrypted-legacy");
        assertThat(store.seller(foreignSeller)).isEmpty();
    }

    @Test void explicitNonExpiringCandidateIsValidButUnknownExpiryAndLegacyNonExpiryAreRejected() {
        assertThatThrownBy(() -> stage("unknown-expiry", null, false, true)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(store.migration(integration)).isEmpty();
        assertThat(store.seller(seller).orElseThrow().revision()).isZero();
        assertThatThrownBy(() -> jdbc.update("UPDATE seller_integrations SET token_non_expiring=TRUE WHERE id=?", integration))
                .isInstanceOf(DataIntegrityViolationException.class);
        stage("explicit-non-expiring", null, true, true);
        assertThat(store.migration(integration).orElseThrow().nonExpiring()).isTrue();
        assertThat(store.migration(integration).orElseThrow().expiresAt()).isNull();
        assertThat(jdbc.queryForObject("SELECT token_type FROM instagram_unified_migrations WHERE integration_id=?", String.class, integration))
                .isEqualTo("BUSINESS_INTEGRATION_SYSTEM_USER");
    }

    @Test void reconnectingRestagesCredentialsAndClearsProofWithoutChangingTheActiveConnection() {
        stage("candidate-before-portfolio-change", now.plusSeconds(7200), false, true);
        transaction.executeWithoutResult(tx -> store.observeUnifiedWebhook(store.lockIngress(store.seller(seller).orElseThrow()), now));
        assertThat(store.migration(integration).orElseThrow().status()).isEqualTo("UNIFIED_VERIFIED");
        var canonical = store.seller(seller).orElseThrow();
        stage("candidate-after-portfolio-change", now.plusSeconds(14400), false, false);
        var candidate = store.migration(integration).orElseThrow();
        assertThat(candidate.status()).isEqualTo("UNIFIED_PENDING");
        assertThat(candidate.identityVerified()).isFalse();
        assertThat(candidate.webhookVerifiedAt()).isNull();
        assertThat(candidate.legacyCiphertext()).isEqualTo("synthetic-encrypted-legacy");
        assertThat(store.seller(seller).orElseThrow().ciphertext()).isEqualTo(canonical.ciphertext());
        assertThat(store.seller(seller).orElseThrow().generation()).isEqualTo(canonical.generation());
        transaction.executeWithoutResult(tx -> store.observeUnifiedWebhook(store.lockIngress(store.seller(seller).orElseThrow()), now));
        assertThat(store.migration(integration).orElseThrow().status()).isEqualTo("UNIFIED_PENDING");
    }

    @Test void olderWebhookAndMismatchedAccountCannotVerifyOrReplaceTheCandidate() {
        stage("retained-candidate", now.plusSeconds(7200), false, true);
        transaction.executeWithoutResult(tx -> store.observeUnifiedWebhook(store.lockIngress(store.seller(seller).orElseThrow()), now.minusSeconds(5)));
        assertThat(store.migration(integration).orElseThrow().webhookVerifiedAt()).isNull();
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> store.stageUnified(
                new InstagramOAuthStateStore.Binding(seller, store.seller(seller).orElseThrow().revision(), InstagramConnectionMode.UNIFIED_LOGIN),
                new InstagramApiClient.Profile("111111111111111", "same_display_name", "BUSINESS"), "wrong-account-credential",
                now.plusSeconds(7200), false, "12345", InstagramApiClient.UNIFIED_SCOPES, true, now)))
                .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class, e -> assertThat(e.outcome()).isEqualTo("account_mismatch"));
        assertThat(store.migration(integration).orElseThrow().ciphertext()).isEqualTo("retained-candidate");
        assertThat(store.seller(seller).orElseThrow().accountId()).isEqualTo(account);
    }

    @ParameterizedTest
    @ValueSource(strings = {"INBOX", "CHECKOUT"})
    void activationServiceRejectsRealPendingWorkAfterSuccessfulSyntheticProviderValidation(String pending) {
        var properties = new InstagramProperties(); properties.setEnabled(true); properties.setUnifiedEnabled(true);
        properties.setUnifiedSourceRoutingVerified(true); properties.setMetaAppSecret("synthetic-meta-secret");
        properties.setWebhookAppSecret("independent-synthetic-legacy-app-secret");
        properties.setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));
        var cipher = new IntegrationTokenCipher(properties);
        String token = "synthetic-unified-provider-token";
        stage(cipher.encrypt(token, seller + ":INSTAGRAM:" + account + ":UNIFIED_LOGIN"), now.plusSeconds(7200), false, true);
        transaction.executeWithoutResult(tx -> store.observeUnifiedWebhook(store.lockIngress(store.seller(seller).orElseThrow()), now));
        if ("INBOX".equals(pending)) inbox().accept(envelope("pending.accepted.legacy", now));
        else jdbc.update("UPDATE conversations SET checkout_context=jsonb_build_object('checkoutId',?::text,'createdAt',?::text) WHERE id=?",
                UUID.randomUUID().toString(), now.toString(), conversation);
        var api = mock(InstagramApiClient.class);
        when(api.unifiedTokenMetadata(token)).thenReturn(new InstagramApiClient.UnifiedToken(token, now.plusSeconds(7200), false, InstagramApiClient.UNIFIED_SCOPES, "12345"));
        when(api.assignedAccounts(token)).thenReturn(List.of(profile()));
        when(api.unifiedParticipants(account, token)).thenReturn(Set.of(CUSTOMER));
        var service = new InstagramIntegrationService(properties, api, store, cipher, Clock.fixed(now, ZoneOffset.UTC), transactionManager, event -> {});
        assertThatThrownBy(() -> service.activateUnified(seller)).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getReason()).isEqualTo("INSTAGRAM_MIGRATION_WORK_PENDING"));
        assertThat(store.seller(seller).orElseThrow().mode()).isEqualTo(InstagramConnectionMode.INSTAGRAM_LOGIN);
        assertThat(store.seller(seller).orElseThrow().ciphertext()).isEqualTo("synthetic-encrypted-legacy");
        assertThat(store.migration(integration).orElseThrow().status()).isEqualTo("UNIFIED_VERIFIED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM instagram_connection_epochs", Integer.class)).isZero();
    }

    @Test void checkoutQuiescenceGuardOnlyReleasesTerminalOrExpiredContextsAndIsIntegrationScoped() {
        assertThat(store.workPending(integration)).isFalse();
        jdbc.update("UPDATE conversations SET checkout_context=jsonb_build_object('checkoutId',?::text,'createdAt',?::text) WHERE id=?",
                UUID.randomUUID().toString(), now.toString(), conversation);
        assertThat(store.workPending(integration)).isTrue();
        assertThat(store.workPending(UUID.randomUUID())).isFalse();
        jdbc.update("UPDATE conversations SET checkout_context=checkout_context || jsonb_build_object('orderId',?::text) WHERE id=?", UUID.randomUUID().toString(), conversation);
        assertThat(store.workPending(integration)).isFalse();
        jdbc.update("UPDATE conversations SET checkout_context=(checkout_context-'orderId') || jsonb_build_object('cancelledAt',?::text) WHERE id=?", now.toString(), conversation);
        assertThat(store.workPending(integration)).isFalse();
        jdbc.update("UPDATE conversations SET checkout_context=(checkout_context-'cancelledAt') || jsonb_build_object('createdAt',?::text) WHERE id=?", now.minusSeconds(25 * 3600).toString(), conversation);
        assertThat(store.workPending(integration)).isFalse();
        jdbc.update("UPDATE conversations SET checkout_context=checkout_context-'createdAt' WHERE id=?", conversation);
        assertThat(store.workPending(integration)).isTrue();
    }

    @Test void unprovedLatePreviousSourceSenderIsDurablyQuarantinedBeforeConversationOrAiDispatch() {
        stage("synthetic-encrypted-unified", now.plusSeconds(7200), false, true);
        transaction.executeWithoutResult(tx -> store.activate(store.lockSwitch(seller), store.migration(integration).orElseThrow(), now.plusMillis(10)));
        String lateSender = "555555555555555";
        var properties = new InstagramProperties(); properties.setEnabled(true); properties.setUnifiedEnabled(true);
        var conversations = mock(ConversationService.class);
        var integrations = mock(InstagramIntegrationService.class);
        when(integrations.verifyRecipient(seller, 10L, lateSender)).thenReturn(false);
        var inbox = new InstagramWebhookInbox(jdbc, store, conversations, transactionManager,
                new SimpleMeterRegistry(), Clock.fixed(now.plusSeconds(2), ZoneOffset.UTC), properties);
        inbox.setIntegrations(integrations);
        var payload = envelope("legacy.late.unproved.sender", now.plusMillis(1));
        ((ObjectNode) payload.path("entry").get(0).path("messaging").get(0).path("sender")).put("id", lateSender);
        inbox.accept(payload, InstagramConnectionMode.INSTAGRAM_LOGIN);
        assertThat(inboxCount()).isEqualTo(1);
        for (int attempt = 0; attempt < 5; attempt++) {
            jdbc.update("UPDATE provider_webhook_inbox SET available_at=NOW() WHERE integration_id=?", integration);
            inbox.drain();
        }
        assertThat(jdbc.queryForMap("SELECT status,attempts,sender_id,content,source_connection_mode FROM provider_webhook_inbox WHERE integration_id=?", integration))
                .containsEntry("status", "FAILED").containsEntry("attempts", 5)
                .containsEntry("sender_id", lateSender).containsEntry("content", "Synthetic isolated customer question")
                .containsEntry("source_connection_mode", "INSTAGRAM_LOGIN");
        verify(integrations, times(5)).verifyRecipient(seller, 10L, lateSender);
        verifyNoInteractions(conversations);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversations WHERE seller_id=?", Integer.class, seller)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_messages WHERE conversation_id=?", Integer.class, conversation)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class)).isZero();
    }

    @Test void verifiedLatePreviousSourceSenderReachesTheExistingConversationContractExactlyOnce() {
        stage("synthetic-encrypted-unified", now.plusSeconds(7200), false, true);
        transaction.executeWithoutResult(tx -> store.activate(store.lockSwitch(seller), store.migration(integration).orElseThrow(), now.plusMillis(10)));
        String lateSender = "555555555555555";
        var properties = new InstagramProperties(); properties.setEnabled(true); properties.setUnifiedEnabled(true);
        var conversations = mock(ConversationService.class);
        var integrations = mock(InstagramIntegrationService.class);
        when(integrations.verifyRecipient(seller, 10L, lateSender)).thenReturn(true);
        var inbox = new InstagramWebhookInbox(jdbc, store, conversations, transactionManager,
                new SimpleMeterRegistry(), Clock.fixed(now.plusSeconds(2), ZoneOffset.UTC), properties);
        inbox.setIntegrations(integrations);
        var payload = envelope("legacy.late.verified.sender", now.plusMillis(1));
        ((ObjectNode) payload.path("entry").get(0).path("messaging").get(0).path("sender")).put("id", lateSender);
        inbox.accept(payload, InstagramConnectionMode.INSTAGRAM_LOGIN); inbox.drain();
        inbox.accept(payload, InstagramConnectionMode.INSTAGRAM_LOGIN); inbox.drain();
        verify(integrations).verifyRecipient(seller, 10L, lateSender);
        verify(conversations).recordProviderMessage(eq(seller), eq(integration), eq("INSTAGRAM"), eq(lateSender),
                eq("legacy.late.verified.sender"), eq("Synthetic isolated customer question"), eq("CUSTOMER"), eq(now.plusMillis(1)), any(InstagramSourceMetadata.class));
        verifyNoMoreInteractions(conversations);
        assertThat(inboxCount()).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT status,attempts,content FROM provider_webhook_inbox WHERE integration_id=?", integration))
                .containsEntry("status", "PROCESSED").containsEntry("attempts", 0).containsEntry("content", "");
    }

    private SellerIntegrationStore.Integration stage(String encrypted, Instant expires, boolean nonExpiring, boolean identity) {
        return transaction.execute(tx -> store.stageUnified(new InstagramOAuthStateStore.Binding(seller,
                store.seller(seller).orElseThrow().revision(), InstagramConnectionMode.UNIFIED_LOGIN), profile(), encrypted,
                expires, nonExpiring, "12345", InstagramApiClient.UNIFIED_SCOPES, identity, now.minusMillis(1)));
    }
    private InstagramApiClient.Profile profile() { return new InstagramApiClient.Profile(account, "unified_merchant", "BUSINESS"); }
    private InstagramWebhookInbox inbox() {
        var properties = new InstagramProperties(); properties.setEnabled(true); properties.setUnifiedEnabled(true);
        return new InstagramWebhookInbox(jdbc, store, mock(ConversationService.class), transactionManager,
                new SimpleMeterRegistry(), Clock.fixed(now.plusSeconds(2), ZoneOffset.UTC), properties);
    }
    private ObjectNode envelope(String mid, Instant occurredAt) {
        var mapper = new ObjectMapper();
        ObjectNode root = mapper.createObjectNode().put("object", "instagram");
        ObjectNode event = root.putArray("entry").addObject().put("id", account).putArray("messaging").addObject()
                .put("timestamp", occurredAt.toEpochMilli());
        event.putObject("sender").put("id", CUSTOMER); event.putObject("recipient").put("id", account);
        event.putObject("message").put("mid", mid).put("text", "Synthetic isolated customer question");
        return root;
    }
    private int inboxCount() { return jdbc.queryForObject("SELECT count(*) FROM provider_webhook_inbox WHERE integration_id=?", Integer.class, integration); }
    private void processed() { jdbc.update("UPDATE provider_webhook_inbox SET status='PROCESSED' WHERE integration_id=?", integration); }
    private static void await(CountDownLatch latch) {
        try { if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Database lock barrier timed out"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }
}
