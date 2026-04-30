package com.smarttijara.product;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProductRepository extends JpaRepository<Product, UUID> {

    Page<Product> findBySellerId(UUID sellerId, Pageable pageable);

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
