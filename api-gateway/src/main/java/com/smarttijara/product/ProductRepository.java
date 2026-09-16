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
import org.springframework.data.repository.query.Param;

public interface ProductRepository extends JpaRepository<Product, UUID> {

    Page<Product> findBySellerId(UUID sellerId, Pageable pageable);

    Optional<Product> findBySellerIdAndId(UUID sellerId, UUID id);

    Optional<Product> findFirstBySellerIdAndNameIgnoreCase(UUID sellerId, String name);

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

    /**
     * Find products whose AI ingestion is not yet SUCCESS, ordered by oldest update first.
     * The exclusion of recent rows (`updatedBefore`) prevents picking rows that the listener
     * is still actively retrying.
     */
    @Query("""
           SELECT p FROM Product p
           WHERE p.aiIngestionStatus <> :status
             AND (p.aiIngestionUpdatedAt IS NULL OR p.aiIngestionUpdatedAt < :updatedBefore)
             AND p.aiIngestionAttempts < :maxAttempts
           ORDER BY p.aiIngestionUpdatedAt ASC NULLS FIRST
           """)
    List<Product> findStaleIngestions(
            @Param("status") Product.AiIngestionStatus status,
            @Param("updatedBefore") Instant updatedBefore,
            @Param("maxAttempts") int maxAttempts,
            Pageable pageable
    );
}
