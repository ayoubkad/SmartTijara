package com.smarttijara.product;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.repository.query.Param;

public interface ProductRepository extends JpaRepository<Product, UUID> {

    Page<Product> findBySellerId(UUID sellerId, Pageable pageable);

    Optional<Product> findBySellerIdAndId(UUID sellerId, UUID id);

    Optional<Product> findFirstBySellerIdAndNameIgnoreCase(UUID sellerId, String name);

    @Query("select p.stockQuantity from Product p where p.sellerId = :sellerId and p.id = :productId")
    Optional<Integer> findCurrentStockQuantity(
            @Param("sellerId") UUID sellerId,
            @Param("productId") UUID productId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id = :id")
    Optional<Product> findByIdForUpdate(@Param("id") UUID id);

    @Modifying
    @Query("""
           UPDATE Product p
           SET p.stockQuantity = p.stockQuantity - :quantity,
               p.updatedAt = :updatedAt
           WHERE p.id = :productId
             AND p.sellerId = :sellerId
             AND (p.stockQuantity IS NULL OR p.stockQuantity >= :quantity)
           """)
    int decrementStockAtomically(
            @Param("productId") UUID productId,
            @Param("sellerId") UUID sellerId,
            @Param("quantity") int quantity,
            @Param("updatedAt") Instant updatedAt
    );

    @Modifying
    @Query("""
           UPDATE Product p
           SET p.stockQuantity = p.stockQuantity + :quantity,
               p.updatedAt = :updatedAt
           WHERE p.id = :productId
             AND p.sellerId = :sellerId
             AND p.stockQuantity IS NOT NULL
           """)
    int restockAtomically(
            @Param("productId") UUID productId,
            @Param("sellerId") UUID sellerId,
            @Param("quantity") int quantity,
            @Param("updatedAt") Instant updatedAt
    );

    /** Recheck actual embedding coverage, and slow capped failures instead of abandoning them. */
    @Query(value = """
           SELECT p.* FROM products p
           WHERE (p.ai_ingestion_status <> 'SUCCESS' OR NOT EXISTS (
               SELECT 1 FROM product_embeddings e WHERE
           """ + ProductIndexConsistencySql.CURRENT_EMBEDDING + """
           ))
             AND ((p.ai_ingestion_attempts < :maxAttempts
                   AND (p.ai_ingestion_updated_at IS NULL OR p.ai_ingestion_updated_at < :updatedBefore))
               OR (p.ai_ingestion_attempts >= :maxAttempts
                   AND (p.ai_ingestion_updated_at IS NULL OR p.ai_ingestion_updated_at < :slowRetryBefore)))
           ORDER BY p.ai_ingestion_updated_at ASC NULLS FIRST, p.id
           """, nativeQuery = true)
    List<Product> findRecoverableIngestions(
            @Param("updatedBefore") Instant updatedBefore,
            @Param("slowRetryBefore") Instant slowRetryBefore,
            @Param("maxAttempts") int maxAttempts,
            @Param("embeddingModelVersion") String embeddingModelVersion,
            Pageable pageable
    );
}
