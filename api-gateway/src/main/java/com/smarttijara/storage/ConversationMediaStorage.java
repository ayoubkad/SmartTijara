package com.smarttijara.storage;

import java.time.Instant;
import java.util.UUID;

public interface ConversationMediaStorage {
    String store(UUID attachmentId, byte[] bytes, String mimeType);
    String read(String storageRef, String mimeType, Instant expiresAt);
    void delete(String storageRef);
}
