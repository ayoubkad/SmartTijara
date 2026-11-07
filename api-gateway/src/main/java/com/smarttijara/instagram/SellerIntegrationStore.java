package com.smarttijara.instagram;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class SellerIntegrationStore {
    private final JdbcTemplate jdbc;

    public Optional<Integration> seller(UUID sellerId) {
        return jdbc.query("SELECT * FROM seller_integrations WHERE seller_id=? AND provider='INSTAGRAM'", this::map, sellerId).stream().findFirst();
    }
    public Optional<Integration> account(String accountId) {
        return jdbc.query("SELECT * FROM seller_integrations WHERE provider_account_id=? AND provider='INSTAGRAM'", this::map, accountId).stream().findFirst();
    }
    public Integration lockIngress(Integration value) {
        return jdbc.query("SELECT * FROM seller_integrations WHERE id=? FOR UPDATE", this::map, value.id())
                .stream().findFirst().orElseThrow(() -> new InstagramApiClient.ConnectionFailure("account_mismatch"));
    }

    /** The source is selected by event time, never by comparing IDs across login products. */
    public boolean admitSource(Integration value, InstagramConnectionMode source, Instant occurredAt) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT CASE WHEN EXISTS(SELECT 1 FROM instagram_connection_epochs WHERE integration_id=?)
                    THEN EXISTS(SELECT 1 FROM instagram_connection_epochs WHERE integration_id=? AND connection_mode=?
                        AND starts_at<=? AND (ends_at IS NULL OR ?<ends_at))
                    ELSE ?='INSTAGRAM_LOGIN' END
                """, Boolean.class, value.id(), value.id(), source.name(), Timestamp.from(occurredAt), Timestamp.from(occurredAt), source.name()));
    }

    public Optional<InstagramConnectionMode> activeEpoch(UUID integrationId) {
        return jdbc.query("SELECT connection_mode FROM instagram_connection_epochs WHERE integration_id=? AND ends_at IS NULL",
                (rs, row) -> InstagramConnectionMode.valueOf(rs.getString("connection_mode")), integrationId).stream().findFirst();
    }

    public Optional<Migration> migration(UUID integrationId) {
        return jdbc.query("SELECT * FROM instagram_unified_migrations WHERE integration_id=?", (rs, row) -> new Migration(
                rs.getObject("integration_id", UUID.class), rs.getString("token_ciphertext"), instant(rs,"token_expires_at"),
                rs.getBoolean("token_non_expiring"), rs.getString("client_business_id"), splitScopes(rs.getString("scopes")),
                rs.getString("username"), rs.getString("account_type"), rs.getString("status"), rs.getBoolean("identity_verified"),
                instant(rs,"webhook_verified_at"), rs.getString("failure"), rs.getString("legacy_token_ciphertext"),
                instant(rs,"legacy_token_expires_at"), splitScopes(rs.getString("legacy_scopes")), rs.getString("legacy_status"),
                instant(rs,"created_at")), integrationId).stream().findFirst();
    }

    public Integration stageUnified(InstagramOAuthStateStore.Binding binding, InstagramApiClient.Profile profile,
                                    String encrypted, Instant expires, boolean nonExpiring, String businessId,
                                    List<String> scopes, boolean identityVerified, Instant now) {
        lockSeller(binding.sellerId());
        var old = seller(binding.sellerId()).orElse(null);
        if (old != null) old = lockIngress(old);
        if ((old == null ? -1L : old.revision()) != binding.revision()) throw new InstagramApiClient.ConnectionFailure("invalid_state");
        if (old != null && !old.accountId().equals(profile.accountId())) throw new InstagramApiClient.ConnectionFailure("account_mismatch");
        var owner = account(profile.accountId()).orElse(null);
        if (owner != null && !owner.sellerId().equals(binding.sellerId())) throw new InstagramApiClient.ConnectionFailure("account_in_use");
        if (old == null) {
            jdbc.update("""
                    INSERT INTO seller_integrations(seller_id,provider,provider_account_id,username,account_type,status)
                    VALUES(?,'INSTAGRAM',?,?,?,'DISCONNECTED')
                    """, binding.sellerId(), profile.accountId(), profile.username(), profile.accountType());
            old = seller(binding.sellerId()).orElseThrow();
        }
        jdbc.update("""
                INSERT INTO instagram_unified_migrations(integration_id,token_ciphertext,token_expires_at,token_non_expiring,
                    client_business_id,scopes,username,account_type,status,identity_verified,legacy_token_ciphertext,
                    legacy_token_expires_at,legacy_scopes,legacy_status,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,'UNIFIED_PENDING',?,?,?,?,?,?,?)
                ON CONFLICT(integration_id) DO UPDATE SET token_ciphertext=EXCLUDED.token_ciphertext,
                    token_expires_at=EXCLUDED.token_expires_at,token_non_expiring=EXCLUDED.token_non_expiring,
                    client_business_id=EXCLUDED.client_business_id,scopes=EXCLUDED.scopes,username=EXCLUDED.username,
                    account_type=EXCLUDED.account_type,status='UNIFIED_PENDING',identity_verified=EXCLUDED.identity_verified,
                    webhook_verified_at=NULL,failure=NULL,created_at=EXCLUDED.created_at,updated_at=EXCLUDED.updated_at
                """, old.id(), encrypted, timestamp(expires), nonExpiring, businessId, String.join(",", scopes), profile.username(),
                profile.accountType(), identityVerified, old.mode()==InstagramConnectionMode.INSTAGRAM_LOGIN ? old.ciphertext() : null,
                timestamp(old.mode()==InstagramConnectionMode.INSTAGRAM_LOGIN ? old.expiresAt() : null), String.join(",", old.scopes()),
                old.status(), Timestamp.from(now), Timestamp.from(now));
        jdbc.update("UPDATE seller_integrations SET revision=revision+1 WHERE id=?",old.id());
        return seller(binding.sellerId()).orElseThrow();
    }

    public Integration directActivateUnified(InstagramOAuthStateStore.Binding binding, InstagramApiClient.Profile profile,
                                             String encrypted, Instant expires, boolean nonExpiring, String businessId,
                                             List<String> scopes, Instant now) {
        lockSeller(binding.sellerId());
        var old = seller(binding.sellerId()).orElse(null);
        if (old != null) old = lockIngress(old);
        if ((old == null ? -1L : old.revision()) != binding.revision()) throw new InstagramApiClient.ConnectionFailure("invalid_state");
        if (old != null && !old.accountId().equals(profile.accountId())) throw new InstagramApiClient.ConnectionFailure("account_mismatch");
        var owner = account(profile.accountId()).orElse(null);
        if (owner != null && !owner.sellerId().equals(binding.sellerId())) throw new InstagramApiClient.ConnectionFailure("account_in_use");

        UUID integrationId;
        if (old == null) {
            integrationId = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,username,account_type,
                        token_ciphertext,token_expires_at,token_non_expiring,scopes,status,connection_mode,
                        revision,connection_generation,created_at,updated_at)
                    VALUES(?,?,'INSTAGRAM',?,?,?,?,?,?,?,'CONNECTED','UNIFIED_LOGIN',0,0,?,?)
                    """, integrationId, binding.sellerId(), profile.accountId(), profile.username(), profile.accountType(),
                    encrypted, timestamp(expires), nonExpiring, String.join(",", scopes), Timestamp.from(now), Timestamp.from(now));
        } else {
            integrationId = old.id();
            jdbc.queryForList("""
                    SELECT id FROM conversations WHERE seller_id=? AND integration_id=? AND channel='INSTAGRAM'
                    ORDER BY id FOR UPDATE
                    """, binding.sellerId(), old.id());
            jdbc.update("""
                    UPDATE conversation_messages SET ai_processing_status='SKIPPED',ai_updated_at=NOW()
                    WHERE seller_id=? AND integration_id=? AND role='CUSTOMER'
                        AND ai_processing_status IN ('QUEUED','DISPATCHED','GENERATING')
                    """, binding.sellerId(), old.id());
            jdbc.update("""
                    UPDATE seller_integrations SET connection_mode='UNIFIED_LOGIN',token_ciphertext=?,token_expires_at=?,token_non_expiring=?,
                        username=?,account_type=?,scopes=?,status='CONNECTED',revision=revision+1,connection_generation=connection_generation+1,updated_at=NOW()
                    WHERE id=?
                    """, encrypted, timestamp(expires), nonExpiring, profile.username(), profile.accountType(), String.join(",", scopes), old.id());
        }

        selectSource(integrationId, old == null ? InstagramConnectionMode.UNIFIED_LOGIN : old.mode(), InstagramConnectionMode.UNIFIED_LOGIN, now);

        jdbc.update("""
                INSERT INTO instagram_unified_migrations(integration_id,token_ciphertext,token_expires_at,token_non_expiring,
                    client_business_id,scopes,username,account_type,status,identity_verified,webhook_verified_at,failure,
                    legacy_token_ciphertext,legacy_token_expires_at,legacy_scopes,legacy_status,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,'UNIFIED_ACTIVE',TRUE,?,NULL,?,?,?,?,?,?)
                ON CONFLICT(integration_id) DO UPDATE SET token_ciphertext=EXCLUDED.token_ciphertext,
                    token_expires_at=EXCLUDED.token_expires_at,token_non_expiring=EXCLUDED.token_non_expiring,
                    client_business_id=EXCLUDED.client_business_id,scopes=EXCLUDED.scopes,username=EXCLUDED.username,
                    account_type=EXCLUDED.account_type,status='UNIFIED_ACTIVE',identity_verified=TRUE,
                    webhook_verified_at=COALESCE(instagram_unified_migrations.webhook_verified_at, EXCLUDED.webhook_verified_at),
                    failure=NULL,updated_at=EXCLUDED.updated_at
                """, integrationId, encrypted, timestamp(expires), nonExpiring, businessId, String.join(",", scopes),
                profile.username(), profile.accountType(), Timestamp.from(now),
                old != null && old.mode() == InstagramConnectionMode.INSTAGRAM_LOGIN ? old.ciphertext() : null,
                timestamp(old != null && old.mode() == InstagramConnectionMode.INSTAGRAM_LOGIN ? old.expiresAt() : null),
                old != null ? String.join(",", old.scopes()) : "",
                old != null ? old.status() : null,
                Timestamp.from(now), Timestamp.from(now));

        return seller(binding.sellerId()).orElseThrow();
    }

    public void observeUnifiedWebhook(Integration integration, Instant occurredAt) {
        jdbc.update("""
                UPDATE instagram_unified_migrations SET webhook_verified_at=?,
                    status=CASE WHEN identity_verified THEN 'UNIFIED_VERIFIED' ELSE 'UNIFIED_PENDING' END,updated_at=NOW()
                WHERE integration_id=? AND status IN ('UNIFIED_PENDING','UNIFIED_VERIFIED') AND created_at<=?
                    AND (token_non_expiring OR token_expires_at>NOW())
                """, Timestamp.from(occurredAt), integration.id(), Timestamp.from(occurredAt));
    }

    public void verifyMigrationIdentity(UUID integrationId) {
        jdbc.update("""
                UPDATE instagram_unified_migrations SET identity_verified=TRUE,
                    status=CASE WHEN webhook_verified_at IS NOT NULL THEN 'UNIFIED_VERIFIED' ELSE 'UNIFIED_PENDING' END,
                    updated_at=NOW()
                WHERE integration_id=? AND status IN ('UNIFIED_PENDING','UNIFIED_VERIFIED')
                """, integrationId);
    }

    public void failMigration(UUID integrationId, String failure) {
        jdbc.update("UPDATE instagram_unified_migrations SET status='MIGRATION_FAILED',failure=?,updated_at=NOW() WHERE integration_id=?", failure, integrationId);
    }
    public void bindUnifiedConfiguration(UUID integrationId,String appId,String configId) {
        jdbc.update("UPDATE instagram_unified_migrations SET meta_app_id=?,oauth_config_id=? WHERE integration_id=?",appId,configId,integrationId);
    }
    public boolean configurationMatches(UUID integrationId,String appId,String configId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM instagram_unified_migrations WHERE integration_id=? AND meta_app_id=? AND oauth_config_id=?)",
                Boolean.class,integrationId,appId,configId));
    }

    public List<String> customerIds(UUID integrationId) {
        return jdbc.queryForList("SELECT provider_external_id FROM conversations WHERE integration_id=? AND channel='INSTAGRAM'",String.class,integrationId);
    }

    /** Lock conversations before integration, the same order as a provider send/reconnect. */
    public Integration lockSwitch(UUID sellerId) {
        lockSeller(sellerId);
        var value=seller(sellerId).orElseThrow(() -> new InstagramApiClient.ConnectionFailure("account_mismatch"));
        jdbc.queryForList("SELECT id FROM conversations WHERE seller_id=? AND integration_id=? ORDER BY id FOR UPDATE",sellerId,value.id());
        return lockIngress(value);
    }

    public boolean workPending(UUID integrationId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM provider_webhook_inbox WHERE integration_id=? AND status IN ('PENDING','FAILED'))
                    OR EXISTS(SELECT 1 FROM conversation_messages WHERE integration_id=? AND
                        (ai_processing_status IN ('QUEUED','DISPATCHED','GENERATING') OR delivery_status='SENDING'))
                    OR EXISTS(SELECT 1 FROM conversations WHERE integration_id=? AND checkout_context IS NOT NULL
                        AND checkout_context->>'orderId' IS NULL AND checkout_context->>'cancelledAt' IS NULL
                        AND COALESCE(NULLIF(checkout_context->>'createdAt','')::timestamptz,NOW())>NOW()-INTERVAL '24 hours')
                """,Boolean.class,integrationId,integrationId,integrationId));
    }

    public void activate(Integration current, Migration candidate, Instant now) {
        if (current.mode()==InstagramConnectionMode.INSTAGRAM_LOGIN) {
            int migrationUpdated=jdbc.update("""
                    UPDATE instagram_unified_migrations SET legacy_token_ciphertext=?,legacy_token_expires_at=?,legacy_scopes=?,legacy_status=? WHERE integration_id=?
                    """,current.ciphertext(),timestamp(current.expiresAt()),String.join(",",current.scopes()),current.status(),current.id());
            if (migrationUpdated!=1) throw new IllegalStateException("Unified migration record changed during activation");
        }
        selectSource(current,InstagramConnectionMode.UNIFIED_LOGIN,now);
        int integrationUpdated=jdbc.update("""
                UPDATE seller_integrations SET connection_mode='UNIFIED_LOGIN',token_ciphertext=?,token_expires_at=?,token_non_expiring=?,
                    username=?,account_type=?,scopes=?,status='CONNECTED',revision=revision+1,connection_generation=connection_generation+1,updated_at=NOW()
                WHERE id=?
                """,candidate.ciphertext(),timestamp(candidate.expiresAt()),candidate.nonExpiring(),candidate.username(),candidate.accountType(),String.join(",",candidate.scopes()),current.id());
        if (integrationUpdated!=1) throw new IllegalStateException("Instagram integration changed during activation");
        int migrationUpdated=jdbc.update("UPDATE instagram_unified_migrations SET status='UNIFIED_ACTIVE',token_expires_at=?,token_non_expiring=?,scopes=?,failure=NULL,updated_at=NOW() WHERE integration_id=?",
                timestamp(candidate.expiresAt()),candidate.nonExpiring(),String.join(",",candidate.scopes()),current.id());
        if (migrationUpdated!=1) throw new IllegalStateException("Unified migration record changed during activation");
    }

    public void rollback(Integration current, Migration saved, Instant now) {
        selectSource(current,InstagramConnectionMode.INSTAGRAM_LOGIN,now);
        jdbc.update("""
                UPDATE seller_integrations SET connection_mode='INSTAGRAM_LOGIN',token_ciphertext=?,token_expires_at=?,token_non_expiring=FALSE,
                    scopes=?,status='CONNECTED',revision=revision+1,connection_generation=connection_generation+1,updated_at=NOW() WHERE id=?
                """,saved.legacyCiphertext(),timestamp(saved.legacyExpiresAt()),String.join(",",saved.legacyScopes()),current.id());
        jdbc.update("UPDATE instagram_unified_migrations SET status='UNIFIED_VERIFIED',updated_at=NOW() WHERE integration_id=?",current.id());
    }

    public void selectSource(Integration current, InstagramConnectionMode next, Instant now) {
        selectSource(current.id(), current.mode(), next, now);
    }

    public void selectSource(UUID integrationId, InstagramConnectionMode currentMode, InstagramConnectionMode next, Instant now) {
        boolean alreadyActive = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM instagram_connection_epochs WHERE integration_id=? AND connection_mode=? AND ends_at IS NULL)",
                Boolean.class, integrationId, next.name()));
        if (alreadyActive) return;

        boolean anyEpochs = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM instagram_connection_epochs WHERE integration_id=?)",
                Boolean.class, integrationId));

        Instant boundary = jdbc.queryForObject("""
                SELECT GREATEST(?::timestamptz,
                    (SELECT MAX(occurred_at)+INTERVAL '1 millisecond' FROM provider_webhook_inbox WHERE integration_id=?),
                    (SELECT MAX(starts_at)+INTERVAL '1 millisecond' FROM instagram_connection_epochs WHERE integration_id=?))
                """, (rs, row) -> {
                    Timestamp ts = rs.getTimestamp(1);
                    return ts == null ? now.truncatedTo(java.time.temporal.ChronoUnit.MILLIS) : ts.toInstant();
                }, Timestamp.from(now.truncatedTo(java.time.temporal.ChronoUnit.MILLIS)), integrationId, integrationId);

        if (boundary == null) {
            boundary = now.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        }

        if (!anyEpochs) {
            if (currentMode == next) {
                jdbc.update("INSERT INTO instagram_connection_epochs(integration_id,starts_at,connection_mode) VALUES(?,TIMESTAMPTZ 'epoch',?)",
                        integrationId, next.name());
                return;
            }
            jdbc.update("""
                    INSERT INTO instagram_connection_epochs(integration_id,starts_at,ends_at,connection_mode)
                    VALUES(?,TIMESTAMPTZ 'epoch',?,?)
                    """, integrationId, Timestamp.from(boundary), currentMode.name());
            jdbc.update("INSERT INTO instagram_connection_epochs(integration_id,starts_at,connection_mode) VALUES(?,?,?)",
                    integrationId, Timestamp.from(boundary), next.name());
            return;
        }

        jdbc.update("UPDATE instagram_connection_epochs SET ends_at=? WHERE integration_id=? AND ends_at IS NULL",
                Timestamp.from(boundary), integrationId);
        jdbc.update("INSERT INTO instagram_connection_epochs(integration_id,starts_at,connection_mode) VALUES(?,?,?)",
                integrationId, Timestamp.from(boundary), next.name());
    }
    public void lockSeller(UUID sellerId) {
        if (jdbc.queryForList("SELECT id FROM sellers WHERE id=? FOR UPDATE", sellerId).isEmpty())
            throw new InstagramApiClient.ConnectionFailure("invalid_state");
    }
    public Integration save(UUID sellerId, long expectedRevision, InstagramApiClient.Profile profile,
                            String encrypted, Instant expires, List<String> scopes) {
        lockSeller(sellerId);
        Integration old = seller(sellerId).orElse(null);
        if ((old == null ? -1L : old.revision()) != expectedRevision) throw new InstagramApiClient.ConnectionFailure("invalid_state");
        if (old != null && !old.accountId().equals(profile.accountId())) throw new InstagramApiClient.ConnectionFailure("account_mismatch");
        Integration owner = account(profile.accountId()).orElse(null);
        if (owner != null && !owner.sellerId().equals(sellerId)) throw new InstagramApiClient.ConnectionFailure("account_in_use");
        if (old == null) {
            jdbc.update("""
                    INSERT INTO seller_integrations(seller_id,provider,provider_account_id,username,account_type,token_ciphertext,token_expires_at,scopes,status)
                    VALUES(?,'INSTAGRAM',?,?,?,?,?,?,'CONNECTED')
                    """, sellerId, profile.accountId(), profile.username(), profile.accountType(), encrypted, Timestamp.from(expires), String.join(",", scopes));
        } else {
            // Serialize reconnect with a send already in progress. Sources claimed
            // under the previous connection must not send with the new credential.
            jdbc.queryForList("""
                    SELECT id FROM conversations WHERE seller_id=? AND integration_id=? AND channel='INSTAGRAM'
                    ORDER BY id FOR UPDATE
                    """, sellerId, old.id());
            jdbc.update("""
                    UPDATE conversation_messages SET ai_processing_status='SKIPPED',ai_updated_at=NOW()
                    WHERE seller_id=? AND integration_id=? AND role='CUSTOMER'
                        AND ai_processing_status IN ('QUEUED','DISPATCHED','GENERATING')
                    """, sellerId, old.id());
            jdbc.update("""
                    UPDATE seller_integrations SET username=?,account_type=?,token_ciphertext=?,token_expires_at=?,scopes=?,
                    status='CONNECTED',revision=revision+1,connection_generation=connection_generation+1,updated_at=NOW() WHERE id=?
                    """, profile.username(), profile.accountType(), encrypted, Timestamp.from(expires), String.join(",", scopes), old.id());
        }
        return seller(sellerId).orElseThrow();
    }
    public boolean invalidate(Integration value, String status) {
        return jdbc.update("""
                UPDATE seller_integrations SET status=?,token_ciphertext=NULL,revision=revision+1,connection_generation=connection_generation+1,updated_at=NOW()
                WHERE id=? AND revision=?
                """, status, value.id(), value.revision()) == 1;
    }
    public void disconnect(UUID sellerId) {
        // Merchant intention wins over an in-flight token renewal; renewal CAS can no longer restore the credential.
        jdbc.update("""
                UPDATE seller_integrations SET status='DISCONNECTED',token_ciphertext=NULL,revision=revision+1,
                connection_generation=connection_generation+1,updated_at=NOW() WHERE seller_id=? AND provider='INSTAGRAM'
                """, sellerId);
    }
    public boolean renew(Integration value, String encrypted, Instant expires) {
        return jdbc.update("""
                UPDATE seller_integrations SET token_ciphertext=?,token_expires_at=?,revision=revision+1,updated_at=NOW()
                WHERE id=? AND revision=? AND status='CONNECTED'
                """, encrypted, Timestamp.from(expires), value.id(), value.revision()) == 1;
    }
    public void updateUnifiedLifecycle(Integration value,InstagramApiClient.UnifiedToken metadata) {
        jdbc.update("""
                UPDATE seller_integrations SET token_expires_at=?,token_non_expiring=?,revision=revision+1
                WHERE id=? AND revision=? AND connection_mode='UNIFIED_LOGIN' AND status='CONNECTED'
                """,timestamp(metadata.expiresAt()),metadata.nonExpiring(),value.id(),value.revision());
    }
    public List<Integration> connected() {
        return jdbc.query("SELECT * FROM seller_integrations WHERE provider='INSTAGRAM' AND status='CONNECTED' ORDER BY token_expires_at LIMIT 1000", this::map);
    }
    private Integration map(ResultSet rs, int row) throws SQLException {
        Timestamp expires = rs.getTimestamp("token_expires_at"), updated = rs.getTimestamp("updated_at");
        String scopes = rs.getString("scopes");
        return new Integration(rs.getObject("id", UUID.class), rs.getObject("seller_id", UUID.class), rs.getString("provider_account_id"),
                rs.getString("username"), rs.getString("account_type"), rs.getString("token_ciphertext"),
                expires == null ? null : expires.toInstant(), scopes.isBlank() ? List.of() : Arrays.asList(scopes.split(",")),
                rs.getString("status"), rs.getLong("revision"), updated.toInstant(), rs.getLong("connection_generation"),
                InstagramConnectionMode.valueOf(rs.getString("connection_mode")),rs.getBoolean("token_non_expiring"));
    }
    public record Integration(UUID id, UUID sellerId, String accountId, String username, String accountType,
                              String ciphertext, Instant expiresAt, List<String> scopes, String status, long revision, Instant updatedAt, long generation,
                              InstagramConnectionMode mode,boolean nonExpiring) {
        public Integration(UUID id,UUID sellerId,String accountId,String username,String accountType,String ciphertext,Instant expiresAt,List<String> scopes,
                           String status,long revision,Instant updatedAt,long generation) {
            this(id,sellerId,accountId,username,accountType,ciphertext,expiresAt,scopes,status,revision,updatedAt,generation,InstagramConnectionMode.INSTAGRAM_LOGIN,false);
        }
        public String encryptionContext() { return sellerId + ":INSTAGRAM:" + accountId + (mode==InstagramConnectionMode.UNIFIED_LOGIN ? ":UNIFIED_LOGIN" : ""); }
        public InstagramConnectionMode activeEpoch() { return mode; }
        public InstagramConnectionMode connectionMode() { return mode; }
        @Override public String toString() { return "SellerIntegration[id=" + id + ",status=" + status + "]"; }
    }
    public record Migration(UUID integrationId,String ciphertext,Instant expiresAt,boolean nonExpiring,String businessId,List<String> scopes,
                            String username,String accountType,String status,boolean identityVerified,Instant webhookVerifiedAt,String failure,
                            String legacyCiphertext,Instant legacyExpiresAt,List<String> legacyScopes,String legacyStatus,Instant createdAt) {
        public Migration withLifecycle(InstagramApiClient.UnifiedToken checked) {
            return new Migration(integrationId,ciphertext,checked.expiresAt(),checked.nonExpiring(),businessId,checked.scopes(),username,accountType,
                    status,identityVerified,webhookVerifiedAt,failure,legacyCiphertext,legacyExpiresAt,legacyScopes,legacyStatus,createdAt);
        }
        @Override public String toString(){return "InstagramMigration[integrationId="+integrationId+",status="+status+"]";}
    }
    private static Timestamp timestamp(Instant value) {return value==null ? null : Timestamp.from(value);}
    private static Instant instant(ResultSet rs,String name) throws SQLException {var value=rs.getTimestamp(name);return value==null ? null : value.toInstant();}
    private static List<String> splitScopes(String value){return value==null || value.isBlank() ? List.of() : Arrays.asList(value.split(","));}
}
