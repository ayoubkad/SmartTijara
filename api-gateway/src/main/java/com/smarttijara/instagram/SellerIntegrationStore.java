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
    public List<Integration> connected() {
        return jdbc.query("SELECT * FROM seller_integrations WHERE provider='INSTAGRAM' AND status='CONNECTED' ORDER BY token_expires_at LIMIT 1000", this::map);
    }
    private Integration map(ResultSet rs, int row) throws SQLException {
        Timestamp expires = rs.getTimestamp("token_expires_at"), updated = rs.getTimestamp("updated_at");
        String scopes = rs.getString("scopes");
        return new Integration(rs.getObject("id", UUID.class), rs.getObject("seller_id", UUID.class), rs.getString("provider_account_id"),
                rs.getString("username"), rs.getString("account_type"), rs.getString("token_ciphertext"),
                expires == null ? null : expires.toInstant(), scopes.isBlank() ? List.of() : Arrays.asList(scopes.split(",")),
                rs.getString("status"), rs.getLong("revision"), updated.toInstant(), rs.getLong("connection_generation"));
    }
    public record Integration(UUID id, UUID sellerId, String accountId, String username, String accountType,
                              String ciphertext, Instant expiresAt, List<String> scopes, String status, long revision, Instant updatedAt, long generation) {
        public String encryptionContext() { return sellerId + ":INSTAGRAM:" + accountId; }
        @Override public String toString() { return "SellerIntegration[id=" + id + ",status=" + status + "]"; }
    }
}
