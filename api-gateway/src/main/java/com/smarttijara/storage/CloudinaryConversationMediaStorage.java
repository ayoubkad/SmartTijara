package com.smarttijara.storage;

import com.cloudinary.Cloudinary;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class CloudinaryConversationMediaStorage implements ConversationMediaStorage {
    private static final String PREFIX = "smarttijara/conversations/";
    private final Cloudinary cloudinary;

    public CloudinaryConversationMediaStorage(Cloudinary cloudinary) { this.cloudinary = cloudinary; }

    @Override
    public String store(UUID attachmentId, byte[] bytes, String mimeType) {
        if (attachmentId == null || bytes == null || bytes.length == 0) throw new IllegalArgumentException("INVALID_MEDIA_STORAGE_REQUEST");
        String format = format(mimeType);
        String reference = PREFIX + attachmentId;
        try {
            Map<?, ?> uploaded = cloudinary.uploader().upload(bytes, Map.of("public_id", reference,
                    "resource_type", "image", "type", "authenticated", "format", format,
                    "overwrite", false, "unique_filename", false, "timeout", 20_000,
                    "connect_timeout", 10_000, "connection_request_timeout", 5_000));
            if (!reference.equals(uploaded.get("public_id")) || !"authenticated".equals(uploaded.get("type")))
                throw new IllegalStateException("MEDIA_STORAGE_REJECTED");
            return reference;
        } catch (Exception failure) {
            throw new IllegalStateException("MEDIA_STORAGE_FAILED");
        }
    }

    @Override
    public String read(String storageRef, String mimeType, Instant expiresAt) {
        validateReference(storageRef);
        if (expiresAt == null || !expiresAt.isAfter(Instant.now()) || expiresAt.isAfter(Instant.now().plusSeconds(3600)))
            throw new IllegalArgumentException("INVALID_MEDIA_ACCESS_EXPIRATION");
        String format = format(mimeType);
        try {
            return cloudinary.privateDownload(storageRef, format, Map.of("resource_type", "image", "type", "authenticated",
                    "expires_at", expiresAt.getEpochSecond(), "attachment", false, "secure", true));
        } catch (Exception failure) {
            throw new IllegalStateException("MEDIA_ACCESS_FAILED");
        }
    }

    @Override
    public void delete(String storageRef) {
        validateReference(storageRef);
        try {
            Map<?, ?> deleted = cloudinary.uploader().destroy(storageRef,
                    Map.of("resource_type", "image", "type", "authenticated", "invalidate", true,
                            "timeout", 20_000, "connect_timeout", 10_000, "connection_request_timeout", 5_000));
            if (!"ok".equals(deleted.get("result")) && !"not found".equals(deleted.get("result")))
                throw new IllegalStateException("MEDIA_DELETE_REJECTED");
        } catch (Exception failure) {
            throw new IllegalStateException("MEDIA_DELETE_FAILED");
        }
    }

    private static void validateReference(String reference) {
        if (reference == null || !reference.startsWith(PREFIX)) throw new IllegalArgumentException("INVALID_MEDIA_STORAGE_REFERENCE");
        String identifier = reference.substring(PREFIX.length());
        try {
            if (!UUID.fromString(identifier).toString().equals(identifier)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("INVALID_MEDIA_STORAGE_REFERENCE");
        }
    }

    private static String format(String mimeType) {
        if ("image/jpeg".equals(mimeType)) return "jpg";
        if ("image/png".equals(mimeType)) return "png";
        throw new IllegalArgumentException("INVALID_MEDIA_STORAGE_MIME");
    }
}
