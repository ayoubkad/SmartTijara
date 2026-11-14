package com.smarttijara.storage;

import java.util.UUID;
import org.springframework.web.multipart.MultipartFile;

public interface ImageStorageService {
    String uploadImage(MultipartFile file);

    default String uploadImage(UUID sellerId, MultipartFile file) {
        return uploadImage(file);
    }

    default void deleteImageByUrl(UUID sellerId, String imageUrl) {
        // Optional best-effort cleanup for tenant-scoped assets.
    }
}
