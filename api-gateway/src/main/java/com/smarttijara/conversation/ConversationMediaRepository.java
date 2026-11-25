package com.smarttijara.conversation;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.instagram.InstagramMessageAttachment;
import com.smarttijara.instagram.IntegrationTokenCipher;
import com.smarttijara.product.OutboundProductMedia;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

@Repository
@RequiredArgsConstructor
public class ConversationMediaRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final IntegrationTokenCipher cipher;

    public record PreparedAttachmentSpec(
            UUID sellerId,
            UUID conversationId,
            String providerMessageId,
            OutboundProductMedia asset,
            String status) {}

    public record ProductAttachmentSpec(
            UUID sellerId,
            UUID conversationId,
            String providerMessageId,
            UUID productId,
            String url,
            String mimeType,
            long sizeBytes) {}

    private record MessageScope(UUID sellerId, UUID conversationId, String providerMessageId) {}

    public String seal(List<InstagramMessageAttachment.Descriptor> descriptors) {
        if (descriptors == null || descriptors.isEmpty()) return null;
        try {
            return mapper.writeValueAsString(descriptors.stream().map(value -> new InstagramMessageAttachment.Descriptor(
                    value.id(), value.position(), value.providerType(), value.mediaType(), value.locator() == null ? null
                            : cipher.encrypt(value.locator(), context(value.id())))).toList());
        } catch (Exception failure) {
            throw new IllegalStateException("Media descriptor persistence unavailable");
        }
    }

    public void attachInbound(UUID sellerId, UUID conversationId, String providerMessageId, String sealed) {
        if (sealed == null) return;
        MessageScope scope = new MessageScope(sellerId, conversationId, providerMessageId);
        try {
            List<InstagramMessageAttachment.Descriptor> descriptors = mapper.readValue(sealed, new TypeReference<>() {});
            for (var descriptor : descriptors) {
                insertInboundDescriptor(scope, descriptor);
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Media descriptor mapping unavailable");
        }
    }

    private void insertInboundDescriptor(MessageScope scope, InstagramMessageAttachment.Descriptor descriptor) {
        boolean supportedImage = "image".equals(descriptor.mediaType()) && descriptor.locator() != null;
        String status = supportedImage ? "PENDING" : "UNSUPPORTED";
        String locator = supportedImage ? descriptor.locator() : null;
        String failureReason = supportedImage ? null : "MEDIA_TYPE_UNSUPPORTED";
        jdbc.update("""
                INSERT INTO conversation_message_attachments(id,message_id,position,provider_type,media_type,status,source_locator,failure_reason)
                SELECT ?,id,?,?,?,?,?,? FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND role='CUSTOMER'
                ON CONFLICT (message_id,position) DO NOTHING
                """, descriptor.id(), descriptor.position(), descriptor.providerType(), descriptor.mediaType(),
                status, locator, failureReason, scope.sellerId(), scope.conversationId(), scope.providerMessageId());
    }

    public void attachProduct(ProductAttachmentSpec spec) {
        jdbc.update("""
                INSERT INTO conversation_message_attachments(id,message_id,position,provider_type,media_type,status,storage_ref,mime_type,size_bytes,product_id)
                SELECT ?,id,0,'image','image','READY',?,?,?,? FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND role='AI'
                ON CONFLICT (message_id,position) DO NOTHING
                """, UUID.randomUUID(), spec.url(), spec.mimeType(), spec.sizeBytes(), spec.productId(),
                spec.sellerId(), spec.conversationId(), spec.providerMessageId());
    }

    public void attachPrepared(PreparedAttachmentSpec spec) {
        OutboundProductMedia asset = spec.asset();
        long sizeBytes = asset.bytes() == null ? 1L : Math.max(asset.bytes(), 1L);
        String failureReason = "FAILED".equals(spec.status()) ? "MEDIA_DELIVERY_FAILED" : null;
        jdbc.update("""
                INSERT INTO conversation_message_attachments(id,message_id,position,provider_type,media_type,status,storage_ref,mime_type,size_bytes,product_id,thumbnail_url,duration_seconds,failure_reason)
                SELECT ?,id,?,?,?,?,?,?,?,?,?,?,? FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND role='AI'
                ON CONFLICT (message_id,position) DO UPDATE SET status=EXCLUDED.status, storage_ref=EXCLUDED.storage_ref,
                    mime_type=EXCLUDED.mime_type, thumbnail_url=EXCLUDED.thumbnail_url, duration_seconds=EXCLUDED.duration_seconds,
                    failure_reason=EXCLUDED.failure_reason, updated_at=now()
                """, UUID.randomUUID(), asset.position(), asset.mediaType(), asset.mediaType(), spec.status(),
                asset.url(), asset.mimeType(), sizeBytes, asset.productId(), asset.thumbnailUrl(),
                asset.durationSeconds(), failureReason, spec.sellerId(), spec.conversationId(), spec.providerMessageId());
    }

    public List<InstagramMessageAttachment> attachments(UUID sellerId, UUID conversationId, String providerMessageId) {
        return jdbc.query("""
                SELECT a.* FROM conversation_message_attachments a JOIN conversation_messages m ON m.id=a.message_id
                WHERE m.seller_id=? AND m.conversation_id=? AND m.provider_message_id=? ORDER BY a.position
                """, (row, index) -> mapAttachment(row), sellerId, conversationId, providerMessageId);
    }

    public Map<String, List<InstagramMessageAttachment>> attachmentsByMessageIds(
            UUID sellerId, UUID conversationId, Collection<String> providerMessageIds) {
        if (providerMessageIds == null || providerMessageIds.isEmpty()) {
            return Map.of();
        }
        String[] ids = providerMessageIds.stream()
                .filter(StringUtils::hasText)
                .distinct()
                .toArray(String[]::new);
        if (ids.length == 0) {
            return Map.of();
        }
        Map<String, List<InstagramMessageAttachment>> grouped = new LinkedHashMap<>();
        jdbc.query("""
                SELECT m.provider_message_id, a.*
                FROM conversation_message_attachments a
                JOIN conversation_messages m ON m.id=a.message_id
                WHERE m.seller_id=? AND m.conversation_id=? AND m.provider_message_id = ANY(?)
                ORDER BY m.provider_message_id, a.position
                """, ps -> {
            ps.setObject(1, sellerId);
            ps.setObject(2, conversationId);
            ps.setArray(3, ps.getConnection().createArrayOf("varchar", ids));
        }, row -> {
            String messageId = row.getString("provider_message_id");
            grouped.computeIfAbsent(messageId, ignored -> new ArrayList<>()).add(mapAttachment(row));
        });
        return grouped;
    }

    public ConversationDTOs.ChatMessage enrich(UUID sellerId, UUID conversationId, ConversationDTOs.ChatMessage message) {
        return applyAttachments(message, attachments(sellerId, conversationId, message.id()));
    }

    public List<ConversationDTOs.ChatMessage> enrichAll(
            UUID sellerId, UUID conversationId, List<ConversationDTOs.ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }
        List<String> messageIds = messages.stream()
                .map(ConversationDTOs.ChatMessage::id)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
        if (messageIds.isEmpty()) {
            return messages;
        }
        Map<String, List<InstagramMessageAttachment>> byMessage =
                attachmentsByMessageIds(sellerId, conversationId, messageIds);
        if (byMessage.isEmpty()) {
            return messages;
        }
        return messages.stream()
                .map(message -> applyAttachments(message, byMessage.get(message.id())))
                .toList();
    }

    private static ConversationDTOs.ChatMessage applyAttachments(
            ConversationDTOs.ChatMessage message, List<InstagramMessageAttachment> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return message;
        }
        long revision = attachments.stream().mapToLong(InstagramMessageAttachment::revision).sum();
        return new ConversationDTOs.ChatMessage(message.id(), message.role(), message.content(), message.createdAt(),
                message.clientSideCorrelationId(), message.deliveryStatus(), message.generationOutcome(), message.failureCategory(),
                message.sourceKind(), message.sourceSubtype(), message.attachmentCount(), attachments, revision);
    }

    private static InstagramMessageAttachment mapAttachment(ResultSet row) throws SQLException {
        UUID productId = row.getObject("product_id", UUID.class);
        String status = row.getString("status");
        String deliveryUrl = resolveCatalogDeliveryUrl(row, productId, status);
        return new InstagramMessageAttachment(
                row.getObject("id", UUID.class),
                row.getInt("position"),
                row.getString("provider_type"),
                row.getString("media_type"),
                status,
                row.getString("mime_type"),
                row.getObject("size_bytes", Long.class),
                row.getString("failure_reason"),
                row.getLong("revision"),
                productId,
                row.getString("thumbnail_url"),
                row.getObject("duration_seconds", Double.class),
                deliveryUrl);
    }

    private static String resolveCatalogDeliveryUrl(ResultSet row, UUID productId, String status) throws SQLException {
        if (productId == null || !"READY".equals(status)) {
            return null;
        }
        String storageRef = row.getString("storage_ref");
        return storageRef != null && storageRef.startsWith("https://res.cloudinary.com/") ? storageRef : null;
    }

    public static String context(UUID attachmentId) {
        return "instagram-message-media:" + attachmentId;
    }
}
