package com.smarttijara.instagram;

import com.smarttijara.conversation.ConversationDTOs;
import com.smarttijara.conversation.ConversationMediaRepository;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.MessageClassifier;
import com.smarttijara.notification.SellerNotificationDTOs.UrgentEscalationAlert;
import com.smarttijara.notification.SellerNotificationService;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j(topic = "com.smarttijara.instagram.InstagramWebhookInbox")
final class InstagramWebhookDrainer {
    private static final int MAX_DRAIN_BATCH = 50;

    private final DrainDependencies deps;

    InstagramWebhookDrainer(DrainDependencies deps) {
        this.deps = deps;
    }

    record DrainDependencies(
            JdbcTemplate jdbc,
            ConversationService conversations,
            PlatformTransactionManager transactionManager,
            MeterRegistry metrics,
            Clock clock,
            ConversationMediaRepository media,
            InstagramIntegrationService integrations,
            SellerNotificationService sellerNotifications
    ) {}

    private record ClaimedInboxRow(long id, UUID integrationId, Map<String, Object> fields) {}

    void drainBatch() {
        for (int i = 0; i < MAX_DRAIN_BATCH; i++) {
            var claimedId = new AtomicReference<Long>();
            try {
                Boolean found = new TransactionTemplate(deps.transactionManager())
                        .execute(tx -> processNextPendingRow(claimedId));
                if (!Boolean.TRUE.equals(found)) break;
            } catch (RuntimeException e) {
                recordFailureBackoff(claimedId.get());
                break;
            }
        }
    }

    private Boolean processNextPendingRow(AtomicReference<Long> claimedId) {
        var rows = deps.jdbc().queryForList(
                "SELECT * FROM provider_webhook_inbox WHERE status='PENDING' AND available_at<=NOW() ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED");
        if (rows.isEmpty()) return false;
        Map<String, Object> row = rows.get(0);
        long id = ((Number) row.get("id")).longValue();
        claimedId.set(id);
        var claimed = new ClaimedInboxRow(id, (UUID) row.get("integration_id"), row);
        return dispatchClaimedRow(claimed);
    }

    private Boolean dispatchClaimedRow(ClaimedInboxRow claimed) {
        // Read connection state before dispatch; no integration lock is held while the conversation is locked.
        // This avoids deadlock when an outbound authorization failure clears credentials in REQUIRES_NEW.
        var connections = deps.jdbc().queryForList(
                "SELECT seller_id,status,connection_generation,token_expires_at,token_non_expiring,connection_mode FROM seller_integrations WHERE id=?",
                claimed.integrationId());
        if (!isConnectionEligibleForDispatch(claimed.fields(), connections)) {
            markRowIgnored(claimed);
            return true;
        }
        Map<String, Object> connection = connections.get(0);
        verifySourceModeTransition(claimed.fields(), connection);
        recordConversationAndMedia(claimed, connection);
        markRowProcessed(claimed);
        return true;
    }

    private boolean isConnectionEligibleForDispatch(
            Map<String, Object> row, List<Map<String, Object>> connections) {
        if (connections.isEmpty()) return false;
        Map<String, Object> connection = connections.get(0);
        if (!"CONNECTED".equals(connection.get("status"))) return false;
        if (!row.get("integration_generation").equals(connection.get("connection_generation"))) return false;
        return hasUnexpiredToken(connection);
    }

    private boolean hasUnexpiredToken(Map<String, Object> connection) {
        if (Boolean.TRUE.equals(connection.get("token_non_expiring"))) return true;
        Object expiresAt = connection.get("token_expires_at");
        if (expiresAt == null) return false;
        return ((Timestamp) expiresAt).toInstant().isAfter(Instant.now(deps.clock()));
    }

    private void verifySourceModeTransition(Map<String, Object> row, Map<String, Object> connection) {
        String eventSource = (String) row.getOrDefault("source_connection_mode", "INSTAGRAM_LOGIN");
        String activeSource = (String) connection.getOrDefault("connection_mode", "INSTAGRAM_LOGIN");
        if (eventSource.equals(activeSource)) return;
        UUID sellerId = (UUID) connection.get("seller_id");
        long generation = ((Number) connection.get("connection_generation")).longValue();
        String senderId = (String) row.get("sender_id");
        if (deps.integrations() == null || !deps.integrations().verifyRecipient(sellerId, generation, senderId)) {
            throw new IllegalStateException("Instagram participant identity is not verified.");
        }
    }

    private void recordConversationAndMedia(ClaimedInboxRow claimed, Map<String, Object> connection) {
        Map<String, Object> row = claimed.fields();
        UUID sellerId = (UUID) connection.get("seller_id");
        var metadata = buildMetadata(row);
        String messageId = (String) row.get("provider_message_id");
        var conversation = deps.conversations().recordProviderMessage(
                sellerId,
                claimed.integrationId(),
                "INSTAGRAM",
                (String) row.get("sender_id"),
                messageId,
                (String) row.get("content"),
                "CUSTOMER",
                ((Timestamp) row.get("occurred_at")).toInstant(),
                metadata);
        attachMediaIfPresent(row, sellerId, conversation, messageId);
        maybeNotifyEscalation(sellerId, conversation, (String) row.get("content"));
    }

    private void maybeNotifyEscalation(
            UUID sellerId, ConversationDTOs.ConversationSummary conversation, String content) {
        if (deps.sellerNotifications() == null || conversation == null) {
            return;
        }
        if (!MessageClassifier.REQUIRES_ATTENTION.equals(conversation.status())) {
            return;
        }
        deps.sellerNotifications().recordUrgentEscalation(new UrgentEscalationAlert(
                sellerId, conversation.id(), conversation.customerName(),
                conversation.customerPhone(), "INSTAGRAM", "TAKEOVER", content));
    }

    private static InstagramSourceMetadata buildMetadata(Map<String, Object> row) {
        Number count = (Number) row.get("attachment_count");
        Integer attachmentCount = count == null ? null : count.intValue();
        return InstagramSourceMetadata.fromStored(
                (String) row.get("source_kind"),
                (String) row.get("source_subtype"),
                attachmentCount,
                (String) row.get("content"));
    }

    private void attachMediaIfPresent(
            Map<String, Object> row,
            UUID sellerId,
            ConversationDTOs.ConversationSummary conversation,
            String messageId) {
        if (deps.media() == null || conversation == null) return;
        Object descriptors = row.get("attachment_descriptors");
        if (descriptors != null) {
            deps.media().attachInbound(sellerId, conversation.id(), messageId, descriptors.toString());
        }
    }

    private void markRowIgnored(ClaimedInboxRow claimed) {
        deps.jdbc().update(
                "UPDATE provider_webhook_inbox SET status='IGNORED',content='',attachment_descriptors=NULL WHERE id=?",
                claimed.id());
    }

    private void markRowProcessed(ClaimedInboxRow claimed) {
        deps.jdbc().update(
                "UPDATE provider_webhook_inbox SET status='PROCESSED',content='',attachment_descriptors=NULL WHERE id=?",
                claimed.id());
        deps.metrics().counter("instagram.message.processed").increment();
    }

    private void recordFailureBackoff(Long claimedId) {
        if (claimedId != null) {
            deps.jdbc().update("""
                    UPDATE provider_webhook_inbox SET attempts=attempts+1,status=CASE WHEN attempts>=4 THEN 'FAILED' ELSE 'PENDING' END,
                    available_at=NOW()+INTERVAL '30 seconds' * POWER(2,LEAST(attempts,5)) WHERE id=? AND status='PENDING'
                    """, claimedId);
        }
        deps.metrics().counter("instagram.webhook.failed").increment();
        log.warn("event=instagram_webhook_processing_failed provider=INSTAGRAM");
    }
}
