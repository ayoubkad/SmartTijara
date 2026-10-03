package com.smarttijara.product;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Immutable snapshot published after a product is committed.
 * Holds field copies (not the JPA entity) so async/after-commit listeners
 * can never trigger LazyInitializationException, and so adding lazy
 * associations to Product cannot silently break ingestion.
 */
public record ProductCreatedEvent(
        UUID productId,
        UUID sellerId,
        String name,
        String description,
        BigDecimal price,
        String category,
        int stockQuantity
) {
    static ProductCreatedEvent fromEntity(Product product) {
        return new ProductCreatedEvent(
                product.getId(),
                product.getSellerId(),
                product.getName(),
                product.getDescription(),
                product.getPrice(),
                product.getCategory(),
                product.getStockQuantity()
        );
    }
}
