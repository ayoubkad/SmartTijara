package com.smarttijara.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.instagram.InstagramSourceMetadata;
import com.smarttijara.order.CheckoutContextService.ContextRequest;
import com.smarttijara.order.CheckoutModels.Draft;
import com.smarttijara.order.CheckoutModels.Proof;
import com.smarttijara.order.CheckoutModels.PurchaseBoundary;
import com.smarttijara.order.CheckoutModels.PurchaseSource;
import com.smarttijara.order.CheckoutModels.Source;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** JDBC and JSONB persistence queries supporting Instagram checkout state and proof evaluation. */
@Component
@RequiredArgsConstructor
class CheckoutPersistenceSupport {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Clock clock;

    Instant now() {
        return Instant.now(clock);
    }

    Draft draft(UUID sellerId, UUID conversationId) {
        String value = jdbc.queryForObject("SELECT checkout_context::text FROM conversations WHERE seller_id=? AND id=?",
                String.class, sellerId, conversationId);
        if (value == null) {
            return null;
        }
        try {
            return mapper.readValue(value, Draft.class);
        } catch (JsonProcessingException ignored) {
            throw CheckoutModels.rejected("CHECKOUT_NOT_READY");
        }
    }

    void store(UUID sellerId, UUID conversationId, Draft draft) {
        try {
            int updated = jdbc.update("UPDATE conversations SET checkout_context=CAST(? AS JSONB) WHERE seller_id=? AND id=?",
                    mapper.writeValueAsString(draft), sellerId, conversationId);
            if (updated != 1) {
                throw CheckoutModels.rejected("CHECKOUT_SOURCE_UNAVAILABLE");
            }
        } catch (JsonProcessingException ignored) {
            throw CheckoutModels.rejected("CHECKOUT_NOT_READY");
        }
    }

    Map<String, Object> loadConnectedInstagramIntegration(UUID integrationId, UUID sellerId) {
        var rows = jdbc.queryForList("""
                SELECT provider_account_id,connection_generation,updated_at FROM seller_integrations
                WHERE id=? AND seller_id=? AND provider='INSTAGRAM' AND status='CONNECTED'
                    AND (token_expires_at>NOW() OR token_non_expiring)
                FOR SHARE
                """, integrationId, sellerId);
        if (rows.isEmpty()) {
            throw CheckoutModels.rejected("CHECKOUT_CONNECTION_CHANGED");
        }
        return rows.get(0);
    }

    List<Source> loadGeneratingSources(ContextRequest request, UUID integrationId) {
        return jdbc.query("""
                SELECT id,provider_message_id,content,ai_processing_status,source_kind,occurred_at,ai_updated_at FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND integration_id=? AND ai_request_id=? AND role='CUSTOMER'
                ORDER BY id
                """, (rs, row) -> mapValidatedSource(rs, row, request.sourceMessageId()),
                request.sellerId(), request.conversationId(), integrationId, request.requestId());
    }

    private Source mapValidatedSource(ResultSet rs, int row, String sourceMessageId) throws SQLException {
        verifyGeneratingClaimFreshness(rs, row, sourceMessageId);
        Timestamp occurredAt = rs.getTimestamp("occurred_at");
        if (occurredAt.toInstant().isAfter(now().plusSeconds(5))) {
            throw CheckoutModels.rejected("CHECKOUT_SOURCE_UNAVAILABLE");
        }
        String kind = rs.getString("source_kind");
        String content = rs.getString("content");
        return new Source(rs.getLong("id"), content, isSemanticSource(kind, content), occurredAt.toInstant());
    }

    private void verifyGeneratingClaimFreshness(ResultSet rs, int row, String sourceMessageId) throws SQLException {
        if (!"GENERATING".equals(rs.getString("ai_processing_status"))) {
            throw CheckoutModels.rejected("CHECKOUT_SOURCE_UNAVAILABLE");
        }
        if (!isFreshClaimTimestamp(rs.getTimestamp("ai_updated_at"))) {
            throw CheckoutModels.rejected("CHECKOUT_SOURCE_UNAVAILABLE");
        }
        if (row == 0 && !sourceMessageId.equals(rs.getString("provider_message_id"))) {
            throw CheckoutModels.rejected("CHECKOUT_SOURCE_UNAVAILABLE");
        }
    }

    private boolean isFreshClaimTimestamp(Timestamp aiUpdatedAt) {
        return aiUpdatedAt != null && !aiUpdatedAt.toInstant().isBefore(now().minus(Duration.ofMinutes(5)));
    }

    private static boolean isSemanticSource(String kind, String content) {
        if ("SUPPORTED_TEXT".equals(kind)) {
            return true;
        }
        return kind == null && !InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER.equals(content);
    }

    boolean hasNewerCustomerSource(UUID sellerId, UUID conversationId, long latestSourceId) {
        Boolean newer = jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM conversation_messages WHERE seller_id=? AND conversation_id=? AND role='CUSTOMER'
                    AND id>? AND (source_kind='SUPPORTED_TEXT' OR (source_kind IS NULL AND content<>?)))
                """, Boolean.class, sellerId, conversationId, latestSourceId,
                InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER);
        return Boolean.TRUE.equals(newer);
    }

    Long sentRecapId(ContextRequest request, Draft draft) {
        return jdbc.queryForObject("""
                SELECT MAX(m.id) FROM conversation_messages m WHERE m.seller_id=? AND m.conversation_id=?
                    AND m.role='AI' AND m.ai_request_id=? AND m.delivery_status='SENT' AND m.content=?
                    AND EXISTS(SELECT 1 FROM conversation_messages confirmation WHERE confirmation.seller_id=m.seller_id
                        AND confirmation.conversation_id=m.conversation_id AND confirmation.role='CUSTOMER'
                        AND confirmation.ai_request_id=? AND confirmation.id>m.id AND confirmation.created_at>m.ai_updated_at)
                    AND NOT EXISTS(SELECT 1 FROM conversation_messages current_source WHERE current_source.seller_id=m.seller_id
                        AND current_source.conversation_id=m.conversation_id AND current_source.role='CUSTOMER'
                        AND current_source.ai_request_id=? AND current_source.occurred_at<=m.ai_updated_at)
                """, Long.class, request.sellerId(), request.conversationId(), draft.summaryRequestId(), draft.summary(),
                request.requestId(), request.requestId());
    }

    List<Long> interveningCustomerMessageIds(UUID sellerId, UUID conversationId, long recapId, long firstSourceId) {
        return jdbc.queryForList("""
                SELECT id FROM conversation_messages WHERE seller_id=? AND conversation_id=? AND role='CUSTOMER'
                    AND id>? AND id<? AND (source_kind='SUPPORTED_TEXT' OR (source_kind IS NULL AND content<>?))
                """, Long.class, sellerId, conversationId, recapId, firstSourceId,
                InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER);
    }

    List<Instant> reviewedSourceTimestamps(ContextRequest request, UUID integrationId, List<Long> reviewed) {
        List<Object> arguments = new ArrayList<>(List.of(request.sellerId(), request.conversationId(),
                integrationId, InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER));
        arguments.addAll(reviewed);
        String placeholders = String.join(",", reviewed.stream().map(id -> "?").toList());
        return jdbc.query("""
                SELECT occurred_at FROM conversation_messages WHERE seller_id=? AND conversation_id=?
                    AND integration_id=? AND role='CUSTOMER'
                    AND (source_kind='SUPPORTED_TEXT' OR (source_kind IS NULL AND content<>?))
                    AND id IN (%s)
                """.formatted(placeholders), (rs, row) -> {
            var timestamp = rs.getTimestamp("occurred_at");
            return timestamp == null ? null : timestamp.toInstant();
        }, arguments.toArray());
    }

    List<String> currentPurchasePhoneTexts(UUID sellerId, UUID conversationId, Proof proof, long intakeStart) {
        return jdbc.queryForList("""
                SELECT content FROM conversation_messages WHERE seller_id=? AND conversation_id=? AND role='CUSTOMER'
                    AND integration_id=? AND id>=? AND id<=? AND occurred_at<=?
                    AND occurred_at>=(SELECT occurred_at FROM conversation_messages intake
                        WHERE intake.seller_id=? AND intake.conversation_id=? AND intake.id=?)
                    AND (source_kind='SUPPORTED_TEXT' OR source_kind IS NULL) ORDER BY id DESC
                """, String.class, sellerId, conversationId, proof.conversation().getIntegrationId(), intakeStart, proof.cutoff(),
                Timestamp.from(proof.occurredCutoff()), sellerId, conversationId, intakeStart);
    }

    List<PurchaseSource> purchaseWindowSources(Proof proof, long sourceCutoff, Instant earliest, Instant boundary) {
        return jdbc.query("""
                SELECT id,provider_message_id FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND integration_id=? AND role='CUSTOMER'
                    AND id>? AND id<=? AND occurred_at>? AND created_at>? AND occurred_at<=?
                    AND (source_kind='SUPPORTED_TEXT' OR (source_kind IS NULL AND content<>?))
                ORDER BY id LIMIT ?
                """, (rs, row) -> new PurchaseSource(rs.getLong("id"), rs.getString("provider_message_id")),
                proof.conversation().getSellerId(), proof.conversation().getId(), proof.conversation().getIntegrationId(),
                sourceCutoff, proof.cutoff(), Timestamp.from(earliest), Timestamp.from(boundary),
                Timestamp.from(proof.occurredCutoff()), InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER,
                CheckoutModels.MAX_PURCHASE_SOURCES + 1);
    }

    List<PurchaseBoundary> legacyBoundaryMarkers(Proof proof, Draft consumed, Instant orderCreatedAt, Instant now) {
        Timestamp orderCreated = Timestamp.from(orderCreatedAt);
        return jdbc.query("""
                SELECT reply.id,GREATEST(reply.created_at,reply.occurred_at,reply.ai_updated_at) AS boundary
                FROM conversation_messages reply JOIN conversation_messages source
                    ON source.seller_id=reply.seller_id AND source.conversation_id=reply.conversation_id
                    AND source.integration_id=reply.integration_id AND source.provider_message_id=reply.source_message_id
                    AND source.ai_request_id=reply.ai_request_id AND source.role='CUSTOMER'
                WHERE reply.seller_id=? AND reply.conversation_id=? AND reply.integration_id=?
                    AND reply.role='AI' AND reply.delivery_status='SENT'
                    AND source.id>? AND source.id<reply.id
                    AND (source.source_kind='SUPPORTED_TEXT' OR (source.source_kind IS NULL AND source.content<>?))
                    AND source.created_at>=? AND source.created_at<=? AND source.occurred_at<=?
                    AND reply.created_at>=? AND reply.occurred_at>=? AND reply.ai_updated_at>=?
                    AND GREATEST(reply.created_at,reply.occurred_at,reply.ai_updated_at)<=?
                ORDER BY boundary DESC,reply.id DESC LIMIT 1
                """, (row, index) -> new PurchaseBoundary(row.getTimestamp("boundary").toInstant(), row.getLong("id"), true),
                proof.conversation().getSellerId(), proof.conversation().getId(), proof.conversation().getIntegrationId(),
                consumed.sourceCutoff(), InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER,
                Timestamp.from(consumed.createdAt()), orderCreated, orderCreated,
                orderCreated, orderCreated, orderCreated, Timestamp.from(now));
    }

    Timestamp latestSentApprovalTimestamp(Proof proof, CheckoutModels.Approval approval, Instant orderCreatedAt) {
        Timestamp created = Timestamp.from(orderCreatedAt);
        return jdbc.queryForObject("""
                SELECT MAX(ai_updated_at) FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND integration_id=? AND role='AI' AND delivery_status='SENT'
                    AND ai_request_id=? AND source_message_id=? AND created_at>=? AND ai_updated_at>=?
                """, Timestamp.class, proof.conversation().getSellerId(), proof.conversation().getId(),
                proof.conversation().getIntegrationId(), approval.requestId(), approval.sourceMessageId(),
                created, created);
    }
}
