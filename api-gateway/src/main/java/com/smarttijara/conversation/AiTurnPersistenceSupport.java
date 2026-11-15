package com.smarttijara.conversation;

import com.smarttijara.conversation.AiTurnModels.ReplyUpdateCommand;
import com.smarttijara.conversation.AiTurnModels.Source;
import com.smarttijara.instagram.InstagramSourceMetadata;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Shared JPA locking, JDBC queries, transaction templates, and turn lifecycle persistence for Instagram AI. */
class AiTurnPersistenceSupport {
    private final JdbcTemplate jdbc;
    private final ConversationRepository repository;
    private final ConversationService conversations;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final TransactionTemplate independentTransaction;

    AiTurnPersistenceSupport(
            JdbcTemplate jdbc,
            ConversationRepository repository,
            ConversationService conversations,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.repository = repository;
        this.conversations = conversations;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactionManager);
        this.independentTransaction = new TransactionTemplate(transactionManager);
        this.independentTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    JdbcTemplate jdbc() {
        return jdbc;
    }

    ConversationRepository repository() {
        return repository;
    }

    TransactionTemplate tx() {
        return transaction;
    }

    TransactionTemplate independentTx() {
        return independentTransaction;
    }

    Instant now() {
        return Instant.now(clock);
    }

    Conversation owned(UUID sellerId, UUID conversationId) {
        Conversation conversation = repository.lockBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "CONVERSATION_UNAVAILABLE"));
        if (!conversation.isInstagram()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "CONVERSATION_UNAVAILABLE");
        }
        return conversation;
    }

    Source source(UUID sellerId, UUID conversationId, String messageId) {
        List<Source> rows = jdbc.query("""
                SELECT id,content,occurred_at,ai_processing_status,ai_request_id,ai_updated_at,source_kind,source_subtype,attachment_count
                FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND role='CUSTOMER'
                """, (rs, row) -> mapSource(rs), sellerId, conversationId, messageId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static Source mapSource(ResultSet rs) throws SQLException {
        Timestamp updatedAt = rs.getTimestamp("ai_updated_at");
        String content = rs.getString("content");
        InstagramSourceMetadata metadata = InstagramSourceMetadata.fromStored(
                rs.getString("source_kind"),
                rs.getString("source_subtype"),
                rs.getObject("attachment_count", Integer.class),
                content);
        return new Source(
                rs.getLong("id"),
                content,
                rs.getTimestamp("occurred_at").toInstant(),
                rs.getString("ai_processing_status"),
                rs.getObject("ai_request_id", UUID.class),
                updatedAt == null ? null : updatedAt.toInstant(),
                metadata);
    }

    void markSource(long id, String status) {
        jdbc.update("UPDATE conversation_messages SET ai_processing_status=?,ai_updated_at=NOW() WHERE id=?", status, id);
    }

    void markBatch(UUID sellerId, UUID conversationId, UUID requestId, String status) {
        jdbc.update("""
                UPDATE conversation_messages SET ai_processing_status=?,ai_updated_at=NOW()
                WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'
                    AND ai_processing_status='GENERATING'
                """, status, sellerId, conversationId, requestId);
    }

    void requireCanonicalSource(UUID sellerId, UUID conversationId, Source source, UUID requestId) {
        Long firstId = jdbc.queryForObject("""
                SELECT MIN(id) FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'
                """, Long.class, sellerId, conversationId, requestId);
        if (firstId == null || firstId != source.id()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_BATCH_SOURCE_ANCHOR");
        }
    }

    boolean isInstagramAiEnabled(UUID sellerId) {
        if (sellerId == null) {
            return true;
        }
        try {
            List<Boolean> list = jdbc.query(
                    "SELECT instagram_ai_enabled FROM sellers WHERE id = ?",
                    (rs, rowNum) -> rs.getBoolean(1),
                    sellerId);
            return list == null || list.isEmpty() || Boolean.TRUE.equals(list.get(0));
        } catch (Exception ex) {
            return true;
        }
    }

    boolean connected(Conversation conversation) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM seller_integrations
                    WHERE id=? AND seller_id=? AND provider='INSTAGRAM' AND status='CONNECTED')
                """, Boolean.class, conversation.getIntegrationId(), conversation.getSellerId()));
    }

    boolean autoResumeIfTakeoverExpired(Conversation conversation, int autoReleaseMinutes) {
        if (!canAutoResumeTakeover(conversation)) {
            return false;
        }
        Instant cutoff = now().minus(autoReleaseMinutes, ChronoUnit.MINUTES);
        if (!conversation.getLastActivity().isBefore(cutoff)) {
            return false;
        }
        String restoredStatus = MessageClassifier.HOT_LEAD.equals(conversation.getPreviousStatus())
                ? MessageClassifier.HOT_LEAD
                : MessageClassifier.AI_HANDLING;
        conversation.setStatus(restoredStatus);
        conversation.setPreviousStatus(null);
        conversation.setLastActivity(now());
        repository.save(conversation);
        AiTurnModels.auditLog().info(
                "event=CONVERSATION_AI_AUTO_RESUMED channel=INSTAGRAM conversation_id={} seller_id={} reason=TAKEOVER_TIMEOUT_EXPIRED",
                conversation.getId(), conversation.getSellerId());
        conversations.publishProviderConversationUpdate(conversation);
        return true;
    }

    private boolean canAutoResumeTakeover(Conversation conversation) {
        if (!conversation.isInstagram() || !MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            return false;
        }
        if (conversation.getLastActivity() == null) {
            return false;
        }
        return isInstagramAiEnabled(conversation.getSellerId());
    }

    void escalate(Conversation conversation) {
        if (!AiTurnModels.isConversationEligible(conversation)) {
            return;
        }
        conversation.setStatus(MessageClassifier.REQUIRES_ATTENTION);
        int currentPriority = conversation.getPriorityScore() == null ? 0 : conversation.getPriorityScore();
        conversation.setPriorityScore(Math.max(currentPriority, 50));
        conversations.publishProviderConversationUpdate(conversation);
    }

    void publishReplyUpdate(ReplyUpdateCommand cmd) {
        if (cmd.metadata().legacy()) {
            conversations.publishProviderAiUpdate(
                    cmd.conversation(), cmd.messageId(), cmd.text(),
                    cmd.delivery(), cmd.occurredAt(), cmd.requestId());
            return;
        }
        conversations.publishProviderAiUpdate(
                cmd.conversation(), cmd.messageId(), cmd.text(),
                cmd.delivery(), cmd.occurredAt(), cmd.requestId(), cmd.metadata());
    }

    /** Called inside the same conversation row lock as takeover/resolve; release never revives these sources. */
    void cancelPending(UUID sellerId, UUID conversationId, boolean hasCheckoutContext) {
        transaction.executeWithoutResult(tx -> {
            Conversation conversation = owned(sellerId, conversationId);
            jdbc.update("""
                    UPDATE conversation_messages SET ai_processing_status='SKIPPED',ai_updated_at=NOW()
                    WHERE seller_id=? AND conversation_id=? AND role='CUSTOMER'
                        AND ai_processing_status IN ('QUEUED','DISPATCHED','GENERATING')
                    """, sellerId, conversationId);
            // Human takeover/resolve invalidates an unconfirmed quote. A consumed command remains
            // durable so returning to AI cannot turn a repeated confirmation into another order.
            if (hasCheckoutContext) {
                jdbc.update("""
                        UPDATE conversations SET checkout_context=jsonb_build_object('cancelledAt',NOW()) WHERE seller_id=? AND id=?
                            AND (checkout_context IS NULL OR checkout_context->>'orderId' IS NULL)
                        """, sellerId, conversationId);
            }
            failCancelledOutboundReplies(conversation, sellerId, conversationId);
        });
    }

    private void failCancelledOutboundReplies(Conversation conversation, UUID sellerId, UUID conversationId) {
        List<Map<String, Object>> replies = jdbc.queryForList("""
                UPDATE conversation_messages SET delivery_status='FAILED',ai_updated_at=NOW()
                WHERE seller_id=? AND conversation_id=? AND role='AI' AND delivery_status='SENDING'
                RETURNING provider_message_id,content,occurred_at,ai_request_id,generation_outcome,failure_category
                """, sellerId, conversationId);
        for (Map<String, Object> reply : replies) {
            UUID requestId = (UUID) reply.get("ai_request_id");
            publishReplyUpdate(new ReplyUpdateCommand(
                    conversation,
                    (String) reply.get("provider_message_id"),
                    (String) reply.get("content"),
                    "FAILED",
                    ((Timestamp) reply.get("occurred_at")).toInstant(),
                    requestId == null ? null : requestId.toString(),
                    AiTurnModels.replyMetadata(reply)));
            AiTurnModels.stage("INSTAGRAM_AI_BATCH_CANCELLED", requestId, "SKIPPED", "HUMAN_CONTROL_OR_CLOSED");
        }
    }

    /** Terminal recovery only: a lost claim/send response never restarts inference or resends a reply. */
    void expireStaleTurns() {
        Instant cutoff = now().minus(Duration.ofMinutes(5));
        List<Map<String, Object>> candidates = jdbc.queryForList("""
                SELECT m.seller_id,m.conversation_id,m.provider_message_id,m.ai_request_id
                FROM conversation_messages m JOIN conversations c ON c.id=m.conversation_id
                WHERE c.channel='INSTAGRAM' AND m.role='CUSTOMER'
                    AND m.ai_processing_status IN ('QUEUED','DISPATCHED','GENERATING')
                    AND m.ai_updated_at<? ORDER BY m.id LIMIT 50
                """, Timestamp.from(cutoff));
        for (Map<String, Object> candidate : candidates) {
            independentTransaction.executeWithoutResult(tx -> expireSingleStaleTurn(candidate, cutoff));
        }
    }

    private void expireSingleStaleTurn(Map<String, Object> candidate, Instant cutoff) {
        UUID sellerId = (UUID) candidate.get("seller_id");
        UUID conversationId = (UUID) candidate.get("conversation_id");
        Conversation conversation = owned(sellerId, conversationId);
        UUID requestId = (UUID) candidate.get("ai_request_id");
        int expired = markStaleTurnMessages(sellerId, conversationId, requestId, cutoff);
        if (expired == 0) {
            return;
        }
        if (!hasSemanticTurnSource(sellerId, conversationId, requestId)) {
            AiTurnModels.stage("INSTAGRAM_AI_TURN_EXPIRED", requestId, "SKIPPED", "NON_SEMANTIC_ONLY");
            return;
        }
        failPendingRepliesOnExpiration(conversation, sellerId, conversationId, requestId);
    }

    private int markStaleTurnMessages(UUID sellerId, UUID conversationId, UUID requestId, Instant cutoff) {
        return jdbc.update("""
                UPDATE conversation_messages SET ai_processing_status=CASE
                    WHEN source_kind IN ('AUXILIARY_EVENT','IGNORED_EVENT') THEN 'SKIPPED' ELSE 'FAILED' END,ai_updated_at=NOW()
                WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'
                    AND ai_processing_status IN ('QUEUED','DISPATCHED','GENERATING')
                    AND EXISTS(SELECT 1 FROM conversation_messages stale
                        WHERE stale.seller_id=? AND stale.conversation_id=? AND stale.ai_request_id=?
                            AND stale.role='CUSTOMER' AND stale.ai_processing_status IN ('QUEUED','DISPATCHED','GENERATING')
                            AND stale.ai_updated_at<?)
                """, sellerId, conversationId, requestId, sellerId, conversationId, requestId, Timestamp.from(cutoff));
    }

    private boolean hasSemanticTurnSource(UUID sellerId, UUID conversationId, UUID requestId) {
        Boolean semantic = jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM conversation_messages
                    WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'
                        AND (source_kind IS NULL OR source_kind NOT IN ('AUXILIARY_EVENT','IGNORED_EVENT')))
                """, Boolean.class, sellerId, conversationId, requestId);
        return Boolean.TRUE.equals(semantic);
    }

    private void failPendingRepliesOnExpiration(
            Conversation conversation, UUID sellerId, UUID conversationId, UUID requestId) {
        List<Map<String, Object>> pendingReplies = jdbc.queryForList("""
                UPDATE conversation_messages SET delivery_status='FAILED',ai_updated_at=NOW()
                WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='AI' AND delivery_status='SENDING'
                RETURNING provider_message_id,content,occurred_at,generation_outcome,failure_category
                """, sellerId, conversationId, requestId);
        escalate(conversation);
        for (Map<String, Object> reply : pendingReplies) {
            publishReplyUpdate(new ReplyUpdateCommand(
                    conversation,
                    (String) reply.get("provider_message_id"),
                    (String) reply.get("content"),
                    "FAILED",
                    ((Timestamp) reply.get("occurred_at")).toInstant(),
                    requestId.toString(),
                    AiTurnModels.replyMetadata(reply)));
        }
        AiTurnModels.stage("INSTAGRAM_AI_TURN_EXPIRED", requestId, "FAILED", "STALE_AI_TURN");
    }
}
