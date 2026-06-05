package com.smarttijara.auth;

import com.smarttijara.auth.AuthDTOs.WhatsAppProvisioningStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SellerRepository extends JpaRepository<Seller, UUID> {

    boolean existsByEmail(String email);

    Optional<Seller> findByEmail(String email);

    /**
     * Atomically locks the row for the given email within the current transaction.
     * Prevents race conditions on concurrent registration/resume attempts (double-click, squatting).
     * If no row exists, returns empty — the caller must rely on the DB unique constraint
     * as a second line of defense for INSERT races.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Seller s WHERE s.email = :email")
    Optional<Seller> findByEmailForUpdate(@Param("email") String email);

    @Query("""
            SELECT s.id FROM Seller s
            WHERE s.whatsappStatus = :status
              AND s.createdAt < :createdBefore
            """)
    List<UUID> findIdsByWhatsAppStatusAndCreatedAtBefore(
            @Param("status") WhatsAppProvisioningStatus status,
            @Param("createdBefore") Instant createdBefore
    );
}
