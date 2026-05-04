package com.smarttijara.product;

import java.util.UUID;

public record ProductDeletedEvent(
        UUID sellerId,
        UUID productId
) {
    public static ProductDeletedEvent fromEntity(Product product) {
        return new ProductDeletedEvent(
                product.getSellerId(),
                product.getId()
        );
    }
}
