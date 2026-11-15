package com.smarttijara.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smarttijara.conversation.AiTurnModels.BoundSource;
import com.smarttijara.conversation.AiTurnModels.RuntimeAdapters;
import com.smarttijara.conversation.AiTurnModels.Source;
import com.smarttijara.conversation.ConversationAiTurnService.HistoryMessage;
import com.smarttijara.conversation.ConversationAiTurnService.SourceMessage;
import com.smarttijara.instagram.InstagramMessageAttachment;
import com.smarttijara.instagram.InstagramSourceMetadata;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Loads bounded conversation history, active checkout intake context, and source attachments for claimed turns. */
class AiTurnIntakeHistoryMapper {
    private static final ObjectMapper CONTEXT_MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    private final AiTurnPersistenceSupport store;
    private final RuntimeAdapters adapters;

    AiTurnIntakeHistoryMapper(AiTurnPersistenceSupport store, RuntimeAdapters adapters) {
        this.store = store;
        this.adapters = adapters;
    }

    List<HistoryMessage> loadClaimContextHistory(
            Conversation conversation, Source first, Source earliestTurn, Instant contextCutoff) {
        List<HistoryMessage> history = store.jdbc().query("""
                SELECT role,content,occurred_at FROM conversation_messages m
                WHERE m.seller_id=? AND m.conversation_id=? AND (
                    (((m.role='CUSTOMER' AND (m.source_kind='SUPPORTED_TEXT'
                            OR (m.source_kind IS NULL AND m.content<>?)))
                        OR (m.role='HUMAN' AND (m.delivery_status IS NULL OR m.delivery_status='SENT')))
                        AND m.id<? AND (m.occurred_at<? OR (m.occurred_at=? AND m.id<?))) OR
                    (m.role='AI' AND m.delivery_status='SENT' AND m.occurred_at<=? AND EXISTS (
                        SELECT 1 FROM conversation_messages prior_source
                        WHERE prior_source.seller_id=m.seller_id AND prior_source.conversation_id=m.conversation_id
                            AND prior_source.role='CUSTOMER' AND prior_source.provider_message_id=m.source_message_id
                            AND prior_source.id<?
                    )))
                ORDER BY m.occurred_at DESC,m.id DESC LIMIT 20
                """, (rs, row) -> new HistoryMessage(rs.getString("role"), rs.getString("content"),
                        rs.getTimestamp("occurred_at").toInstant()),
                conversation.getSellerId(), conversation.getId(),
                InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER,
                first.id(), Timestamp.from(earliestTurn.occurredAt()),
                Timestamp.from(earliestTurn.occurredAt()), earliestTurn.id(),
                Timestamp.from(contextCutoff), first.id());
        List<HistoryMessage> ordered = new ArrayList<>(history);
        Collections.reverse(ordered);
        return ordered;
    }

    void logHistoryLoaded(UUID batchId, Conversation conversation, List<HistoryMessage> history, int batchSize) {
        AiTurnModels.auditLog().info(
                "event=AI_CONTEXT_HISTORY_LOADED request_id={} seller_id={} conversation_id={} channel=INSTAGRAM "
                        + "history_message_count={} batch_source_count={} history_character_count={} "
                        + "customer_role_count={} human_role_count={} ai_role_count={} "
                        + "oldest_message_timestamp={} newest_history_timestamp={}",
                batchId, conversation.getSellerId(), conversation.getId(), history.size(), batchSize,
                history.stream().mapToInt(msg -> msg.content().codePointCount(0, msg.content().length())).sum(),
                history.stream().filter(msg -> "CUSTOMER".equals(msg.role())).count(),
                history.stream().filter(msg -> "HUMAN".equals(msg.role())).count(),
                history.stream().filter(msg -> "AI".equals(msg.role())).count(),
                history.isEmpty() ? null : history.get(0).createdAt(),
                history.isEmpty() ? null : history.get(history.size() - 1).createdAt());
    }

    /** Retain current-intake customer statements without widening the ordinary chat history.
     * These facts never authorize an order; CheckoutContextService independently verifies its proof.
     */
    List<HistoryMessage> checkoutIntakeHistory(Conversation conversation, long currentSourceId, Instant cutoff) {
        List<Map<String, Object>> rows = store.jdbc().queryForList("""
                SELECT c.checkout_context::text AS context,i.connection_generation FROM conversations c
                JOIN seller_integrations i ON i.id=c.integration_id AND i.seller_id=c.seller_id
                WHERE c.seller_id=? AND c.id=? AND c.channel='INSTAGRAM'
                    AND i.provider='INSTAGRAM' AND i.status='CONNECTED' AND (i.token_expires_at>NOW() OR i.token_non_expiring)
                    AND c.checkout_context IS NOT NULL
                """, conversation.getSellerId(), conversation.getId());
        if (rows.isEmpty()) {
            return List.of();
        }
        long intakeStart = parseValidIntakeStart(conversation, rows.get(0), currentSourceId);
        if (intakeStart < 1) {
            return List.of();
        }
        List<HistoryMessage> messages = queryIntakeMessages(conversation, intakeStart, currentSourceId, cutoff);
        return boundIntakeMessagesByChars(messages);
    }

    private long parseValidIntakeStart(Conversation conversation, Map<String, Object> row, long currentSourceId) {
        try {
            JsonNode context = CONTEXT_MAPPER.readTree((String) row.get("context"));
            if (!isActiveContextMatchingIntegration(conversation, context, (Number) row.get("connection_generation"))) {
                return 0;
            }
            if (!isFreshCreatedTimestamp(context.get("createdAt"))) {
                return 0;
            }
            long intakeStart = context.path("intakeStart").asLong(0);
            return intakeStart >= 1 && intakeStart < currentSourceId ? intakeStart : 0;
        } catch (RuntimeException | IOException invalidStoredContext) {
            return 0;
        }
    }

    private static boolean isActiveContextMatchingIntegration(
            Conversation conversation, JsonNode context, Number connectionGeneration) {
        if (hasPresentJsonField(context.path("cancelledAt")) || hasPresentJsonField(context.path("orderId"))) {
            return false;
        }
        if (!conversation.getIntegrationId().toString().equals(context.path("integrationId").asText())) {
            return false;
        }
        return context.path("generation").asLong(-1) == connectionGeneration.longValue();
    }

    private static boolean hasPresentJsonField(JsonNode field) {
        return !field.isNull() && !field.isMissingNode();
    }

    private boolean isFreshCreatedTimestamp(JsonNode createdNode) throws IOException {
        Instant created = CONTEXT_MAPPER.treeToValue(createdNode, Instant.class);
        if (created == null) {
            return false;
        }
        Instant now = store.now();
        return !created.isAfter(now) && !created.isBefore(now.minus(Duration.ofHours(24)));
    }

    private List<HistoryMessage> queryIntakeMessages(
            Conversation conversation, long intakeStart, long currentSourceId, Instant cutoff) {
        return store.jdbc().query("""
                SELECT content,occurred_at FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND integration_id=? AND role='CUSTOMER'
                    AND id>=? AND id<? AND occurred_at<=?
                    AND (source_kind='SUPPORTED_TEXT' OR (source_kind IS NULL AND content<>?))
                ORDER BY occurred_at,id LIMIT 40
                """, (rs, row) -> new HistoryMessage("CUSTOMER", rs.getString("content"),
                        rs.getTimestamp("occurred_at").toInstant()),
                conversation.getSellerId(), conversation.getId(),
                conversation.getIntegrationId(), intakeStart, currentSourceId, Timestamp.from(cutoff),
                InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER);
    }

    private static List<HistoryMessage> boundIntakeMessagesByChars(List<HistoryMessage> messages) {
        List<HistoryMessage> bounded = new ArrayList<>();
        int characters = 0;
        for (HistoryMessage message : messages) {
            if (message.content() == null || characters + message.content().length() > 8000) {
                break;
            }
            bounded.add(message);
            characters += message.content().length();
        }
        return List.copyOf(bounded);
    }

    SourceMessage toSourceMessage(UUID sellerId, UUID conversationId, BoundSource item) {
        var media = adapters.media;
        List<InstagramMessageAttachment> attachments = media == null
                ? List.of()
                : media.attachments(sellerId, conversationId, item.messageId());
        boolean hasAttachments = !attachments.isEmpty();
        return new SourceMessage(
                item.messageId(),
                item.source().content(),
                item.source().occurredAt(),
                item.source().metadata().kind().name(),
                item.source().metadata().subtype().name(),
                item.source().metadata().attachmentCount(),
                hasAttachments ? attachments : null,
                hasAttachments ? attachments.stream().mapToLong(InstagramMessageAttachment::revision).sum() : null);
    }
}
