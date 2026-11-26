package com.smarttijara.auth;

import com.smarttijara.auth.AuthDTOs.WhatsAppProvisioningStatus;
import com.smarttijara.security.SellerPlanResolver.SellerPlan;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface SellerRepository extends JpaRepository<Seller, UUID> {

    boolean existsByEmail(String email);

    Optional<Seller> findByEmail(String email);

    Optional<Seller> findByGoogleSubject(String googleSubject);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Seller s WHERE s.id = :sellerId")
    Optional<Seller> findByIdForUpdate(@Param("sellerId") UUID sellerId);

    /**
     * Atomically locks the row for the given email within the current transaction.
     * Prevents race conditions on concurrent registration/resume attempts (double-click, squatting).
     * If no row exists, returns empty — the caller must rely on the DB unique constraint
     * as a second line of defense for INSERT races.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Seller s WHERE s.email = :email")
    Optional<Seller> findByEmailForUpdate(@Param("email") String email);

    /**
     * Keyset-paginated, minimal projection for the periodic health-check job.
     * A cursor avoids both the memory cost of loading all READY sellers and the
     * progressively slower OFFSET scans on a large tenant base.
     */
    @Query("""
            SELECT new com.smarttijara.auth.WhatsAppConnectionTarget(s.id, s.whatsappInstanceName)
            FROM Seller s
            WHERE s.whatsappStatus = :status
              AND (:afterId IS NULL OR s.id > :afterId)
            ORDER BY s.id
            """)
    List<WhatsAppConnectionTarget> findWhatsAppConnectionTargets(
            @Param("status") WhatsAppProvisioningStatus status,
            @Param("afterId") UUID afterId,
            Pageable pageable
    );

    /**
     * Atomically moves a seller to DISCONNECTED. The affected-row count is a
     * precise state-change signal for idempotent webhook and scheduler handling.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE Seller s
            SET s.whatsappStatus = :disconnected
            WHERE s.id = :sellerId
              AND (s.whatsappStatus IS NULL OR (s.whatsappStatus <> :disconnected
                   AND s.whatsappStatus <> :manual))
            """)
    int markWhatsAppDisconnectedIfNeeded(
            @Param("sellerId") UUID sellerId,
            @Param("disconnected") WhatsAppProvisioningStatus disconnected,
            @Param("manual") WhatsAppProvisioningStatus manual
    );

    /** Avoids materializing seller PII/password data on the rate-limit hot path. */
    @Transactional(readOnly = true)
    @Query("SELECT s.plan FROM Seller s WHERE s.id = :sellerId")
    Optional<SellerPlan> findPlanById(@Param("sellerId") UUID sellerId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Seller s SET s.plan = :plan WHERE s.id = :sellerId")
    int updatePlanIfExists(@Param("sellerId") UUID sellerId, @Param("plan") SellerPlan plan);

    @Query("""
            SELECT s.id FROM Seller s
            WHERE s.whatsappStatus = :status
              AND s.createdAt < :createdBefore
              AND s.whatsappSetupAt IS NULL
            """)
    List<UUID> findIdsByWhatsAppStatusAndCreatedAtBefore(
            @Param("status") WhatsAppProvisioningStatus status,
            @Param("createdBefore") Instant createdBefore
    );
}
