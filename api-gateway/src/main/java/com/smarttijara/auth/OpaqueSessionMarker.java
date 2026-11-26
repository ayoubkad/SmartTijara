package com.smarttijara.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** One-way session fingerprint. This value is not a bearer credential. */
final class OpaqueSessionMarker {
    private OpaqueSessionMarker() { }

    static String fromCredential(String credential) {
        if (credential == null || credential.isBlank()) {
            return null;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(credential.getBytes(StandardCharsets.UTF_8));
            return "s1_" + HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required for session markers.", exception);
        }
    }
}
