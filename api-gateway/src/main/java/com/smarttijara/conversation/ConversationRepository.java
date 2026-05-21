package com.smarttijara.conversation;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ConversationRepository extends JpaRepository<Conversation, UUID> {

    Page<Conversation> findBySellerIdOrderByLastActivityDesc(UUID sellerId, Pageable pageable);

    Page<Conversation> findBySellerIdAndStatusOrderByPriorityScoreDescLastActivityDesc(
            UUID sellerId,
            String status,
            Pageable pageable
    );

    Optional<Conversation> findBySellerIdAndCustomerPhone(UUID sellerId, String customerPhone);

    List<Conversation> findBySellerIdAndStatusInOrderByLastActivityDesc(UUID sellerId, List<String> statuses);

    Optional<Conversation> findBySellerIdAndId(UUID sellerId, UUID id);

    @Query("select c.status as status, count(c) as count from Conversation c where c.sellerId = :sellerId group by c.status")
    List<StatusCountProjection> countBySellerIdGroupByStatus(@Param("sellerId") UUID sellerId);

    @Query("""
        SELECT c FROM Conversation c
        WHERE c.status = 'HUMAN_TAKEN'
          AND c.lastActivity < :cutoff
        """)
    List<Conversation> findStuckHumanTakenConversations(@Param("cutoff") Instant cutoff);

    interface StatusCountProjection {
        String getStatus();
        long getCount();
    }
}
