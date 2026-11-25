package com.smarttijara.storage;

import java.util.List;
import java.util.UUID;

public final class CloudinaryMedia {
    public static final long MAX_IMAGE_BYTES = 10L * 1024 * 1024;
    public static final long MAX_VIDEO_BYTES = 50L * 1024 * 1024;
    public static final long MAX_WHATSAPP_VIDEO_BYTES = 16_777_216L;
    public static final double MAX_VIDEO_SECONDS = 25.0;

    private CloudinaryMedia() {}

    public record SignedUpload(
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

    public record SignedImageVerificationCommand(
            UUID sellerId,
            String publicId,
            Long version,
            String signature,
            String format,
            Long bytes,
            Integer width,
            Integer height) {}

    public record ResourceInspectionSpec(
            String cloudName,
            UUID sellerId,
            String publicId,
            String resourceType) {}

    public record InspectedAsset(
            String publicId,
            String resourceType,
            String format,
            String sourceUrl,
            String deliveryUrl,
            String thumbnailUrl,
            Long bytes,
            Double durationSeconds,
            Integer width,
            Integer height,
            String mimeType) {}
}
