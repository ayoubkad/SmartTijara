package com.smarttijara.instagram;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record InstagramMessageAttachment(
        UUID id,
        int position,
        String providerType,
        String mediaType,
        String status,
        String mimeType,
        Long sizeBytes,
        String failureReason,
        long revision,
        UUID productId,
        String thumbnailUrl,
        Double durationSeconds,
        String deliveryUrl) {

    public record Descriptor(UUID id, int position, String providerType, String mediaType, String locator) {
        @Override
        public String toString() {
            return "Descriptor[id=" + id + ", position=" + position + "]";
        }
    }
}
