package com.smarttijara.conversation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import com.smarttijara.instagram.InstagramSourceMetadata;
import lombok.Getter;

/** Durable provider history. Existing WhatsApp Redis history remains unchanged. */
@Getter
@Entity
@Table(name = "conversation_messages")
public class ConversationMessage {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "seller_id", nullable = false)
    private UUID sellerId;
    @Column(name = "conversation_id", nullable = false)
    private UUID conversationId;
    @Column(name = "integration_id", nullable = false)
    private UUID integrationId;
    @Column(name = "provider_message_id", nullable = false, length = 512)
    private String providerMessageId;
    @Column(nullable = false, length = 20)
    private String role;
    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;
    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "client_side_correlation_id", length = 100)
    private String clientSideCorrelationId;

    @Column(name = "delivery_status", length = 20)
    private String deliveryStatus;

    @Column(name = "generation_outcome", length = 20)
    private String generationOutcome;

    @Column(name = "failure_category", length = 40)
    private String failureCategory;

    @Column(name = "source_kind", length = 32)
    private String sourceKind;
    @Column(name = "source_subtype", length = 40)
    private String sourceSubtype;
    @Column(name = "attachment_count")
    private Integer attachmentCount;

    public ConversationDTOs.ChatMessage toChatMessage() {
        var metadata = "CUSTOMER".equals(role)
                ? InstagramSourceMetadata.fromStored(sourceKind, sourceSubtype, attachmentCount, content) : null;
        String displayed = metadata != null && metadata.kind() == InstagramSourceMetadata.Kind.UNKNOWN_EVENT
                && InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER.equals(content) ? metadata.displayLabel() : content;
        return new ConversationDTOs.ChatMessage(providerMessageId, role, displayed,
                occurredAt, clientSideCorrelationId, deliveryStatus, generationOutcome, failureCategory,
                metadata == null ? null : metadata.kind().name(), metadata == null ? null : metadata.subtype().name(),
                metadata == null ? null : metadata.attachmentCount());
    }
}
