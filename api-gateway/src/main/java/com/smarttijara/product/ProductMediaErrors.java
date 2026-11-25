package com.smarttijara.product;

import java.util.Map;

/** Merchant-visible explanations for product media rejections. */
public final class ProductMediaErrors {
    private static final Map<String, String> MESSAGES = Map.ofEntries(
            Map.entry("MEDIA_DURATION_INVALID", "Video duration must be greater than 0 and at most 25 seconds."),
            Map.entry("MEDIA_TOO_LARGE", "The file exceeds the maximum size allowed for this media type."),
            Map.entry("MEDIA_FORMAT_INVALID", "This file format is not allowed. Use JPG, PNG, or WebP for images and MP4, MOV, or WebM for video."),
            Map.entry("MEDIA_UNVERIFIED", "The uploaded file could not be verified. Please try the upload again."),
            Map.entry("MEDIA_FORBIDDEN", "This file does not belong to the current store."),
            Map.entry("MEDIA_LIMIT", "A product can have at most 3 images and 1 video."),
            Map.entry("MEDIA_COVER_INVALID", "Choose exactly one cover image."),
            Map.entry("MEDIA_POSITION_INVALID", "Image positions must be unique."),
            Map.entry("MEDIA_VIDEO_INVALID", "A product video cannot be marked as the cover."),
            Map.entry("MEDIA_TYPE_INVALID", "The media type is not valid."),
            Map.entry("MEDIA_STAGING_NOT_FOUND", "This upload expired before it was saved. Please choose the file again."),
            Map.entry("MEDIA_INVALID", "The product media could not be saved."));

    private ProductMediaErrors() {}

    public static String describe(String code) {
        return MESSAGES.getOrDefault(code, "The product media could not be saved.");
    }
}
