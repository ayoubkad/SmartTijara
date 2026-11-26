package com.smarttijara.conversation;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.repository.query.Param;

public interface ConversationRepository extends JpaRepository<Conversation, UUID> {

    Page<Conversation> findBySellerIdOrderByLastActivityDesc(UUID sellerId, Pageable pageable);

    Page<Conversation> findBySellerIdAndStatusOrderByPriorityScoreDescLastActivityDesc(
            UUID sellerId,
            String status,
            Pageable pageable
    );

    Page<Conversation> findBySellerIdAndChannelOrderByLastActivityDescIdDesc(
            UUID sellerId, String channel, Pageable pageable);

    Page<Conversation> findBySellerIdAndChannelAndStatusOrderByPriorityScoreDescLastActivityDescIdDesc(
            UUID sellerId, String channel, String status, Pageable pageable);

    Optional<Conversation> findBySellerIdAndCustomerPhone(UUID sellerId, String customerPhone);

    @Query("select c.id from Conversation c where c.sellerId = :sellerId and c.channel = 'WHATSAPP' and c.customerPhone = :phone")
    Optional<UUID> findOwnedWhatsAppIdByPhone(@Param("sellerId") UUID sellerId, @Param("phone") String phone);

    List<Conversation> findBySellerIdAndStatusInOrderByLastActivityDesc(UUID sellerId, List<String> statuses);

    Optional<Conversation> findBySellerIdAndId(UUID sellerId, UUID id);

    @Query("select c.channel from Conversation c where c.sellerId = :sellerId and c.id = :id")
    Optional<String> findOwnedChannel(@Param("sellerId") UUID sellerId, @Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Conversation c where c.sellerId = :sellerId and c.id = :id")
    Optional<Conversation> lockBySellerIdAndId(@Param("sellerId") UUID sellerId, @Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Conversation> findBySellerIdAndIntegrationIdAndChannelAndProviderExternalId(
            UUID sellerId, UUID integrationId, String channel, String providerExternalId);

    /** The integration's stored owner, rather than an inbound identifier, authorizes creation. */
    @Modifying
    @Query(value = """
            INSERT INTO conversations (id, seller_id, channel, integration_id, provider_external_id,
                    status, priority_score, last_activity, created_at, updated_at)
            SELECT :id, :sellerId, 'INSTAGRAM', :integrationId, :externalId,
                    'AI_HANDLING', 0, :occurredAt, NOW(), NOW()
            FROM seller_integrations i
            WHERE i.id = :integrationId AND i.seller_id = :sellerId AND i.provider = 'INSTAGRAM'
            ON CONFLICT (seller_id, integration_id, provider_external_id) DO NOTHING
            """, nativeQuery = true)
    int insertProviderConversation(@Param("id") UUID id, @Param("sellerId") UUID sellerId,
            @Param("integrationId") UUID integrationId, @Param("externalId") String externalId,
            @Param("occurredAt") Instant occurredAt);

    @Query("select c.status as status, count(c) as count from Conversation c where c.sellerId = :sellerId group by c.status")
    List<StatusCountProjection> countBySellerIdGroupByStatus(@Param("sellerId") UUID sellerId);

    @Query("""
            select c.status as status, count(c) as count from Conversation c
            where c.sellerId = :sellerId and c.channel = :channel group by c.status
            """)
    List<StatusCountProjection> countBySellerIdAndChannelGroupByStatus(
            @Param("sellerId") UUID sellerId, @Param("channel") String channel);

    @Query("""
        SELECT c FROM Conversation c
        WHERE c.status = 'HUMAN_TAKEN'
          AND c.lastActivity < :cutoff
        """)
    List<Conversation> findStuckHumanTakenConversations(@Param("cutoff") Instant cutoff);

    @Modifying
    @Query(value = "UPDATE orders SET conversation_id = NULL WHERE conversation_id = :conversationId", nativeQuery = true)
    int detachOrdersFromConversation(@Param("conversationId") UUID conversationId);

    @Query("SELECT c.customerAvatarPublicId FROM Conversation c WHERE c.sellerId = :sellerId AND c.channel = 'INSTAGRAM' AND c.customerAvatarPublicId IS NOT NULL")
    List<String> findInstagramAvatarPublicIdsBySellerId(@Param("sellerId") UUID sellerId);

    @Modifying
    @Query("UPDATE Conversation c SET c.customerAvatarUrl = NULL, c.customerAvatarPublicId = NULL WHERE c.sellerId = :sellerId AND c.channel = 'INSTAGRAM'")
    int clearInstagramAvatarsBySellerId(@Param("sellerId") UUID sellerId);

    interface StatusCountProjection {
        String getStatus();
        long getCount();
    }
}
