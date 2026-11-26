package com.smarttijara.notification;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SellerNotificationRepository extends JpaRepository<SellerNotification, UUID> {

    List<SellerNotification> findBySellerIdOrderByCreatedAtDescIdDesc(UUID sellerId, Pageable pageable);

    Optional<SellerNotification> findBySellerIdAndId(UUID sellerId, UUID id);

    long countBySellerIdAndReadFalse(UUID sellerId);

    boolean existsBySellerIdAndTypeAndReferenceIdAndReadFalse(
            UUID sellerId,
            SellerNotificationType type,
            String referenceId
    );

    @Modifying
    @Query("UPDATE SellerNotification n SET n.read = true WHERE n.sellerId = :sellerId AND n.id = :id AND n.read = false")
    int markReadBySellerIdAndId(@Param("sellerId") UUID sellerId, @Param("id") UUID id);

    @Modifying
    @Query("UPDATE SellerNotification n SET n.read = true WHERE n.sellerId = :sellerId AND n.read = false")
    int markAllReadBySellerId(@Param("sellerId") UUID sellerId);
}
