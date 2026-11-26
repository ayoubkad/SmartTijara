package com.smarttijara.product;

public record OutboundProductMedia(
        java.util.UUID productId,
        String mediaType,
        String url,
        String mimeType,
        Long bytes,
        String thumbnailUrl,
        Double durationSeconds,
        int position) {

    public static OutboundProductMedia from(ProductMedia row, int position) {
        return new OutboundProductMedia(row.getProductId(), row.getMediaType(), row.getDeliveryUrl(), row.getMimeType(),
                row.getBytes(), row.getThumbnailUrl(), row.getDurationSeconds(), position);
    }
}
