package com.smarttijara.conversation;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.instagram.InstagramMessageAttachment;
import com.smarttijara.instagram.IntegrationTokenCipher;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ConversationMediaRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final IntegrationTokenCipher cipher;

    public String seal(List<InstagramMessageAttachment.Descriptor> descriptors) {
        if (descriptors == null || descriptors.isEmpty()) return null;
        try {
            return mapper.writeValueAsString(descriptors.stream().map(value -> new InstagramMessageAttachment.Descriptor(
                    value.id(), value.position(), value.providerType(), value.mediaType(), value.locator() == null ? null
                            : cipher.encrypt(value.locator(), context(value.id())))).toList());
        } catch (Exception failure) { throw new IllegalStateException("Media descriptor persistence unavailable"); }
    }

    public void attachInbound(UUID sellerId, UUID conversationId, String providerMessageId, String sealed) {
        if (sealed == null) return;
        try {
            List<InstagramMessageAttachment.Descriptor> descriptors = mapper.readValue(sealed, new TypeReference<>() {});
            for (var descriptor : descriptors) {
                boolean image = "image".equals(descriptor.mediaType()) && descriptor.locator() != null;
                jdbc.update("""
                        INSERT INTO conversation_message_attachments(id,message_id,position,provider_type,media_type,status,source_locator,failure_reason)
                        SELECT ?,id,?,?,?,?,?,? FROM conversation_messages
                        WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND role='CUSTOMER'
                        ON CONFLICT (message_id,position) DO NOTHING
                        """, descriptor.id(), descriptor.position(), descriptor.providerType(), descriptor.mediaType(),
                        image ? "PENDING" : "UNSUPPORTED", image ? descriptor.locator() : null,
                        image ? null : "MEDIA_TYPE_UNSUPPORTED", sellerId, conversationId, providerMessageId);
            }
        } catch (Exception failure) { throw new IllegalStateException("Media descriptor mapping unavailable"); }
    }

    public void attachProduct(UUID sellerId, UUID conversationId, String providerMessageId, UUID productId,
            String url, String mimeType, long sizeBytes) {
        jdbc.update("""
                INSERT INTO conversation_message_attachments(id,message_id,position,provider_type,media_type,status,storage_ref,mime_type,size_bytes,product_id)
                SELECT ?,id,0,'image','image','READY',?,?,?,? FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND role='AI'
                ON CONFLICT (message_id,position) DO NOTHING
                """, UUID.randomUUID(), url, mimeType, sizeBytes, productId, sellerId, conversationId, providerMessageId);
    }

    public List<InstagramMessageAttachment> attachments(UUID sellerId, UUID conversationId, String providerMessageId) {
        return jdbc.query("""
                SELECT a.* FROM conversation_message_attachments a JOIN conversation_messages m ON m.id=a.message_id
                WHERE m.seller_id=? AND m.conversation_id=? AND m.provider_message_id=? ORDER BY a.position
                """, (row, index) -> new InstagramMessageAttachment(row.getObject("id", UUID.class), row.getInt("position"),
                row.getString("provider_type"), row.getString("media_type"), row.getString("status"), row.getString("mime_type"),
                row.getObject("size_bytes", Long.class), row.getString("failure_reason"), row.getLong("revision"),
                row.getObject("product_id", UUID.class)), sellerId, conversationId, providerMessageId);
    }

    public ConversationDTOs.ChatMessage enrich(UUID sellerId, UUID conversationId, ConversationDTOs.ChatMessage message) {
        var attachments = attachments(sellerId, conversationId, message.id());
        if (attachments.isEmpty()) return message;
        long revision = attachments.stream().mapToLong(InstagramMessageAttachment::revision).sum();
        return new ConversationDTOs.ChatMessage(message.id(), message.role(), message.content(), message.createdAt(),
                message.clientSideCorrelationId(), message.deliveryStatus(), message.generationOutcome(), message.failureCategory(),
                message.sourceKind(), message.sourceSubtype(), message.attachmentCount(), attachments, revision);
    }

    public static String context(UUID attachmentId) { return "instagram-message-media:" + attachmentId; }
}
