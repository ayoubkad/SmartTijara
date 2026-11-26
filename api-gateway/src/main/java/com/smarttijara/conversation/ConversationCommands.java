package com.smarttijara.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.instagram.InstagramCustomerProfileService;
import com.smarttijara.instagram.InstagramSourceMetadata;
import com.smarttijara.order.WhatsAppPurchaseService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/** Command records, runtime adapter holder, and pure helper functions for conversation services. */
final class ConversationCommands {
    static final String SELLER_PHONE_UNIQUE_CONSTRAINT = "uq_conversations_seller_customer_phone";
    static final String PREVIOUS_STATUS_KEY_PREFIX = "smarttijara:conversation:previous-status:";
    static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v6:";

    private ConversationCommands() {}

    record ConversationListQuery(UUID sellerId, String status, int page, int size, String channel) {}

    record ConversationCountsQuery(UUID sellerId, String channel) {}

    record ConversationDetailQuery(UUID sellerId, UUID conversationId, String before, int limit) {}

    record CustomerPageQuery(UUID sellerId, int page, int size) {}

    record CustomerLookupQuery(UUID sellerId, UUID customerId) {}

    record ManualMessageCommand(UUID sellerId, UUID conversationId, String message, String clientSideCorrelationId) {}

    record SessionScope(UUID sellerId, String customerPhone) {}

    record HistoryMessageKeySpec(SessionScope scope, String messageId) {}

    record ReleaseStatusSpec(String previousStatus, String lastMessageRole, String lastMessage) {}

    record MessageSignature(String role, String content) {}

    record ProviderMessageCommand(
            UUID sellerId,
            UUID integrationId,
            String channel,
            String externalId,
            String mid,
            String content,
            String role,
            Instant occurredAt,
            InstagramSourceMetadata sourceMetadata) {}

    record ProviderHistoryCommand(
            Conversation conversation,
            String mid,
            String content,
            String role,
            Instant occurredAt,
            String correlationId,
            InstagramSourceMetadata sourceMetadata) {}

    record ProviderAiUpdateCommand(
            Conversation conversation,
            String mid,
            String content,
            String deliveryStatus,
            Instant occurredAt,
            String requestId,
            AiReplyMetadata metadata) {}

    record AiReplyHistoryEntry(
            UUID sellerId,
            String customerPhone,
            String agentReply,
            AiReplyMetadata metadata,
            String messageId) {}

    record WhatsAppReplyCommand(
            UUID sellerId,
            String customerPhone,
            String reply,
            String mediaUrl,
            String mediaType,
            boolean escalationNotice,
            UUID expectedConversationId,
            Long expectedAiEpoch,
            AiReplyMetadata metadata,
            String sourceMessageId,
            java.util.List<com.smarttijara.product.OutboundProductMedia> attachments) {}

    record ConversationReopenCommand(
            UUID sellerId,
            String customerPhone,
            String newStatus,
            String lastMessage,
            String messageId) {}

    record ConversationUpsertCommand(
            UUID sellerId,
            String customerPhone,
            String customerName,
            String lastMessage,
            String lastMessageRole,
            String status,
            int priorityDelta,
            Boolean recordHistory,
            String messageId,
            Instant createdAt) {}

    record HistoryAppendCommand(
            UUID sellerId,
            String customerPhone,
            String role,
            String content,
            String messageId,
            Instant createdAt,
            UUID conversationId,
            String clientSideCorrelationId,
            AiReplyMetadata metadata) {}

    record MessagePublishCommand(
            UUID sellerId,
            String phone,
            UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt,
            String correlationId,
            String deliveryStatus,
            AiReplyMetadata metadata,
            InstagramSourceMetadata sourceMetadata) {}

    static final class RuntimeAdapters {
        ConversationMessageRepository providerMessages;
        InstagramMessagingGateway instagramMessagingGateway;
        ConversationAiTurnService aiTurns;
        AiReplyMetrics replyMetrics;
        ConversationMediaRepository media;
        WhatsAppPurchaseService whatsAppPurchases;
        JdbcTemplate outboundJdbc;
        TransactionTemplate outboundTransaction;
        InstagramCustomerProfileService instagramCustomerProfileService;
        int autoReleaseMinutes = 5;
    }

    static String normalizePhone(String rawPhone) {
        return PhoneNormalizer.normalizeMoroccan(rawPhone);
    }

    static String toRemoteJid(Conversation conversation) {
        String phone = conversation.getCustomerPhone();
        return phone.contains("@") ? phone : phone + "@s.whatsapp.net";
    }

    static int safePriority(Conversation conversation) {
        Integer priorityScore = conversation.getPriorityScore();
        return priorityScore != null ? priorityScore : 0;
    }

    static String truncateCustomerName(String value) {
        String trimmed = value.trim();
        return trimmed.length() <= 100 ? trimmed : trimmed.substring(0, 100);
    }

    static String previousStatusKey(UUID conversationId) {
        return PREVIOUS_STATUS_KEY_PREFIX + conversationId;
    }

    static String historyKey(SessionScope scope) {
        return "session:" + secureSessionKey(scope);
    }

    static String historyMessageIdKey(HistoryMessageKeySpec spec) {
        return "smarttijara:conversation:history-message:"
                + secureSessionKey(spec.scope())
                + ":"
                + sha256Hex(spec.messageId());
    }

    static String secureSessionKey(SessionScope scope) {
        return sha256Hex(scope.sellerId() + "||" + scope.customerPhone());
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available.", exception);
        }
    }

    static String normalizeRole(String role) {
        if (!StringUtils.hasText(role)) {
            return "AI";
        }
        return switch (role.trim().toLowerCase()) {
            case "user", "customer" -> "CUSTOMER";
            case "human", "merchant", "seller" -> "HUMAN";
            default -> "AI";
        };
    }

    static long parseCursor(ConversationDetailQuery query, long total) {
        if (!StringUtils.hasText(query.before())) {
            return total;
        }
        try {
            long parsed = Long.parseLong(query.before());
            return Math.max(0L, Math.min(parsed, total));
        } catch (NumberFormatException ignored) {
            return total;
        }
    }

    static Instant parseCreatedAt(JsonNode node) {
        String value = node.path("createdAt").asText(null);
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (Exception ignored) {
            return null;
        }
    }

    static String firstMessageId(JsonNode node) {
        String messageId = node.path("messageId").asText(null);
        if (StringUtils.hasText(messageId)) {
            return messageId.trim();
        }
        String fallbackId = node.path("id").asText(null);
        return StringUtils.hasText(fallbackId) ? fallbackId.trim() : null;
    }

    static boolean isSameLastMessage(Conversation conversation, MessageSignature expected) {
        if (!StringUtils.hasText(expected.content()) || !StringUtils.hasText(conversation.getLastMessage())) {
            return false;
        }
        if (!StringUtils.hasText(conversation.getLastMessageRole())) {
            return false;
        }
        return expected.role().equalsIgnoreCase(conversation.getLastMessageRole().trim())
                && expected.content().trim().equals(conversation.getLastMessage().trim());
    }

    static void copyConversationState(Conversation source, Conversation target) {
        copyConversationMessageFields(source, target);
        copyConversationStatusFields(source, target);
    }

    private static void copyConversationMessageFields(Conversation source, Conversation target) {
        if (source.getCustomerName() != null) target.setCustomerName(source.getCustomerName());
        if (source.getLastMessage() != null) target.setLastMessage(source.getLastMessage());
        if (source.getLastMessageRole() != null) target.setLastMessageRole(source.getLastMessageRole());
        if (source.getLastMessageId() != null) target.setLastMessageId(source.getLastMessageId());
    }

    private static void copyConversationStatusFields(Conversation source, Conversation target) {
        if (source.getStatus() != null) target.setStatus(source.getStatus());
        if (source.getPriorityScore() != null) target.setPriorityScore(source.getPriorityScore());
        if (source.getLastActivity() != null) target.setLastActivity(source.getLastActivity());
        if (source.getPreviousStatus() != null) target.setPreviousStatus(source.getPreviousStatus());
    }

    static boolean isSellerCustomerPhoneConflict(DataIntegrityViolationException exception) {
        Throwable cause = exception.getMostSpecificCause();
        if (cause instanceof ConstraintViolationException constraintViolation) {
            String constraintName = constraintViolation.getConstraintName();
            return constraintName != null && constraintName.contains(SELLER_PHONE_UNIQUE_CONSTRAINT);
        }
        String message = exception.getMessage();
        return message != null && message.contains(SELLER_PHONE_UNIQUE_CONSTRAINT);
    }

    static String resolveReleaseStatus(ReleaseStatusSpec spec) {
        String previous = StringUtils.trimWhitespace(spec.previousStatus());
        if (MessageClassifier.ORDER_CONFIRMED.equalsIgnoreCase(previous)) {
            return MessageClassifier.ORDER_CONFIRMED;
        }
        if ("HUMAN".equalsIgnoreCase(StringUtils.trimWhitespace(spec.lastMessageRole()))
                || MessageClassifier.REQUIRES_ATTENTION.equalsIgnoreCase(previous)) {
            return MessageClassifier.AI_HANDLING;
        }
        if (!MessageClassifier.isKnownStatus(spec.previousStatus()) || MessageClassifier.HUMAN_TAKEN.equals(spec.previousStatus())) {
            return MessageClassifier.classify(spec.lastMessage());
        }
        return MessageClassifier.normalizeStatus(spec.previousStatus());
    }
}
