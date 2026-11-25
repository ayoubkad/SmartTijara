package com.smarttijara.product;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

public final class ProductDTOs {

    private ProductDTOs() {
    }

    public record MediaUploadSignatureRequest(
            @NotBlank @Pattern(regexp = "image|video") String mediaType) {}

    public record BatchMediaUploadSignatureRequest(
            @NotEmpty @Size(max = 4) List<@NotNull @Valid MediaUploadSignatureRequest> items) {}

    public record MediaUploadSignatureResponse(
            String cloudName,
            String apiKey,
            long timestamp,
            String signature,
            String folder,
            String publicId,
            String resourceType,
            List<String> allowedFormats,
            String eager,
            long maxFileSizeBytes,
            Double maxDurationSeconds) {}

    public record BatchMediaUploadSignatureResponse(
            List<MediaUploadSignatureResponse> signatures) {}

    public record ProductMediaInput(
            @NotBlank @Size(max = 512) String publicId,
            @NotBlank @Pattern(regexp = "image|video") String resourceType,
            @Min(0) @Max(2) int position,
            boolean isCover,
            Long version,
            @Size(max = 128) String cloudinarySignature,
            @Size(max = 32) String format,
            Long bytes,
            Integer width,
            Integer height) {
        public ProductMediaInput(String publicId, String resourceType, int position, boolean isCover) {
            this(publicId, resourceType, position, isCover, null, null, null, null, null, null);
        }
    }

    public record ProductMediaItem(
            UUID id,
            String mediaType,
            String resourceType,
            String publicId,
            String url,
            String deliveryUrl,
            String thumbnailUrl,
            String format,
            Long bytes,
            Double durationSeconds,
            int position,
            boolean isCover) {}

    public record CreateProductRequest(
            @NotBlank String name,
            @NotBlank String description,
            @NotNull @Positive BigDecimal price,
            @NotBlank String category,
            @NotNull @Positive Integer stockQuantity,
            @Valid @Size(max = 4) List<ProductMediaInput> media
    ) {
        public CreateProductRequest(String name, String description, BigDecimal price, String category, Integer stockQuantity) {
            this(name, description, price, category, stockQuantity, null);
        }
    }

    public record UpdateProductRequest(
            @NotBlank String name,
            @NotBlank String description,
            @NotNull @Positive BigDecimal price,
            @NotBlank String category,
            @NotNull @Positive Integer stockQuantity,
            @Valid @Size(max = 4) List<ProductMediaInput> media
    ) {
        public UpdateProductRequest(String name, String description, BigDecimal price, String category, Integer stockQuantity) {
            this(name, description, price, category, stockQuantity, null);
        }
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
            Instant updatedAt,
            List<ProductMediaItem> images,
            ProductMediaItem video
    ) {
        public static ProductResponse fromEntity(Product product) {
            return from(product, List.of());
        }

        public static ProductResponse from(Product product, List<ProductMedia> media) {
            List<ProductMediaItem> images = new ArrayList<>();
            ProductMediaItem video = null;
            List<ProductMedia> ordered = new ArrayList<>(media == null ? List.of() : media);
            ordered.sort(Comparator.comparing(ProductMedia::isCover).reversed().thenComparingInt(ProductMedia::getPosition));
            for (ProductMedia item : ordered) {
                ProductMediaItem mapped = toItem(item);
                if ("video".equals(item.getMediaType())) {
                    video = mapped;
                } else {
                    images.add(mapped);
                }
            }
            return new ProductResponse(
                    product.getId(), product.getSellerId(), product.getName(), product.getDescription(),
                    product.getPrice(), product.getCategory(), product.getStockQuantity(), product.getCoverImageUrl(),
                    product.getCreatedAt(), product.getUpdatedAt(), List.copyOf(images), video);
        }

        private static ProductMediaItem toItem(ProductMedia item) {
            return new ProductMediaItem(item.getId(), item.getMediaType(), item.getResourceType(), item.getPublicId(),
                    item.getUrl(), item.getDeliveryUrl(), item.getThumbnailUrl(), item.getFormat(), item.getBytes(),
                    item.getDurationSeconds(), item.getPosition(), item.isCover());
        }
    }

    public record BulkImportResponse(int importedCount, List<String> importErrors) {
    }
}
