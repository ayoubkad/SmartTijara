package com.smarttijara.product;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ProductDTOs {

    private ProductDTOs() {
    }

    public record CreateProductRequest(
            @NotBlank String name,
            @NotBlank String description,
            @NotNull @Positive BigDecimal price,
            @NotBlank String category,
            @NotNull @Positive Integer stockQuantity
    ) {
    }

    public record UpdateProductRequest(
            @NotBlank String name,
            @NotBlank String description,
            @NotNull @Positive BigDecimal price,
            @NotBlank String category,
            @NotNull @Positive Integer stockQuantity
    ) {
    }

    public record ProductResponse(
            UUID id,
            UUID sellerId,
            String name,
            String description,
            BigDecimal price,
            String category,
            Integer stockQuantity,
            String coverImageUrl,
            Instant createdAt,
            Instant updatedAt
    ) {
        public static ProductResponse fromEntity(Product product) {
            return new ProductResponse(
                    product.getId(),
                    product.getSellerId(),
                    product.getName(),
                    product.getDescription(),
                    product.getPrice(),
                    product.getCategory(),
                    product.getStockQuantity(),
                    product.getCoverImageUrl(),
                    product.getCreatedAt(),
                    product.getUpdatedAt()
            );
        }
    }

    public record BulkImportResponse(int importedCount, List<String> importErrors) {
    }
}
