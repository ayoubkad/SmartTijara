package com.smarttijara.conversation;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.smarttijara.instagram.InstagramSourceMetadata;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ConversationDTOs {

    private ConversationDTOs() {
    }

    public record ConversationSummary(
            UUID id,
            String customerPhone,
            String customerName,
            String lastMessage,
            String lastMessageRole,
            String lastMessageId,
            String status,
            int priorityScore,
            int unreadCount,
            Instant lastActivity,
            String channel,
            String providerExternalId,
            UUID integrationId,
            Instant lastCustomerMessageAt,
            String instagramUsername,
            String customerAvatarUrl
    ) {
        /** Compatibility constructor for existing WhatsApp callers. */
        public ConversationSummary(UUID id, String customerPhone, String customerName, String lastMessage,
                String lastMessageRole, String lastMessageId, String status, int priorityScore,
                int unreadCount, Instant lastActivity) {
            this(id, customerPhone, customerName, lastMessage, lastMessageRole, lastMessageId,
                    status, priorityScore, unreadCount, lastActivity, "WHATSAPP", null, null, null, null, null);
        }

        /** Compatibility constructor without profile enrichment fields. */
        public ConversationSummary(UUID id, String customerPhone, String customerName, String lastMessage,
                String lastMessageRole, String lastMessageId, String status, int priorityScore,
                int unreadCount, Instant lastActivity, String channel, String providerExternalId,
                UUID integrationId, Instant lastCustomerMessageAt) {
            this(id, customerPhone, customerName, lastMessage, lastMessageRole, lastMessageId,
                    status, priorityScore, unreadCount, lastActivity, channel, providerExternalId,
                    integrationId, lastCustomerMessageAt, null, null);
        }

        public static ConversationSummary fromEntity(Conversation conversation, int unreadCount) {
            String displayedLastMessage = conversation.isInstagram()
                    && InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER.equals(conversation.getLastMessage())
                    ? InstagramSourceMetadata.fromStored(null, null, null, conversation.getLastMessage()).displayLabel()
                    : conversation.getLastMessage();
            return new ConversationSummary(
                    conversation.getId(),
                    conversation.getCustomerPhone(),
                    conversation.getCustomerName(),
                    displayedLastMessage,
                    conversation.getLastMessageRole(),
                    conversation.getLastMessageId(),
                    conversation.getStatus(),
                    conversation.getPriorityScore() != null ? conversation.getPriorityScore() : 0,
                    unreadCount,
                    conversation.getLastActivity(),
                    conversation.getChannel(),
                    conversation.getProviderExternalId(),
                    conversation.getIntegrationId(),
                    conversation.getLastCustomerMessageAt(),
                    conversation.getInstagramUsername(),
                    conversation.getCustomerAvatarUrl()
            );
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChatMessage(
            String id,
            String role,
            String content,
            Instant createdAt,
            String clientSideCorrelationId,
            String deliveryStatus,
            String generationOutcome,
            String failureCategory,
            String sourceKind,
            String sourceSubtype,
            Integer attachmentCount,
            List<com.smarttijara.instagram.InstagramMessageAttachment> attachments,
            Long mediaRevision
    ) {
        public ChatMessage(String id, String role, String content, Instant createdAt,
                String clientSideCorrelationId, String deliveryStatus, String generationOutcome, String failureCategory,
                String sourceKind, String sourceSubtype, Integer attachmentCount) {
            this(id, role, content, createdAt, clientSideCorrelationId, deliveryStatus, generationOutcome, failureCategory,
                    sourceKind, sourceSubtype, attachmentCount, null, null);
        }
        public ChatMessage(String id, String role, String content, Instant createdAt,
                String clientSideCorrelationId, String deliveryStatus, String generationOutcome, String failureCategory) {
            this(id, role, content, createdAt, clientSideCorrelationId, deliveryStatus, generationOutcome, failureCategory,
                    null, null, null);
        }
        public ChatMessage(String id, String role, String content, Instant createdAt,
                String clientSideCorrelationId, String deliveryStatus) {
            this(id, role, content, createdAt, clientSideCorrelationId, deliveryStatus, null, null);
        }
        public ChatMessage(String id, String role, String content, Instant createdAt,
                String clientSideCorrelationId) {
            this(id, role, content, createdAt, clientSideCorrelationId, null);
        }
    }

    public record ConversationDetail(
            ConversationSummary summary,
            List<ChatMessage> messages,
            String nextCursor
    ) {
    }

    public record SendMessageRequest(
            @NotBlank
            @Size(max = 2_000)
            String message,
            @Size(max = 100)
            String clientSideCorrelationId
    ) {
    }

    public record ConversationUpsertRequest(
            @NotNull UUID sellerId,
            @NotBlank @Size(max = 20) String customerPhone,
            @Size(max = 100) String customerName,
            @Size(max = 4_000) String lastMessage,
            @Size(max = 20) String lastMessageRole,
            @NotBlank @Size(max = 20) String status,
            int priorityDelta,
            Boolean recordHistory,
            String messageId,
            Instant createdAt
    ) {
    }

    public record CreateCustomerRequest(
            @Size(max = 100) String name,
            @NotBlank @Size(max = 20) String phone
    ) {
    }

    public record UpdateCustomerRequest(
            @Size(max = 100) String name,
            @Size(max = 20) String phone
    ) {
    }

    public record ConversationCounts(
            long all,
            long requiresAttention,
            long hotLead,
            long aiHandling,
            long humanTaken,
            long resolved
    ) {
    }

    /**
     * Internal escalation API result. HTTP 2xx is always returned so the AI service does not retry;
     * {@code outcome} distinguishes a real escalation from an intentional no-op.
     */
    public record EscalationResponse(
            String outcome,
            String reason,
            UUID conversationId
    ) {
        public static final String OUTCOME_APPLIED = "APPLIED";
        public static final String OUTCOME_IGNORED = "IGNORED";
        public static final String REASON_UNSUPPORTED_STATUS = "UNSUPPORTED_STATUS";
        public static final String REASON_SELLER_DELETED = "SELLER_DELETED";

        public static EscalationResponse applied(UUID conversationId) {
            return new EscalationResponse(OUTCOME_APPLIED, null, conversationId);
        }

        public static EscalationResponse ignored(String reason) {
            return new EscalationResponse(OUTCOME_IGNORED, reason, null);
        }
    }
}
