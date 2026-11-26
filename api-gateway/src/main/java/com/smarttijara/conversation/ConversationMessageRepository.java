package com.smarttijara.conversation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ConversationMessageRepository extends JpaRepository<ConversationMessage, Long> {
    java.util.Optional<ConversationMessage> findBySellerIdAndConversationIdAndProviderMessageId(
            UUID sellerId, UUID conversationId, String providerMessageId);
    @Modifying
    @Query(value = """
            INSERT INTO conversation_messages (seller_id, conversation_id, integration_id,
                    provider_message_id, role, content, occurred_at, created_at, client_side_correlation_id)
            VALUES (:sellerId, :conversationId, :integrationId, :messageId, :role, :content,
                    :occurredAt, NOW(), :correlationId)
            ON CONFLICT (integration_id, provider_message_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("sellerId") UUID sellerId, @Param("conversationId") UUID conversationId,
            @Param("integrationId") UUID integrationId, @Param("messageId") String messageId,
            @Param("role") String role, @Param("content") String content,
            @Param("occurredAt") Instant occurredAt, @Param("correlationId") String correlationId);

    @Modifying
    @Query(value = """
            INSERT INTO conversation_messages (seller_id, conversation_id, integration_id,
                    provider_message_id, role, content, occurred_at, created_at, client_side_correlation_id,
                    source_kind, source_subtype, attachment_count, ai_processing_status)
            VALUES (:sellerId, :conversationId, :integrationId, :messageId, :role, :content,
                    :occurredAt, NOW(), :correlationId, :sourceKind, :sourceSubtype, :attachmentCount,
                    CASE WHEN :sourceKind IN ('AUXILIARY_EVENT','IGNORED_EVENT') THEN 'SKIPPED' ELSE NULL END)
            ON CONFLICT (integration_id, provider_message_id) DO NOTHING
            """, nativeQuery = true)
    int insertWithSourceMetadata(@Param("sellerId") UUID sellerId, @Param("conversationId") UUID conversationId,
            @Param("integrationId") UUID integrationId, @Param("messageId") String messageId,
            @Param("role") String role, @Param("content") String content, @Param("occurredAt") Instant occurredAt,
            @Param("correlationId") String correlationId, @Param("sourceKind") String sourceKind,
            @Param("sourceSubtype") String sourceSubtype, @Param("attachmentCount") Integer attachmentCount);

    @Query("""
            select m from ConversationMessage m
            where m.sellerId = :sellerId and m.conversationId = :conversationId and m.id < :beforeId
            order by m.id desc
            """)
    List<ConversationMessage> history(@Param("sellerId") UUID sellerId,
            @Param("conversationId") UUID conversationId, @Param("beforeId") long beforeId,
            Pageable pageable);
}
